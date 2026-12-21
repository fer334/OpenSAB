package com.opensab.domain.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Resolves the latest compatible OpenSAB Assist model entry, falling back to
 * [AiModelCatalog.ASSIST_MODEL] when offline or if the remote manifest is invalid.
 */
interface ModelCatalogRepository {
    suspend fun resolveLatest(): AiModelCatalogEntry
}

/**
 * Parses and validates the remote `manifest.json` describing the latest OpenSAB Assist model.
 *
 * Security & compatibility checks:
 * - Only HTTPS URLs accepted by [AiModelCatalog.isAllowedDownloadUrl] are accepted.
 * - SHA-256 digest must be 64 hex characters.
 * - Runtime version must fall within `[minRuntimeVersion, maxRuntimeVersion]` so an older APK
 *   never downloads a `.litertlm` built for a newer incompatible LiteRT-LM runtime.
 * - Prompt format must match [PromptFormat.ASSIST_V1].
 */
object ModelManifestParser {

    /** Current `litertlm-android` minor version bundled in this APK (`0.20.x`). */
    const val CURRENT_LITERTLM_RUNTIME_VERSION: Int = 20

    private const val UTF8_BOM = "﻿"
    private val hex64 = Regex("^[0-9a-fA-F]{64}$")
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class RemoteModelManifestDto(
        val schemaVersion: Int = 1,
        val id: String = "",
        val displayName: String = "",
        val fileName: String = "",
        val sizeBytes: Long = 0L,
        val minRamGb: Int = 4,
        val license: String = "Apache 2.0",
        val directDownloadUrl: String = "",
        val sha256: String = "",
        val browserPageUrl: String = "",
        val promptFormat: String = "",
        val minRuntimeVersion: Int = CURRENT_LITERTLM_RUNTIME_VERSION,
        val maxRuntimeVersion: Int = CURRENT_LITERTLM_RUNTIME_VERSION,
    )

    fun parse(
        rawJson: String,
        runtimeVersion: Int = CURRENT_LITERTLM_RUNTIME_VERSION,
    ): AiModelCatalogEntry? {
        val dto = try {
            json.decodeFromString<RemoteModelManifestDto>(rawJson.removePrefix(UTF8_BOM))
        } catch (_: Exception) {
            return null
        }

        if (dto.schemaVersion != 1) return null
        if (dto.id.isBlank() || dto.displayName.isBlank()) return null
        if (!dto.fileName.endsWith(".litertlm")) return null
        if (dto.sizeBytes <= 0L) return null
        if (dto.minRamGb !in 2..32) return null
        if (!AiModelCatalog.isAllowedDownloadUrl(dto.directDownloadUrl.trim())) return null
        if (!hex64.matches(dto.sha256)) return null
        if (dto.promptFormat != PromptFormat.ASSIST_V1.name) return null
        if (runtimeVersion !in dto.minRuntimeVersion..dto.maxRuntimeVersion) return null

        val tier = when {
            dto.minRamGb < 7 -> HardwareAiTier.LIGHT
            dto.minRamGb < 12 -> HardwareAiTier.STANDARD
            else -> HardwareAiTier.HIGH
        }

        return AiModelCatalogEntry(
            id = dto.id.trim(),
            displayName = dto.displayName.trim(),
            fileName = dto.fileName.trim(),
            sizeBytes = dto.sizeBytes,
            minRamGb = dto.minRamGb,
            minTier = tier,
            license = dto.license.ifBlank { "Apache 2.0" },
            directDownloadUrl = dto.directDownloadUrl.trim(),
            sha256 = dto.sha256.lowercase(),
            browserPageUrl = dto.browserPageUrl.ifBlank { AiModelCatalog.ASSIST_MODEL.browserPageUrl },
            promptFormat = PromptFormat.ASSIST_V1,
        )
    }
}
