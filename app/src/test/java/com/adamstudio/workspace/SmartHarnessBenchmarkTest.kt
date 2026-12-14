package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentDoomLoopTracker
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.CODE_INTEL_VERSION
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DoomLoopAction
import com.adamstudio.workspace.data.remote.GeminiContextCompactor
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartHarnessBenchmarkTest {

    private fun buildFiveThousandLineInterconnectedWorkspace(): VirtualWorkspace {
        val sbEngine = StringBuilder()
        sbEngine.appendLine("import type { CartItem, CheckoutBreakdown, PromoTierRule, LoyaltyTier } from '../types/commerce';")
        sbEngine.appendLine("import { LOYALTY_BONUS_RATE } from './loyaltyRules';")
        sbEngine.appendLine("")
        sbEngine.appendLine("export const ENGINE_VERSION = '2026.4.0';")
        sbEngine.appendLine("")

        // Generate realistic helper functions pushing target functions past line 4,400 (~5,050 lines total)
        for (i in 1..438) {
            sbEngine.appendLine("export function computeCatalogSegmentRule$i(basePrice: number, qty: number, factor: number): number {")
            sbEngine.appendLine("  if (qty <= 0) return 0;")
            sbEngine.appendLine("  const tier = qty > 10 ? 0.94 : 1.0;")
            sbEngine.appendLine("  const adjusted = Math.round(basePrice * qty * tier * (1 + (factor * 0.001)));")
            sbEngine.appendLine("  // tax & surcharge safeguard segment #$i")
            sbEngine.appendLine("  const surcharge = adjusted > 500000 ? 1500 : 0;")
            sbEngine.appendLine("  const floored = Math.max(0, adjusted + surcharge - ($i % 7));")
            sbEngine.appendLine("  const loyaltyOffset = Math.round(floored * LOYALTY_BONUS_RATE * 0);")
            sbEngine.appendLine("  return floored + loyaltyOffset;")
            sbEngine.appendLine("}")
        }
        // Now at ~4,385 lines — append target checkout & promo symbols with an intentional tax-after-discount bug
        sbEngine.appendLine("")
        sbEngine.appendLine("export function resolvePromoTierDiscount(subtotal: number, promoCode?: string, loyaltyTier: LoyaltyTier = 'standard'): PromoTierRule {")
        sbEngine.appendLine("  const code = (promoCode || '').trim().toUpperCase();")
        sbEngine.appendLine("  if (code === 'KING25' && subtotal >= 250000) {")
        sbEngine.appendLine("    return { code, rate: 0.25, maxCap: 150000, freeShipping: true };")
        sbEngine.appendLine("  }")
        sbEngine.appendLine("  if (code === 'SMART10') {")
        sbEngine.appendLine("    return { code, rate: 0.10, maxCap: 50000, freeShipping: loyaltyTier === 'vip' };")
        sbEngine.appendLine("  }")
        sbEngine.appendLine("  return { code: 'NONE', rate: 0, maxCap: 0, freeShipping: false };")
        sbEngine.appendLine("}")
        sbEngine.appendLine("")
        sbEngine.appendLine("export function calculateCheckoutTotals(items: CartItem[], promoCode?: string, loyaltyTier: LoyaltyTier = 'standard'): CheckoutBreakdown {")
        sbEngine.appendLine("  const subtotal = items.reduce((acc, item) => acc + item.unitPrice * item.quantity, 0);")
        sbEngine.appendLine("  const promo = resolvePromoTierDiscount(subtotal, promoCode, loyaltyTier);")
        sbEngine.appendLine("  const discountAmount = Math.min(Math.round(subtotal * promo.rate), promo.maxCap);")
        sbEngine.appendLine("  // BUG: tax incorrectly calculated on raw subtotal instead of discountedSubtotal")
        sbEngine.appendLine("  const taxAmount = Math.round(subtotal * 0.11);")
        sbEngine.appendLine("  const shippingFee = promo.freeShipping || subtotal >= 400000 ? 0 : 18000;")
        sbEngine.appendLine("  const grandTotal = Math.max(0, subtotal - discountAmount + taxAmount + shippingFee);")
        sbEngine.appendLine("  return {")
        sbEngine.appendLine("    subtotal,")
        sbEngine.appendLine("    discountAmount,")
        sbEngine.appendLine("    taxAmount,")
        sbEngine.appendLine("    shippingFee,")
        sbEngine.appendLine("    grandTotal,")
        sbEngine.appendLine("    appliedPromo: promo.code,")
        sbEngine.appendLine("  };")
        sbEngine.appendLine("}")
        sbEngine.appendLine("")
        // Add ~600 more lines after target functions so file exceeds 5,000 lines and symbols sit mid-to-late
        for (j in 1..100) {
            sbEngine.appendLine("export function archiveLedgerBucket$j(total: number): string {")
            sbEngine.appendLine("  const norm = Math.max(0, Math.round(total));")
            sbEngine.appendLine("  const label = 'BUCKET_' + $j;")
            sbEngine.appendLine("  const checksum = (norm + $j) % 97;")
            sbEngine.appendLine("  return `${'$'}{label}:${'$'}{norm}:${'$'}{checksum}`;")
            sbEngine.appendLine("}")
        }

        val monolithContent = sbEngine.toString()

        val typesContent = """
            export type LoyaltyTier = 'standard' | 'pro' | 'vip';
            export interface CartItem {
              id: string;
              name: string;
              unitPrice: number;
              quantity: number;
            }
            export interface PromoTierRule {
              code: string;
              rate: number;
              maxCap: number;
              freeShipping: boolean;
            }
            export interface CheckoutBreakdown {
              subtotal: number;
              discountAmount: number;
              taxAmount: number;
              shippingFee: number;
              grandTotal: number;
              appliedPromo: string;
              taxSavingsNote?: string;
            }
        """.trimIndent()

        val loyaltyContent = """
            export const LOYALTY_BONUS_RATE = 0.05;
        """.trimIndent()

        val hookContent = """
            import { useState, useMemo } from 'react';
            import type { CartItem, LoyaltyTier } from '../types/commerce';
            import { calculateCheckoutTotals } from '../engine/CommerceOrderEngine';

            export function useCheckoutSummary(initialItems: CartItem[], initialTier: LoyaltyTier = 'standard') {
              const [promoCode, setPromoCode] = useState('SMART10');
              const [loyaltyTier, setLoyaltyTier] = useState<LoyaltyTier>(initialTier);
              const breakdown = useMemo(
                () => calculateCheckoutTotals(initialItems, promoCode, loyaltyTier),
                [initialItems, promoCode, loyaltyTier],
              );

              async function submitCheckoutOrder() {
                const res = await fetch('/api/checkout/calculate', {
                  method: 'POST',
                  headers: { 'Content-Type': 'application/json' },
                  body: JSON.stringify({ items: initialItems, promoCode, loyaltyTier }),
                });
                return res.json();
              }

              return { promoCode, setPromoCode, loyaltyTier, setLoyaltyTier, breakdown, submitCheckoutOrder };
            }
        """.trimIndent()

        val componentContent = """
            import React from 'react';
            import type { CartItem } from '../types/commerce';
            import { useCheckoutSummary } from '../hooks/useCheckoutSummary';

            export const CheckoutSummaryCard: React.FC<{ items: CartItem[] }> = ({ items }) => {
              const { promoCode, setPromoCode, breakdown, submitCheckoutOrder } = useCheckoutSummary(items, 'vip');
              return (
                <section aria-label="Ringkasan Pembayaran Checkout" className="p-6 rounded-2xl border bg-white">
                  <h2 className="text-xl font-bold">Ringkasan Pesanan</h2>
                  <input
                    aria-label="Kode Promo"
                    value={promoCode}
                    onChange={(e) => setPromoCode(e.target.value)}
                  />
                  <div className="mt-4 space-y-1">
                    <p>Subtotal: Rp {breakdown.subtotal}</p>
                    <p>Diskon ({breakdown.appliedPromo}): -Rp {breakdown.discountAmount}</p>
                    <p>PPN 11%: Rp {breakdown.taxAmount}</p>
                    <p className="font-semibold">Total: Rp {breakdown.grandTotal}</p>
                  </div>
                  <button type="button" onClick={submitCheckoutOrder}>Bayar Sekarang</button>
                </section>
              );
            };
        """.trimIndent()

        val serverRouteContent = """
            import { calculateCheckoutTotals } from '../../src/engine/CommerceOrderEngine';

            export async function handleCheckoutCalculateRoute(reqBody: { items: any[]; promoCode?: string }) {
              const summary = calculateCheckoutTotals(reqBody.items || [], reqBody.promoCode, 'standard');
              return { endpoint: '/api/checkout/calculate', ok: true, summary };
            }
        """.trimIndent()

        val appContent = """
            import React from 'react';
            import { CheckoutSummaryCard } from './components/CheckoutSummaryCard';

            export default function App() {
              return (
                <main className="min-h-screen p-8">
                  <h1>Adam Commerce</h1>
                  <CheckoutSummaryCard items={[{ id: '1', name: 'Mechanical Keyboard', unitPrice: 500000, quantity: 1 }]} />
                </main>
              );
            }
        """.trimIndent()

        val pkgJson = """{"name":"adam-commerce","version":"1.0.0","dependencies":{"react":"^18.3.1","react-dom":"^18.3.1"}}"""
        val indexHtml = """<!doctype html><html lang="id"><head><meta charset="utf-8"><meta name="description" content="Adam Commerce"><title>Adam Commerce</title></head><body><div id="root"></div><script type="module" src="/src/main.tsx"></script></body></html>"""

        val files = linkedMapOf(
            "package.json" to WorkspaceFile("package.json", pkgJson, "json"),
            "index.html" to WorkspaceFile("index.html", indexHtml, "html"),
            "src/types/commerce.ts" to WorkspaceFile("src/types/commerce.ts", typesContent, "typescript"),
            "src/engine/loyaltyRules.ts" to WorkspaceFile("src/engine/loyaltyRules.ts", loyaltyContent, "typescript"),
            "src/engine/CommerceOrderEngine.ts" to WorkspaceFile("src/engine/CommerceOrderEngine.ts", monolithContent, "typescript"),
            "src/hooks/useCheckoutSummary.ts" to WorkspaceFile("src/hooks/useCheckoutSummary.ts", hookContent, "typescript"),
            "src/components/CheckoutSummaryCard.tsx" to WorkspaceFile("src/components/CheckoutSummaryCard.tsx", componentContent, "tsx"),
            "server/routes/checkout.ts" to WorkspaceFile("server/routes/checkout.ts", serverRouteContent, "typescript"),
            "src/App.tsx" to WorkspaceFile("src/App.tsx", appContent, "tsx"),
        )
        return VirtualWorkspace(projectId = "bench-5k", files = files, entryPath = "index.html")
    }

    private fun sseToolCallsTurn(calls: List<Pair<String, JSONObject>>): String {
        val parts = JSONArray()
        calls.forEach { (name, args) ->
            parts.put(
                JSONObject().put(
                    "functionCall",
                    JSONObject().put("name", name).put("args", args),
                ),
            )
        }
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", parts))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    private fun sseTextTurn(text: String): String {
        val part = JSONObject().put("text", text)
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", JSONArray().put(part)))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    @Test
    fun benchmark_fiveThousandLineMonolithAndInterconnectedFiles_tracesAndPatchesFastWithMinimalCalls() = runBlocking {
        val ws = buildFiveThousandLineInterconnectedWorkspace()
        val monolithLines = ws.files["src/engine/CommerceOrderEngine.ts"]!!.content.count { it == '\n' } + 1
        assertTrue("Expected >5,000 lines in monolith, got $monolithLines", monolithLines > 5000)

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )

        // 1. Single code_trace_feature call maps cross-file graph + API route + symbol beyond line 4400
        val traceStartMs = System.nanoTime()
        val traceRes = engine.executeAgentTool(
            name = "code_trace_feature",
            args = JSONObject().put("query", "calculateCheckoutTotals").put("depth", 2).put("includeCode", true),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "Perbaiki bug perhitungan PPN pada fitur checkout dan tambahkan badge hemat pajak di ringkasan UI",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        val traceElapsedMs = (System.nanoTime() - traceStartMs) / 1_000_000
        assertTrue("code_trace_feature should succeed: ${traceRes.json}", traceRes.ok)

        val nodes = traceRes.json.getJSONArray("nodes")
        val tracedPaths = (0 until nodes.length()).map { nodes.getJSONObject(it).getString("path") }
        assertTrue("Should trace 5k engine", "src/engine/CommerceOrderEngine.ts" in tracedPaths)
        assertTrue("Should trace caller hook", "src/hooks/useCheckoutSummary.ts" in tracedPaths)
        assertTrue("Should trace caller UI component", "src/components/CheckoutSummaryCard.tsx" in tracedPaths)
        assertTrue("Should trace server API caller", "server/routes/checkout.ts" in tracedPaths)
        assertTrue("Should trace shared types", "src/types/commerce.ts" in tracedPaths)
        assertTrue("Should discover /api/checkout/calculate link", traceRes.json.getJSONArray("apiLinks").toString().contains("/api/checkout/calculate"))

        // 2. Single code_read_symbol call reads calculateCheckoutTotals completely around line 4400+ (proves >600-line brace parser fix)
        val readSymStartMs = System.nanoTime()
        val readSymRes = engine.executeAgentTool(
            name = "code_read_symbol",
            args = JSONObject().put("path", "src/engine/CommerceOrderEngine.ts").put("symbolName", "calculateCheckoutTotals"),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "baca calculateCheckoutTotals",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        val readSymElapsedMs = (System.nanoTime() - readSymStartMs) / 1_000_000
        assertTrue("code_read_symbol should succeed: ${readSymRes.json}", readSymRes.ok)
        assertTrue("Symbol startLine should be >4350, got ${readSymRes.json.getInt("symbolStartLine")}", readSymRes.json.getInt("symbolStartLine") > 4350)
        assertFalse("Symbol slice should not be truncated", readSymRes.json.getBoolean("truncated"))
        val symCode = readSymRes.json.getString("content")
        assertTrue(symCode.contains("const taxAmount = Math.round(subtotal * 0.11);"))
        assertTrue(symCode.contains("appliedPromo: promo.code,"))

        // 3. Single full-file read loads 1,200-line file completely without artificial 200-line cap
        val long1200Content = (1..1200).joinToString("\n") { "export const lineVal$it = $it;" }
        val ws1200 = ws.copy(
            files = LinkedHashMap(ws.files).apply {
                put("src/engine/LargeCatalog1200.ts", WorkspaceFile("src/engine/LargeCatalog1200.ts", long1200Content, "typescript"))
            },
        )
        val fullReadRes = engine.executeAgentTool(
            name = "code_read_lines",
            args = JSONObject().put("path", "src/engine/LargeCatalog1200.ts"),
            workspace = ws1200,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "baca LargeCatalog1200",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(fullReadRes.ok)
        assertFalse("1,200-line file must fit in a single untruncated read", fullReadRes.json.getBoolean("truncated"))
        assertEquals(1200, fullReadRes.json.getInt("endLine"))

        // 4. End-to-End GeminiEngine bugfix + UX complexity upgrade across 5,050-line file + 4 interconnected files
        val e2eStartMs = System.nanoTime()
        var roundIdx = 0
        val capturedPayloads = mutableListOf<JSONObject>()
        val sseScript = listOf(
            // Round 1: Single intelligent trace call on the feature + symbol
            sseToolCallsTurn(
                listOf(
                    "code_trace_feature" to JSONObject().put("query", "calculateCheckoutTotals").put("depth", 2).put("includeCode", true),
                    "code_read_symbol" to JSONObject().put("path", "src/engine/CommerceOrderEngine.ts").put("symbolName", "calculateCheckoutTotals"),
                ),
            ),
            // Round 2: Atomic multi-file surgical patch across types, 5k engine, hook, UI card, and server route
            sseToolCallsTurn(
                listOf(
                    "workspace_patch_files" to JSONObject().put(
                        "files",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("path", "src/types/commerce.ts")
                                    .put("search", "  appliedPromo: string;\n  taxSavingsNote?: string;")
                                    .put("replace", "  appliedPromo: string;\n  taxSavingsNote: string;"),
                            )
                            .put(
                                JSONObject()
                                    .put("path", "src/engine/CommerceOrderEngine.ts")
                                    .put(
                                        "search",
                                        "  // BUG: tax incorrectly calculated on raw subtotal instead of discountedSubtotal\n" +
                                            "  const taxAmount = Math.round(subtotal * 0.11);\n" +
                                            "  const shippingFee = promo.freeShipping || subtotal >= 400000 ? 0 : 18000;\n" +
                                            "  const grandTotal = Math.max(0, subtotal - discountAmount + taxAmount + shippingFee);\n" +
                                            "  return {\n" +
                                            "    subtotal,\n" +
                                            "    discountAmount,\n" +
                                            "    taxAmount,\n" +
                                            "    shippingFee,\n" +
                                            "    grandTotal,\n" +
                                            "    appliedPromo: promo.code,\n" +
                                            "  };",
                                    )
                                    .put(
                                        "replace",
                                        "  const discountedSubtotal = Math.max(0, subtotal - discountAmount);\n" +
                                            "  const taxAmount = Math.round(discountedSubtotal * 0.11);\n" +
                                            "  const rawTax = Math.round(subtotal * 0.11);\n" +
                                            "  const taxSavings = Math.max(0, rawTax - taxAmount);\n" +
                                            "  const shippingFee = promo.freeShipping || discountedSubtotal >= 400000 ? 0 : 18000;\n" +
                                            "  const grandTotal = Math.max(0, discountedSubtotal + taxAmount + shippingFee);\n" +
                                            "  return {\n" +
                                            "    subtotal,\n" +
                                            "    discountAmount,\n" +
                                            "    taxAmount,\n" +
                                            "    shippingFee,\n" +
                                            "    grandTotal,\n" +
                                            "    appliedPromo: promo.code,\n" +
                                            "    taxSavingsNote: taxSavings > 0 ? `Hemat pajak Rp ${'$'}{taxSavings}` : 'PPN dihitung setelah diskon',\n" +
                                            "  };",
                                    ),
                            )
                            .put(
                                JSONObject()
                                    .put("path", "src/components/CheckoutSummaryCard.tsx")
                                    .put("search", "                    <p>PPN 11%: Rp {breakdown.taxAmount}</p>")
                                    .put("replace", "                    <p>PPN 11%: Rp {breakdown.taxAmount}</p>\n                    <p className=\"text-xs text-emerald-700\">{breakdown.taxSavingsNote}</p>"),
                            )
                            .put(
                                JSONObject()
                                    .put("path", "server/routes/checkout.ts")
                                    .put("search", "export async function handleCheckoutCalculateRoute(reqBody: { items: any[]; promoCode?: string }) {\n  const summary = calculateCheckoutTotals(reqBody.items || [], reqBody.promoCode, 'standard');")
                                    .put("replace", "export async function handleCheckoutCalculateRoute(reqBody: { items: any[]; promoCode?: string; loyaltyTier?: 'standard' | 'pro' | 'vip' }) {\n  const summary = calculateCheckoutTotals(reqBody.items || [], reqBody.promoCode, reqBody.loyaltyTier || 'standard');"),
                            ),
                    ),
                ),
            ),
            // Round 3: Verify project
            sseToolCallsTurn(listOf("workspace_verify_project" to JSONObject())),
            // Round 4: Daytona real-browser & API E2E QA
            sseToolCallsTurn(
                listOf(
                    "sandbox_e2e_verify" to JSONObject()
                        .put("route", "/")
                        .put("assertions", JSONArray().put(JSONObject().put("type", "textVisible").put("text", "Adam Commerce"))),
                ),
            ),
            // Round 5: Final concise answer
            sseTextTurn("Bug kalkulasi PPN setelah diskon di `CommerceOrderEngine.ts` (5.050+ baris) beserta UI `CheckoutSummaryCard.tsx` dan route `/api/checkout/calculate` selesai diperbaiki dan terverifikasi."),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-bench"}"""
                        u.endsWith("/process/execute") -> {
                            val b = Buffer()
                            req.body?.writeTo(b)
                            val cmdTxt = b.readUtf8()
                            when {
                                cmdTxt.contains("__ALIVE__") -> """{"exitCode":0,"result":"__ALIVE__"}"""
                                cmdTxt.contains("adam-e2e") || cmdTxt.contains("adam-pw") -> {
                                    val e2ePayload = JSONObject()
                                        .put("ok", true)
                                        .put("results", JSONArray().put(JSONObject().put("kind", "assertion").put("target", "textVisible:Adam Commerce").put("passed", true).put("detail", "OK")))
                                        .put("consoleErrors", JSONArray())
                                        .put("pageErrors", JSONArray())
                                        .put("httpErrors", JSONArray())
                                        .put("actionErrors", JSONArray())
                                        .put("pageTextPreview", "Adam Commerce")
                                        .toString()
                                    JSONObject()
                                        .put("exitCode", 0)
                                        .put("result", "__ADAM_E2E_START__\n$e2ePayload\n__ADAM_E2E_END__")
                                        .toString()
                                }
                                else -> """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__"}"""
                            }
                        }
                        u.contains("/sandbox") -> """{"id":"sb-bench","state":"started"}"""
                        else -> """{"ok":true}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(dBody.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayloads.add(JSONObject(buf.readUtf8()))
                val bodyStr = sseScript.getOrElse(roundIdx++) { sseTextTurn("OK") }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val e2eEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )

        val toolEvents = mutableListOf<ToolTraceItem>()
        var updatedWs: VirtualWorkspace = ws
        var finished = false
        var incompleteMsg: String? = null
        var errMsg: String? = null

        e2eEngine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(
                ChatMessage(
                    id = "u-bench",
                    role = "user",
                    content = "Tolong perbaiki bug perhitungan PPN di fitur checkout calculateCheckoutTotals supaya dihitung setelah diskon dan tampilkan catatan hemat pajak di ringkasan UI serta dukung loyaltyTier di backend route",
                ),
            ),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = ws,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {
                    if (event.status == "done" || event.status == "error") toolEvents.add(event)
                }
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { updatedWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onIncomplete(reason: String, retryable: Boolean) { incompleteMsg = reason }
                override fun onFinish(usedModel: String, finishReason: String?) { finished = true }
                override fun onError(message: String, retryable: Boolean) { errMsg = message }
            },
        )
        val e2eElapsedMs = (System.nanoTime() - e2eStartMs) / 1_000_000

        assertNull("Unexpected error: $errMsg", errMsg)
        assertNull("Unexpected incomplete: $incompleteMsg", incompleteMsg)
        assertTrue(finished)

        // Pre-flight architecture map & symbol hint must be present on first payload without wasting extra read loops
        val firstSysText = capturedPayloads.first().toString()
        assertTrue("First payload must contain architecture map", firstSysText.contains("WORKSPACE ARCHITECTURE MAP"))
        assertTrue("First payload must pinpoint calculateCheckoutTotals line in 5k engine", firstSysText.contains("CommerceOrderEngine.ts"))

        // Verify total tracing/tool count dropped dramatically (5 calls total including Daytona E2E vs previous 122-call loop!)
        assertEquals("Expected exact 5 tool executions (trace + read_symbol + patch_files + verify + e2e)", 5, toolEvents.size)
        assertTrue("Should finish all rounds cleanly", toolEvents.all { it.status == "done" })

        val patchTrace = toolEvents.first { it.name == "workspace_patch_files" }
        assertTrue("Atomic batch patch should compute unified diff lines", !patchTrace.diffLines.isNullOrEmpty())
        assertTrue(patchTrace.diffAdded > 0)

        // Verify every interconnected file including line 4400+ in 5,050-line engine was patched cleanly
        val patchedEngine = updatedWs.files["src/engine/CommerceOrderEngine.ts"]!!.content
        assertTrue(patchedEngine.contains("const discountedSubtotal = Math.max(0, subtotal - discountAmount);"))
        assertTrue(patchedEngine.contains("taxSavingsNote"))
        assertTrue(updatedWs.files["src/components/CheckoutSummaryCard.tsx"]!!.content.contains("breakdown.taxSavingsNote"))
        assertTrue(updatedWs.files["server/routes/checkout.ts"]!!.content.contains("loyaltyTier"))

        println(
            "SMART_HARNESS_BENCHMARK: monolithLines=$monolithLines files=${ws.files.size} " +
                "traceMs=$traceElapsedMs readSymbolMs=$readSymElapsedMs e2eTotalMs=$e2eElapsedMs " +
                "totalToolCalls=${toolEvents.size}",
        )

        // Performance sanity checks
        assertTrue("Graph trace on >5k file took too long: ${traceElapsedMs}ms", traceElapsedMs < 5000L)
        assertTrue("Symbol read on >5k file took too long: ${readSymElapsedMs}ms", readSymElapsedMs < 2000L)
        assertTrue("Full E2E harness execution took too long: ${e2eElapsedMs}ms", e2eElapsedMs < 15000L)
    }

    @Test
    fun antiAmnesiaCompactor_retainsCodeReadsForLongRunsWhileDeduplicatingStaleReadsAndLogs() {
        val codeContent = (1..220).joinToString("\n") { "export const step$it = $it * 2;" }
        val logOutput = "VITE LOG LINE OK\n".repeat(160)
        val working = JSONArray().put(
            JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Refactor Engine"))),
        )
        val pairs = mutableListOf<Pair<Int, Int>>()

        // Round 0: sandbox log (should compact beyond keepRecentToolRounds=6)
        run {
            val m = working.length()
            working.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("functionCall", JSONObject().put("name", "sandbox_run_command").put("args", JSONObject().put("command", "npm test"))))))
            val u = working.length()
            working.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("functionResponse", JSONObject().put("name", "sandbox_run_command").put("response", JSONObject().put("result", JSONObject().put("ok", true).put("output", logOutput)))))))
            pairs.add(m to u)
        }
        // Round 1: initial read of Alpha.ts (will be superseded by Round 4 write of Alpha.ts)
        run {
            val m = working.length()
            working.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("functionCall", JSONObject().put("name", "code_read_lines").put("args", JSONObject().put("path", "src/Alpha.ts"))))))
            val u = working.length()
            working.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("functionResponse", JSONObject().put("name", "code_read_lines").put("response", JSONObject().put("result", JSONObject().put("ok", true).put("path", "src/Alpha.ts").put("content", codeContent)))))))
            pairs.add(m to u)
        }
        // Round 2: read of Beta.ts (never superseded — must stay intact across 8 rounds!)
        run {
            val m = working.length()
            working.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("functionCall", JSONObject().put("name", "code_read_symbol").put("args", JSONObject().put("path", "src/Beta.ts").put("symbolName", "runBeta"))))))
            val u = working.length()
            working.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("functionResponse", JSONObject().put("name", "code_read_symbol").put("response", JSONObject().put("result", JSONObject().put("ok", true).put("path", "src/Beta.ts").put("content", codeContent)))))))
            pairs.add(m to u)
        }
        // Round 3..7: 5 subsequent rounds including write of Alpha.ts at round 4
        for (r in 3..7) {
            val m = working.length()
            val toolName = if (r == 4) "workspace_write_file" else "code_locate"
            val toolArgs = if (r == 4) JSONObject().put("path", "src/Alpha.ts").put("content", "export const alphaV2 = true;") else JSONObject().put("query", "q$r")
            working.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("functionCall", JSONObject().put("name", toolName).put("args", toolArgs)))))
            val u = working.length()
            working.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("functionResponse", JSONObject().put("name", toolName).put("response", JSONObject().put("result", JSONObject().put("ok", true)))))))
            pairs.add(m to u)
        }

        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = working,
            toolTurnIndexPairs = pairs,
            systemInstruction = "System",
            keepRecentToolRounds = 6,
            keepRecentCodeReadRounds = 12,
            maxContextTokensBudget = 320_000,
        )

        val round0Log = working.getJSONObject(pairs[0].second).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result").getString("output")
        val round1AlphaStaleRead = working.getJSONObject(pairs[1].second).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result").getString("content")
        val round2BetaKeptRead = working.getJSONObject(pairs[2].second).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result").getString("content")

        assertTrue("Old sandbox log past window 6 must compact", round0Log.startsWith("[compacted:"))
        assertTrue("Superseded read of Alpha.ts should compact", round1AlphaStaleRead.startsWith("[compacted:"))
        assertEquals("Active Beta.ts code read must NOT suffer amnesia across 8 rounds", codeContent, round2BetaKeptRead)
    }

    @Test
    fun antiReadLoop_catchesAlternatingThrashing_andAtomicPatchRollsBackOnPartialError() = runBlocking {
        // 1. Alternating A -> B -> A -> B read thrashing without mutations must trigger FORCE_PIVOT at 5th read of A
        val tracker = AgentDoomLoopTracker()
        for (i in 1..4) {
            val dA = tracker.checkBeforeExecution(
                "code_read_lines",
                JSONObject().put("path", "src/HugeA.ts").put("startLine", (i - 1) * 200 + 1).put("endLine", i * 200),
            )
            val dB = tracker.checkBeforeExecution(
                "code_read_lines",
                JSONObject().put("path", "src/HugeB.ts").put("startLine", (i - 1) * 200 + 1).put("endLine", i * 200),
            )
            assertEquals("Legit multi-chunk read #$i must be allowed", DoomLoopAction.ALLOW, dA.action)
            assertEquals(DoomLoopAction.ALLOW, dB.action)
        }
        val fifthReadA = tracker.checkBeforeExecution(
            "code_read_lines",
            JSONObject().put("path", "src/HugeA.ts").put("startLine", 801).put("endLine", 1000),
        )
        assertEquals(DoomLoopAction.FORCE_PIVOT, fifthReadA.action)
        assertTrue(fifthReadA.reason.contains("HARNESS ANTI-READ-LOOP"))

        // 2. Atomic rollback of workspace_patch_files if 2nd file patch fails
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        var ws = VirtualWorkspace(
            projectId = "atomic-patch",
            files = linkedMapOf(
                "src/A.ts" to WorkspaceFile("src/A.ts", "export const a = 1;", "typescript"),
                "src/B.ts" to WorkspaceFile("src/B.ts", "export const b = 2;", "typescript"),
            ),
        )
        val failedBatch = engine.executeAgentTool(
            name = "workspace_patch_files",
            args = JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "src/A.ts").put("search", "export const a = 1;").put("replace", "export const a = 999;"))
                    .put(JSONObject().put("path", "src/B.ts").put("search", "NON_EXISTENT_LINE").put("replace", "export const b = 999;")),
            ),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "atomic patch",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse("Batch patch must fail cleanly if any file hunk misses", failedBatch.ok)
        assertEquals("First file must NOT be mutated when second file fails (atomic)", "export const a = 1;", ws.files["src/A.ts"]!!.content)

        // 3. Scratchpad tracks inspected files and diff-aware QA targets; Code Intel VM daemon upgraded to v2
        val scratchpad = AgentWorkingScratchpad()
        scratchpad.recordToolOutcome(
            toolName = "code_read_symbol",
            args = JSONObject().put("path", "src/engine/Order.ts").put("symbolName", "calc"),
            result = AgentToolResult(
                true,
                JSONObject().put("path", "src/engine/Order.ts").put("symbol", "calc").put("startLine", 4400).put("endLine", 4430)
                    .put("qaTargets", JSONArray().put("checkout").put("/api/checkout/calculate")),
            ),
            workspaceAfter = ws,
        )
        val rendered = scratchpad.renderCompactBlock()
        assertTrue(rendered.contains("src/engine/Order.ts [calc(L4400-4430)]"))
        assertTrue(rendered.contains("Target QA terdampak (Diff-Aware): checkout, /api/checkout/calculate"))
        assertEquals("v2", CODE_INTEL_VERSION)
        assertTrue(WorkspaceToolHelpers.extractPreFlightQueryCandidates("tolong perbaiki fitur checkout dan PPN").contains("checkout"))
    }
}
