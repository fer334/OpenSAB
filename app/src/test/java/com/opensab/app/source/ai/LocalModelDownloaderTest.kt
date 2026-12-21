package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelCatalogEntry
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.HardwareAiTier
import com.opensab.domain.ai.PromptFormat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class LocalModelDownloaderTest {

    private lateinit var rootDir: File
    private lateinit var store: LocalModelStore

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("opensab-dl-test").toFile()
        store = LocalModelStore(rootDir, minValidBytes = 16L)
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun downloadsVerifiesSha256AndInstallsModelAtomically() = runBlocking {
        val payload = ByteArray(128) { (it % 251).toByte() }.apply {
            this[0] = 0x50
            this[1] = 0x4B
            this[2] = 0x03
            this[3] = 0x04
        }
        val entry = AiModelCatalogEntry(
            id = "test-model",
            displayName = "Test Model",
            fileName = "test.task",
            sizeBytes = payload.size.toLong(),
            minRamGb = 4,
            minTier = HardwareAiTier.LIGHT,
            license = "Apache 2.0",
            directDownloadUrl = "${AiModelCatalog.ALLOWED_RELEASE_URL_PREFIX}test/test.task",
            sha256 = sha256Hex(payload),
            browserPageUrl = "https://models.example",
            promptFormat = PromptFormat.GENERIC_V1,
        )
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

        val downloader = LocalModelDownloader(store, client)
        val result = downloader.download(entry)

        assertTrue(result.isSuccess)
        assertEquals(ModelDownloadState.Idle, downloader.state.value)
        assertTrue(store.state.value is AiModelState.Installed)
        assertEquals(payload.size.toLong(), store.activeModelFile()?.length())
    }

    @Test
    fun checksumMismatchDeletesStagedFileAndEmitsFailed() = runBlocking {
        val payload = ByteArray(128) { 9 }
        val entry = AiModelCatalogEntry(
            id = "corrupt-model",
            displayName = "Corrupt",
            fileName = "corrupt.task",
            sizeBytes = payload.size.toLong(),
            minRamGb = 4,
            minTier = HardwareAiTier.LIGHT,
            license = "Apache 2.0",
            directDownloadUrl = "${AiModelCatalog.ALLOWED_RELEASE_URL_PREFIX}test/corrupt.task",
            sha256 = "0".repeat(64),
            browserPageUrl = "https://models.example",
            promptFormat = PromptFormat.GENERIC_V1,
        )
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

        val downloader = LocalModelDownloader(store, client)
        val result = downloader.download(entry)

        assertTrue(result.isFailure)
        assertTrue(downloader.state.value is ModelDownloadState.Failed)
        assertNull(store.activeModelFile())
        assertEquals(AiModelState.NotInstalled, store.state.value)
    }

    @Test
    fun httpErrorEmitsFailedWithoutInstallingModel() = runBlocking {
        val entry = AiModelCatalogEntry(
            id = "missing",
            displayName = "Missing",
            fileName = "missing.task",
            sizeBytes = 64L,
            minRamGb = 4,
            minTier = HardwareAiTier.LIGHT,
            license = "Apache 2.0",
            directDownloadUrl = "${AiModelCatalog.ALLOWED_RELEASE_URL_PREFIX}test/missing.task",
            sha256 = "0".repeat(64),
            browserPageUrl = "https://models.example",
            promptFormat = PromptFormat.GENERIC_V1,
        )
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("".toResponseBody())
                    .build()
            }
            .build()

        val downloader = LocalModelDownloader(store, client)
        val result = downloader.download(entry)

        assertTrue(result.isFailure)
        assertEquals(ModelDownloadState.Failed("missing", "HTTP 404"), downloader.state.value)
        assertNull(store.activeModelFile())
    }

    private fun taskPayload(size: Int = 128): ByteArray = ByteArray(size) { (it % 251).toByte() }.apply {
        this[0] = 0x50
        this[1] = 0x4B
        this[2] = 0x03
        this[3] = 0x04
    }

    private fun entry(
        payload: ByteArray,
        sha256: String? = sha256Hex(payload),
        url: String = "${AiModelCatalog.ALLOWED_RELEASE_URL_PREFIX}test/model.task",
        sizeBytes: Long = payload.size.toLong(),
    ) = AiModelCatalogEntry(
        id = "hardening-model",
        displayName = "Hardening",
        fileName = "model.task",
        sizeBytes = sizeBytes,
        minRamGb = 4,
        minTier = HardwareAiTier.LIGHT,
        license = "Apache 2.0",
        directDownloadUrl = url,
        sha256 = sha256,
        browserPageUrl = "https://models.example",
        promptFormat = PromptFormat.GENERIC_V1,
    )

    private class ServingClient(private val body: ByteArray) {
        var calls = 0
        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()
    }

    @Test
    fun missingSha256FailsClosedWithoutDownloading() = runBlocking {
        val payload = taskPayload()
        for (missing in listOf(null, "", "   ")) {
            val server = ServingClient(payload)
            val downloader = LocalModelDownloader(store, server.client)

            val result = downloader.download(entry(payload, sha256 = missing))

            assertTrue(result.isFailure)
            assertEquals("Missing SHA-256 digest", result.exceptionOrNull()?.message)
            assertEquals(0, server.calls)
            assertNull(store.activeModelFile())
            assertTrue(downloader.state.value is ModelDownloadState.Failed)
        }
    }

    @Test
    fun disallowedUrlIsRejectedWithoutDownloading() = runBlocking {
        val payload = taskPayload()
        val server = ServingClient(payload)
        val downloader = LocalModelDownloader(store, server.client)

        val result = downloader.download(entry(payload, url = "https://evil.example/model.task"))

        assertTrue(result.isFailure)
        assertEquals(0, server.calls)
        assertNull(store.activeModelFile())
        assertTrue(downloader.state.value is ModelDownloadState.Failed)
    }

    @Test
    fun injectedUrlValidatorDecidesWhichUrlsAreAccepted() = runBlocking {
        val payload = taskPayload()
        val server = ServingClient(payload)
        val downloader = LocalModelDownloader(store, server.client, urlValidator = { it.startsWith("https://mirror.test/") })

        assertTrue(downloader.download(entry(payload, url = "https://mirror.test/model.task")).isSuccess)
        assertEquals(1, server.calls)
    }

    @Test
    fun bodyLargerThanDeclaredSizeIsCutOffAndNothingIsInstalled() = runBlocking {
        val oversized = taskPayload(4096)
        val declared = oversized.copyOf(1024)
        val server = ServingClient(oversized)
        val downloader = LocalModelDownloader(store, server.client)

        val result = downloader.download(entry(declared))

        assertTrue(result.isFailure)
        assertEquals("Download exceeded expected size", result.exceptionOrNull()?.message)
        assertNull(store.activeModelFile())
        assertTrue(rootDir.listFiles().orEmpty().none { it.name.endsWith(".part") })
        assertTrue(downloader.state.value is ModelDownloadState.Failed)
    }

    @Test
    fun unknownDeclaredSizeFallsBackToTheConfiguredCap() = runBlocking {
        val oversized = taskPayload(4096)
        val server = ServingClient(oversized)
        val downloader = LocalModelDownloader(store, server.client, maxUnknownSizeBytes = 2048L)

        val result = downloader.download(entry(oversized, sizeBytes = 0L))

        assertTrue(result.isFailure)
        assertNull(store.activeModelFile())
    }
}
