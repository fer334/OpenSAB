package com.opensab.app.source.update

import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateError
import com.opensab.domain.update.AppUpdateException
import com.opensab.domain.update.AppVersion
import com.opensab.domain.update.GitHubReleaseParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AndroidAppUpdateDownloaderTest {

    private lateinit var updatesDir: File

    @Before
    fun setUp() {
        updatesDir = Files.createTempDirectory("opensab-update-dl-test").toFile()
    }

    @After
    fun tearDown() {
        updatesDir.deleteRecursively()
    }

    private fun validZipPayload(extraPayloadSize: Int = 1024, manifest: ByteArray = byteArrayOf(3, 0, 8, 0)): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(manifest)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/payload.bin"))
            zip.write(ByteArray(extraPayloadSize) { (it % 251).toByte() })
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun rejectsPlainTextManifest() = runBlocking {
        assertInvalidArchive(validZipPayload(manifest = "<manifest/>".toByteArray()))
    }

    @Test
    fun rejectsWrongCrcInSecondEntry() = runBlocking {
        val bytes = validZipPayload()
        val centralHeader = byteArrayOf(0x50, 0x4b, 1, 2)
        val offset = (bytes.size - 4 downTo 0).first { i ->
            centralHeader.indices.all { bytes[i + it] == centralHeader[it] }
        }
        bytes[offset + 16] = bytes[offset + 16].inc()
        assertInvalidArchive(bytes)
    }

    private suspend fun assertInvalidArchive(bytes: ByteArray) {
        val client = OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(bytes.toResponseBody()).build()
        }.build()
        val result = AndroidAppUpdateDownloader(updatesDir, client)
            .download(sampleRelease(sizeBytes = bytes.size.toLong(), sha256 = sha256Hex(bytes)), { _, _ -> }, {})
        assertEquals(AppUpdateError.InvalidApk, (result.exceptionOrNull() as? AppUpdateException)?.error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancellationDuringStalledBodyReleasesDownloaderForRetry() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(131072)))
                .throttleBody(65536, 5, TimeUnit.SECONDS))
            val payload = validZipPayload()
            server.enqueue(MockResponse().setBody(Buffer().write(payload)))
            val url = server.url("/")
            val client = OkHttpClient.Builder()
                .addInterceptor { it.proceed(it.request().newBuilder().url(url).build()) }.build()
            val downloader = AndroidAppUpdateDownloader(updatesDir, client)
            val started = CountDownLatch(1)
            val job = async(Dispatchers.IO) {
                downloader.download(sampleRelease(sizeBytes = 131072), { _, _ -> started.countDown() }, {})
            }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            delay(100)
            job.cancel()
            withTimeout(2000) {
                job.join()
                assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
                assertTrue(
                    downloader.download(
                        sampleRelease(sizeBytes = payload.size.toLong(), sha256 = sha256Hex(payload)),
                        { _, _ -> },
                        {},
                    ).isSuccess
                )
            }
        }
    }

    private fun validZipWithoutManifest(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/README.txt"))
            zip.write("not an apk".toByteArray())
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun fakeMagicOnlyPayload(size: Int = 1024): ByteArray = ByteArray(size) { (it % 251).toByte() }.apply {
        this[0] = 0x50 // P
        this[1] = 0x4B // K
        this[2] = 0x03
        this[3] = 0x04
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sampleRelease(
        version: AppVersion = AppVersion(1, 0, 3),
        sizeBytes: Long = 1024L,
        sha256: String? = UNVERIFIABLE_SHA256,
        apkUrl: String = "${GitHubReleaseParser.ALLOWED_APK_URL_PREFIX}v1.0.3/OpenSAB-v1.0.3.apk",
    ) = AppReleaseInfo(
        tagName = version.tagName,
        version = version,
        releaseNotes = "Notes",
        apkUrl = apkUrl,
        apkSizeBytes = sizeBytes,
        apkSha256 = sha256,
        htmlUrl = "${GitHubReleaseParser.RELEASES_HTML_URL}/tag/${version.tagName}",
    )

    @Test
    fun downloadsVerifiesHeaderAndSha256AtomicallyRenamesAndCleansOldApks() = runBlocking {
        val staleApk = File(updatesDir, "opensab-1.0.1.apk").apply { writeText("old") }
        val stalePart = File(updatesDir, "opensab-1.0.2.apk.part").apply { writeText("part") }
        val payload = validZipPayload(128 * 1024)
        val release = sampleRelease(sizeBytes = payload.size.toLong(), sha256 = sha256Hex(payload))

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()

        val progressEvents = mutableListOf<Pair<Long, Long>>()
        var verifyingCalled = false

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(
            release = release,
            onProgress = { dl, total -> progressEvents += dl to total },
            onVerifying = { verifyingCalled = true },
        )

        assertTrue(result.isSuccess)
        val file = result.getOrThrow()
        assertTrue(file.exists())
        assertEquals("opensab-1.0.3.apk", file.name)
        assertEquals(payload.size.toLong(), file.length())
        assertTrue(verifyingCalled)
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(payload.size.toLong(), progressEvents.last().first)
        assertFalse("Old cached APK must be cleaned up", staleApk.exists())
        assertFalse("Stale partial file must be cleaned up", stalePart.exists())
        assertEquals(listOf("opensab-1.0.3.apk"), updatesDir.list()?.toList())
    }

    @Test
    fun rejectsNonZipPayloadAndDeletesPartFile() = runBlocking {
        val badPayload = "<html>not an apk</html>".toByteArray()
        val release = sampleRelease(sizeBytes = badPayload.size.toLong(), sha256 = sha256Hex(badPayload))
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(badPayload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.InvalidApk, err.error)
        assertTrue("No staged or final files may remain", updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsSha256MismatchAndDeletesPartFile() = runBlocking {
        val payload = validZipPayload(2048)
        val release = sampleRelease(sizeBytes = payload.size.toLong(), sha256 = "0".repeat(64))
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.ChecksumMismatch, err.error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun missingSha256FailsClosedWithoutHittingNetwork() = runBlocking {
        for (missing in listOf(null, "", "  ")) {
            var called = false
            val client = OkHttpClient.Builder()
                .addInterceptor {
                    called = true
                    error("should not be called")
                }
                .build()

            val result = AndroidAppUpdateDownloader(updatesDir, client)
                .download(sampleRelease(sha256 = missing), onProgress = { _, _ -> }, onVerifying = {})

            assertFalse(called)
            val err = result.exceptionOrNull() as AppUpdateException
            assertEquals(AppUpdateError.ChecksumMismatch, err.error)
            assertEquals("Missing SHA-256 checksum", err.message)
            assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun rejectsDisallowedApkUrlWithoutHittingNetwork() = runBlocking {
        var called = false
        val client = OkHttpClient.Builder()
            .addInterceptor {
                called = true
                error("should not be called")
            }
            .build()
        val release = sampleRelease(apkUrl = "https://evil.example/OpenSAB.apk")

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})

        assertFalse(called)
        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.InvalidApk, err.error)
    }

    @Test
    fun returnsHttpStatusFailureOnServerError() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("".toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(sampleRelease(), onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.HttpStatus(503), err.error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rethrowsCancellationExceptionAndCleansPartFile() = runBlocking {
        val slowBody = object : ResponseBody() {
            override fun contentType() = "application/vnd.android.package-archive".toMediaType()
            override fun contentLength() = 10_000_000L
            override fun source(): BufferedSource = object : Source {
                private var chunks = 0
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (chunks == 0) {
                        sink.write(validZipPayload(1024))
                        chunks++
                        return 1024L
                    }
                    Thread.sleep(50)
                    sink.write(ByteArray(1024))
                    chunks++
                    return 1024L
                }
                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(slowBody)
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        var rethrownCancellation = false
        val job = async {
            try {
                downloader.download(sampleRelease(sizeBytes = 10_000_000L), onProgress = { _, _ -> }, onVerifying = {})
            } catch (ce: CancellationException) {
                rethrownCancellation = true
                throw ce
            }
        }
        delay(80)
        job.cancel()
        runCatching { job.await() }

        assertTrue("CancellationException must be rethrown", rethrownCancellation)
        assertTrue("Part file must be deleted on cancel", updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsFakeZipWithOnlyMagicHeaderBytesAndDeletesPartFile() = runBlocking {
        val payload = fakeMagicOnlyPayload(2048)
        val release = sampleRelease(sizeBytes = payload.size.toLong(), sha256 = sha256Hex(payload))
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.InvalidApk, err.error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsValidZipMissingAndroidManifestAndDeletesPartFile() = runBlocking {
        val payload = validZipWithoutManifest()
        val release = sampleRelease(sizeBytes = payload.size.toLong(), sha256 = sha256Hex(payload))
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.InvalidApk, err.error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsTruncatedDownloadWhenByteCountLessThanReleaseSize() = runBlocking {
        val payload = validZipPayload(2048)
        val release = sampleRelease(sizeBytes = payload.size.toLong() + 1024L)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.ChecksumMismatch, err.error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun enforcesHardUpperWriteBoundForKnownAndUnknownReleaseSizes() = runBlocking {
        val oversizedPayload = validZipPayload(8192)
        val halfLimit = (oversizedPayload.size / 2).toLong()
        assertTrue("Test payload must be at least 200 bytes", halfLimit >= 100L)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversizedPayload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(
            updatesDir = updatesDir,
            client = client,
            maxUnknownSizeBytes = halfLimit,
        )

        val knownTooBig = downloader.download(
            release = sampleRelease(sizeBytes = halfLimit),
            onProgress = { _, _ -> },
            onVerifying = {},
        )
        assertTrue(knownTooBig.isFailure)
        assertEquals(AppUpdateError.ChecksumMismatch, (knownTooBig.exceptionOrNull() as AppUpdateException).error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())

        val unknownTooBig = downloader.download(
            release = sampleRelease(sizeBytes = 0L),
            onProgress = { _, _ -> },
            onVerifying = {},
        )
        assertTrue(unknownTooBig.isFailure)
        assertEquals(AppUpdateError.InvalidApk, (unknownTooBig.exceptionOrNull() as AppUpdateException).error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cleansStaleFilesBeforeCheckingAvailableDiskSpace() = runBlocking {
        File(updatesDir, "opensab-1.0.0.apk").writeText("stale-apk")
        File(updatesDir, "opensab-1.0.1.apk.part").writeText("stale-part")

        val payload = validZipPayload(1024)
        var staleFilesAtSpaceCheck = -1
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(
            updatesDir = updatesDir,
            client = client,
            usableSpaceProvider = { dir ->
                staleFilesAtSpaceCheck = dir.listFiles().orEmpty().size
                100L * 1024L * 1024L
            },
        )

        val result = downloader.download(
            release = sampleRelease(sizeBytes = payload.size.toLong(), sha256 = sha256Hex(payload)),
            onProgress = { _, _ -> },
            onVerifying = {},
        )

        assertTrue(result.isSuccess)
        assertEquals("Stale files must be deleted before checking free space", 0, staleFilesAtSpaceCheck)
    }

    @Test
    fun avoidsArithmeticOverflowInFreeSpaceCheck() = runBlocking {
        var networkHit = false
        val client = OkHttpClient.Builder()
            .addInterceptor {
                networkHit = true
                error("should not hit network")
            }
            .build()
        val downloader = AndroidAppUpdateDownloader(
            updatesDir = updatesDir,
            client = client,
            usableSpaceProvider = { 100L * 1024L * 1024L },
        )

        val result = downloader.download(
            release = sampleRelease(sizeBytes = Long.MAX_VALUE),
            onProgress = { _, _ -> },
            onVerifying = {},
        )

        assertFalse(networkHit)
        assertTrue(result.isFailure)
        assertEquals(AppUpdateError.InsufficientStorage, (result.exceptionOrNull() as AppUpdateException).error)
    }

    @Test
    fun mapsEnospcIoExceptionToInsufficientStorageInsteadOfNetwork() = runBlocking {
        val enospcBody = object : ResponseBody() {
            override fun contentType() = "application/vnd.android.package-archive".toMediaType()
            override fun contentLength() = 4096L
            override fun source(): BufferedSource = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    throw IOException("write failed: ENOSPC (No space left on device)")
                }
                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(enospcBody)
                    .build()
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val result = downloader.download(sampleRelease(sizeBytes = 4096L), onProgress = { _, _ -> }, onVerifying = {})

        assertTrue(result.isFailure)
        assertEquals(AppUpdateError.InsufficientStorage, (result.exceptionOrNull() as AppUpdateException).error)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancellingFirstDownloadCancelsOnlyItsOwnCallAndDoesNotAbortRetry() = runBlocking {
        val payload = validZipPayload(2048)
        val callNumber = AtomicInteger(0)
        val firstStarted = CountDownLatch(1)
        val firstCanceled = CountDownLatch(1)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (callNumber.incrementAndGet() == 1) {
                    firstStarted.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (!chain.call().isCanceled() && System.nanoTime() < deadline) {
                        Thread.sleep(10)
                    }
                    if (chain.call().isCanceled()) {
                        firstCanceled.countDown()
                    }
                    throw IOException("Canceled")
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(payload.toResponseBody())
                        .build()
                }
            }
            .build()

        val downloader = AndroidAppUpdateDownloader(updatesDir, client)
        val release = sampleRelease(sizeBytes = payload.size.toLong(), sha256 = sha256Hex(payload))

        val firstJob = async(Dispatchers.Default) {
            downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})
        }
        assertTrue(firstStarted.await(3, TimeUnit.SECONDS))
        firstJob.cancel()
        assertTrue("First call must be cancelled via coroutine cancellation", firstCanceled.await(3, TimeUnit.SECONDS))
        runCatching { firstJob.await() }

        val retryResult = downloader.download(release, onProgress = { _, _ -> }, onVerifying = {})
        assertTrue("Retry download must succeed cleanly", retryResult.isSuccess)
    }

    private companion object {
        /** Well-formed digest that matches no payload: for cases that must fail before it is checked. */
        val UNVERIFIABLE_SHA256 = "f".repeat(64)
    }
}
