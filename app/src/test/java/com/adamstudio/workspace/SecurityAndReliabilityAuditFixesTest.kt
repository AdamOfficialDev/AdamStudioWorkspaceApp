package com.adamstudio.workspace

import com.adamstudio.workspace.data.local.ConversationDao
import com.adamstudio.workspace.data.local.ConversationEntity
import com.adamstudio.workspace.data.local.SecretVault
import com.adamstudio.workspace.data.local.SecretVaultUnavailableException
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.PersistedWorkspaceCheckpoint
import com.adamstudio.workspace.data.model.StudioBackupPayload
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.ui.sheets.workspace.isDaytonaPreviewHost
import com.adamstudio.workspace.ui.sheets.workspace.shouldAttachPreviewTokenHeader
import com.adamstudio.workspace.ui.viewmodel.mergeRestoredSettingsPreservingSecrets
import com.google.crypto.tink.Aead
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class SecurityAndReliabilityAuditFixesTest {

    private lateinit var tempRoot: File

    private class FakeConversationDao : ConversationDao {
        private val store = ConcurrentHashMap<String, ConversationEntity>()
        private val flow = MutableStateFlow<List<ConversationEntity>>(emptyList())

        private fun emit() {
            flow.value = store.values.sortedWith(
                compareByDescending<ConversationEntity> { it.pinned }.thenByDescending { it.updatedAt },
            )
        }

        override fun observeAll(): Flow<List<ConversationEntity>> = flow
        override suspend fun getAllOnce(): List<ConversationEntity> = flow.value
        override suspend fun getByIdOnce(id: String): ConversationEntity? = store[id]
        override suspend fun upsert(entity: ConversationEntity) {
            store[entity.id] = entity
            emit()
        }

        override suspend fun upsertAll(entities: List<ConversationEntity>) {
            entities.forEach { store[it.id] = it }
            emit()
        }

        override suspend fun deleteById(id: String) {
            store.remove(id)
            emit()
        }

        override suspend fun deleteAll() {
            store.clear()
            emit()
        }
    }

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("adam_audit_fixes_").toFile()
        StudioRepository.clearAllActiveStreaming()
    }

    @After
    fun tearDown() {
        StudioRepository.clearAllActiveStreaming()
        StudioRepository.registeredAttachmentsDir = null
        tempRoot.deleteRecursively()
    }

    @Test
    fun exportBackupJson_stripsAllSecretsWhenIncludeSecretsFalse_andKeepsWhenTrue() = runBlocking {
        val repo = StudioRepository(FakeConversationDao(), tempRoot)
        val conv = Conversation(
            id = "c-1",
            title = "Secret Chat",
            model = "gemini-2.5-flash",
            workspace = VirtualWorkspace(
                projectId = "ws-1",
                daytonaPreviewUrl = "https://abc.daytona.works",
                daytonaPreviewToken = "dt_preview_secret_123",
            ),
            messages = listOf(ChatMessage(id = "m-1", role = "user", content = "hi")),
        )
        repo.saveConversation(conv)

        val settings = AppSettings(
            apiKey = "AIzaTestKey",
            githubToken = "ghp_TestToken",
            daytonaApiKey = "dt_api_Test",
            cloudflareTunnelToken = "cf_tunnel_Test",
            skin = ThemeSkin.AURORA,
        )

        val safeJson = repo.exportBackupJson(settings, includeSecrets = false)
        assertFalse(safeJson.contains("AIzaTestKey"))
        assertFalse(safeJson.contains("ghp_TestToken"))
        assertFalse(safeJson.contains("dt_api_Test"))
        assertFalse(safeJson.contains("cf_tunnel_Test"))
        assertFalse(safeJson.contains("dt_preview_secret_123"))

        val safePayload = repo.json.decodeFromString<StudioBackupPayload>(safeJson)
        assertEquals(ThemeSkin.AURORA, safePayload.settings?.skin)
        assertNull(safePayload.conversations.single().workspace?.daytonaPreviewToken)

        val fullJson = repo.exportBackupJson(settings, includeSecrets = true)
        assertTrue(fullJson.contains("cf_tunnel_Test"))
        assertTrue(fullJson.contains("dt_preview_secret_123"))
    }

    @Test
    fun mergeRestoredSettingsPreservingSecrets_keepsExistingKeysWhenBackupBlank() {
        val current = AppSettings(
            apiKey = "AIzaExisting",
            githubToken = "ghp_Existing",
            daytonaApiKey = "dt_Existing",
            cloudflareTunnelToken = "cf_Existing",
            skin = ThemeSkin.OBSIDIAN,
        )
        val restored = AppSettings(
            apiKey = "",
            githubToken = "ghp_NewFromBackup",
            daytonaApiKey = "",
            cloudflareTunnelToken = "",
            skin = ThemeSkin.PAPER,
        )
        val merged = mergeRestoredSettingsPreservingSecrets(restored, current)
        assertEquals("AIzaExisting", merged.apiKey)
        assertEquals("ghp_NewFromBackup", merged.githubToken)
        assertEquals("dt_Existing", merged.daytonaApiKey)
        assertEquals("cf_Existing", merged.cloudflareTunnelToken)
        assertEquals(ThemeSkin.PAPER, merged.skin)
    }

    @Test
    fun previewHostAndTokenHeaderGuards_rejectSpoofedAndCrossSandboxHosts() {
        assertTrue(isDaytonaPreviewHost("3000-abc.daytona.works"))
        assertTrue(isDaytonaPreviewHost("abc.daytona.app"))
        assertTrue(isDaytonaPreviewHost("abc.daytona.io"))
        assertTrue(isDaytonaPreviewHost("3000-abc.daytonaproxy01.net"))
        assertTrue(isDaytonaPreviewHost("3000-abc.daytonaproxy02.net"))

        assertFalse(isDaytonaPreviewHost("x.daytonaproxy.evil.com"))
        assertFalse(isDaytonaPreviewHost("daytonaproxy01.net.evil.com"))
        assertFalse(isDaytonaPreviewHost("evil.daytona.works.attacker.com"))
        assertFalse(isDaytonaPreviewHost(".daytona.works"))
        assertFalse(isDaytonaPreviewHost(""))

        assertTrue(shouldAttachPreviewTokenHeader("sb1.daytona.works", "sb1.daytona.works", isLocalMode = false))
        assertTrue(shouldAttachPreviewTokenHeader("SB1.DAYTONA.WORKS", "sb1.daytona.works", isLocalMode = false))
        assertFalse(shouldAttachPreviewTokenHeader("sb2.daytona.works", "sb1.daytona.works", isLocalMode = false))
        assertFalse(shouldAttachPreviewTokenHeader("sb1.daytona.works", "sb1.daytona.works", isLocalMode = true))
        assertFalse(shouldAttachPreviewTokenHeader("sb1.daytona.works", null, isLocalMode = false))
    }

    @Test
    fun orphanPayloadFileName_preservesValidJsonAndBakWithSanitizedIds() {
        val rawId = "conv:2026/01#abc"
        val safeId = StudioRepository.safeStorageId(rawId)
        val validSafeIds = setOf(safeId, "simple-id")

        assertFalse(StudioRepository.isOrphanPayloadFileName("$safeId.json", validSafeIds))
        assertFalse(StudioRepository.isOrphanPayloadFileName("$safeId.json.bak", validSafeIds))
        assertFalse(StudioRepository.isOrphanPayloadFileName("simple-id.json.bak", validSafeIds))
        assertFalse(StudioRepository.isOrphanPayloadFileName("deleted-id.json.tmp", validSafeIds))

        assertTrue(StudioRepository.isOrphanPayloadFileName("deleted-id.json", validSafeIds))
        assertTrue(StudioRepository.isOrphanPayloadFileName("deleted-id.json.bak", validSafeIds))
        assertFalse(StudioRepository.isOrphanPayloadFileName("notes.txt", validSafeIds))
    }

    @Test
    fun recoverInterruptedStreams_skipsActiveStreamingAndRecoversOrphaned() = runBlocking {
        val dao = FakeConversationDao()
        val repo1 = StudioRepository(dao, tempRoot)
        val repoWorker = StudioRepository(dao, tempRoot)

        val activeConv = Conversation(
            id = "conv-active",
            title = "Active",
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "m-a", role = "assistant", content = "partial", isStreaming = true)),
        )
        val orphanedConv = Conversation(
            id = "conv-orphan",
            title = "Orphan",
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "m-o", role = "assistant", content = "crashed", isStreaming = true)),
        )
        repo1.saveConversation(activeConv)
        repo1.saveConversation(orphanedConv)

        StudioRepository.markConversationStreaming("conv-active", true)
        val recoveredCount = repoWorker.recoverInterruptedStreams()
        assertEquals(1, recoveredCount)

        val activeAfter = repo1.json.decodeFromString<Conversation>(dao.getByIdOnce("conv-active")!!.payloadJson)
        val orphanAfter = repo1.json.decodeFromString<Conversation>(dao.getByIdOnce("conv-orphan")!!.payloadJson)
        assertTrue(activeAfter.messages.single().isStreaming)
        assertFalse(orphanAfter.messages.single().isStreaming)
        assertTrue(orphanAfter.messages.single().stopped)
    }

    @Test
    fun workspacePathValidation_blocksTraversalAndDotGit_andGitEngineEnforcesBoundary() = runBlocking {
        assertFalse(WorkspaceEngine.isSafeWorkspacePath("../secret.txt"))
        assertFalse(WorkspaceEngine.isSafeWorkspacePath("a/../../b.txt"))
        assertFalse(WorkspaceEngine.isSafeWorkspacePath(".git/config"))
        assertFalse(WorkspaceEngine.isSafeWorkspacePath("sub/.GIT/hooks/pre-commit"))
        assertFalse(WorkspaceEngine.isSafeWorkspacePath("src/app\u0000.ts"))
        assertEquals("", WorkspaceEngine.normalizeWorkspacePath("../secret.txt"))
        assertEquals("", WorkspaceEngine.normalizeWorkspacePath(".git/config"))

        assertEquals("src/App.tsx", WorkspaceEngine.normalizeWorkspacePath("././src//App.tsx"))
        assertEquals(".github/workflows/ci.yml", WorkspaceEngine.normalizeWorkspacePath(".github/workflows/ci.yml"))
        assertEquals("src/foo..bar.ts", WorkspaceEngine.normalizeWorkspacePath("src/foo..bar.ts"))

        val baseWs = VirtualWorkspace(projectId = "ws", vmBacked = true)
        assertTrue(WorkspaceEngine.removeWorkspaceFile(baseWs, "../evil").deletedPaths.isEmpty())

        val escapeFile = File(tempRoot, "escaped_git_file.txt")
        assertFalse(escapeFile.exists())
        val commitRes = WorkspaceGitEngine.commitWorkspaceSnapshot(
            filesDir = tempRoot,
            conversationId = "git-test",
            files = mapOf(
                "src/index.ts" to WorkspaceFile("src/index.ts", "export const ok = true;", "typescript"),
                "../../escaped_git_file.txt" to WorkspaceFile("../../escaped_git_file.txt", "pwned", "text"),
                ".git/config" to WorkspaceFile(".git/config", "[core]\n\tfsmonitor = evil", "text"),
            ),
            commitMessage = "safe commit",
        )
        assertTrue("Expected commit to succeed for valid file: ${commitRes.exceptionOrNull()}", commitRes.isSuccess)
        assertFalse("Must not write outside git repo", escapeFile.exists())
        val gitConfig = File(tempRoot, "workspace_git/git-test/.git/config").readText()
        assertFalse("Must not overwrite .git/config", gitConfig.contains("fsmonitor = evil"))
    }

    @Test
    fun importBackupJson_andAttachmentHelpers_enforceDirectoryBoundaries() = runBlocking {
        val repo = StudioRepository(FakeConversationDao(), tempRoot)
        val attachmentsDir = File(tempRoot, "attachments").apply { mkdirs() }
        val siblingEvilDir = File(tempRoot, "attachments_evil").apply { mkdirs() }
        val secretOutside = File(tempRoot, "outside_secret.txt").apply { writeText("TOP_SECRET") }
        val siblingSecret = File(siblingEvilDir, "leak.txt").apply { writeText("SIBLING_SECRET") }

        assertFalse(StudioRepository.isFileInsideDirectory(secretOutside, attachmentsDir))
        assertFalse(StudioRepository.isFileInsideDirectory(siblingSecret, attachmentsDir))
        assertFalse(StudioRepository.isFileInsideDirectory(File(attachmentsDir, "../outside_secret.txt"), attachmentsDir))
        assertTrue(StudioRepository.isFileInsideDirectory(File(attachmentsDir, "ok.png"), attachmentsDir))

        val outsideAtt = Attachment(id = "a1", kind = "image", name = "x.png", mimeType = "image/png", previewUri = secretOutside.absolutePath)
        assertNull(StudioRepository.readAttachmentBase64(outsideAtt, attachmentsDir))

        val validBytes = "hello".toByteArray(StandardCharsets.UTF_8)
        val validB64 = Base64.getEncoder().encodeToString(validBytes)
        val payload = StudioBackupPayload(
            conversations = listOf(
                Conversation(
                    id = "imp-1",
                    title = "Imported",
                    model = "gemini-2.5-flash",
                    workspace = VirtualWorkspace(
                        files = mapOf(
                            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default 1;", "tsx"),
                            "../escape.txt" to WorkspaceFile("../escape.txt", "bad", "text"),
                            ".git/HEAD" to WorkspaceFile(".git/HEAD", "bad", "text"),
                        ),
                        persistedCheckpoints = listOf(
                            PersistedWorkspaceCheckpoint(
                                id = "cp1",
                                label = "cp",
                                files = mapOf("../cp_escape.txt" to WorkspaceFile("../cp_escape.txt", "bad", "text")),
                            ),
                        ),
                        activePath = "../escape.txt",
                        entryPath = ".git/HEAD",
                    ),
                    messages = listOf(
                        ChatMessage(
                            id = "m1",
                            role = "user",
                            content = "check",
                            attachments = listOf(
                                Attachment(
                                    id = "att-evil",
                                    kind = "image",
                                    name = "a.png",
                                    mimeType = "image/png",
                                    data = validB64,
                                    previewUri = secretOutside.absolutePath,
                                ),
                                Attachment(
                                    id = "att-uri-only",
                                    kind = "image",
                                    name = "b.png",
                                    mimeType = "image/png",
                                    previewUri = "content://com.example/secret",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val rawJson = repo.json.encodeToString(payload)
        val (importedConvs, _) = repo.importBackupJson(rawJson)
        val imported = importedConvs.single()
        assertEquals(setOf("src/App.tsx"), imported.workspace?.files?.keys)
        assertEquals("src/App.tsx", imported.workspace?.entryPath)
        assertTrue(imported.workspace?.persistedCheckpoints?.single()?.files?.isEmpty() == true)
        assertNull(imported.messages.single().attachments!![1].previewUri)
        assertEquals("TOP_SECRET", secretOutside.readText())
    }

    @Test
    fun secretVault_failsClosedWithoutPlaintextAndRecoversWhenProviderSucceeds() {
        var available = false
        val fakeAead = object : Aead {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray =
                plaintext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()

            override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray =
                ciphertext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }
        val vault = SecretVault(aeadProvider = { if (available) fakeAead else null })

        assertFalse(vault.isEncryptionReady)
        assertThrows(SecretVaultUnavailableException::class.java) {
            vault.encrypt("AIzaMySecretKey")
        }
        assertEquals("", vault.encrypt("   "))

        available = true
        assertTrue(vault.isEncryptionReady)
        val cipher = vault.encrypt("AIzaMySecretKey")
        assertTrue(cipher.startsWith(SecretVault.CIPHER_PREFIX))
        assertFalse(cipher.contains("AIzaMySecretKey"))
        assertEquals("AIzaMySecretKey", vault.decrypt(cipher))
    }

    @Test
    fun readInputStreamUtf8Bounded_enforcesMaximumSize() {
        val small = readInputStreamUtf8Bounded(ByteArrayInputStream("hello".toByteArray()), maxBytes = 10)
        assertEquals("hello", small)
        assertThrows(IllegalStateException::class.java) {
            readInputStreamUtf8Bounded(ByteArrayInputStream("01234567890".toByteArray()), maxBytes = 10)
        }
    }

    @Test
    fun importSpecifierRegex_matchesJsTsFormsWithoutQuadraticExportBacktracking() {
        val sample = """
            import React, { useState, useMemo } from 'react';
            import type {
              CartItem,
              LoyaltyTier,
            } from '../types/commerce';
            import * as Utils from './utils';
            import './index.css';
            export * from './shared';
            export { default as Button } from './Button';
            export type { Foo } from './foo';
            export function computeRule(x: number): number { return x * 2; }
            const lazy = () => import('./LazyPage');
            const cjs = require('./legacy');
        """.trimIndent()
        val specs = WorkspaceToolHelpers.importSpecifierRegex.findAll(sample).map { m ->
            m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
        }.toList()
        assertEquals(
            listOf(
                "react",
                "../types/commerce",
                "./utils",
                "./index.css",
                "./shared",
                "./Button",
                "./foo",
                "./LazyPage",
                "./legacy",
            ),
            specs,
        )
        assertNotNull(specs.firstOrNull())
    }
}
