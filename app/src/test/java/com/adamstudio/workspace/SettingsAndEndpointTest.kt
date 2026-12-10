package com.adamstudio.workspace

import com.adamstudio.workspace.audio.SoundChimePlayer
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.StudioBackupPayload
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAndEndpointTest {

    @Test
    fun normalizeGeminiBaseUrl_handlesDefaultsTrailingSlashesAndVersions() {
        assertEquals(
            AppSettings.DEFAULT_GEMINI_BASE_URL,
            StudioFormatUtils.normalizeGeminiBaseUrl(null),
        )
        assertEquals(
            AppSettings.DEFAULT_GEMINI_BASE_URL,
            StudioFormatUtils.normalizeGeminiBaseUrl("   "),
        )
        assertEquals(
            "https://proxy.adamstudio.dev",
            StudioFormatUtils.normalizeGeminiBaseUrl("https://proxy.adamstudio.dev/"),
        )
        assertEquals(
            "https://proxy.adamstudio.dev",
            StudioFormatUtils.normalizeGeminiBaseUrl("proxy.adamstudio.dev/v1beta/"),
        )
        assertEquals(
            "https://proxy.adamstudio.dev/gemini",
            StudioFormatUtils.normalizeGeminiBaseUrl("https://proxy.adamstudio.dev/gemini/v1/"),
        )
        assertEquals(
            "http://127.0.0.1:8787",
            StudioFormatUtils.normalizeGeminiBaseUrl("http://127.0.0.1:8787/v1beta"),
        )
    }

    @Test
    fun appSettings_backwardCompatibleJsonDeserializationDefaultsGeminiBaseUrl() {
        val legacyJson = """
            {
              "version": 3,
              "exportedAt": 1700000000000,
              "conversations": [],
              "settings": {
                "apiKey": "AIzaTestKey123",
                "skin": "aurora",
                "density": "compact",
                "includeThoughts": false
              }
            }
        """.trimIndent()
        val parser = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = true
        }
        val decoded = parser.decodeFromString<StudioBackupPayload>(legacyJson)
        val settings = decoded.settings!!

        assertEquals("AIzaTestKey123", settings.apiKey)
        assertEquals(AppSettings.DEFAULT_GEMINI_BASE_URL, settings.geminiBaseUrl)
        assertEquals(ThemeSkin.AURORA, settings.skin)
        assertEquals(DensityMode.COMPACT, settings.density)
        assertEquals(false, settings.includeThoughts)
    }

    @Test
    fun keyPoolStatusProbe_usesCustomNormalizedGeminiBaseUrl() = runBlocking {
        var capturedUrl = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"totalTokens":2}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        var persistedCooldowns: String? = null
        val manager = KeyPoolCooldownManager(
            loadCooldownJson = { persistedCooldowns },
            saveCooldownJson = { persistedCooldowns = it },
            httpClient = mockHttp,
        )

        val summary = manager.getStatusSnapshot(
            rawKeys = "AIzaMockKeyOne123456",
            targetModel = "gemini-2.5-flash",
            probe = true,
            geminiBaseUrl = "https://gateway.example.org/custom/v1beta/",
        )

        assertTrue(summary.probed)
        assertEquals(1, summary.ready)
        assertEquals(
            "https://gateway.example.org/custom/v1beta/models/gemini-2.5-flash:countTokens",
            capturedUrl,
        )
    }

    @Test
    fun completionChimePcm_producesAudiblePeakAndZeroClickEndpoints() {
        val samples = SoundChimePlayer.buildCompletionChimePcm()
        assertEquals(21_168, samples.size)
        assertEquals(0.toShort(), samples.first())
        assertEquals(0.toShort(), samples.last())

        val peak = samples.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("Expected crisp audible peak >= 15000, got $peak", peak >= 15_000)
    }
}
