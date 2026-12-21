package com.opensab.domain.ai

/** Hardware capability snapshot used to recommend an on-device local LLM. */
data class DeviceAiHardware(
    val totalRamBytes: Long,
    val availableStorageBytes: Long,
    val isArm64: Boolean,
    val isMeteredNetwork: Boolean = false,
) {
    /** Total physical RAM rounded to whole gigabytes (binary-friendly threshold). */
    val totalRamGb: Int
        get() = ((totalRamBytes + BYTES_PER_GB / 2) / BYTES_PER_GB).toInt().coerceAtLeast(0)

    private companion object {
        const val BYTES_PER_GB = 1_000_000_000L
    }
}

/** Coarse hardware tier that maps a phone's RAM & ABI to an appropriate model size. */
enum class HardwareAiTier {
    UNSUPPORTED,
    LIGHT,
    STANDARD,
    HIGH,
}

/** One verified LiteRT / MediaPipe `.task` model entry offered in Settings. */
data class AiModelCatalogEntry(
    val id: String,
    val displayName: String,
    val fileName: String,
    val sizeBytes: Long,
    val minRamGb: Int,
    val minTier: HardwareAiTier,
    val license: String,
    val directDownloadUrl: String?,
    val sha256: String?,
    val browserPageUrl: String,
    val promptFormat: PromptFormat,
) {
    val supportsDirectDownload: Boolean get() = directDownloadUrl != null

    /** Storage headroom required before starting a download (file size + 256 MiB margin). */
    fun requiredFreeBytes(): Long = sizeBytes + STORAGE_HEADROOM_BYTES

    private companion object {
        const val STORAGE_HEADROOM_BYTES = 256L * 1024L * 1024L
    }
}

/**
 * Built-in catalog containing the dedicated OpenSAB Assist model.
 *
 * OpenSAB downloads the verified `.litertlm` bundle directly over HTTPS from GitHub Releases and
 * checks its pinned SHA-256 digest before enabling on-device AI — no accounts, no Play Services,
 * and no third-party model hubs.
 */
object AiModelCatalog {

    /**
     * Public manifest URL checked when opening Local AI settings so newer model releases
     * become available without reinstalling the APK.
     */
    const val MANIFEST_URL: String =
        "https://github.com/subenoeva/OpenSAB/releases/download/assist-model-manifest/manifest.json"

    /** Only model downloads hosted under this official release prefix are accepted from manifests. */
    const val ALLOWED_RELEASE_URL_PREFIX: String =
        "https://github.com/subenoeva/OpenSAB/releases/download/"

    val ASSIST_MODEL: AiModelCatalogEntry = AiModelCatalogEntry(
        id = "opensab-assist-0.5b-v1",
        displayName = "OpenSAB Assist 0.5B v1",
        fileName = "opensab-assist-0.5b-v1-int8.litertlm",
        sizeBytes = 509_804_544L,
        minRamGb = 4,
        minTier = HardwareAiTier.LIGHT,
        license = "Apache 2.0",
        directDownloadUrl = "https://github.com/subenoeva/OpenSAB/releases/download/assist-model-v1/opensab-assist-0.5b-v1-int8.litertlm",
        sha256 = "bc3345ed3654528238a155bd715dad83f0a13e2fbdb59f6257746a32e1d95e75",
        browserPageUrl = "https://github.com/subenoeva/OpenSAB/releases/tag/assist-model-v1",
        promptFormat = PromptFormat.ASSIST_V1,
    )

    val entries: List<AiModelCatalogEntry> = listOf(ASSIST_MODEL)

    /**
     * True only for an HTTPS asset under [ALLOWED_RELEASE_URL_PREFIX] with no query, fragment,
     * whitespace, backslash or (possibly percent-encoded) dot segment that could climb out of it.
     */
    fun isAllowedDownloadUrl(url: String): Boolean {
        if (!url.startsWith(ALLOWED_RELEASE_URL_PREFIX)) return false
        val suffix = url.substring(ALLOWED_RELEASE_URL_PREFIX.length)
        if (suffix.isEmpty()) return false
        if (suffix.any { it.isWhitespace() || it.isISOControl() || it in FORBIDDEN_URL_CHARS }) return false
        if ('%' in suffix) return false
        return suffix.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    private val FORBIDDEN_URL_CHARS = setOf('?', '#', '\\')

    fun promptFormatFor(catalogId: String?): PromptFormat {
        if (catalogId == null) return PromptFormat.ASSIST_V1
        entries.firstOrNull { it.id == catalogId }?.let { return it.promptFormat }
        return PromptFormat.ASSIST_V1
    }

    fun classify(hardware: DeviceAiHardware): HardwareAiTier {
        if (!hardware.isArm64 || hardware.totalRamGb < 4) return HardwareAiTier.UNSUPPORTED
        return when {
            hardware.totalRamGb < 7 -> HardwareAiTier.LIGHT
            hardware.totalRamGb < 12 -> HardwareAiTier.STANDARD
            else -> HardwareAiTier.HIGH
        }
    }

    fun isCompatible(entry: AiModelCatalogEntry, hardware: DeviceAiHardware): Boolean {
        if (!hardware.isArm64) return false
        return hardware.totalRamGb >= entry.minRamGb &&
            hardware.availableStorageBytes >= entry.requiredFreeBytes()
    }

    /** Returns [ASSIST_MODEL] if it fits [hardware], or `null` if the device is unsupported. */
    fun recommendedFor(hardware: DeviceAiHardware): AiModelCatalogEntry? {
        if (classify(hardware) == HardwareAiTier.UNSUPPORTED) return null
        return ASSIST_MODEL.takeIf { isCompatible(it, hardware) }
    }
}
