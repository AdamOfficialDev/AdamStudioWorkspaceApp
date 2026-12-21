package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeWave2HarnessTool
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaModelRoutingTest {

    private fun buildMockEngine(
        onRequest: (String) -> Pair<Int, String>,
    ): GeminiEngine {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val (code, body) = onRequest(req.url.encodedPath)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
        )
    }

    @Test
    fun modelCatalogPresetsContainOnlyCurrentDefaultsWithoutObsoleteOrPaidModels() {
        assertEquals("gemini-3.1-flash-lite-image", ModelCatalog.DEFAULT_IMAGE_MODEL_ID)
        assertEquals(listOf("gemini-3.1-flash-lite-image"), ModelCatalog.PRESET_IMAGE_MODELS.map { it.id })
        assertEquals(listOf("gemini-3.1-flash-lite-image"), ModelCatalog.IMAGE_CAPABLE_FALLBACK_MODELS)

        assertEquals("gemini-3.8-flash-tts", ModelCatalog.DEFAULT_TTS_MODEL_ID)
        assertEquals(listOf("gemini-3.8-flash-tts"), ModelCatalog.PRESET_TTS_MODELS.map { it.id })

        val allPresetIds = ModelCatalog.PRESET_IMAGE_MODELS.map { it.id } +
            ModelCatalog.PRESET_TTS_MODELS.map { it.id } +
            ModelCatalog.PRESET_MODELS.map { it.id }
        assertFalse(allPresetIds.contains("gemini-2.5-flash-image"))
        assertFalse(allPresetIds.contains("gemini-2.0-flash-exp-image-generation"))
        assertFalse(allPresetIds.contains("gemini-2.5-pro-preview-tts"))
        assertFalse(allPresetIds.contains("gemini-2.5-flash-preview-tts"))
    }

    @Test
    fun appSettingsDecodesLegacyJsonWithDefaultImageAndTtsModels() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<AppSettings>("""{"apiKey":"test-key"}""")
        assertEquals("gemini-3.1-flash-lite-image", decoded.imageModelId)
        assertEquals("gemini-3.8-flash-tts", decoded.ttsModelId)
        assertTrue(decoded.customSavedImageModels.isEmpty())
        assertTrue(decoded.customSavedTtsModels.isEmpty())
    }

    @Test
    fun rasterImageToolUsesExactCustomModelWithNoKeywordFilterAndNoFallbackOnError() = runBlocking {
        val hits = mutableListOf<String>()
        val engine = buildMockEngine { path ->
            hits.add(path)
            404 to """{"error":{"message":"Model not found"}}"""
        }
        var ws = WorkspaceEngine.createEmptyWorkspace()
        val result = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "hero")
                .put("format", "raster")
                .put("prompt", "Indonesian horror village at night"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockKey",
                demoMode = false,
                imageModelId = "models/nano-banana-custom-v9",
            ),
            latestUserPrompt = "Buatkan poster horor",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(result)
        assertTrue("Expected single hit to custom model, got: $hits", hits.size == 1)
        assertTrue(
            "Expected normalized custom model path, got: ${hits.single()}",
            hits.single().contains("nano-banana-custom-v9"),
        )
        assertFalse(hits.any { it.contains("gemini-3.1-flash-lite-image") })
        assertFalse(hits.any { it.contains("gemini-2.5-flash-image") })
        assertFalse(hits.any { it.contains("gemini-2.0-flash-exp-image-generation") })
        val note = result!!.json.optString("note")
        assertTrue("Expected error note to tag exact model, got: $note", note.contains("[nano-banana-custom-v9]"))
    }

    @Test
    fun voiceoverTtsUsesExactCustomModelAndNeverFallsBackToProTts() = runBlocking {
        val hits = mutableListOf<String>()
        val engine = buildMockEngine { path ->
            hits.add(path)
            404 to """{"error":{"message":"TTS model unavailable"}}"""
        }
        val res = engine.generateVoiceoverWav(
            scriptText = "Selamat datang di studio.",
            voiceName = "Kore",
            rawApiKeys = "AIzaMockKey",
            preferredTtsModel = "models/custom-voice-beta",
        )
        assertTrue(res.isFailure)
        assertEquals("Expected single hit to custom TTS model, got: $hits", 1, hits.size)
        assertTrue(hits.single().contains("custom-voice-beta"))
        assertFalse(hits.any { it.contains("gemini-2.5-pro-preview-tts") })
        assertFalse(hits.any { it.contains("gemini-3.8-flash-tts") })
        val errMsg = res.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected error message to tag exact model, got: $errMsg", errMsg.contains("[custom-voice-beta]"))
    }

    @Test
    fun voiceoverTtsDefaultUsesOnlyFlashTtsWithoutProFallback() = runBlocking {
        val hits = mutableListOf<String>()
        val engine = buildMockEngine { path ->
            hits.add(path)
            429 to """{"error":{"message":"Quota exceeded"}}"""
        }
        val res = engine.generateVoiceoverWav(
            scriptText = "Tes voiceover default.",
            voiceName = "Kore",
            rawApiKeys = "AIzaMockKey",
        )
        assertTrue(res.isFailure)
        assertEquals(1, hits.size)
        assertTrue(hits.single().contains("gemini-3.8-flash-tts"))
        assertFalse(hits.any { it.contains("gemini-2.5-pro-preview-tts") })
        assertFalse(hits.any { it.contains("gemini-2.5-flash-preview-tts") })
        assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("[gemini-3.8-flash-tts]"))
    }

    @Test
    fun remotionAudioToolPassesConfiguredTtsModelFromSettings() = runBlocking {
        val hits = mutableListOf<String>()
        val engine = buildMockEngine { path ->
            hits.add(path)
            404 to """{"error":{"message":"Model not found"}}"""
        }
        var ws = WorkspaceEngine.createEmptyWorkspace()
        val result = engine.executeWave2HarnessTool(
            name = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "voiceover")
                .put("text", "Halo dunia")
                .put("voiceName", "Kore"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockKey",
                demoMode = false,
                ttsModelId = "gemini-custom-tts-2026",
            ),
            latestUserPrompt = "Buat video remotion dengan voiceover",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(result)
        assertFalse(result!!.ok)
        assertEquals(1, hits.size)
        assertTrue("Expected custom TTS model hit, got: ${hits.single()}", hits.single().contains("gemini-custom-tts-2026"))
        assertFalse(hits.any { it.contains("gemini-2.5-pro-preview-tts") })
        assertFalse(hits.any { it.contains("gemini-3.8-flash-tts") })
        assertFalse(hits.any { it.contains("gemini-2.5-flash-preview-tts") })
        assertTrue(
            "Expected error to tag exact configured model, got: ${result.json}",
            result.json.optString("error").contains("[gemini-custom-tts-2026]"),
        )
    }
}
