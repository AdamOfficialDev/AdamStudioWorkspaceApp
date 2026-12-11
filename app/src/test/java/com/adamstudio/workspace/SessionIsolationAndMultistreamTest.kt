package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class SessionIsolationAndMultistreamTest {

    @Test
    fun composerStatesIsolatedPerSessionAndFreshNewChat() {
        val registry = StudioSessionRegistry()
        val newKey1 = registry.currentSessionKey()
        registry.mutateComposerState(newKey1) {
            it.copy(
                draft = "Draft on first new chat",
                builderMode = BuilderMode.EMERGENT,
                attachments = listOf(Attachment(id = "att-1", kind = "text", name = "spec.md", mimeType = "text/markdown")),
                visualTarget = VisualTarget(
                    id = "vt-1",
                    tagName = "button",
                    selector = "button.hero-btn",
                    textSnippet = "Go",
                    outerHtml = "<button class=\"hero-btn\">Go</button>",
                ),
            )
        }

        // Switching to saved session A must have empty default composer
        registry.selectConversation("conv-A")
        assertEquals("conv-A", registry.currentSessionKey())
        assertEquals("", registry.getComposerState("conv-A").draft)

        registry.mutateComposerState("conv-A") {
            it.copy(draft = "Prompt for Project A")
        }

        // Clicking + New Chat must allocate a brand-new unique session key with zero leftover draft/attachments
        val newKey2 = registry.startFreshNewSession()
        assertNotEquals(newKey1, newKey2)
        assertNull(registry.activeConversationId.value)
        val freshState = registry.getComposerState(newKey2)
        assertEquals("", freshState.draft)
        assertTrue(freshState.attachments.isEmpty())
        assertNull(freshState.visualTarget)
        assertEquals(BuilderMode.CHAT, freshState.builderMode)

        // Returning to previous sessions preserves their exact isolated composer state
        assertEquals("Draft on first new chat", registry.getComposerState(newKey1).draft)
        assertEquals(1, registry.getComposerState(newKey1).attachments.size)
        assertEquals("Prompt for Project A", registry.getComposerState("conv-A").draft)
    }

    @Test
    fun newChatMigrationTransfersStateCleanlyToSavedConversation() {
        val registry = StudioSessionRegistry()
        val newKey = registry.startFreshNewSession()
        val artifact = ArtifactItem(
            id = "art-1",
            title = "Dashboard",
            language = "html",
            content = "<h1>Hi</h1>",
            kind = "html",
        )
        registry.mutateComposerState(newKey) { it.copy(draft = "Follow up", builderMode = BuilderMode.EMERGENT) }
        registry.setActiveArtifact(newKey, artifact)
        registry.setWorkspaceSheetOpen(newKey, true)
        registry.setDaytonaBusy(newKey, true, "Provisioning VM")
        registry.terminalEntriesByConv[newKey] = listOf(
            TerminalEntry(id = "t1", kind = "info", command = "ls", output = "ok"),
        )

        registry.migrateSession(newKey, "conv-saved-1")

        assertEquals("Follow up", registry.getComposerState("conv-saved-1").draft)
        assertEquals(artifact, registry.getActiveArtifact("conv-saved-1"))
        assertTrue(registry.isWorkspaceSheetOpen("conv-saved-1"))
        assertTrue(registry.isDaytonaBusy("conv-saved-1"))
        assertEquals(1, registry.terminalEntriesByConv["conv-saved-1"]?.size)

        // Original ephemeral key is emptied after migration
        assertEquals("", registry.getComposerState(newKey).draft)
        assertNull(registry.getActiveArtifact(newKey))
        assertFalse(registry.isWorkspaceSheetOpen(newKey))
        assertFalse(registry.isDaytonaBusy(newKey))
    }

    @Test
    fun concurrentMultistreamStatesIsolatedAndSelectiveStop() {
        val registry = StudioSessionRegistry()
        registry.updateStreamState(
            "conv-A",
            ActiveStreamState(
                conversationId = "conv-A",
                messageId = "msg-A",
                isStreaming = true,
                content = "Building Project A...",
                statusText = "Menulis kode A...",
            ),
        )
        registry.updateStreamState(
            "conv-B",
            ActiveStreamState(
                conversationId = "conv-B",
                messageId = "msg-B",
                isStreaming = true,
                content = "Building Project B...",
                statusText = "Menulis kode B...",
            ),
        )

        assertTrue(registry.isStreaming("conv-A"))
        assertTrue(registry.isStreaming("conv-B"))
        assertEquals("Building Project A...", registry.streamStatesByConv.value["conv-A"]?.content)
        assertEquals("Building Project B...", registry.streamStatesByConv.value["conv-B"]?.content)

        // Stopping conv-A must NOT stop conv-B
        registry.markStreamStopped("conv-A")
        assertFalse(registry.isStreaming("conv-A"))
        assertEquals("Dihentikan", registry.streamStatesByConv.value["conv-A"]?.statusText)
        assertTrue(registry.isStreaming("conv-B"))
        assertEquals("Building Project B...", registry.streamStatesByConv.value["conv-B"]?.content)

        // Mismatched messageId must not clear stream state
        registry.clearStreamStateIfMatches("conv-A", "stale-msg")
        assertTrue(registry.streamStatesByConv.value.containsKey("conv-A"))

        registry.clearStreamStateIfMatches("conv-A", "msg-A")
        assertFalse(registry.streamStatesByConv.value.containsKey("conv-A"))
        assertTrue(registry.isStreaming("conv-B"))
    }

    @Test
    fun selectiveJobCancellationAbortsOnlyTargetSessionHttpWhilePeerCompletes() = runBlocking {
        ServerSocket(0).use { server ->
            val port = server.localPort
            val acceptThread = Thread {
                repeat(2) {
                    runCatching {
                        val sock = server.accept()
                        Thread {
                            runCatching {
                                val reader = sock.getInputStream().bufferedReader()
                                val requestLine = reader.readLine().orEmpty()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                if (requestLine.contains("/sessionA")) {
                                    // Hang socket to simulate active SSE stream for Session A
                                    Thread.sleep(6_000)
                                } else {
                                    Thread.sleep(250)
                                    val body = "session-b-ok".toByteArray(StandardCharsets.UTF_8)
                                    val headers = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                    sock.getOutputStream().write(headers.toByteArray(StandardCharsets.US_ASCII))
                                    sock.getOutputStream().write(body)
                                    sock.getOutputStream().flush()
                                }
                            }
                            runCatching { sock.close() }
                        }.apply { isDaemon = true; start() }
                    }
                }
            }.apply { isDaemon = true; start() }

            val sharedClient = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val activeCalls = ConcurrentHashMap.newKeySet<Call>()
            var sessionACancelled = false

            val jobA = launch(Dispatchers.IO) {
                try {
                    val req = Request.Builder().url("http://127.0.0.1:$port/sessionA").get().build()
                    sharedClient.newCall(req).executeCancellable(activeCalls) { resp ->
                        resp.body?.string()
                    }
                } catch (_: CancellationException) {
                    sessionACancelled = true
                }
            }

            val deferredB = async(Dispatchers.IO) {
                val req = Request.Builder().url("http://127.0.0.1:$port/sessionB").get().build()
                sharedClient.newCall(req).executeCancellable(activeCalls) { resp ->
                    resp.body?.string()
                }
            }

            // Cancel ONLY Session A coroutine (like ViewModel.stopStreaming(convA))
            delay(100)
            val stopStart = System.currentTimeMillis()
            jobA.cancel()
            jobA.join()
            val stopElapsed = System.currentTimeMillis() - stopStart

            // Session B on the exact same OkHttpClient must succeed uninterrupted
            val resultB = deferredB.await()

            assertTrue("Session A must cancel promptly via coroutine Job cancellation", sessionACancelled)
            assertTrue("Session A cancellation took ${stopElapsed}ms", stopElapsed < 1_000)
            assertEquals("session-b-ok", resultB)
            assertTrue("All completed/cancelled calls removed from activeCalls", activeCalls.isEmpty())
            acceptThread.join(1_000)
        }
    }

    @Test
    fun daytonaBusyTelemetryCompactionAndSheetStatesIsolatedPerSession() {
        val registry = StudioSessionRegistry()
        registry.setDaytonaBusy("conv-A", true, "Deploying preview A")
        registry.setVmTelemetryLoading("conv-A", true)
        registry.setContextCompacting("conv-A", true, "Summarizing A")
        registry.setWorkspaceSheetOpen("conv-A", true)
        registry.transcribingStatusBySession["conv-A"] = "Transcribing audio A"

        assertTrue(registry.isDaytonaBusy("conv-A"))
        assertFalse(registry.isDaytonaBusy("conv-B"))
        assertTrue(registry.isVmTelemetryLoading("conv-A"))
        assertFalse(registry.isVmTelemetryLoading("conv-B"))
        assertTrue(registry.isContextCompacting("conv-A"))
        assertFalse(registry.isContextCompacting("conv-B"))
        assertTrue(registry.isWorkspaceSheetOpen("conv-A"))
        assertFalse(registry.isWorkspaceSheetOpen("conv-B"))
        assertFalse(registry.transcribingStatusBySession.containsKey("conv-B"))

        registry.removeSession("conv-A")
        assertFalse(registry.isDaytonaBusy("conv-A"))
        assertFalse(registry.isWorkspaceSheetOpen("conv-A"))
    }
}
