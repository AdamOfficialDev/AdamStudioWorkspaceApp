package com.adamstudio.workspace

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.ui.dialogs.GitHubPushDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class GitHubPushDialogAndApiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun gitHubClient_listBranchesAndCreateRepo_parseAndSendExpectedPayloads() = runBlocking {
        var capturedCreateBody = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("/branches") -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""[{"name":"main"},{"name":"feat/dark-ui"}]""".toResponseBody("application/json".toMediaType()))
                        .build()

                    url.endsWith("/user/repos") && req.method == "POST" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        capturedCreateBody = buf.readUtf8()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(201)
                            .message("Created")
                            .body(
                                """
                                {
                                  "full_name": "adam/new-emergent-app",
                                  "name": "new-emergent-app",
                                  "default_branch": "main",
                                  "private": true,
                                  "description": "Created from test",
                                  "owner": { "login": "adam" }
                                }
                                """.trimIndent().toResponseBody("application/json".toMediaType()),
                            )
                            .build()
                    }

                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val client = GitHubClient(mockHttp)
        val branchesRes = client.listBranches("ghp_test123", "adam", "demo")
        assertTrue(branchesRes.isSuccess)
        assertEquals(listOf("main", "feat/dark-ui"), branchesRes.getOrThrow())

        val createRes = client.createRepo(
            token = "ghp_test123",
            name = "new-emergent-app",
            isPrivate = true,
            description = "Created from test",
        )
        assertTrue(createRes.isSuccess)
        val created = createRes.getOrThrow()
        assertEquals("adam/new-emergent-app", created.fullName)
        assertTrue(created.isPrivate)

        val payloadJson = JSONObject(capturedCreateBody)
        assertEquals("new-emergent-app", payloadJson.getString("name"))
        assertTrue(payloadJson.getBoolean("private"))
        assertFalse(payloadJson.getBoolean("auto_init"))
        assertEquals("Created from test", payloadJson.getString("description"))
    }

    @Test
    fun gitHubPushDialog_repoPickerAndCreateRepoFlow_selectsRepositoryAndBranches() {
        var createdName = ""
        var fetchedBranchesFor = ""
        val sampleRepos = listOf(
            GitHubRepoSummary(
                fullName = "adam/alpha-ui",
                owner = "adam",
                repo = "alpha-ui",
                defaultBranch = "main",
                isPrivate = true,
                description = "Alpha frontend",
                updatedAt = null,
            ),
            GitHubRepoSummary(
                fullName = "adam/beta-api",
                owner = "adam",
                repo = "beta-api",
                defaultBranch = "develop",
                isPrivate = false,
                description = "Backend API",
                updatedAt = null,
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                GitHubPushDialog(
                    hasToken = true,
                    defaultRepoSlug = "",
                    defaultBranch = "main",
                    workspaceFileCount = 12,
                    onAnalyzeDiff = { _, _, _, _, _ -> Result.failure(IllegalStateException("unused")) },
                    onGenerateCommit = { _, _ -> Result.success("") },
                    onExecutePush = { _, _, _, _, _, _ -> GitHubPushResult(false, "unused") },
                    onListRepos = { Result.success(sampleRepos) },
                    onListBranches = { o, r ->
                        fetchedBranchesFor = "$o/$r"
                        Result.success(listOf("develop", "feat/checkout"))
                    },
                    onCreateRepo = { name, isPriv, _ ->
                        createdName = "$name:$isPriv"
                        Result.success(
                            GitHubRepoSummary(
                                fullName = "adam/$name",
                                owner = "adam",
                                repo = name,
                                defaultBranch = "main",
                                isPrivate = isPriv,
                                description = null,
                                updatedAt = null,
                            ),
                        )
                    },
                    onOpenSettingsKeys = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        // Open repo picker, search for beta, select it
        composeTestRule.onNodeWithTag("github_push_pick_repo_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_push_repo_search_input").performTextInput("beta")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("adam/beta-api").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals("adam/beta-api", fetchedBranchesFor)
        composeTestRule.onNodeWithText("feat/checkout").assertIsDisplayed()

        // Switch to Create New Repo panel and create one
        composeTestRule.onNodeWithTag("github_push_new_repo_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_create_repo_name_input").performTextInput("studio-fresh-app")
        composeTestRule.onNodeWithTag("github_create_repo_submit_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals("studio-fresh-app:true", createdName)
        composeTestRule.onNodeWithText("adam/studio-fresh-app").assertIsDisplayed()
    }

    @Test
    fun gitHubPushDialog_analyzeFilterStalePrefixAiCommitAndPush_worksEndToEnd() {
        var pushedArgs = ""
        var aiCommitCalled = false
        val sampleDiff = GitHubDiffSummary(
            ok = true,
            owner = "adam",
            repo = "studio-app",
            defaultBranch = "main",
            targetBranch = "feat/push-ui",
            branchExists = true,
            isEmptyRepo = false,
            baseCommitSha = "abc1234567890",
            baseTreeSha = "tree123",
            addedPaths = listOf("src/NewDialog.kt"),
            modifiedPaths = listOf("src/MainActivity.kt"),
            deletedPaths = listOf("src/Old.kt"),
            unchangedCount = 8,
            missingWorkflowScope = false,
            addedFiles = listOf("src/NewDialog.kt" to "code"),
            modifiedFiles = listOf("src/MainActivity.kt" to "code"),
            fileDiffs = listOf(
                UnifiedFileDiff("src/NewDialog.kt", "added", 10, 0, listOf("+fun New() {}")),
                UnifiedFileDiff("src/MainActivity.kt", "modified", 2, 1, listOf("-old", "+new")),
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                GitHubPushDialog(
                    hasToken = true,
                    defaultRepoSlug = "adam/studio-app",
                    defaultBranch = "feat/push-ui",
                    workspaceFileCount = 11,
                    onAnalyzeDiff = { _, _, b, _, _ ->
                        Result.success(sampleDiff.copy(targetBranch = b))
                    },
                    onGenerateCommit = { _, detail ->
                        aiCommitCalled = true
                        Result.success(if (detail) "feat: detail commit body" else "feat: polish github push modal")
                    },
                    onExecutePush = { owner, repo, branch, msg, _, _ ->
                        pushedArgs = "$owner/$repo@$branch|$msg"
                        GitHubPushResult(
                            ok = true,
                            message = "Berhasil push 3 perubahan ke $branch.",
                            commitSha = "9876543210abcdef",
                            commitUrl = "https://github.com/$owner/$repo/commit/9876543210abcdef",
                            branch = branch,
                        )
                    },
                    onOpenSettingsKeys = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        // Analyze diff
        composeTestRule.onNodeWithTag("github_analyze_diff_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("+1 ditambah").assertIsDisplayed()
        composeTestRule.onNodeWithText("~1 diubah").assertIsDisplayed()
        composeTestRule.onNodeWithText("-1 dihapus").assertIsDisplayed()
        composeTestRule.onNodeWithText("src/NewDialog.kt").assertIsDisplayed()

        // Filter added only -> hides MainActivity.kt in file list
        composeTestRule.onNodeWithTag("github_diff_filter_added").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("src/NewDialog.kt").assertIsDisplayed()
        composeTestRule.onNodeWithText("src/MainActivity.kt").assertDoesNotExist()

        // Generate AI Commit Short (scroll body down to reveal diff actions + Step 3)
        composeTestRule.onNodeWithTag("github_push_body_scroll")
            .performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, 350f) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_ai_commit_short").performClick()
        composeTestRule.waitForIdle()
        assertTrue("AI commit button click did not invoke callback", aiCommitCalled)

        composeTestRule.onNodeWithTag("github_push_body_scroll")
            .performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, 350f) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_push_commit_input")
            .assertTextContains("feat: polish github push modal")

        // Apply fix: conventional prefix chip
        composeTestRule.onNodeWithTag("github_commit_prefix_fix").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_push_commit_input")
            .assertTextContains("fix: polish github push modal")

        // Change branch -> scroll back up and trigger stale warning
        composeTestRule.onNodeWithTag("github_push_body_scroll")
            .performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, -700f) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_push_branch_input").performTextReplacement("feat/push-v2")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Konfigurasi repo/branch berubah — analisis ulang diff disarankan.")
            .assertIsDisplayed()

        // Sticky Push CTA remains clickable without scrolling past diff!
        composeTestRule.onNodeWithTag("github_push_execute_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("adam/studio-app@feat/push-v2|fix: polish github push modal", pushedArgs)
        composeTestRule.onNodeWithTag("github_push_body_scroll")
            .performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, 1500f) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_push_success_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("SHA: 98765432").assertIsDisplayed()
        composeTestRule.onNodeWithText("Buat PR").assertIsDisplayed()
    }
}
