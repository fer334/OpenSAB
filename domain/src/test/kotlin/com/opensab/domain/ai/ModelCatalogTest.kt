package com.opensab.domain.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    private val gb = 1_000_000_000L

    @Test
    fun nonArm64OrLowRamIsClassifiedAsUnsupportedAndRecommendsNothing() {
        val x86 = DeviceAiHardware(totalRamBytes = 8 * gb, availableStorageBytes = 40 * gb, isArm64 = false)
        assertEquals(HardwareAiTier.UNSUPPORTED, AiModelCatalog.classify(x86))
        assertNull(AiModelCatalog.recommendedFor(x86))

        val ram3Gb = DeviceAiHardware(totalRamBytes = 3 * gb, availableStorageBytes = 40 * gb, isArm64 = true)
        assertEquals(HardwareAiTier.UNSUPPORTED, AiModelCatalog.classify(ram3Gb))
        assertNull(AiModelCatalog.recommendedFor(ram3Gb))
    }

    @Test
    fun fourGbOrMoreArm64DevicesRecommendOpenSabAssist() {
        val light = DeviceAiHardware(totalRamBytes = 6 * gb, availableStorageBytes = 20 * gb, isArm64 = true)
        assertEquals(HardwareAiTier.LIGHT, AiModelCatalog.classify(light))
        assertEquals("opensab-assist-0.5b-v1", AiModelCatalog.recommendedFor(light)?.id)

        val pixel7 = DeviceAiHardware(totalRamBytes = 8 * gb, availableStorageBytes = 30 * gb, isArm64 = true)
        assertEquals(HardwareAiTier.STANDARD, AiModelCatalog.classify(pixel7))
        assertEquals("opensab-assist-0.5b-v1", AiModelCatalog.recommendedFor(pixel7)?.id)

        val flagship = DeviceAiHardware(totalRamBytes = 12 * gb, availableStorageBytes = 40 * gb, isArm64 = true)
        assertEquals(HardwareAiTier.HIGH, AiModelCatalog.classify(flagship))
        assertEquals("opensab-assist-0.5b-v1", AiModelCatalog.recommendedFor(flagship)?.id)
    }

    @Test
    fun insufficientStorageMakesAssistModelIncompatible() {
        val lowStorage = DeviceAiHardware(totalRamBytes = 8 * gb, availableStorageBytes = 200_000_000L, isArm64 = true)
        assertFalse(AiModelCatalog.isCompatible(AiModelCatalog.ASSIST_MODEL, lowStorage))
        assertNull(AiModelCatalog.recommendedFor(lowStorage))
    }

    @Test
    fun assistModelCarriesValidHttpsUrlSha256AndAssistV1Format() {
        val hex64 = Regex("^[0-9a-fA-F]{64}$")
        assertEquals(1, AiModelCatalog.entries.size)
        val assist = AiModelCatalog.ASSIST_MODEL
        assertTrue(assist.supportsDirectDownload)
        assertTrue(assist.directDownloadUrl!!.startsWith("https://"))
        assertNotNull(assist.sha256)
        assertTrue(hex64.matches(assist.sha256!!))
        assertEquals(PromptFormat.ASSIST_V1, assist.promptFormat)
        assertEquals(PromptFormat.ASSIST_V1, AiModelCatalog.promptFormatFor(assist.id))
        assertEquals(PromptFormat.ASSIST_V1, AiModelCatalog.promptFormatFor(null))
    }

    @Test
    fun allowedDownloadUrlAcceptsOnlyOfficialReleaseAssets() {
        val prefix = AiModelCatalog.ALLOWED_RELEASE_URL_PREFIX
        assertTrue(AiModelCatalog.isAllowedDownloadUrl(AiModelCatalog.ASSIST_MODEL.directDownloadUrl!!))
        assertTrue(AiModelCatalog.isAllowedDownloadUrl("${prefix}assist-model-v2/model.litertlm"))

        val rejected = listOf(
            "",
            prefix,
            "${prefix.replaceFirst("https://", "http://")}v1/model.litertlm",
            "${prefix.replaceFirst("github.com/", "github.com.evil.example/")}v1/model.litertlm",
            "https://evil.example/model.litertlm",
            "https://github.com/someone/else/releases/download/v1/model.litertlm",
            "${prefix}../../../evil/model.litertlm",
            "${prefix}%2e%2e/%2e%2e/evil/model.litertlm",
            "${prefix}%252e%252e/evil/model.litertlm",
            "${prefix}v1/model.litertlm?redirect=https://evil.example",
            "${prefix}v1/model.litertlm#frag",
            "${prefix}v1/mo del.litertlm",
            "${prefix}v1\\model.litertlm",
        )
        rejected.forEach { url ->
            assertFalse("Expected rejection for '$url'", AiModelCatalog.isAllowedDownloadUrl(url))
        }
    }
}
