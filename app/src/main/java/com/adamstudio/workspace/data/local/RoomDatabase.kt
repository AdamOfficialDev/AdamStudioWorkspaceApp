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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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
    val conversationsFlow: Flow<List<Conversation>> = dao.observeAll().map { entities ->
        entities.mapNotNull { entity ->
            runCatching { json.decodeFromString<Conversation>(entity.payloadJson) }.getOrNull()
        }
    }

    suspend fun saveConversation(conversation: Conversation) {
        withContext(Dispatchers.IO) {
            val sanitized = stripOversizedAttachmentData(conversation)
            val entity = ConversationEntity(
                id = sanitized.id,
                title = sanitized.title,
                updatedAt = sanitized.updatedAt,
                createdAt = sanitized.createdAt,
                pinned = sanitized.pinned,
                payloadJson = json.encodeToString(sanitized),
            )
            dao.upsert(entity)
        }
    }

    suspend fun saveAllConversations(conversations: List<Conversation>) {
        withContext(Dispatchers.IO) {
            val entities = conversations.map { conv ->
                val sanitized = stripOversizedAttachmentData(conv)
                ConversationEntity(
                    id = sanitized.id,
                    title = sanitized.title,
                    updatedAt = sanitized.updatedAt,
                    createdAt = sanitized.createdAt,
                    pinned = sanitized.pinned,
                    payloadJson = json.encodeToString(sanitized),
                )
            }
            dao.upsertAll(entities)
        }
    }

    suspend fun deleteConversation(id: String) {
        withContext(Dispatchers.IO) {
            dao.deleteById(id)
        }
    }

    suspend fun clearAllConversations() {
        withContext(Dispatchers.IO) {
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
