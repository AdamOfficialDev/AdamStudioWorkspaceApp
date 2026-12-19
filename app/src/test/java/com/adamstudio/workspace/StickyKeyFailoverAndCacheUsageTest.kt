package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.COOLDOWN_BILLING_LIMIT_MS
import com.adamstudio.workspace.data.remote.COOLDOWN_DAILY_QUOTA_MS
import com.adamstudio.workspace.data.remote.COOLDOWN_INVALID_KEY_MS
import com.adamstudio.workspace.data.remote.COOLDOWN_OVERLOAD_MS
import com.adamstudio.workspace.data.remote.COOLDOWN_RATE_LIMIT_MS
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.classifyGeminiKeyFailure
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.transport.GeminiSseClientStreamSingleRound
import com.adamstudio.workspace.harness.transport.addTokenUsage
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class StickyKeyFailoverAndCacheUsageTest {

    private val noOpCallbacks = object : GeminiStreamCallbacks {
        override fun onDelta(text: String) {}
        override fun onThought(text: String) {}
        override fun onStatus(message: String) {}
        override fun onToolEvent(event: ToolTraceItem) {}
        override fun onClarification(clarification: EmergentClarification) {}
        override fun onPlan(plan: EmergentPlan) {}
        override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
        override fun onGrounding(grounding: GroundingMetadataInfo) {}
        override fun onUsage(usage: TokenUsage) {}
        override fun onFinish(usedModel: String, finishReason: String?) {}
        override fun onError(message: String, retryable: Boolean) {}
    }

    @Test
    fun buildOrderedCandidates_staysStickyUntilActiveKeyFails() = runBlocking {
        val manager = KeyPoolCooldownManager({ null }, {})
        val keys = listOf("AIzaKeyA1111111", "AIzaKeyB2222222", "AIzaKeyC3333333")

        val round1 = manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
        val round2 = manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
        val round3 = manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
        assertEquals("AIzaKeyA1111111", round1.first().key)
        assertEquals("AIzaKeyA1111111", round2.first().key)
        assertEquals("AIzaKeyA1111111", round3.first().key)

        // Cooldown active key -> sticky pointer fails over to B and stays on B
        manager.recordCooldown(
            apiKey = "AIzaKeyA1111111",
            durationMs = COOLDOWN_BILLING_LIMIT_MS,
            reason = "billing_limit",
            statusCode = 429,
            model = "gemini-2.5-flash",
            message = "Your project has exceeded its spending cap.",
            scope = "global",
        )
        val afterA = manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
        val afterA2 = manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
        assertEquals("AIzaKeyB2222222", afterA.first().key)
        assertEquals("AIzaKeyB2222222", afterA2.first().key)

        // Marking C healthy pins C as sticky for subsequent calls
        manager.markKeyHealthy("AIzaKeyC3333333")
        val afterC = manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
        assertEquals("AIzaKeyC3333333", afterC.first().key)
    }

    @Test
    fun classifyGeminiKeyFailure_distinguishesBillingCapDailyQuotaRateLimitAndGeneric400() {
        val spendCap = classifyGeminiKeyFailure(
            statusCode = 429,
            message = "Your project has exceeded its spending cap.",
        )
        assertNotNull(spendCap)
        assertEquals("billing_limit", spendCap!!.reason)
        assertEquals("global", spendCap.scope)
        assertEquals(COOLDOWN_BILLING_LIMIT_MS, spendCap.durationMs)

        val paymentReq = classifyGeminiKeyFailure(statusCode = 402, message = "Payment required")
        assertEquals("billing_limit", paymentReq?.reason)
        assertEquals(COOLDOWN_BILLING_LIMIT_MS, paymentReq?.durationMs)

        val daily = classifyGeminiKeyFailure(
            statusCode = 429,
            message = "Quota exceeded for metric: generate_content_free_tier_requests, PerDay",
        )
        assertEquals("quota_exhausted", daily?.reason)
        assertEquals("model", daily?.scope)
        assertEquals(COOLDOWN_DAILY_QUOTA_MS, daily?.durationMs)

        val rpm = classifyGeminiKeyFailure(
            statusCode = 429,
            message = "Quota exceeded for metric: requests per minute",
            rawBody = """{"error":{"details":[{"retryDelay":"45s"}]}}""",
        )
        assertEquals("rate_limit", rpm?.reason)
        assertEquals("model", rpm?.scope)
        assertEquals(45_000L, rpm?.durationMs)

        val rpmDefault = classifyGeminiKeyFailure(statusCode = 429, message = "Too many requests")
        assertEquals(COOLDOWN_RATE_LIMIT_MS, rpmDefault?.durationMs)

        val invalid400 = classifyGeminiKeyFailure(statusCode = 400, message = "API key not valid.")
        assertEquals("invalid_key", invalid400?.reason)
        assertEquals(COOLDOWN_INVALID_KEY_MS, invalid400?.durationMs)

        val overload503 = classifyGeminiKeyFailure(statusCode = 503, message = "Service unavailable")
        assertEquals("overload", overload503?.reason)
        assertEquals(COOLDOWN_OVERLOAD_MS, overload503?.durationMs)

        val generic400 = classifyGeminiKeyFailure(
            statusCode = 400,
            message = "Invalid value at 'contents[0].parts'",
        )
        assertNull(generic400)
    }

    @Test
    fun streamSingleRound_failsOverPastMoreThanTenExhaustedKeysAndReportsCachedTokens() = runBlocking {
        val keys = (1..14).map { "AIzaPoolKey${it.toString().padStart(2, '0')}XYZ" }
        val targetWorkingKey = keys.last()
        val seenKeys = CopyOnWriteArrayList<String>()
        var savedCooldownJson = ""
        val usagesSeen = CopyOnWriteArrayList<TokenUsage>()

        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val key = req.header("x-goog-api-key").orEmpty()
                seenKeys.add(key)
                if (key == targetWorkingKey) {
                    val sse = """data: {"usageMetadata":{"promptTokenCount":17000,"candidatesTokenCount":300,"thoughtsTokenCount":120,"totalTokenCount":17420,"cachedContentTokenCount":14500},"candidates":[{"content":{"parts":[{"text":"OK key 14"}]},"finishReason":"STOP"}]}""" + "\n\n"
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sse.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                } else {
                    val body = """{"error":{"message":"Your project has exceeded its spending cap."}}"""
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val keyPool = KeyPoolCooldownManager(
            loadCooldownJson = { null },
            saveCooldownJson = { savedCooldownJson = it },
            httpClient = http,
        )
        val runtime = HarnessRuntime(
            keyPoolManager = keyPool,
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
            activeCalls = mutableSetOf(),
        )
        val contents = JSONArray().put(
            JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "hi"))),
        )

        val res = GeminiSseClientStreamSingleRound(
            runtime = runtime,
            targetModel = "gemini-2.5-flash",
            apiKeys = keys,
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = object : GeminiStreamCallbacks by noOpCallbacks {
                override fun onUsage(usage: TokenUsage) {
                    usagesSeen.add(usage)
                }
            },
        )

        assertTrue("Expected failover to key #14 to succeed, error=${res.errorMessage}", res.ok)
        assertEquals(14, seenKeys.size)
        assertEquals(targetWorkingKey, seenKeys.last())
        assertTrue(savedCooldownJson.contains("billing_limit"))
        assertEquals(14500, usagesSeen.lastOrNull()?.cachedContentTokenCount)

        // Next round stays sticky on key #14 without retrying exhausted keys 1..13
        seenKeys.clear()
        val res2 = GeminiSseClientStreamSingleRound(
            runtime = runtime,
            targetModel = "gemini-2.5-flash",
            apiKeys = keys,
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
        )
        assertTrue(res2.ok)
        assertEquals(listOf(targetWorkingKey), seenKeys.toList())
    }

    @Test
    fun addTokenUsageAndCooldownFormatter_handleCachedTokensAndLongDurations() {
        val u1 = TokenUsage(promptTokenCount = 17_000, candidatesTokenCount = 400, totalTokenCount = 17_400, cachedContentTokenCount = 12_000)
        val u2 = TokenUsage(promptTokenCount = 20_000, candidatesTokenCount = 500, totalTokenCount = 20_500, cachedContentTokenCount = 16_000)
        val sum = addTokenUsage(u1, u2)
        assertEquals(28_000, sum?.cachedContentTokenCount)

        val uNoCache = TokenUsage(promptTokenCount = 500, candidatesTokenCount = 100, totalTokenCount = 600)
        assertEquals(12_000, addTokenUsage(u1, uNoCache)?.cachedContentTokenCount)
        assertNull(addTokenUsage(uNoCache, uNoCache)?.cachedContentTokenCount)

        assertEquals("45s", StudioFormatUtils.formatCooldownRemaining(45))
        assertEquals("15m", StudioFormatUtils.formatCooldownRemaining(900))
        assertEquals("6j", StudioFormatUtils.formatCooldownRemaining(21_600))
        assertEquals("1j 30m", StudioFormatUtils.formatCooldownRemaining(5_400))
    }
}
