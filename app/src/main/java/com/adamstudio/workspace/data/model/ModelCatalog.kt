package com.adamstudio.workspace.data.model

enum class ModelCategory(val label: String) {
    FEATURED("Featured"),
    GEMINI("Gemini"),
    CUSTOM("Custom"),
}

data class ThinkingLevelMeta(
    val level: ThinkingLevel,
    val label: String,
    val shortDesc: String,
    val apiValue: String?,
)

data class ThinkingCapabilities(
    val supported: Boolean,
    val canDisable: Boolean,
    val supportedLevels: List<ThinkingLevel>,
    val defaultLevel: ThinkingLevel,
    val note: String,
)

data class ModelInfo(
    val id: String,
    val name: String,
    val description: String,
    val inputPricePerMillion: Double,
    val outputPricePerMillion: Double,
    val contextLimit: Int,
    val contextLabel: String,
    val releaseDate: String,
    val isNew: Boolean = false,
    val categories: List<ModelCategory>,
    val thinking: ThinkingCapabilities? = null,
)

data class MediaModelPreset(
    val id: String,
    val name: String,
    val description: String,
    val badge: String = "DEFAULT",
)

object ModelCatalog {
    const val DEFAULT_MODEL_ID = "gemini-helium"
    const val DEFAULT_FAST_MODEL_ID = "gemini-3.8-flash"
    const val DEFAULT_IMAGE_MODEL_ID = "gemini-3.1-flash-lite-image"
    const val DEFAULT_TTS_MODEL_ID = "gemini-3.8-flash-tts"
    val IMAGE_CAPABLE_FALLBACK_MODELS = listOf(
        "gemini-3.1-flash-lite-image",
    )

    val PRESET_IMAGE_MODELS: List<MediaModelPreset> = listOf(
        MediaModelPreset(
            id = DEFAULT_IMAGE_MODEL_ID,
            name = "Nano Banana 2 Lite",
            description = "Gemini 3.1 Flash Lite Image — model generate & edit gambar default yang paling hemat dan tersedia di Google AI Studio.",
            badge = "DEFAULT",
        ),
    )

    val PRESET_TTS_MODELS: List<MediaModelPreset> = listOf(
        MediaModelPreset(
            id = DEFAULT_TTS_MODEL_ID,
            name = "Gemini 3.8 Flash TTS",
            description = "Model Text-to-Speech terbaru untuk narasi voiceover Remotion & audio WAV.",
            badge = "DEFAULT",
        ),
    )

    fun normalizeModelIdInput(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("models/", ignoreCase = true)) {
            trimmed.substringAfter('/').trim()
        } else {
            trimmed
        }
    }

    fun resolveLiveUiSubAgentModel(
        explicitModel: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        enableTieredRouting: Boolean = false,
        fastModelOverride: String = "",
        reviewModelOverride: String = "",
        fallbackModel: String = DEFAULT_FAST_MODEL_ID,
    ): String {
        val explicit = normalizeModelIdInput(explicitModel)
        if (explicit.isNotBlank()) return explicit
        val fastOverride = normalizeModelIdInput(fastModelOverride)
        if (fastOverride.isNotBlank()) return fastOverride
        val normalizedUrl = geminiBaseUrl.trim()
        val isOfficialGoogleEndpoint = normalizedUrl.isEmpty() ||
            normalizedUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)
        if (isOfficialGoogleEndpoint) {
            return normalizeModelIdInput(fallbackModel).ifBlank { DEFAULT_FAST_MODEL_ID }
        }
        return resolveTieredModel(
            primaryModel = DEFAULT_MODEL_ID,
            task = HarnessModelTask.SUBAGENT_EXPLORATION,
            geminiBaseUrl = geminiBaseUrl,
            enableTieredRouting = enableTieredRouting,
            fastModelOverride = fastModelOverride,
            reviewModelOverride = reviewModelOverride,
            fallbackModel = fallbackModel,
        )
    }

    val THINKING_LEVEL_META: Map<ThinkingLevel, ThinkingLevelMeta> = mapOf(
        ThinkingLevel.OFF to ThinkingLevelMeta(ThinkingLevel.OFF, "Off", "Tanpa reasoning tambahan", "OFF"),
        ThinkingLevel.MINIMAL to ThinkingLevelMeta(ThinkingLevel.MINIMAL, "Minimal", "Ultra-cepat, reasoning ringan", "MINIMAL"),
        ThinkingLevel.LOW to ThinkingLevelMeta(ThinkingLevel.LOW, "Low", "Cepat untuk task harian", "LOW"),
        ThinkingLevel.MEDIUM to ThinkingLevelMeta(ThinkingLevel.MEDIUM, "Medium", "Seimbang untuk coding & analisis", "MEDIUM"),
        ThinkingLevel.HIGH to ThinkingLevelMeta(ThinkingLevel.HIGH, "High", "Deep reasoning & arsitektur kompleks", "HIGH"),
        ThinkingLevel.XHIGH to ThinkingLevelMeta(ThinkingLevel.XHIGH, "X-High", "Reasoning ekstra dalam untuk tugas tersulit", "XHIGH"),
    )

    val PRESET_MODELS: List<ModelInfo> = listOf(
        ModelInfo(
            id = "gemini-helium",
            name = "Gemini Helium",
            description = "Model flagship terbaru dari Gemini dengan konteks 1M token, agentic workflow, multimodal, dan dukungan X-High reasoning.",
            inputPricePerMillion = 1.5,
            outputPricePerMillion = 7.5,
            contextLimit = 1_048_576,
            contextLabel = "1M context",
            releaseDate = "Dec 2026",
            isNew = true,
            categories = listOf(ModelCategory.FEATURED, ModelCategory.GEMINI),
            thinking = ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(
                    ThinkingLevel.MINIMAL,
                    ThinkingLevel.LOW,
                    ThinkingLevel.MEDIUM,
                    ThinkingLevel.HIGH,
                    ThinkingLevel.XHIGH,
                ),
                defaultLevel = ThinkingLevel.HIGH,
                note = "Gemini Helium mendukung Minimal, Low, Medium, High, dan X-High.",
            ),
        ),
        ModelInfo(
            id = "gemini-4-hydrogen",
            name = "Gemini 4 Hydrogen",
            description = "Model flagship generasi sebelumnya untuk eksekusi cepat, arsitektur web kompleks, agentic workflow, dan multimodal.",
            inputPricePerMillion = 1.5,
            outputPricePerMillion = 7.5,
            contextLimit = 1_000_000,
            contextLabel = "All context lengths",
            releaseDate = "Nov 13, 2026",
            isNew = false,
            categories = listOf(ModelCategory.FEATURED, ModelCategory.GEMINI),
            thinking = ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(
                    ThinkingLevel.LOW,
                    ThinkingLevel.MEDIUM,
                    ThinkingLevel.HIGH,
                    ThinkingLevel.XHIGH,
                ),
                defaultLevel = ThinkingLevel.HIGH,
                note = "Model flagship reasoning: mendukung Low, Medium, High, dan X-High.",
            ),
        ),
        ModelInfo(
            id = "gemini-3.8-flash",
            name = "Gemini 3.8 Flash",
            description = "Model Flash generasi terbaru berlatensi rendah untuk eksplorasi repo, ringkasan konteks cepat, dan transkripsi audio.",
            inputPricePerMillion = 0.15,
            outputPricePerMillion = 0.6,
            contextLimit = 1_000_000,
            contextLabel = "1M context",
            releaseDate = "2026",
            categories = listOf(ModelCategory.FEATURED, ModelCategory.GEMINI),
            thinking = ThinkingCapabilities(
                supported = true,
                canDisable = true,
                supportedLevels = listOf(
                    ThinkingLevel.OFF,
                    ThinkingLevel.MINIMAL,
                    ThinkingLevel.LOW,
                    ThinkingLevel.MEDIUM,
                    ThinkingLevel.HIGH,
                ),
                defaultLevel = ThinkingLevel.MEDIUM,
                note = "Seri Flash mendukung penuh Off, Minimal, Low, Medium, dan High.",
            ),
        ),
    )

    fun getModelThinkingCapabilities(modelId: String): ThinkingCapabilities {
        PRESET_MODELS.find { it.id == modelId }?.thinking?.let { return it }
        val id = modelId.lowercase().trim()

        if (
            Regex("gemini-1\\.").containsMatchIn(id) ||
            (Regex("gemini-2\\.0").containsMatchIn(id) && !id.contains("thinking")) ||
            Regex("gemma|embedding|imagen|veo").containsMatchIn(id)
        ) {
            return ThinkingCapabilities(
                supported = false,
                canDisable = true,
                supportedLevels = emptyList(),
                defaultLevel = ThinkingLevel.OFF,
                note = "Model generasi ini tidak menggunakan parameter thinkingLevel.",
            )
        }

        if (Regex("gemini-2\\.0.*thinking").containsMatchIn(id)) {
            return ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(ThinkingLevel.MEDIUM),
                defaultLevel = ThinkingLevel.MEDIUM,
                note = "Thinking aktif otomatis pada seri 2.0 Thinking.",
            )
        }

        if (Regex("gemini-2\\.5-pro").containsMatchIn(id)) {
            return ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
                defaultLevel = ThinkingLevel.MEDIUM,
                note = "Gemini 2.5 Pro mewajibkan thinking aktif (Low / Medium / High).",
            )
        }

        if (Regex("gemini-2\\.5").containsMatchIn(id)) {
            return ThinkingCapabilities(
                supported = true,
                canDisable = true,
                supportedLevels = listOf(ThinkingLevel.OFF, ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
                defaultLevel = ThinkingLevel.MEDIUM,
                note = "Seri Gemini 2.5 Flash mendukung Off, Low, Medium, dan High.",
            )
        }

        if (Regex("pro|ultra|hydrogen|neon|deep").containsMatchIn(id) && !id.contains("flash")) {
            return ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(
                    ThinkingLevel.LOW,
                    ThinkingLevel.MEDIUM,
                    ThinkingLevel.HIGH,
                    ThinkingLevel.XHIGH,
                ),
                defaultLevel = ThinkingLevel.HIGH,
                note = "Model flagship Pro/Reasoning mendukung Low, Medium, High, dan X-High.",
            )
        }

        return ThinkingCapabilities(
            supported = true,
            canDisable = true,
            supportedLevels = listOf(
                ThinkingLevel.OFF,
                ThinkingLevel.MINIMAL,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
            ),
            defaultLevel = ThinkingLevel.MEDIUM,
            note = "Model Gemini modern (Flash/Lite) mendukung Off, Minimal, Low, Medium, High.",
        )
    }

    fun resolveValidThinkingLevel(modelId: String, desired: ThinkingLevel): ThinkingLevel {
        val caps = getModelThinkingCapabilities(modelId)
        if (!caps.supported || caps.supportedLevels.isEmpty()) return ThinkingLevel.OFF
        if (caps.supportedLevels.contains(desired)) return desired
        return when (desired) {
            ThinkingLevel.OFF -> if (caps.supportedLevels.contains(ThinkingLevel.MINIMAL)) {
                ThinkingLevel.MINIMAL
            } else {
                caps.supportedLevels.first()
            }
            ThinkingLevel.MINIMAL -> if (caps.supportedLevels.contains(ThinkingLevel.LOW)) {
                ThinkingLevel.LOW
            } else {
                caps.supportedLevels.first()
            }
            ThinkingLevel.XHIGH -> if (caps.supportedLevels.contains(ThinkingLevel.HIGH)) {
                ThinkingLevel.HIGH
            } else {
                caps.defaultLevel
            }
            else -> caps.defaultLevel
        }
    }

    fun getModelInfo(modelId: String): ModelInfo {
        return PRESET_MODELS.find { it.id == modelId } ?: ModelInfo(
            id = modelId,
            name = modelId,
            description = "Custom model identifier forwarded directly to the Gemini SSE endpoint.",
            inputPricePerMillion = 1.5,
            outputPricePerMillion = 7.5,
            contextLimit = 1_000_000,
            contextLabel = "Custom endpoint",
            releaseDate = "Custom",
            categories = listOf(ModelCategory.CUSTOM),
        )
    }

    fun estimateCostNumber(modelId: String, usage: TokenUsage?): Double {
        if (usage == null) return 0.0
        val info = getModelInfo(modelId)
        val inputTokens = usage.promptTokenCount ?: 0
        val outputTokens = usage.candidatesTokenCount ?: 0
        return (inputTokens / 1_000_000.0) * info.inputPricePerMillion +
            (outputTokens / 1_000_000.0) * info.outputPricePerMillion
    }

    fun estimateCostUsd(modelId: String, usage: TokenUsage?): String? {
        val cost = estimateCostNumber(modelId, usage)
        if (cost <= 0.0) return null
        return if (cost < 0.0001) "<$0.0001" else "$${"%.4f".format(cost)}"
    }

    enum class HarnessModelTask {
        PRIMARY,
        SUBAGENT_EXPLORATION,
        SUBAGENT_REVIEW,
        CONTEXT_COMPACTION,
    }

    fun resolveTieredModel(
        primaryModel: String,
        task: HarnessModelTask,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        enableTieredRouting: Boolean = true,
        fastModelOverride: String = "",
        reviewModelOverride: String = "",
        fallbackModel: String = DEFAULT_FAST_MODEL_ID,
    ): String {
        val base = normalizeModelIdInput(primaryModel).ifBlank { DEFAULT_MODEL_ID }
        if (task == HarnessModelTask.PRIMARY || !enableTieredRouting) return base

        val explicitFast = normalizeModelIdInput(fastModelOverride)
        val explicitReview = normalizeModelIdInput(reviewModelOverride)
        val normalizedUrl = geminiBaseUrl.trim()
        val isOfficialGoogleEndpoint = normalizedUrl.isEmpty() ||
            normalizedUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)

        return when (task) {
            HarnessModelTask.PRIMARY -> base
            HarnessModelTask.SUBAGENT_REVIEW -> explicitReview.ifBlank { base }
            HarnessModelTask.SUBAGENT_EXPLORATION,
            HarnessModelTask.CONTEXT_COMPACTION -> {
                if (explicitFast.isNotBlank()) {
                    explicitFast
                } else if (!isOfficialGoogleEndpoint) {
                    base
                } else {
                    val lower = base.lowercase()
                    if (lower.contains("flash") || lower.contains("lite")) {
                        base
                    } else {
                        normalizeModelIdInput(fallbackModel).ifBlank { DEFAULT_FAST_MODEL_ID }
                    }
                }
            }
        }
    }
}
