package com.opensab.app.source.update

import android.system.ErrnoException
import android.system.OsConstants
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateError
import com.opensab.domain.update.AppUpdateException
import com.opensab.domain.update.GitHubReleaseParser
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipFile

/**
 * Streams a release APK into `cacheDir/updates/<version>.apk.part`, enforces exact byte count and
 * write bounds, verifies the mandatory SHA-256 digest (a release without one is refused before any
 * byte is fetched) and ZIP/APK structure (`AndroidManifest.xml`),
 * promotes it atomically to `<version>.apk`, and cleans up stale cached files.
 *
 * **Owner:** singleton DI graph (`UpdateModule`); serialized via an internal [Mutex] so only one
 * APK transfer runs at a time, with each HTTP [Call] bound strictly to its own coroutine's
 * cancellation.
 */
class AndroidAppUpdateDownloader(
    private val updatesDir: File,
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val minHeadroomBytes: Long = DEFAULT_HEADROOM_BYTES,
    private val usableSpaceProvider: (File) -> Long = { it.usableSpace },
    private val maxUnknownSizeBytes: Long = DEFAULT_MAX_APK_BYTES,
) : AppUpdateDownloader {

    private val downloadMutex = Mutex()

    override suspend fun download(
        release: AppReleaseInfo,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit,
        onVerifying: () -> Unit,
    ): Result<File> = withContext(ioDispatcher) {
        if (!GitHubReleaseParser.isAllowedApkUrl(release.apkUrl)) {
            return@withContext Result.failure(
                AppUpdateException(AppUpdateError.InvalidApk, "Disallowed APK URL")
            )
        }
        val expectedSha = release.apkSha256?.trim()
        if (expectedSha.isNullOrEmpty()) {
            Log.w("APK download refused for %s: no SHA-256 checksum published", release.tagName)
            return@withContext Result.failure(
                AppUpdateException(AppUpdateError.ChecksumMismatch, "Missing SHA-256 checksum")
            )
        }

        downloadMutex.withLock {
            updatesDir.mkdirs()
            cleanupAllFiles()

            val usable = usableSpaceProvider(updatesDir)
            if (usable > 0L && release.apkSizeBytes > 0L &&
                (usable <= minHeadroomBytes || usable - minHeadroomBytes < release.apkSizeBytes)
            ) {
                return@withLock Result.failure(
                    AppUpdateException(AppUpdateError.InsufficientStorage, "Insufficient storage")
                )
            }

            val safeVersion = release.version.toString().replace(Regex("[^0-9A-Za-z._-]"), "_")
            val finalFile = File(updatesDir, "opensab-$safeVersion.apk")
            val partFile = File(updatesDir, "opensab-$safeVersion.apk.part")
            partFile.delete()

            val request = Request.Builder()
                .url(release.apkUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "OpenSAB-Android")
                .get()
                .build()

            val call = client.newCall(request)
            // A normal completion handler would wait for the blocked read to finish.
            @OptIn(InternalCoroutinesApi::class)
            val cancelHandle = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }

            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.w("APK download HTTP %d for %s", response.code, release.tagName)
                        return@withLock Result.failure(
                            AppUpdateException(AppUpdateError.HttpStatus(response.code), "HTTP ${response.code}")
                        )
                    }
                    val body = response.body ?: return@withLock Result.failure(
                        AppUpdateException(AppUpdateError.InvalidApk, "Empty response body")
                    )

                    val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                    val maxWriteBytes = if (release.apkSizeBytes > 0L) {
                        release.apkSizeBytes
                    } else {
                        maxUnknownSizeBytes
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(BUFFER_SIZE)
                    var downloaded = 0L
                    var lastReported = 0L
                    var sizeLimitExceeded = false

                    body.byteStream().use { input ->
                        partFile.outputStream().buffered().use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                if (read.toLong() > maxWriteBytes - downloaded) {
                                    sizeLimitExceeded = true
                                    break
                                }
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloaded += read
                                if (downloaded - lastReported >= PROGRESS_STEP_BYTES ||
                                    (totalBytes > 0L && downloaded >= totalBytes)
                                ) {
                                    lastReported = downloaded
                                    onProgress(downloaded, totalBytes)
                                }
                            }
                        }
                    }

                    if (sizeLimitExceeded) {
                        partFile.delete()
                        val err = if (release.apkSizeBytes > 0L) {
                            AppUpdateError.ChecksumMismatch
                        } else {
                            AppUpdateError.InvalidApk
                        }
                        Log.w("Downloaded APK for %s exceeded byte limit (%d)", release.tagName, maxWriteBytes)
                        return@withLock Result.failure(
                            AppUpdateException(err, "Download exceeded maximum allowed size")
                        )
                    }

                    currentCoroutineContext().ensureActive()
                    onVerifying()

                    if (release.apkSizeBytes > 0L && downloaded != release.apkSizeBytes) {
                        partFile.delete()
                        Log.w(
                            "Downloaded APK for %s size mismatch: expected %d, got %d",
                            release.tagName,
                            release.apkSizeBytes,
                            downloaded,
                        )
                        return@withLock Result.failure(
                            AppUpdateException(
                                AppUpdateError.ChecksumMismatch,
                                "Downloaded byte count mismatch",
                            )
                        )
                    }

                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        partFile.delete()
                        Log.w("Downloaded APK for %s failed SHA-256 verification", release.tagName)
                        return@withLock Result.failure(
                            AppUpdateException(AppUpdateError.ChecksumMismatch, "SHA-256 mismatch")
                        )
                    }

                    if (!isValidApkArchive(partFile)) {
                        partFile.delete()
                        Log.w("Downloaded file for %s failed ZIP/AndroidManifest check", release.tagName)
                        return@withLock Result.failure(
                            AppUpdateException(AppUpdateError.InvalidApk, "Invalid APK archive")
                        )
                    }

                    moveAtomically(partFile, finalFile)
                    cleanupStaleFiles(keep = finalFile)
                    Log.i("Update %s downloaded and verified (%d bytes)", release.tagName, downloaded)
                    Result.success(finalFile)
                }
            } catch (ce: CancellationException) {
                partFile.delete()
                throw ce
            } catch (e: IOException) {
                partFile.delete()
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("APK download cancelled", e)
                }
                if (isOutOfSpace(e)) {
                    Log.w("APK download out of storage for %s", release.tagName)
                    Result.failure(AppUpdateException(AppUpdateError.InsufficientStorage, "Insufficient storage", e))
                } else {
                    Log.w("APK download IO error for %s: %s", release.tagName, e.javaClass.simpleName)
                    Result.failure(AppUpdateException(AppUpdateError.Network, "Network error", e))
                }
            } catch (e: Exception) {
                partFile.delete()
                Log.w("APK download error for %s: %s", release.tagName, e.javaClass.simpleName)
                Result.failure(AppUpdateException(AppUpdateError.Unknown, "Download failed", e))
            } finally {
                cancelHandle.dispose()
            }
        }
    }

    private suspend fun isValidApkArchive(file: File): Boolean = try {
        ZipFile(file).use { zip ->
            val buffer = ByteArray(8192)
            var foundManifest = false
            for (entry in zip.entries()) {
                val crc = CRC32()
                var size = 0L
                zip.getInputStream(entry).use { input ->
                    if (entry.name == ANDROID_MANIFEST_ENTRY) {
                        if (foundManifest || entry.isDirectory) return false
                        for (expected in AXML_HEADER) {
                            if (input.read() != expected) return false
                            crc.update(expected)
                            size++
                        }
                        foundManifest = true
                    }
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        crc.update(buffer, 0, count)
                        size += count
                    }
                }
                if (size != entry.size || crc.value != entry.crc) return false
            }
            foundManifest
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun moveAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun cleanupAllFiles() {
        updatesDir.listFiles().orEmpty().forEach { it.delete() }
    }

    private fun cleanupStaleFiles(keep: File) {
        updatesDir.listFiles().orEmpty()
            .filter { it.name != keep.name }
            .forEach { it.delete() }
    }

    companion object {
        const val CACHE_FOLDER = "updates"
        private val AXML_HEADER = intArrayOf(3, 0, 8, 0)
        private const val ANDROID_MANIFEST_ENTRY = "AndroidManifest.xml"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 64L * 1024L
        private const val DEFAULT_HEADROOM_BYTES = 8L * 1024L * 1024L
        private const val DEFAULT_MAX_APK_BYTES = 256L * 1024L * 1024L

        internal fun isOutOfSpace(throwable: Throwable): Boolean {
            val visited = HashSet<Throwable>()
            var current: Throwable? = throwable
            while (current != null && visited.add(current)) {
                val enospc = OsConstants.ENOSPC
                if (enospc != 0 && current is ErrnoException && current.errno == enospc) {
                    return true
                }
                val msg = current.message
                if (msg != null && (
                        msg.contains("ENOSPC", ignoreCase = true) ||
                            msg.contains("no space left", ignoreCase = true) ||
                            msg.contains("not enough space", ignoreCase = true) ||
                            msg.contains("disk full", ignoreCase = true)
                        )
                ) {
                    return true
                }
                current = current.cause
            }
            return false
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }
}
