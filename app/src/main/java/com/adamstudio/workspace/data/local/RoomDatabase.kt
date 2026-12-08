package com.adamstudio.workspace.data.local

import android.content.Context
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
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.StudioBackupPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
            val sanitized = stripOversizedAttachmentData(conversation)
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
                val sanitized = stripOversizedAttachmentData(conv)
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
            decodeCache.remove(id)
            dao.deleteById(id)
        }
    }

    suspend fun clearAllConversations() {
        withContext(Dispatchers.IO) {
            decodeCache.clear()
            dao.deleteAll()
        }
    }

    suspend fun exportBackupJson(settings: AppSettings): String = withContext(Dispatchers.IO) {
        val convs = dao.getAllOnce().mapNotNull {
            runCatching { json.decodeFromString<Conversation>(it.payloadJson) }.getOrNull()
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

    private fun stripOversizedAttachmentData(conversation: Conversation): Conversation {
        val compactMessages = conversation.messages.map { msg ->
            val atts = msg.attachments?.map { att ->
                if (att.size > 1_200_000L && att.data != null) {
                    att.copy(data = null)
                } else {
                    att
                }
            }
            msg.copy(attachments = atts)
        }
        return conversation.copy(messages = compactMessages)
    }
}
