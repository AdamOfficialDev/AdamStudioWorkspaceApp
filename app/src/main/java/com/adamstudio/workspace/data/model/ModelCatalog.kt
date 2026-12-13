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

object ModelCatalog {
    const val DEFAULT_MODEL_ID = "gemini-4-hydrogen"

    val THINKING_LEVEL_META: Map<ThinkingLevel, ThinkingLevelMeta> = mapOf(
        ThinkingLevel.OFF to ThinkingLevelMeta(ThinkingLevel.OFF, "Off", "Tanpa reasoning tambahan", "OFF"),
        ThinkingLevel.MINIMAL to ThinkingLevelMeta(ThinkingLevel.MINIMAL, "Minimal", "Ultra-cepat, reasoning ringan", "MINIMAL"),
        ThinkingLevel.LOW to ThinkingLevelMeta(ThinkingLevel.LOW, "Low", "Cepat untuk task harian", "LOW"),
        ThinkingLevel.MEDIUM to ThinkingLevelMeta(ThinkingLevel.MEDIUM, "Medium", "Seimbang untuk coding & analisis", "MEDIUM"),
        ThinkingLevel.HIGH to ThinkingLevelMeta(ThinkingLevel.HIGH, "High", "Deep reasoning & arsitektur kompleks", "HIGH"),
    )

    val PRESET_MODELS: List<ModelInfo> = listOf(
        ModelInfo(
            id = "gemini-4-hydrogen",
            name = "Gemini 4 Hydrogen",
            description = "An efficient model with cutting-edge intelligence for fast, dependable execution across coding, agentic workflows, and multimodal knowledge work.",
            inputPricePerMillion = 1.5,
            outputPricePerMillion = 7.5,
            contextLimit = 1_000_000,
            contextLabel = "All context lengths",
            releaseDate = "Nov 13, 2026",
            isNew = true,
            categories = listOf(ModelCategory.FEATURED, ModelCategory.GEMINI),
            thinking = ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
                defaultLevel = ThinkingLevel.HIGH,
                note = "Model flagship reasoning: mendukung Low, Medium, dan High.",
            ),
        ),
        ModelInfo(
            id = "gemini-3.8-flash",
            name = "Gemini 3.8 Flash",
            description = "Model Flash generasi terbaru berlatensi rendah untuk chat real-time, transkripsi audio, dan ringkasan konteks cepat.",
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
        ModelInfo(
            id = "gemini-2.5-flash",
            name = "Gemini 2.5 Flash",
            description = "Model resmi Google Gemini berkecepatan tinggi dengan reasoning adaptif untuk chat, multimodal, dan agentic coding.",
            inputPricePerMillion = 0.30,
            outputPricePerMillion = 2.50,
            contextLimit = 1_000_000,
            contextLabel = "1M context",
            releaseDate = "2025",
            categories = listOf(ModelCategory.FEATURED, ModelCategory.GEMINI),
            thinking = ThinkingCapabilities(
                supported = true,
                canDisable = true,
                supportedLevels = listOf(
                    ThinkingLevel.OFF,
                    ThinkingLevel.LOW,
                    ThinkingLevel.MEDIUM,
                    ThinkingLevel.HIGH,
                ),
                defaultLevel = ThinkingLevel.MEDIUM,
                note = "Seri Gemini 2.5 Flash mendukung Off, Low, Medium, dan High.",
            ),
        ),
        ModelInfo(
            id = "gemini-2.5-pro",
            name = "Gemini 2.5 Pro",
            description = "Model flagship resmi Google Gemini 2.5 untuk arsitektur kompleks, debugging mendalam, dan coding agent.",
            inputPricePerMillion = 1.25,
            outputPricePerMillion = 10.0,
            contextLimit = 1_000_000,
            contextLabel = "1M context",
            releaseDate = "2025",
            categories = listOf(ModelCategory.GEMINI),
            thinking = ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
                defaultLevel = ThinkingLevel.MEDIUM,
                note = "Gemini 2.5 Pro mewajibkan thinking aktif (Low / Medium / High).",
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

        if (Regex("pro|ultra|hydrogen|deep").containsMatchIn(id) && !id.contains("flash")) {
            return ThinkingCapabilities(
                supported = true,
                canDisable = false,
                supportedLevels = listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
                defaultLevel = ThinkingLevel.HIGH,
                note = "Model flagship Pro/Reasoning mendukung Low, Medium, dan High.",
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
    ): String {
        val base = primaryModel.trim().ifBlank { DEFAULT_MODEL_ID }
        val normalizedUrl = geminiBaseUrl.trim()
        val isOfficialGoogleEndpoint = normalizedUrl.isEmpty() ||
            normalizedUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)
        if (!isOfficialGoogleEndpoint) return base

        return when (task) {
            HarnessModelTask.PRIMARY,
            HarnessModelTask.SUBAGENT_REVIEW -> base
            HarnessModelTask.SUBAGENT_EXPLORATION,
            HarnessModelTask.CONTEXT_COMPACTION -> {
                val lower = base.lowercase()
                if (lower.contains("flash") || lower.contains("lite") || lower.contains("gemini-2.0")) {
                    base
                } else if (lower.contains("hydrogen") || lower.contains("gemini-3") || lower.contains("gemini-4")) {
                    "gemini-3.8-flash"
                } else {
                    "gemini-2.5-flash"
                }
            }
        }
    }
}
