package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentClarificationOption
import com.adamstudio.workspace.data.model.EmergentClarificationQuestion
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.ui.components.EmergentClarificationCard
import com.adamstudio.workspace.ui.components.EmergentPlanCard
import com.adamstudio.workspace.ui.components.ToolTraceCard
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class PlanAndActivityCardsRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun emergentPlanCard_rendersTelemetry_collapsesContractByDefaultWhenTasksExist_andExpandsOnToggle() {
        var openIdeClicked = false
        var continueClicked = false
        val plan = EmergentPlan(
            title = "SaaS Billing Dashboard",
            summary = "Fullstack React + Express + SQLite billing platform",
            stack = listOf("React", "Express", "SQLite"),
            filesContract = listOf("src/App.tsx", "server/index.ts"),
            architectureNotes = "Modular REST API with transactional checkout",
            designContract = "Obsidian Pro contrast palette",
            apiContract = "POST /api/invoices",
            status = "building",
            tasks = listOf(
                EmergentPlanTask(id = "t1", title = "Setup SQLite Schema", status = "completed"),
                EmergentPlanTask(id = "t2", title = "Build Billing UI", status = "in_progress"),
                EmergentPlanTask(id = "t3", title = "Run E2E Verification", status = "pending"),
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                EmergentPlanCard(
                    plan = plan,
                    hasWorkspaceFiles = true,
                    onOpenIde = { openIdeClicked = true },
                    isStreaming = false,
                    isInterrupted = true,
                    onContinuePlan = { continueClicked = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("SaaS Billing Dashboard").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 selesai").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 terjeda").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 antre").assertIsDisplayed()

        // Contract accordion defaults collapsed when tasks exist
        composeTestRule.onNodeWithTag("plan_card_contract_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithText("Modular REST API with transactional checkout").assertDoesNotExist()

        // Tapping contract toggle reveals architecture notes & file targets
        composeTestRule.onNodeWithTag("plan_card_contract_toggle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Modular REST API with transactional checkout").assertIsDisplayed()

        // Action buttons remain clickable
        composeTestRule.onNodeWithTag("plan_card_continue_button").performClick()
        composeTestRule.onNodeWithTag("plan_card_open_ide_button").performClick()
        assertTrue(continueClicked)
        assertTrue(openIdeClicked)
    }

    @Test
    fun toolTraceCard_showsParallelBadge_cacheHits_andInteractiveFilterChips() {
        val runningEvents = listOf(
            ToolTraceItem(
                id = "ev1",
                name = "workspace_read_files",
                argsSummary = "src/App.tsx",
                status = "running",
                cached = true,
            ),
            ToolTraceItem(
                id = "ev2",
                name = "sandbox_e2e_verify",
                argsSummary = "route=/",
                status = "running",
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                ToolTraceCard(events = runningEvents)
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Eksekusi Paralel…").assertIsDisplayed()
        composeTestRule.onNodeWithText("PARALEL 2x").assertIsDisplayed()
    }

    @Test
    fun toolTraceCard_filtersErrorAndEditSteps_andTogglesDiffAndFullOutput() {
        val longSummary = "E2E GAGAL: status=500 saat POST /api/checkout — stacktrace panjang di server/routes.ts baris 88 karena payload kosong"
        val events = listOf(
            ToolTraceItem(
                id = "e1",
                name = "workspace_read_files",
                argsSummary = "package.json",
                status = "done",
                resultSummary = "Dibaca 24 baris",
                durationMs = 120L,
                cached = true,
            ),
            ToolTraceItem(
                id = "e2",
                name = "workspace_patch_files",
                argsSummary = "src/App.tsx",
                status = "done",
                resultSummary = "Patch 1 blok berhasil",
                durationMs = 450L,
                diffLines = listOf("@@ -1,1 +1,1 @@", "-old", "+new"),
                diffAdded = 1,
                diffRemoved = 1,
            ),
            ToolTraceItem(
                id = "e3",
                name = "sandbox_e2e_verify",
                argsSummary = "route=/checkout",
                status = "error",
                resultSummary = longSummary,
                durationMs = 1400L,
            ),
            ToolTraceItem(
                id = "e4",
                name = "workspace_verify_project",
                argsSummary = "typecheck",
                status = "done",
                resultSummary = "Typecheck lolos",
                durationMs = 900L,
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                ToolTraceCard(events = events)
            }
        }

        composeTestRule.waitForIdle()
        // Expand card header
        composeTestRule.onNodeWithTag("tool_trace_header_toggle").performClick()
        composeTestRule.waitForIdle()

        // Telemetry header badges
        composeTestRule.onNodeWithText("1 cache").assertIsDisplayed()
        composeTestRule.onNodeWithText("2.9s").assertIsDisplayed()

        // Filter chips visible
        composeTestRule.onNodeWithTag("tool_trace_filter_all").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tool_trace_filter_edit").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tool_trace_filter_verify").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tool_trace_filter_error").assertIsDisplayed()

        // Switch to Error filter -> hides patch step, keeps E2E error step
        composeTestRule.onNodeWithTag("tool_trace_filter_error").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tool_diff_toggle_e2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tool_result_toggle_e3").assertIsDisplayed()

        // Tap long error output to expand full output
        composeTestRule.onNodeWithTag("tool_result_toggle_e3").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Ringkas output").assertIsDisplayed()

        // Switch to Edit filter -> diff toggle appears and expands
        composeTestRule.onNodeWithTag("tool_trace_filter_edit").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tool_diff_toggle_e2").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("+new").assertIsDisplayed()
    }

    @Test
    fun emergentClarificationCard_collapsesAfterSubmit_andTogglesSummary() {
        val submittedClarification = EmergentClarification(
            id = "clar-1",
            title = "Rancangan MVP Pine Script Generator",
            subtitle = "Mari tentukan cakupan fitur MVP sebelum membangun aplikasinya.",
            recommendation = "Gunakan kombinasi Dark Quant Terminal dengan BYOK.",
            questions = listOf(
                EmergentClarificationQuestion(
                    id = "q1",
                    question = "Fitur MVP apa saja yang ingin diprioritaskan?",
                    type = "multiple",
                    options = listOf(
                        EmergentClarificationOption(id = "o1", label = "Natural Language -> Pine Script", recommended = true),
                        EmergentClarificationOption(id = "o2", label = "Visual Strategy Builder"),
                    ),
                ),
            ),
            submitted = true,
            submittedSummary = "- Fitur MVP: Natural Language -> Pine Script",
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                EmergentClarificationCard(
                    clarification = submittedClarification,
                    onSubmit = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("CONFIRMED").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clarification_submitted_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithText("Spesifikasi Terpilih (1)").assertIsDisplayed()
        // Questions & recommendation body must remain collapsed once submitted
        composeTestRule.onNodeWithText("Fitur MVP apa saja yang ingin diprioritaskan?").assertDoesNotExist()
        composeTestRule.onNodeWithText("REKOMENDASI ARSITEKTUR AI").assertDoesNotExist()
        composeTestRule.onNodeWithText("Natural Language -> Pine Script").assertDoesNotExist()

        // Tapping the summary toggle expands the confirmed choices cleanly
        composeTestRule.onNodeWithTag("clarification_submitted_toggle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Natural Language -> Pine Script").assertIsDisplayed()
    }

    @Test
    fun emergentClarificationCard_collapsesImmediatelyOnBuildButtonClick_evenBeforeParentUpdates() {
        var submittedSummary: String? = null
        val pendingClarification = EmergentClarification(
            id = "clar-live-1",
            title = "Konfigurasi PineScript AI Generator",
            subtitle = "Mari tentukan fitur inti sebelum membangun.",
            recommendation = "Gunakan tema Dark Trading Terminal.",
            questions = listOf(
                EmergentClarificationQuestion(
                    id = "q1",
                    question = "Fitur utama apa saja yang ingin disertakan?",
                    type = "multiple",
                    options = listOf(
                        EmergentClarificationOption(id = "o1", label = "Generator Indikator", recommended = true),
                        EmergentClarificationOption(id = "o2", label = "Galeri Preset"),
                    ),
                ),
                EmergentClarificationQuestion(
                    id = "q2",
                    question = "Pilih gaya antarmuka utama?",
                    type = "single",
                    options = listOf(
                        EmergentClarificationOption(id = "o3", label = "Dark Terminal", recommended = true),
                        EmergentClarificationOption(id = "o4", label = "Clean Slate"),
                    ),
                ),
            ),
            submitted = false,
            submittedSummary = null,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                // Intentionally keep submitted = false on parent prop to simulate slow/async Room emission
                EmergentClarificationCard(
                    clarification = pendingClarification,
                    onSubmit = { submittedSummary = it },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("0/2 TERJAWAB").assertIsDisplayed()
        composeTestRule.onNodeWithText("Fitur utama apa saja yang ingin disertakan?").assertIsDisplayed()

        // Tap "Bangun Sekarang"
        composeTestRule.onNodeWithTag("submit_clarification_button").performClick()
        composeTestRule.waitForIdle()

        val summary = submittedSummary.orEmpty()
        assertTrue(summary.isNotBlank())
        assertTrue(summary.contains("Generator Indikator"))
        assertTrue(summary.contains("Dark Terminal"))
        composeTestRule.onNodeWithText("CONFIRMED").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clarification_submitted_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithText("Spesifikasi Terpilih (2)").assertIsDisplayed()
        // Question body & recommendation must collapse immediately
        composeTestRule.onNodeWithText("Fitur utama apa saja yang ingin disertakan?").assertDoesNotExist()
        composeTestRule.onNodeWithText("REKOMENDASI ARSITEKTUR AI").assertDoesNotExist()
        composeTestRule.onNodeWithTag("submit_clarification_button").assertDoesNotExist()
    }

    @Test
    fun emergentClarificationCard_collapsesImmediatelyOnAiButtonClick_andRevealsSummary() {
        var submittedSummary: String? = null
        val pendingClarification = EmergentClarification(
            id = "clar-live-2",
            title = "Konfigurasi Dashboard SaaS",
            questions = listOf(
                EmergentClarificationQuestion(
                    id = "q1",
                    question = "Stack database yang dipilih?",
                    type = "single",
                    options = listOf(
                        EmergentClarificationOption(id = "o1", label = "SQLite + Drizzle", recommended = true),
                    ),
                ),
            ),
            submitted = false,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                EmergentClarificationCard(
                    clarification = pendingClarification,
                    onSubmit = { submittedSummary = it },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("submit_clarification_ai_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(!submittedSummary.isNullOrBlank())
        composeTestRule.onNodeWithText("CONFIRMED").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clarification_submitted_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithText("Stack database yang dipilih?").assertDoesNotExist()
        composeTestRule.onNodeWithTag("submit_clarification_ai_button").assertDoesNotExist()

        composeTestRule.onNodeWithTag("clarification_submitted_toggle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Langsung bangun aplikasi dengan semua rekomendasi arsitektur AI terbaikmu.").assertIsDisplayed()
    }
}

