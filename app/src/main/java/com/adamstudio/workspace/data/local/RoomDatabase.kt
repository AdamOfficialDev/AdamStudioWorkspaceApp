package com.adamstudio.workspace.data.local

import android.content.Context
import android.util.Base64
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.PersistedWorkspaceCheckpoint
import com.adamstudio.workspace.data.model.StudioBackupPayload
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class ExternalPayloadPointer(
    val __externalPayloadVersion: Int = 1,
    val fileName: String,
    val byteLength: Int = 0,
    val contentHash: Int = 0,
    val updatedAt: Long = 0L,
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val updatedAt: Long,
    val createdAt: Long,
    val pinned: Boolean,
    val payloadJson: String,
)

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY pinned DESC, updatedAt DESC")
    suspend fun getAllOnce(): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getByIdOnce(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ConversationEntity>)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM conversations")
    suspend fun deleteAll()
}

@Database(entities = [ConversationEntity::class], version = 1, exportSchema = false)
abstract class StudioDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao

    companion object {
        @Volatile
        private var INSTANCE: StudioDatabase? = null

        fun getInstance(context: Context): StudioDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    StudioDatabase::class.java,
                    "adam_studio_db",
                ).fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

class StudioRepository(
    private val dao: ConversationDao,
    private val filesDir: File? = null,
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    },
) {
    private data class CachedConvEntry(
        val updatedAt: Long,
        val payloadLen: Int,
        val payloadHash: Int,
        val pinned: Boolean,
        val conversation: Conversation,
    )

    private val decodeCache = ConcurrentHashMap<String, CachedConvEntry>()

    init {
        filesDir?.let { base ->
            registeredAttachmentsDir = File(base, "attachments")
        }
    }

    private fun lockForConversation(id: String): Mutex =
        convWriteLocks.getOrPut(id) { Mutex() }

    private val attachmentsDir: File?
        get() = filesDir?.let { base ->
            File(base, "attachments").apply { if (!exists()) mkdirs() }
        }

    private val conversationsDataDir: File?
        get() = filesDir?.let { base ->
            File(base, "conversations_data").apply { if (!exists()) mkdirs() }
        }

    private fun workspaceGitDirFor(conversationId: String): File? = filesDir?.let { base ->
        File(File(base, "workspace_git"), safeStorageId(conversationId))
    }

    val conversationsFlow: Flow<List<Conversation>> = dao.observeAll().map { entities ->
        val activeIds = HashSet<String>(entities.size * 2)
        val result = entities.mapNotNull { entity ->
            activeIds.add(entity.id)
            val len = entity.payloadJson.length
            val hash = entity.payloadJson.hashCode()
            val cached = decodeCache[entity.id]
            if (cached != null &&
                cached.updatedAt == entity.updatedAt &&
                cached.payloadLen == len &&
                cached.payloadHash == hash &&
                cached.pinned == entity.pinned
            ) {
                cached.conversation
            } else {
                decodeEntityConversation(entity)?.also { decoded ->
                    decodeCache[entity.id] = CachedConvEntry(
                        updatedAt = entity.updatedAt,
                        payloadLen = len,
                        payloadHash = hash,
                        pinned = entity.pinned,
                        conversation = decoded,
                    )
                }
            }
        }
        decodeCache.keys.retainAll(activeIds)
        result
    }.flowOn(Dispatchers.IO)
        .catch { emit(decodeCache.values.sortedByDescending { it.updatedAt }.map { it.conversation }) }

    /**
     * Recover any conversation whose assistant message was left with `isStreaming = true`
     * because the OS killed the process or an unexpected crash terminated an active stream.
     * Preserves 100% of partial text, thoughts, tool traces, plans, and workspace edits.
     */
    suspend fun recoverInterruptedStreams(
        activeIds: Set<String> = activeStreamingConversationIds,
    ): Int = withContext(Dispatchers.IO) {
        var recoveredCount = 0
        val entities = runCatching { dao.getAllOnce() }.getOrElse { emptyList() }
        for (entity in entities) {
            if (entity.id in activeIds) continue
            val recovered = lockForConversation(entity.id).withLock {
                if (entity.id in activeIds) return@withLock false
                val latestEntity = runCatching { dao.getByIdOnce(entity.id) }.getOrNull() ?: return@withLock false
                val conv = decodeEntityConversation(latestEntity) ?: return@withLock false
                val hasOrphanedStream = conv.messages.any { it.isStreaming }
                if (!hasOrphanedStream) return@withLock false

                val fixedMessages = conv.messages.map { msg ->
                    if (!msg.isStreaming) {
                        msg
                    } else {
                        val fixedTools = msg.toolEvents?.map { ev ->
                            if (ev.status == "running") {
                                ev.copy(
                                    status = "error",
                                    resultSummary = ev.resultSummary
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "Terhenti saat sesi ditutup — progres tersimpan lokal",
                                )
                            } else {
                                ev
                            }
                        }
                        val planProgressNote = msg.plan
                            ?.takeIf { p -> p.tasks.any { it.status != "completed" } }
                            ?.let { p ->
                                val done = p.tasks.count { it.status == "completed" }
                                "Terhenti pada $done/${p.tasks.size} tahap Emergent Build Plan — siap dilanjutkan."
                            }
                        msg.copy(
                            isStreaming = false,
                            stopped = true,
                            statusText = planProgressNote ?: msg.statusText,
                            toolEvents = fixedTools,
                        )
                    }
                }
                saveConversationUnlocked(
                    conv.copy(
                        messages = fixedMessages,
                        updatedAt = maxOf(conv.updatedAt, System.currentTimeMillis()),
                    )
                )
                true
            }
            if (recovered) recoveredCount += 1
        }
        recoveredCount
    }

    private suspend fun saveConversationUnlocked(conversation: Conversation) {
        val entity = prepareEntityForStorage(conversation)
        dao.upsert(entity)
    }

    suspend fun saveConversation(conversation: Conversation) {
        withContext(Dispatchers.IO) {
            lockForConversation(conversation.id).withLock {
                saveConversationUnlocked(conversation)
            }
        }
    }

    suspend fun saveAllConversations(conversations: List<Conversation>) {
        withContext(Dispatchers.IO) {
            val entities = conversations.map { conv ->
                lockForConversation(conv.id).withLock {
                    prepareEntityForStorage(conv)
                }
            }
            dao.upsertAll(entities)
        }
    }

    suspend fun deleteConversation(id: String) {
        withContext(Dispatchers.IO) {
            lockForConversation(id).withLock {
                val existing = decodeCache[id]?.conversation
                    ?: dao.getByIdOnce(id)?.let { decodeEntityConversation(it) }
                existing?.messages?.forEach { msg ->
                    msg.attachments?.forEach { att ->
                        deleteLocalAttachmentFile(att)
                    }
                }
                deleteExternalPayloadFiles(id)
                workspaceGitDirFor(id)?.let { dir ->
                    if (dir.exists()) runCatching { dir.deleteRecursively() }
                }
                decodeCache.remove(id)
                dao.deleteById(id)
            }
            convWriteLocks.remove(id)
        }
    }

    suspend fun clearAllConversations() {
        withContext(Dispatchers.IO) {
            decodeCache.clear()
            attachmentsDir?.listFiles()?.forEach { runCatching { it.delete() } }
            conversationsDataDir?.listFiles()?.forEach { runCatching { it.delete() } }
            filesDir?.let { base ->
                val gitRoot = File(base, "workspace_git")
                if (gitRoot.exists()) runCatching { gitRoot.deleteRecursively() }
            }
            dao.deleteAll()
        }
    }

    suspend fun exportBackupJson(
        settings: AppSettings,
        includeSecrets: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val convs = dao.getAllOnce().mapNotNull { entity ->
            decodeEntityConversation(entity)
                ?.let { hydrateConversationAttachments(it) }
                ?.let { conv ->
                    if (includeSecrets) conv else conv.copy(workspace = conv.workspace?.copy(daytonaPreviewToken = null))
                }
        }
        val exportedSettings = if (includeSecrets) {
            settings
        } else {
            settings.copy(
                apiKey = "",
                githubToken = "",
                daytonaApiKey = "",
                cloudflareTunnelToken = "",
            )
        }
        val payload = StudioBackupPayload(
            version = 3,
            exportedAt = System.currentTimeMillis(),
            conversations = convs,
            settings = exportedSettings,
        )
        json.encodeToString(payload)
    }

    suspend fun importBackupJson(rawJson: String): Pair<List<Conversation>, AppSettings?> =
        withContext(Dispatchers.IO) {
            val payload = json.decodeFromString<StudioBackupPayload>(rawJson)
            val sanitizedConversations = payload.conversations.map { sanitizeImportedConversation(it) }
            if (sanitizedConversations.isNotEmpty()) {
                saveAllConversations(sanitizedConversations)
            }
            sanitizedConversations to payload.settings
        }

    fun saveGeneratedImageAttachment(
        mimeType: String,
        base64Data: String,
        namePrefix: String = "gemini_image",
        explicitFileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoute: String? = null,
        qaTarget: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ): Attachment? {
        val cleanB64 = base64Data.trim()
        if (cleanB64.isEmpty()) return null
        val bytes = runCatching { Base64.decode(cleanB64, Base64.DEFAULT) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val id = java.util.UUID.randomUUID().toString()
        val ext = attachmentExtension(mimeType, "")
        val fileName = explicitFileName?.takeIf { it.isNotBlank() } ?: "${namePrefix}_${System.currentTimeMillis()}.$ext"
        val dir = attachmentsDir
        val savedPath = if (dir != null) {
            val targetFile = File(dir, "$id.$ext")
            val ok = runCatching {
                targetFile.writeBytes(bytes)
                true
            }.getOrDefault(false)
            if (ok) targetFile.absolutePath else null
        } else {
            null
        }
        val resolvedMime = mimeType.ifBlank { "image/png" }
        val resolvedKind = when {
            resolvedMime.startsWith("video/", ignoreCase = true) -> "video"
            resolvedMime.startsWith("audio/", ignoreCase = true) -> "audio"
            else -> "image"
        }
        return Attachment(
            id = id,
            kind = resolvedKind,
            name = fileName,
            mimeType = resolvedMime,
            size = bytes.size.toLong(),
            data = if (savedPath == null && bytes.size <= 900_000) cleanB64 else null,
            previewUri = savedPath,
            tokenCount = if (resolvedKind == "image") 258 else null,
            tokenExact = resolvedKind == "image",
            badgeLabel = badgeLabel,
            viewport = viewport,
            comparisonGroup = comparisonGroup,
            qaRoute = qaRoute,
            qaTarget = qaTarget,
            qaRoundLabel = qaRoundLabel,
            qaMetricsSummary = qaMetricsSummary,
        )
    }

    fun saveGeneratedFileAttachment(
        sourceFile: File,
        mimeType: String,
        explicitFileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ): Attachment? {
        if (!sourceFile.exists() || !sourceFile.isFile) return null
        val sizeBytes = sourceFile.length()
        if (sizeBytes <= 0L) return null
        val id = java.util.UUID.randomUUID().toString()
        val ext = attachmentExtension(mimeType, sourceFile.name)
        val fileName = explicitFileName?.takeIf { it.isNotBlank() } ?: sourceFile.name
        val dir = attachmentsDir
        val savedPath = if (dir != null) {
            val targetFile = File(dir, "$id.$ext")
            val ok = runCatching {
                sourceFile.copyTo(targetFile, overwrite = true)
                true
            }.getOrDefault(false)
            if (ok) targetFile.absolutePath else sourceFile.absolutePath
        } else {
            sourceFile.absolutePath
        }
        val resolvedMime = mimeType.ifBlank { "video/mp4" }
        val resolvedKind = when {
            resolvedMime.startsWith("video/", ignoreCase = true) -> "video"
            resolvedMime.startsWith("audio/", ignoreCase = true) -> "audio"
            else -> "image"
        }
        return Attachment(
            id = id,
            kind = resolvedKind,
            name = fileName,
            mimeType = resolvedMime,
            size = sizeBytes,
            data = null,
            previewUri = savedPath,
            tokenCount = null,
            tokenExact = false,
            badgeLabel = badgeLabel,
            viewport = viewport,
            comparisonGroup = comparisonGroup,
            qaRoundLabel = qaRoundLabel,
            qaMetricsSummary = qaMetricsSummary,
        )
    }

    private fun prepareEntityForStorage(conversation: Conversation): ConversationEntity {
        val sanitized = offloadAttachmentDataToDisk(conversation)
        val fullEncoded = json.encodeToString(sanitized)
        val dataDir = conversationsDataDir

        val shouldOffload = dataDir != null && (
            fullEncoded.length >= EXTERNAL_PAYLOAD_THRESHOLD_CHARS ||
                (
                    fullEncoded.length >= EXTERNAL_PAYLOAD_UTF8_CHECK_CHARS &&
                        fullEncoded.toByteArray(Charsets.UTF_8).size >= EXTERNAL_PAYLOAD_THRESHOLD_BYTES
                    )
            )
        val storedPayloadJson = if (shouldOffload && dataDir != null) {
            val fileName = "${safeStorageId(sanitized.id)}.json"
            val written = writeAtomicPayloadFile(dataDir, fileName, fullEncoded)
            if (written) {
                json.encodeToString(
                    ExternalPayloadPointer(
                        __externalPayloadVersion = 1,
                        fileName = fileName,
                        byteLength = fullEncoded.length,
                        contentHash = fullEncoded.hashCode(),
                        updatedAt = sanitized.updatedAt,
                    )
                )
            } else {
                fullEncoded
            }
        } else {
            deleteExternalPayloadFiles(sanitized.id)
            fullEncoded
        }

        decodeCache[sanitized.id] = CachedConvEntry(
            updatedAt = sanitized.updatedAt,
            payloadLen = storedPayloadJson.length,
            payloadHash = storedPayloadJson.hashCode(),
            pinned = sanitized.pinned,
            conversation = sanitized,
        )
        return ConversationEntity(
            id = sanitized.id,
            title = sanitized.title,
            updatedAt = sanitized.updatedAt,
            createdAt = sanitized.createdAt,
            pinned = sanitized.pinned,
            payloadJson = storedPayloadJson,
        )
    }

    private fun decodeEntityConversation(entity: ConversationEntity): Conversation? {
        val raw = entity.payloadJson
        if (raw.contains("__externalPayloadVersion")) {
            val pointer = runCatching { json.decodeFromString<ExternalPayloadPointer>(raw) }.getOrNull()
            if (pointer != null) {
                val dir = conversationsDataDir
                if (dir != null) {
                    val primary = File(dir, pointer.fileName)
                    val backup = File(dir, "${pointer.fileName}.bak")
                    val externalRaw = listOf(primary, backup).firstNotNullOfOrNull { f ->
                        if (isFileInsideDirectory(f, dir) && f.exists() && f.isFile && f.length() > 0L) {
                            runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
                        } else {
                            null
                        }
                    }
                    if (!externalRaw.isNullOrBlank()) {
                        return runCatching { json.decodeFromString<Conversation>(externalRaw) }.getOrNull()
                    }
                }
            }
        }
        return runCatching { json.decodeFromString<Conversation>(raw) }.getOrNull()
    }

    private fun writeAtomicPayloadFile(dir: File, fileName: String, content: String): Boolean {
        return runCatching {
            val target = File(dir, fileName)
            val tmp = File(dir, "$fileName.tmp")
            val bak = File(dir, "$fileName.bak")
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (target.exists() && target.length() > 0L) {
                runCatching {
                    if (bak.exists()) bak.delete()
                    target.copyTo(bak, overwrite = true)
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    private fun deleteExternalPayloadFiles(conversationId: String) {
        val dir = conversationsDataDir ?: return
        val base = safeStorageId(conversationId)
        runCatching { File(dir, "$base.json").delete() }
        runCatching { File(dir, "$base.json.bak").delete() }
        runCatching { File(dir, "$base.json.tmp").delete() }
    }

    private fun hydrateConversationAttachments(conversation: Conversation): Conversation {
        val allowedDir = attachmentsDir
        val hydratedMessages = conversation.messages.map { msg ->
            val atts = msg.attachments?.map { att ->
                val diskSize = att.previewUri
                    ?.takeIf { it.startsWith("/") }
                    ?.let { File(it) }
                    ?.takeIf { it.exists() && it.isFile }
                    ?.length()
                    ?: att.size
                if (att.data == null && !att.previewUri.isNullOrBlank() && diskSize in 1L..1_400_000L) {
                    val b64 = readAttachmentBase64(att, allowedDir)
                    if (b64 != null && b64.length <= 1_800_000) att.copy(data = b64) else att
                } else {
                    att
                }
            }
            msg.copy(attachments = atts)
        }
        return conversation.copy(messages = hydratedMessages)
    }

    private fun offloadAttachmentDataToDisk(conversation: Conversation): Conversation {
        val dir = attachmentsDir
        val compactMessages = conversation.messages.map { msg ->
            val atts = msg.attachments?.map { att ->
                val rawBase64 = att.data
                if (!rawBase64.isNullOrBlank() && dir != null) {
                    val existingFile = att.previewUri
                        ?.takeIf { it.startsWith("/") }
                        ?.let { File(it) }
                        ?.takeIf { isFileInsideDirectory(it, dir) }
                    val ext = attachmentExtension(att.mimeType, att.name)
                    val safeId = safeStorageId(att.id)
                    val targetFile = existingFile ?: File(dir, "$safeId.$ext")
                    val saved = if (isFileInsideDirectory(targetFile, dir)) {
                        runCatching {
                            if (!targetFile.exists() || targetFile.length() == 0L) {
                                val decoded = java.util.Base64.getMimeDecoder().decode(rawBase64)
                                targetFile.writeBytes(decoded)
                            }
                            true
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                    if (saved) {
                        att.copy(
                            data = null,
                            previewUri = targetFile.absolutePath,
                            size = targetFile.length().takeIf { it > 0L } ?: att.size,
                        )
                    } else if (att.size > 1_200_000L) {
                        att.copy(data = null)
                    } else {
                        att
                    }
                } else if (att.size > 1_200_000L && att.data != null) {
                    att.copy(data = null)
                } else {
                    att
                }
            }
            msg.copy(attachments = atts)
        }
        return conversation.copy(messages = compactMessages)
    }

    private fun deleteLocalAttachmentFile(att: Attachment) {
        val uri = att.previewUri ?: return
        val dir = attachmentsDir ?: return
        val candidate = File(uri)
        if (isFileInsideDirectory(candidate, dir)) {
            runCatching { candidate.delete() }
        }
    }

    companion object {
        internal const val EXTERNAL_PAYLOAD_THRESHOLD_CHARS = 60_000
        internal const val EXTERNAL_PAYLOAD_UTF8_CHECK_CHARS = 32_000
        internal const val EXTERNAL_PAYLOAD_THRESHOLD_BYTES = 80_000
        private val safeIdRegex = Regex("[^a-zA-Z0-9_-]")
        private val convWriteLocks = ConcurrentHashMap<String, Mutex>()

        internal val activeStreamingConversationIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile
        internal var registeredAttachmentsDir: File? = null

        fun markConversationStreaming(id: String, active: Boolean) {
            if (active) activeStreamingConversationIds.add(id) else activeStreamingConversationIds.remove(id)
        }

        fun clearAllActiveStreaming() {
            activeStreamingConversationIds.clear()
        }

        internal fun safeStorageId(rawId: String): String =
            rawId.replace(safeIdRegex, "_").ifBlank { "conv" }

        internal fun isFileInsideDirectory(file: File, directory: File): Boolean =
            runCatching {
                val dirPath = directory.canonicalFile.path
                val filePath = file.canonicalFile.path
                val prefix = if (dirPath.endsWith(File.separator)) dirPath else "$dirPath${File.separator}"
                filePath != dirPath && filePath.startsWith(prefix)
            }.getOrDefault(false)

        internal fun isOrphanPayloadFileName(fileName: String, validSafeIds: Set<String>): Boolean {
            if (fileName.endsWith(".tmp")) return false
            val baseId = when {
                fileName.endsWith(".json.bak") -> fileName.removeSuffix(".json.bak")
                fileName.endsWith(".json") -> fileName.removeSuffix(".json")
                else -> return false
            }
            return baseId.isNotBlank() && !validSafeIds.contains(baseId)
        }

        internal fun sanitizeImportedConversation(conversation: Conversation): Conversation {
            val cleanMessages = conversation.messages.map { msg ->
                val cleanAttachments = msg.attachments?.map { att ->
                    if (!att.previewUri.isNullOrBlank()) att.copy(previewUri = null) else att
                }
                msg.copy(attachments = cleanAttachments)
            }
            val cleanWorkspace = conversation.workspace?.let { sanitizeImportedWorkspace(it) }
            return conversation.copy(messages = cleanMessages, workspace = cleanWorkspace)
        }

        private fun sanitizeWorkspaceFileMap(files: Map<String, WorkspaceFile>): Map<String, WorkspaceFile> {
            if (files.isEmpty()) return emptyMap()
            val out = LinkedHashMap<String, WorkspaceFile>(files.size)
            for ((rawPath, wf) in files) {
                val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
                if (norm.isBlank()) continue
                out[norm] = if (wf.path == norm) wf else wf.copy(path = norm)
            }
            return out
        }

        private fun sanitizeImportedWorkspace(workspace: VirtualWorkspace): VirtualWorkspace {
            val cleanFiles = sanitizeWorkspaceFileMap(workspace.files)
            val cleanEntry = WorkspaceEngine.pickEntryPath(cleanFiles, WorkspaceEngine.normalizeWorkspacePath(workspace.entryPath))
            val normActive = WorkspaceEngine.normalizeWorkspacePath(workspace.activePath)
            val cleanActive = if (normActive.isNotBlank() && cleanFiles.containsKey(normActive)) normActive else cleanEntry
            val cleanCheckpoints = workspace.persistedCheckpoints.map { cp: PersistedWorkspaceCheckpoint ->
                val cpFiles = sanitizeWorkspaceFileMap(cp.files)
                val cpEntry = WorkspaceEngine.pickEntryPath(cpFiles, WorkspaceEngine.normalizeWorkspacePath(cp.entryPath))
                val cpNormActive = WorkspaceEngine.normalizeWorkspacePath(cp.activePath)
                val cpActive = if (cpNormActive.isNotBlank() && cpFiles.containsKey(cpNormActive)) cpNormActive else cpEntry
                cp.copy(files = cpFiles, activePath = cpActive, entryPath = cpEntry)
            }
            return workspace.copy(
                files = cleanFiles,
                activePath = cleanActive,
                entryPath = cleanEntry,
                deletedPaths = workspace.deletedPaths.map { WorkspaceEngine.normalizeWorkspacePath(it) }.filter { it.isNotBlank() }.distinct(),
                vmFileTree = workspace.vmFileTree.map { WorkspaceEngine.normalizeWorkspacePath(it) }.filter { it.isNotBlank() }.distinct(),
                persistedCheckpoints = cleanCheckpoints,
            )
        }

        fun readAttachmentBase64(
            attachment: Attachment,
            allowedDir: File? = registeredAttachmentsDir,
        ): String? {
            if (!attachment.data.isNullOrBlank()) return attachment.data
            val path = attachment.previewUri?.takeIf { it.startsWith("/") } ?: return null
            val file = File(path)
            if (allowedDir != null && !isFileInsideDirectory(file, allowedDir)) return null
            if (!file.exists() || !file.isFile) return null
            if (file.length() > 16_000_000L) return null
            return runCatching {
                java.util.Base64.getEncoder().encodeToString(file.readBytes())
            }.getOrNull()
        }

        private fun attachmentExtension(mimeType: String, name: String): String {
            val fromName = name.substringAfterLast('.', "").lowercase().takeIf {
                it.matches(Regex("[a-z0-9]{1,8}"))
            }
            if (fromName != null) return fromName
            return when (mimeType.lowercase()) {
                "image/webp" -> "webp"
                "image/jpeg", "image/jpg" -> "jpg"
                "image/png" -> "png"
                "image/gif" -> "gif"
                "application/pdf" -> "pdf"
                "audio/wav", "audio/x-wav" -> "wav"
                "audio/mp4", "audio/m4a" -> "m4a"
                "audio/mpeg" -> "mp3"
                "video/mp4" -> "mp4"
                "video/webm" -> "webm"
                else -> "bin"
            }
        }
    }
}
