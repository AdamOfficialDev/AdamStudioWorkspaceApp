package com.adamstudio.workspace.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.adamstudio.workspace.data.model.JarvisMemoryEntry
import com.adamstudio.workspace.data.model.JarvisMemorySnapshot
import com.adamstudio.workspace.data.model.JarvisRoutine
import com.adamstudio.workspace.data.model.JarvisRoutineStep
import com.adamstudio.workspace.domain.TemplateResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.jarvisMemoryDataStore: DataStore<Preferences> by preferencesDataStore(name = "jarvis_memory_prefs")

/**
 * Isolated persistent DataStore for J.A.R.V.I.S. personal long-term memories & multi-step routines.
 * Deliberately kept separate from [StudioDatabase] so normal Chat/Emergent/Reanimate Room schema
 * stays 100% untouched.
 */
class JarvisMemoryStore(
    private val context: Context? = null,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    },
) {
    private val KEY_SNAPSHOT = stringPreferencesKey("jarvis_memory_snapshot_v1")
    private val mutex = Mutex()

    @Volatile
    private var inMemoryFallback: JarvisMemorySnapshot = JarvisMemorySnapshot()

    val snapshotFlow: Flow<JarvisMemorySnapshot> = if (context != null) {
        context.jarvisMemoryDataStore.data
            .map { prefs -> decodeSnapshot(prefs[KEY_SNAPSHOT]) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
            .catch { emit(inMemoryFallback) }
    } else {
        kotlinx.coroutines.flow.flowOf(inMemoryFallback)
    }

    private fun decodeSnapshot(raw: String?): JarvisMemorySnapshot {
        if (raw.isNullOrBlank()) return JarvisMemorySnapshot()
        return runCatching { json.decodeFromString<JarvisMemorySnapshot>(raw) }
            .getOrDefault(JarvisMemorySnapshot())
    }

    suspend fun getSnapshot(): JarvisMemorySnapshot {
        val ctx = context ?: return inMemoryFallback
        val prefs = runCatching { ctx.jarvisMemoryDataStore.data.first() }.getOrNull()
        return decodeSnapshot(prefs?.get(KEY_SNAPSHOT))
    }

    private suspend fun updateSnapshot(transform: (JarvisMemorySnapshot) -> JarvisMemorySnapshot): JarvisMemorySnapshot {
        return mutex.withLock {
            val current = getSnapshot()
            val next = transform(current)
            inMemoryFallback = next
            if (context != null) {
                val encoded = json.encodeToString(next)
                context.jarvisMemoryDataStore.edit { prefs ->
                    prefs[KEY_SNAPSHOT] = encoded
                }
            }
            next
        }
    }

    suspend fun saveMemory(
        key: String,
        value: String,
        category: String = "general",
    ): JarvisMemoryEntry {
        val cleanKey = key.trim().take(80)
        val cleanVal = value.trim().take(400)
        val cleanCat = category.trim().lowercase().ifBlank { "general" }.take(32)
        val now = System.currentTimeMillis()
        lateinit var saved: JarvisMemoryEntry
        updateSnapshot { cur ->
            val existingIdx = cur.memories.indexOfFirst { it.key.equals(cleanKey, ignoreCase = true) }
            saved = if (existingIdx >= 0) {
                cur.memories[existingIdx].copy(
                    key = cleanKey,
                    value = cleanVal,
                    category = cleanCat,
                    updatedAt = now,
                )
            } else {
                JarvisMemoryEntry(
                    id = UUID.randomUUID().toString(),
                    key = cleanKey,
                    value = cleanVal,
                    category = cleanCat,
                    updatedAt = now,
                )
            }
            val nextList = cur.memories.toMutableList().apply {
                if (existingIdx >= 0) this[existingIdx] = saved else add(0, saved)
            }.sortedByDescending { it.updatedAt }.take(MAX_MEMORIES)
            cur.copy(memories = nextList)
        }
        return saved
    }

    suspend fun recallMemories(query: String = "", category: String = ""): List<JarvisMemoryEntry> {
        val q = query.trim().lowercase()
        val cat = category.trim().lowercase()
        val snap = getSnapshot()
        return snap.memories.filter { entry ->
            val catOk = cat.isEmpty() || entry.category.equals(cat, ignoreCase = true)
            val qOk = q.isEmpty() ||
                entry.key.lowercase().contains(q) ||
                entry.value.lowercase().contains(q) ||
                entry.category.lowercase().contains(q)
            catOk && qOk
        }
    }

    suspend fun forgetMemory(keyOrId: String): Boolean {
        val target = keyOrId.trim()
        if (target.isEmpty()) return false
        var removed = false
        updateSnapshot { cur ->
            val filtered = cur.memories.filterNot {
                val match = it.id.equals(target, ignoreCase = true) ||
                    it.key.equals(target, ignoreCase = true)
                if (match) removed = true
                match
            }
            cur.copy(memories = filtered)
        }
        return removed
    }

    suspend fun saveRoutine(
        name: String,
        description: String,
        steps: List<JarvisRoutineStep>,
    ): JarvisRoutine {
        val cleanName = name.trim().take(64)
        val cleanDesc = description.trim().take(240)
        val cleanSteps = steps.filter { it.tool.isNotBlank() }.take(LiveConfigRegistry.tuning.maxRoutineSteps)
        val now = System.currentTimeMillis()
        lateinit var saved: JarvisRoutine
        updateSnapshot { cur ->
            val existingIdx = cur.routines.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
            saved = if (existingIdx >= 0) {
                cur.routines[existingIdx].copy(
                    name = cleanName,
                    description = cleanDesc,
                    steps = cleanSteps,
                    updatedAt = now,
                )
            } else {
                JarvisRoutine(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    description = cleanDesc,
                    steps = cleanSteps,
                    updatedAt = now,
                )
            }
            val nextRoutines = cur.routines.toMutableList().apply {
                if (existingIdx >= 0) this[existingIdx] = saved else add(0, saved)
            }.sortedByDescending { it.updatedAt }.take(MAX_ROUTINES)
            cur.copy(routines = nextRoutines)
        }
        return saved
    }

    suspend fun findRoutine(nameOrId: String): JarvisRoutine? {
        val target = nameOrId.trim()
        if (target.isEmpty()) return null
        val snap = getSnapshot()
        return snap.routines.firstOrNull {
            it.id.equals(target, ignoreCase = true) ||
                it.name.equals(target, ignoreCase = true)
        } ?: snap.routines.firstOrNull {
            it.name.contains(target, ignoreCase = true)
        }
    }

    suspend fun deleteRoutine(nameOrId: String): Boolean {
        val target = nameOrId.trim()
        if (target.isEmpty()) return false
        var removed = false
        updateSnapshot { cur ->
            val filtered = cur.routines.filterNot {
                val match = it.id.equals(target, ignoreCase = true) ||
                    it.name.equals(target, ignoreCase = true)
                if (match) removed = true
                match
            }
            cur.copy(routines = filtered)
        }
        return removed
    }

    suspend fun clearAll() {
        updateSnapshot { JarvisMemorySnapshot() }
    }

    fun formatPromptContext(
        snapshot: JarvisMemorySnapshot,
        maxMemories: Int = LiveConfigRegistry.tuning.defaultPromptMemories,
    ): String {
        if (snapshot.memories.isEmpty() && snapshot.routines.isEmpty()) return ""
        val user = LiveConfigRegistry.userName
        val assistant = LiveConfigRegistry.assistantName
        return buildString {
            if (snapshot.memories.isNotEmpty()) {
                append(
                    TemplateResourceLoader.load(
                        "live/memory_header.tpl",
                        mapOf("USER_NAME_UPPER" to user.uppercase(), "USER_NAME" to user),
                    ),
                )
                if (!endsWith('\n')) append('\n')
                snapshot.memories.take(maxMemories).forEach { m ->
                    append("- [").append(m.category).append("] ").append(m.key).append(": ").append(m.value).append('\n')
                }
            }
            if (snapshot.routines.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(
                    TemplateResourceLoader.load(
                        "live/routines_header.tpl",
                        mapOf("ASSISTANT_NAME" to assistant),
                    ),
                )
                if (!endsWith('\n')) append('\n')
                snapshot.routines.take(LiveConfigRegistry.tuning.defaultPromptRoutines).forEach { r ->
                    val desc = r.description.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                    append("- ").append(r.name).append(" (").append(r.steps.size).append(" steps)").append(desc).append('\n')
                }
            }
        }.trim()
    }

    companion object {
        private val MAX_MEMORIES: Int get() = LiveConfigRegistry.tuning.maxMemories
        private val MAX_ROUTINES: Int get() = LiveConfigRegistry.tuning.maxRoutines
    }
}
