package com.adamstudio.workspace

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeWave2HarnessTool
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.dialogs.ModelSelectorDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class ModelSelectorEndToEndRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private data class RecordedCall(
        val path: String,
        val body: String,
    )

    private fun buildRecordingEngine(
        calls: MutableList<RecordedCall>,
        responder: (RecordedCall) -> Pair<Int, String>,
    ): GeminiEngine {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val recorded = RecordedCall(path = req.url.encodedPath, body = buf.readUtf8())
                calls.add(recorded)
                val (code, respBody) = responder(recorded)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(respBody.toResponseBody("application/json".toMediaType()))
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

    private fun pngInlineResponse(): String {
        val tinyPng = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        return JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", "image/png")
                                    .put("data", tinyPng),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()
    }

    private fun pcmInlineResponse(): String {
        val pcmB64 = Base64.getEncoder().encodeToString(ByteArray(4800))
        return JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", "audio/L16;rate=24000")
                                    .put("data", pcmB64),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()
    }

    private fun textResponse(text: String): String {
        return JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", text)),
                    ),
                ),
            ),
        ).toString()
    }

    @Test
    fun modelSelectorDialog_supportsChatImageAndTtsDefaultsCustomInputsAndHistory() {
        var selectedChat: String? = null
        var selectedImage: String? = null
        var removedImage: String? = null
        var selectedTts: String? = null
        var removedTts: String? = null
        var dismissCount = 0

        composeTestRule.setContent {
            AdamStudioTheme {
                ModelSelectorDialog(
                    activeModelId = ModelCatalog.DEFAULT_MODEL_ID,
                    customSavedModels = listOf("custom-chat-saved"),
                    onSelectModel = { selectedChat = it },
                    activeImageModelId = ModelCatalog.DEFAULT_IMAGE_MODEL_ID,
                    customSavedImageModels = listOf("saved-img-v1"),
                    onSelectImageModel = { selectedImage = it },
                    onRemoveCustomImageModel = { removedImage = it },
                    activeTtsModelId = ModelCatalog.DEFAULT_TTS_MODEL_ID,
                    customSavedTtsModels = listOf("saved-tts-v1"),
                    onSelectTtsModel = { selectedTts = it },
                    onRemoveCustomTtsModel = { removedTts = it },
                    onDismiss = { dismissCount += 1 },
                )
            }
        }

        // Chat tab defaults + custom input normalization
        composeTestRule.onNodeWithTag("model_card_gemini-4-hydrogen").assertIsDisplayed()
        composeTestRule.onNodeWithText("Custom").performClick()
        composeTestRule.onNodeWithTag("custom_model_input").performTextReplacement("  models/custom-chat-2026  ")
        composeTestRule.onNodeWithTag("custom_model_apply_button").performScrollTo().performClick()
        assertEquals("custom-chat-2026", selectedChat)
        assertEquals(1, dismissCount)

        // Gambar tab: Nano Banana 2 Lite default present, obsolete/paid models absent, custom input normalized
        composeTestRule.onNodeWithText("Gambar").performClick()
        composeTestRule.onNodeWithTag("image_model_card_gemini-3.1-flash-lite-image").assertIsDisplayed()
        composeTestRule.onNodeWithText("Nano Banana 2 Lite").assertIsDisplayed()
        composeTestRule.onNodeWithTag("image_model_card_gemini-2.5-flash-image").assertDoesNotExist()
        composeTestRule.onNodeWithTag("image_model_card_gemini-2.0-flash-exp-image-generation").assertDoesNotExist()

        composeTestRule.onNodeWithTag("saved_image_model_saved-img-v1").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Hapus model kustom saved-img-v1").performScrollTo().performClick()
        assertEquals("saved-img-v1", removedImage)

        composeTestRule.onNodeWithTag("image_custom_model_input").performScrollTo().performTextReplacement("models/custom-image-2026")
        composeTestRule.onNodeWithText("Akan dikirim sebagai: custom-image-2026").assertIsDisplayed()
        composeTestRule.onNodeWithTag("image_custom_model_apply_button").performScrollTo().performClick()
        assertEquals("custom-image-2026", selectedImage)
        assertEquals(2, dismissCount)

        // TTS tab: gemini-3.8-flash-tts default present, old/paid TTS models absent, custom input normalized
        composeTestRule.onNodeWithText("TTS").performClick()
        composeTestRule.onNodeWithTag("tts_model_card_gemini-3.8-flash-tts").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gemini 3.8 Flash TTS").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_model_card_gemini-2.5-flash-preview-tts").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tts_model_card_gemini-2.5-pro-preview-tts").assertDoesNotExist()

        composeTestRule.onNodeWithTag("saved_tts_model_saved-tts-v1").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Hapus model kustom saved-tts-v1").performScrollTo().performClick()
        assertEquals("saved-tts-v1", removedTts)

        composeTestRule.onNodeWithTag("tts_custom_model_input").performScrollTo().performTextReplacement("models/custom-tts-2026")
        composeTestRule.onNodeWithText("Akan dikirim sebagai: custom-tts-2026").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_custom_model_apply_button").performScrollTo().performClick()
        assertEquals("custom-tts-2026", selectedTts)
        assertEquals(3, dismissCount)
    }

    @Test
    fun settingsStore_persistsAndNormalizesCustomAndDefaultMediaModels() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(ctx)

        store.saveSettings(
            AppSettings(
                imageModelId = "  models/my-free-image  ",
                ttsModelId = "models/my-free-tts",
                customSavedImageModels = listOf("models/img-a", "img-a", " ", "img-b"),
                customSavedTtsModels = listOf("models/tts-a", "tts-a", "", "tts-b"),
            ),
        )
        val loadedCustom = store.settingsFlow.first()
        assertEquals("my-free-image", loadedCustom.imageModelId)
        assertEquals("my-free-tts", loadedCustom.ttsModelId)
        assertEquals(listOf("img-a", "img-b"), loadedCustom.customSavedImageModels)
        assertEquals(listOf("tts-a", "tts-b"), loadedCustom.customSavedTtsModels)

        // Blank values safely fall back to latest defaults
        store.saveSettings(AppSettings(imageModelId = "   ", ttsModelId = ""))
        val loadedDefaults = store.settingsFlow.first()
        assertEquals("gemini-3.1-flash-lite-image", loadedDefaults.imageModelId)
        assertEquals("gemini-3.8-flash-tts", loadedDefaults.ttsModelId)
    }

    @Test
    fun endToEndRouting_defaultAndCustomModelsWorkWithValidPayloadsAndZeroFallback() = runBlocking {
        val calls = mutableListOf<RecordedCall>()
        val engine = buildRecordingEngine(calls) { call ->
            when {
                call.path.contains("pic") || call.path.contains("flash-lite-image") -> 200 to pngInlineResponse()
                call.path.contains("voice") || call.path.contains("flash-tts") -> 200 to pcmInlineResponse()
                call.path.contains("caption-custom") -> 200 to textResponse("[]")
                else -> 200 to textResponse("ok-custom-text")
            }
        }

        // 1. Default Image model succeeds & sends IMAGE + aspectRatio
        var ws = WorkspaceEngine.createEmptyWorkspace()
        calls.clear()
        val defaultImgRes = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "hero")
                .put("format", "raster")
                .put("aspectRatio", "16:9")
                .put("prompt", "Modern coffee studio"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaMockKey", demoMode = false),
            latestUserPrompt = "buat hero",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(defaultImgRes)
        assertTrue(defaultImgRes!!.ok)
        assertFalse(defaultImgRes.json.optBoolean("fallbackUsed", true))
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/gemini-3.1-flash-lite-image:generateContent"))
        val defaultImgPayload = JSONObject(calls.single().body).getJSONObject("generationConfig")
        assertEquals("IMAGE", defaultImgPayload.getJSONArray("responseModalities").getString(0))
        assertEquals("16:9", defaultImgPayload.getJSONObject("imageConfig").getString("aspectRatio"))

        // 2. Custom manual Image model (without "image" substring) succeeds directly
        calls.clear()
        val customImgRes = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "hero")
                .put("format", "raster")
                .put("aspectRatio", "1:1")
                .put("prompt", "Neon synthwave avatar"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockKey",
                demoMode = false,
                imageModelId = "models/my-custom-pic-v1",
            ),
            latestUserPrompt = "buat avatar",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(customImgRes)
        assertTrue(customImgRes!!.ok)
        assertFalse(customImgRes.json.optBoolean("fallbackUsed", true))
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/my-custom-pic-v1:generateContent"))
        assertEquals(
            "1:1",
            JSONObject(calls.single().body).getJSONObject("generationConfig").getJSONObject("imageConfig").getString("aspectRatio"),
        )

        // 3. Default TTS model succeeds via generate_remotion_audio, wraps PCM->WAV, and builds captions.ts
        calls.clear()
        val defaultTtsRes = engine.executeWave2HarnessTool(
            name = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "voiceover")
                .put("text", "Halo selamat datang di Adam Studio")
                .put("voiceName", "Puck"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaMockKey", demoMode = false),
            latestUserPrompt = "buat voiceover",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(defaultTtsRes)
        assertTrue(defaultTtsRes!!.ok)
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/gemini-3.8-flash-tts:generateContent"))
        val defaultTtsCfg = JSONObject(calls.single().body).getJSONObject("generationConfig")
        assertEquals("AUDIO", defaultTtsCfg.getJSONArray("responseModalities").getString(0))
        assertEquals(
            "Puck",
            defaultTtsCfg.getJSONObject("speechConfig").getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"),
        )
        assertTrue(ws.files.containsKey("src/remotion/captions.ts"))

        // 4. Custom manual TTS model succeeds directly & wraps PCM->WAV
        calls.clear()
        val customTtsRes = engine.executeWave2HarnessTool(
            name = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "voiceover")
                .put("text", "Tes suara custom")
                .put("voiceName", "Aoede"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockKey",
                demoMode = false,
                ttsModelId = "models/my-custom-voice-v1",
            ),
            latestUserPrompt = "buat voiceover custom",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(customTtsRes)
        assertTrue(customTtsRes!!.ok)
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/my-custom-voice-v1:generateContent"))
        assertEquals(
            "Aoede",
            JSONObject(calls.single().body)
                .getJSONObject("generationConfig")
                .getJSONObject("speechConfig")
                .getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig")
                .getString("voiceName"),
        )

        // 5. Custom manual Chat single-turn helpers route strictly to chosen model
        calls.clear()
        val promptRes = engine.enhancePrompt("buat toko online", "AIzaMockKey", "models/custom-chat-enhance")
        assertTrue(promptRes.isSuccess)
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/custom-chat-enhance:generateContent"))

        calls.clear()
        val sttRes = engine.transcribeWavAudio(ByteArray(128), "AIzaMockKey", "models/custom-stt-model")
        assertTrue(sttRes.isSuccess)
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/custom-stt-model:generateContent"))

        calls.clear()
        val commitRes = engine.generateCommitMessage(
            owner = "adam",
            repo = "studio",
            branch = "main",
            addedPaths = listOf("a.kt"),
            modifiedPaths = listOf("b.kt"),
            deletedPaths = emptyList(),
            detailMode = false,
            rawApiKeys = "AIzaMockKey",
            model = "models/caption-custom-model",
        )
        assertTrue(commitRes.isSuccess)
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/models/caption-custom-model:generateContent"))
    }
}
