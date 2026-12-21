package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelCatalogEntry
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Progress state of an in-app model download. */
sealed interface ModelDownloadState {
    data object Idle : ModelDownloadState
    data class Downloading(
        val modelId: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : ModelDownloadState
    data class Verifying(val modelId: String) : ModelDownloadState
    data class Failed(val modelId: String, val reason: String) : ModelDownloadState
}

/**
 * Streams a verified `.task` model directly into a unique staging file owned by [LocalModelStore],
 * with live progress, on-the-fly SHA-256 verification, and serialized cancellation-safe cleanup.
 *
 * Fails closed: the URL must pass [urlValidator] (official release assets only, by default), the
 * entry must carry a SHA-256 digest, and the stream is cut off as soon as it exceeds the declared
 * size (or [maxUnknownSizeBytes] when the entry declares none), so a hostile or broken server can
 * neither skip verification nor fill the disk.
 *
 * **Owner:** singleton DI container (`AiModule`).
 */
class LocalModelDownloader(
    private val modelStore: LocalModelStore,
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val urlValidator: (String) -> Boolean = AiModelCatalog::isAllowedDownloadUrl,
    private val maxUnknownSizeBytes: Long = DEFAULT_MAX_UNKNOWN_SIZE_BYTES,
) {
    private val downloadMutex = Mutex()
    private val _state = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    @Volatile
    private var activeCall: Call? = null

    fun cancel() {
        activeCall?.cancel()
    }

    suspend fun download(entry: AiModelCatalogEntry): Result<File> = withContext(ioDispatcher) {
        val url = entry.directDownloadUrl
            ?: return@withContext Result.failure(IllegalArgumentException("Model requires browser download"))
        if (!urlValidator(url)) {
            Log.w("Model download refused for ${entry.id}: disallowed URL")
            return@withContext failBeforeDownload(entry, IllegalArgumentException("Disallowed model download URL"))
        }
        val expectedSha = entry.sha256?.trim()
        if (expectedSha.isNullOrEmpty()) {
            Log.w("Model download refused for ${entry.id}: no SHA-256 digest")
            return@withContext failBeforeDownload(entry, IllegalArgumentException("Missing SHA-256 digest"))
        }
        val maxWriteBytes = if (entry.sizeBytes > 0L) entry.sizeBytes else maxUnknownSizeBytes

        downloadMutex.withLock {
            val usableBytes = modelStore.usableSpaceBytes()
            if (usableBytes > 0L && usableBytes < entry.requiredFreeBytes()) {
                val reason = "Not enough free storage space"
                _state.value = ModelDownloadState.Failed(entry.id, reason)
                return@withLock Result.failure(IOException(reason))
            }
            val staged = modelStore.createStagingFile()
            _state.value = ModelDownloadState.Downloading(entry.id, 0L, entry.sizeBytes)
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "OpenSAB-Android")
                .get()
                .build()

            val call = client.newCall(request)
            activeCall = call

            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val reason = "HTTP ${response.code}"
                        Log.w("Model download failed for ${entry.id}: $reason")
                        _state.value = ModelDownloadState.Failed(entry.id, reason)
                        return@withLock Result.failure(IOException(reason))
                    }
                    val body = response.body ?: run {
                        _state.value = ModelDownloadState.Failed(entry.id, "Empty response")
                        return@withLock Result.failure(IOException("Empty response"))
                    }

                    val totalBytes = body.contentLength().takeIf { it > 0L } ?: entry.sizeBytes
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(BUFFER_SIZE)
                    var downloaded = 0L
                    var lastReported = 0L
                    var sizeLimitExceeded = false

                    body.byteStream().use { input ->
                        staged.outputStream().buffered().use { output ->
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
                                if (downloaded - lastReported >= PROGRESS_EMIT_STEP_BYTES || downloaded >= totalBytes) {
                                    lastReported = downloaded
                                    _state.value = ModelDownloadState.Downloading(entry.id, downloaded, totalBytes)
                                }
                            }
                        }
                    }

                    if (sizeLimitExceeded) {
                        staged.delete()
                        val reason = "Download exceeded expected size"
                        Log.w("Model download for ${entry.id} exceeded $maxWriteBytes bytes")
                        _state.value = ModelDownloadState.Failed(entry.id, reason)
                        return@withLock Result.failure(IOException(reason))
                    }

                    _state.value = ModelDownloadState.Verifying(entry.id)
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        staged.delete()
                        val reason = "SHA-256 checksum mismatch"
                        Log.w("Model checksum mismatch for ${entry.id}")
                        _state.value = ModelDownloadState.Failed(entry.id, reason)
                        return@withLock Result.failure(IOException(reason))
                    }

                    val promoted = modelStore.promoteStagedFile(staged, entry.displayName, catalogId = entry.id)
                    if (promoted.isSuccess) {
                        Log.i("Model ${entry.id} downloaded and verified (${downloaded / BYTES_PER_MB} MB)")
                        _state.value = ModelDownloadState.Idle
                    } else {
                        val msg = promoted.exceptionOrNull()?.message ?: "Install failed"
                        _state.value = ModelDownloadState.Failed(entry.id, msg)
                    }
                    promoted
                }
            } catch (ce: CancellationException) {
                staged.delete()
                _state.value = ModelDownloadState.Idle
                throw ce
            } catch (e: Exception) {
                staged.delete()
                if (call.isCanceled()) {
                    _state.value = ModelDownloadState.Idle
                } else {
                    val reason = e.javaClass.simpleName
                    Log.w("Model download error for ${entry.id}: $reason")
                    _state.value = ModelDownloadState.Failed(entry.id, reason)
                }
                Result.failure(e)
            } finally {
                if (activeCall === call) {
                    activeCall = null
                }
            }
        }
    }

    private fun failBeforeDownload(entry: AiModelCatalogEntry, error: Exception): Result<File> {
        _state.value = ModelDownloadState.Failed(entry.id, error.message ?: error.javaClass.simpleName)
        return Result.failure(error)
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val DEFAULT_MAX_UNKNOWN_SIZE_BYTES = 1024L * 1024L * 1024L
        private const val PROGRESS_EMIT_STEP_BYTES = 256L * 1024L
        private const val BYTES_PER_MB = 1024L * 1024L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }
}
