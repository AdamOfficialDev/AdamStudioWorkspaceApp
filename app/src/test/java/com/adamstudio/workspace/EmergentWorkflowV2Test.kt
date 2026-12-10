package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.StudioBackupPayload
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildActivePlanSystemSection
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.mergePlanPreservingProgress
import com.adamstudio.workspace.data.remote.runDemoSseStream
import com.adamstudio.workspace.data.remote.splitWhitespacePreservingTokens
import com.adamstudio.workspace.domain.StudioImageCompressor
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.domain.WorkspaceToolHelpers.PatchHunk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergentWorkflowV2Test {

    @Test
    fun verifyWorkspaceProject_validatesImportsAliasesBracesPlaceholdersAndOfflinePackages() {
        val validFiles = linkedMapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"demo","dependencies":{"react":"^18.0.0","lucide-react":"^0.400.0"}}""",
                "json",
            ),
            "src/components/Hero.tsx" to WorkspaceFile(
                "src/components/Hero.tsx",
                "import { Sparkles } from 'lucide-react';\nexport function Hero() { return <section><Sparkles /></section>; }",
                "tsx",
            ),
            "src/App.tsx" to WorkspaceFile(
                "src/App.tsx",
                "import { Hero } from '@/components/Hero';\nexport default function App() { return <main><Hero /></main>; }",
                "tsx",
            ),
        )
        val (validOk, validReport) = WorkspaceToolHelpers.verifyWorkspaceProject(validFiles, daytonaActive = false)
        assertTrue("Valid workspace should pass verification: $validReport", validOk)

        // 1. Broken local @/ alias import
        val brokenAlias = validFiles.toMutableMap().apply {
            put(
                "src/App.tsx",
                WorkspaceFile(
                    "src/App.tsx",
                    "import { Missing } from '@/components/Missing';\nexport default function App() { return <Missing />; }",
                    "tsx",
                ),
            )
        }
        val (aliasOk, aliasReport) = WorkspaceToolHelpers.verifyWorkspaceProject(brokenAlias, daytonaActive = false)
        assertFalse(aliasOk)
        @Suppress("UNCHECKED_CAST")
        val aliasIssues = aliasReport["issues"] as List<String>
        assertTrue(aliasIssues.any { it.contains("@/components/Missing") })

        // 2. Unsupported npm dependency in offline mode vs allowed with Daytona active
        val withAxios = validFiles.toMutableMap().apply {
            put(
                "src/components/Hero.tsx",
                WorkspaceFile(
                    "src/components/Hero.tsx",
                    "import axios from 'axios';\nexport function Hero() { return <div>{String(!!axios)}</div>; }",
                    "tsx",
                ),
            )
        }
        val (offlineOk, offlineReport) = WorkspaceToolHelpers.verifyWorkspaceProject(withAxios, daytonaActive = false)
        assertFalse(offlineOk)
        @Suppress("UNCHECKED_CAST")
        val offlineIssues = offlineReport["issues"] as List<String>
        assertTrue(offlineIssues.any { it.contains("axios") })

        val (daytonaOk, daytonaReport) = WorkspaceToolHelpers.verifyWorkspaceProject(withAxios, daytonaActive = true)
        assertTrue("With Daytona active, external package should pass with warning instead of hard offline error", daytonaOk)
        @Suppress("UNCHECKED_CAST")
        val daytonaWarnings = daytonaReport["warnings"] as List<String>
        assertTrue(daytonaWarnings.any { it.contains("axios") })

        // 3. Unbalanced braces & TODO placeholder
        val brokenSyntax = validFiles.toMutableMap().apply {
            put(
                "src/components/Hero.tsx",
                WorkspaceFile(
                    "src/components/Hero.tsx",
                    "// TODO: finish component\nexport function Hero() { if (true) { return <div />;",
                    "tsx",
                ),
            )
        }
        val (syntaxOk, syntaxReport) = WorkspaceToolHelpers.verifyWorkspaceProject(brokenSyntax, daytonaActive = true)
        assertFalse(syntaxOk)
        @Suppress("UNCHECKED_CAST")
        val syntaxIssues = syntaxReport["issues"] as List<String>
        assertTrue(syntaxIssues.any { it.contains("TODO") })
        assertTrue(syntaxIssues.any { it.contains("kurung kurawal") })
    }

    @Test
    fun applyPatchAndMultiPatch_handlesWhitespaceToleranceAndMultipleHunks() {
        val original = """
            export function Navbar() {
              return (
                <header className="old-header">
                  <h1>Old Title</h1>
                  <button>Click</button>
                </header>
              );
            }
        """.trimIndent()

        // Indentation in search intentionally differs slightly to exercise replaceTrimmedLineSpan fallback
        val multiRes = WorkspaceToolHelpers.applyMultiPatch(
            original = original,
            hunks = listOf(
                PatchHunk(
                    search = "<header className=\"old-header\">\n<h1>Old Title</h1>",
                    replace = "<header className=\"new-header flex items-center\">\n<h1>Adam Studio</h1>",
                ),
                PatchHunk(
                    search = "<button>Click</button>",
                    replace = "<button className=\"btn-primary\">Mulai</button>",
                ),
            ),
        )
        assertTrue("Multi-patch should succeed: ${multiRes.exceptionOrNull()}", multiRes.isSuccess)
        val patched = multiRes.getOrThrow()
        assertTrue(patched.contains("new-header flex items-center"))
        assertTrue(patched.contains("Adam Studio"))
        assertTrue(patched.contains("btn-primary"))

        // If second hunk fails, multi-patch must fail and indicate patch index #2
        val failRes = WorkspaceToolHelpers.applyMultiPatch(
            original = original,
            hunks = listOf(
                PatchHunk(search = "Old Title", replace = "New Title"),
                PatchHunk(search = "NON_EXISTENT_ANCHOR", replace = "x"),
            ),
        )
        assertTrue(failRes.isFailure)
        assertTrue(failRes.exceptionOrNull()?.message.orEmpty().contains("Patch #2"))
    }

    @Test
    fun mergePlanPreservingProgress_keepsCompletedTasksAndMergesFilesContract() {
        val prevPlan = EmergentPlan(
            title = "SaaS Landing",
            summary = "Initial summary",
            stack = listOf("React", "Tailwind CSS"),
            filesContract = listOf("src/App.tsx", "src/components/Hero.tsx"),
            architectureNotes = "Minimalist obsidian glass layout",
            tasks = listOf(
                EmergentPlanTask("t1", "Setup scaffold", "completed", "Done"),
                EmergentPlanTask("t2", "Build Hero", "in_progress"),
            ),
            status = "building",
        )

        val merged = mergePlanPreservingProgress(
            prevPlan = prevPlan,
            incomingTitle = "SaaS Landing v2",
            incomingSummary = "Updated summary",
            incomingStack = listOf("React", "TypeScript"),
            incomingFilesContract = listOf("src/components/Hero.tsx", "src/components/Pricing.tsx"),
            incomingArchitectureNotes = "Obsidian + emerald accents",
            incomingTasks = listOf(
                EmergentPlanTask("t1", "Setup scaffold", "pending"), // attempt to downgrade should be blocked
                EmergentPlanTask("t2", "Build Hero", "completed"),
                EmergentPlanTask("t3", "Build Pricing", "pending"),
            ),
            explicitPlanStatus = "building",
            isResumeTurn = true,
        )

        assertEquals("completed", merged.tasks.first { it.id == "t1" }.status)
        assertEquals("completed", merged.tasks.first { it.id == "t2" }.status)
        assertEquals("pending", merged.tasks.first { it.id == "t3" }.status)
        assertEquals(
            listOf("src/App.tsx", "src/components/Hero.tsx", "src/components/Pricing.tsx"),
            merged.filesContract,
        )
        assertEquals("Obsidian + emerald accents", merged.architectureNotes)

        val promptSection = buildActivePlanSystemSection(merged, VirtualWorkspace(), isResumeTurn = true)
        assertTrue(promptSection.contains("Kontrak File Target (3)"))
        assertTrue(promptSection.contains("src/components/Pricing.tsx"))
        assertTrue(promptSection.contains("Obsidian + emerald accents"))
    }

    @Test
    fun compactOlderToolTurnsInPlace_prunesOldWritesAndOldScreenshotBlobsWhilePreservingRecent() {
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        val longContent = "const line = 1;\n".repeat(40) // > 300 chars

        fun makeWriteRound(path: String, withScreenshot: Boolean): Pair<JSONObject, JSONObject> {
            val modelTurn = JSONObject().put("role", "model").put(
                "parts",
                JSONArray().put(
                    JSONObject().put(
                        "functionCall",
                        JSONObject()
                            .put("name", "workspace_write_file")
                            .put("args", JSONObject().put("path", path).put("content", longContent)),
                    )
                ),
            )
            val userParts = JSONArray().put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject().put("name", "workspace_write_file").put("response", JSONObject().put("ok", true)),
                )
            )
            if (withScreenshot) {
                userParts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().put("mimeType", "image/webp").put("data", "UklGRg=="),
                    )
                )
            }
            val userTurn = JSONObject().put("role", "user").put("parts", userParts)
            return modelTurn to userTurn
        }

        val working = JSONArray()
        val pairs = mutableListOf<Pair<Int, Int>>()
        listOf(
            makeWriteRound("src/Old1.tsx", withScreenshot = true),
            makeWriteRound("src/Recent2.tsx", withScreenshot = true),
            makeWriteRound("src/Recent3.tsx", withScreenshot = true),
        ).forEach { (m, u) ->
            val mIdx = working.length()
            working.put(m)
            val uIdx = working.length()
            working.put(u)
            pairs.add(mIdx to uIdx)
        }

        engine.compactOlderToolTurnsInPlace(working, pairs, keepRecentToolRounds = 2)

        // Round 0 should have pruned content and stripped inlineData
        val round0FcArgs = working.getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionCall").getJSONObject("args")
        assertTrue(round0FcArgs.getString("content").startsWith("[pruned:"))

        val round0UserParts = working.getJSONObject(1).getJSONArray("parts")
        assertFalse((0 until round0UserParts.length()).any { round0UserParts.getJSONObject(it).has("inlineData") })
        assertTrue((0 until round0UserParts.length()).any { round0UserParts.getJSONObject(it).optString("text").contains("dievaluasi") })

        // Round 1 & 2 (most recent 2) should remain unpruned and retain their inlineData
        val round1FcArgs = working.getJSONObject(2).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionCall").getJSONObject("args")
        assertEquals(longContent, round1FcArgs.getString("content"))

        val round2UserParts = working.getJSONObject(5).getJSONArray("parts")
        assertTrue((0 until round2UserParts.length()).any { round2UserParts.getJSONObject(it).has("inlineData") })
    }

    @Test
    fun executeAgentTool_batchWriteMultiPatchAndScreenshotValidation() = runBlocking {
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        var currentWs = VirtualWorkspace(projectId = "test-v2")

        // 1. workspace_write_files batch write
        val writeRes = engine.executeAgentTool(
            name = "workspace_write_files",
            args = JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "src/A.tsx").put("content", "export const A = () => <div>Alpha</div>;"))
                    .put(JSONObject().put("path", "src/B.tsx").put("content", "export const B = () => <div>Beta</div>;")),
            ),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "build",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(writeRes.ok)
        assertTrue(currentWs.files.containsKey("src/A.tsx"))
        assertTrue(currentWs.files.containsKey("src/B.tsx"))

        // 2. workspace_patch_file with multi-hunk patches array
        val patchRes = engine.executeAgentTool(
            name = "workspace_patch_file",
            args = JSONObject()
                .put("path", "src/A.tsx")
                .put(
                    "patches",
                    JSONArray()
                        .put(JSONObject().put("search", "Alpha").put("replace", "Omega")),
                ),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "patch",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(patchRes.ok)
        assertTrue(currentWs.files["src/A.tsx"]!!.content.contains("Omega"))

        // 3. sandbox_capture_screenshot rejects gracefully when Daytona API key is empty
        val shotRes = engine.executeAgentTool(
            name = "sandbox_capture_screenshot",
            args = JSONObject().put("phase", "before"),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = ""),
            latestUserPrompt = "screenshot",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(shotRes.ok)
        assertTrue(shotRes.json.optString("error").contains("DAYTONA_API_KEY"))
    }

    @Test
    fun backwardCompatibleDeserializationAndEmptyCompressorGuards() {
        val legacyJson = """
            {
              "version": 3,
              "exportedAt": 1700000000000,
              "conversations": [
                {
                  "id": "c1",
                  "title": "Legacy",
                  "model": "gemini-2.5-flash",
                  "messages": [
                    {
                      "id": "m1",
                      "role": "assistant",
                      "content": "Hi",
                      "attachments": [
                        {"id": "a1", "kind": "image", "name": "pic.png", "mimeType": "image/png", "size": 120}
                      ],
                      "plan": {
                        "title": "Plan",
                        "summary": "Sum",
                        "stack": ["React"],
                        "tasks": [],
                        "status": "ready"
                      }
                    }
                  ],
                  "updatedAt": 1700000000000
                }
              ]
            }
        """.trimIndent()

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
        val payload = json.decodeFromString<StudioBackupPayload>(legacyJson)
        val conv: Conversation = payload.conversations.first()
        val att: Attachment = conv.messages.first().attachments!!.first()
        val plan: EmergentPlan = conv.messages.first().plan!!

        assertNull(att.badgeLabel)
        assertNull(att.viewport)
        assertNull(att.comparisonGroup)
        assertEquals(emptyList<String>(), plan.filesContract)
        assertNull(plan.architectureNotes)

        assertNull(StudioImageCompressor.compressImageBytesToWebp(ByteArray(0)))
        assertNull(StudioImageCompressor.compressBase64ImageToWebp("   "))
        assertNotNull(att.id)
    }

    @Test
    fun demoModeTokenizerAndStreamWithAttachments_completesWithoutLookBehindCrash() = runBlocking {
        val sample = "  Halo   dunia!\nBaris\t kedua  "
        val tokens = splitWhitespacePreservingTokens(sample)
        assertEquals(sample, tokens.joinToString(""))
        assertEquals(emptyList<String>(), splitWhitespacePreservingTokens(""))

        val deltaBuf = StringBuilder()
        val thoughtBuf = StringBuilder()
        var finalFinishReason: String? = null
        var errorMsg: String? = null

        val userMsg = ChatMessage(
            id = "u1",
            role = "user",
            content = "test",
            attachments = listOf(
                Attachment(
                    id = "att-1",
                    kind = "image",
                    name = "sample.webp",
                    mimeType = "image/webp",
                    size = 4096L,
                ),
            ),
        )

        runDemoSseStream(
            model = "gemini-4-hydrogen",
            messages = listOf(userMsg),
            settings = AppSettings(demoMode = true, includeThoughts = true),
            builderMode = BuilderMode.CHAT,
            workspaceInitial = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) { deltaBuf.append(text) }
                override fun onThought(text: String) { thoughtBuf.append(text) }
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) { finalFinishReason = finishReason }
                override fun onError(message: String, retryable: Boolean) { errorMsg = message }
            },
        )

        assertNull(errorMsg)
        assertEquals("STOP", finalFinishReason)
        assertTrue(thoughtBuf.isNotEmpty())
        assertTrue(deltaBuf.toString().contains("sample.webp"))
    }
}
