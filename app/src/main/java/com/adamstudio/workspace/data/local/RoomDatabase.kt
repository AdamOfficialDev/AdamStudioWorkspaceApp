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
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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

    private val attachmentsDir: File?
        get() = filesDir?.let { base ->
            File(base, "attachments").apply { if (!exists()) mkdirs() }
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
                runCatching { json.decodeFromString<Conversation>(entity.payloadJson) }
                    .getOrNull()
                    ?.also { decoded ->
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

    suspend fun saveConversation(conversation: Conversation) {
        withContext(Dispatchers.IO) {
            val sanitized = offloadAttachmentDataToDisk(conversation)
            val encoded = json.encodeToString(sanitized)
            decodeCache[sanitized.id] = CachedConvEntry(
                updatedAt = sanitized.updatedAt,
                payloadLen = encoded.length,
                payloadHash = encoded.hashCode(),
                pinned = sanitized.pinned,
                conversation = sanitized,
            )
            val entity = ConversationEntity(
                id = sanitized.id,
                title = sanitized.title,
                updatedAt = sanitized.updatedAt,
                createdAt = sanitized.createdAt,
                pinned = sanitized.pinned,
                payloadJson = encoded,
            )
            dao.upsert(entity)
        }
    }

    suspend fun saveAllConversations(conversations: List<Conversation>) {
        withContext(Dispatchers.IO) {
            val entities = conversations.map { conv ->
                val sanitized = offloadAttachmentDataToDisk(conv)
                val encoded = json.encodeToString(sanitized)
                decodeCache[sanitized.id] = CachedConvEntry(
                    updatedAt = sanitized.updatedAt,
                    payloadLen = encoded.length,
                    payloadHash = encoded.hashCode(),
                    pinned = sanitized.pinned,
                    conversation = sanitized,
                )
                ConversationEntity(
                    id = sanitized.id,
                    title = sanitized.title,
                    updatedAt = sanitized.updatedAt,
                    createdAt = sanitized.createdAt,
                    pinned = sanitized.pinned,
                    payloadJson = encoded,
                )
            }
            dao.upsertAll(entities)
        }
    }

    suspend fun deleteConversation(id: String) {
        withContext(Dispatchers.IO) {
            val existing = decodeCache[id]?.conversation ?: dao.getByIdOnce(id)?.let {
                runCatching { json.decodeFromString<Conversation>(it.payloadJson) }.getOrNull()
            }
            existing?.messages?.forEach { msg ->
                msg.attachments?.forEach { att ->
                    deleteLocalAttachmentFile(att)
                }
            }
            decodeCache.remove(id)
            dao.deleteById(id)
        }
    }

    suspend fun clearAllConversations() {
        withContext(Dispatchers.IO) {
            decodeCache.clear()
            attachmentsDir?.listFiles()?.forEach { runCatching { it.delete() } }
            dao.deleteAll()
        }
    }

    suspend fun exportBackupJson(settings: AppSettings): String = withContext(Dispatchers.IO) {
        val convs = dao.getAllOnce().mapNotNull { entity ->
            runCatching { json.decodeFromString<Conversation>(entity.payloadJson) }
                .getOrNull()
                ?.let { hydrateConversationAttachments(it) }
        }
        val payload = StudioBackupPayload(
            version = 3,
            exportedAt = System.currentTimeMillis(),
            conversations = convs,
            settings = settings,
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

    fun hydrateAttachmentBase64(attachment: Attachment): String? {
        return readAttachmentBase64(attachment)
    }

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
        fun readAttachmentBase64(attachment: Attachment): String? {
            if (!attachment.data.isNullOrBlank()) return attachment.data
            val path = attachment.previewUri?.takeIf { it.startsWith("/") } ?: return null
            val file = File(path)
            if (!file.exists() || !file.isFile) return null
            return runCatching {
                Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            }.getOrNull()
        }

        fun decodeAttachmentBytes(attachment: Attachment): ByteArray? {
            if (!attachment.data.isNullOrBlank()) {
                return runCatching { Base64.decode(attachment.data, Base64.DEFAULT) }.getOrNull()
            }
            val path = attachment.previewUri?.takeIf { it.startsWith("/") } ?: return null
            val file = File(path)
            if (!file.exists() || !file.isFile) return null
            return runCatching { file.readBytes() }.getOrNull()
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
