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
import com.adamstudio.workspace.data.model.StudioBackupPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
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
    private val convWriteLocks = ConcurrentHashMap<String, Mutex>()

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

    /**
     * Recover any conversation whose assistant message was left with `isStreaming = true`
     * because the OS killed the process or an unexpected crash terminated an active stream.
     * Preserves 100% of partial text, thoughts, tool traces, plans, and workspace edits.
     */
    suspend fun recoverInterruptedStreams(): Int = withContext(Dispatchers.IO) {
        var recoveredCount = 0
        val entities = runCatching { dao.getAllOnce() }.getOrElse { emptyList() }
        for (entity in entities) {
            val conv = decodeEntityConversation(entity) ?: continue
            val hasOrphanedStream = conv.messages.any { it.isStreaming }
            if (!hasOrphanedStream) continue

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
            saveConversation(
                conv.copy(
                    messages = fixedMessages,
                    updatedAt = maxOf(conv.updatedAt, System.currentTimeMillis()),
                )
            )
            recoveredCount += 1
        }
        recoveredCount
    }

    suspend fun saveConversation(conversation: Conversation) {
        withContext(Dispatchers.IO) {
            lockForConversation(conversation.id).withLock {
                val entity = prepareEntityForStorage(conversation)
                dao.upsert(entity)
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
            convWriteLocks.clear()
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
            decodeEntityConversation(entity)?.let { hydrateConversationAttachments(it) }
        }
        val exportedSettings = if (includeSecrets) {
            settings
        } else {
            settings.copy(
                apiKey = "",
                githubToken = "",
                daytonaApiKey = "",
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
            if (payload.conversations.isNotEmpty()) {
                saveAllConversations(payload.conversations)
            }
            payload.conversations to payload.settings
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
        return Attachment(
            id = id,
            kind = "image",
            name = fileName,
            mimeType = resolvedMime,
            size = bytes.size.toLong(),
            data = if (savedPath == null && bytes.size <= 900_000) cleanB64 else null,
            previewUri = savedPath,
            tokenCount = 258,
            tokenExact = true,
            badgeLabel = badgeLabel,
            viewport = viewport,
            comparisonGroup = comparisonGroup,
            qaRoute = qaRoute,
            qaTarget = qaTarget,
            qaRoundLabel = qaRoundLabel,
            qaMetricsSummary = qaMetricsSummary,
        )
    }

    private fun prepareEntityForStorage(conversation: Conversation): ConversationEntity {
        val sanitized = offloadAttachmentDataToDisk(conversation)
        val fullEncoded = json.encodeToString(sanitized)
        val dataDir = conversationsDataDir

        val storedPayloadJson = if (dataDir != null && fullEncoded.length >= EXTERNAL_PAYLOAD_THRESHOLD_CHARS) {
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
                        if (f.exists() && f.isFile && f.length() > 0L) {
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

    private fun safeStorageId(rawId: String): String =
        rawId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "conv" }

    private fun hydrateConversationAttachments(conversation: Conversation): Conversation {
        val hydratedMessages = conversation.messages.map { msg ->
            val atts = msg.attachments?.map { att ->
                if (att.data == null && !att.previewUri.isNullOrBlank()) {
                    val b64 = readAttachmentBase64(att)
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
                    val existingFile = att.previewUri?.takeIf { it.startsWith("/") }?.let { File(it) }
                    val ext = attachmentExtension(att.mimeType, att.name)
                    val safeId = att.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    val targetFile = existingFile ?: File(dir, "$safeId.$ext")
                    val saved = runCatching {
                        if (!targetFile.exists() || targetFile.length() == 0L) {
                            val decoded = Base64.decode(rawBase64, Base64.DEFAULT)
                            targetFile.writeBytes(decoded)
                        }
                        true
                    }.getOrDefault(false)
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
        if (uri.startsWith(dir.absolutePath)) {
            runCatching { File(uri).delete() }
        }
    }

    companion object {
        private const val EXTERNAL_PAYLOAD_THRESHOLD_CHARS = 180_000

        fun readAttachmentBase64(attachment: Attachment): String? {
            if (!attachment.data.isNullOrBlank()) return attachment.data
            val path = attachment.previewUri?.takeIf { it.startsWith("/") } ?: return null
            val file = File(path)
            if (!file.exists() || !file.isFile) return null
            return runCatching {
                Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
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
                else -> "bin"
            }
        }
    }
}
