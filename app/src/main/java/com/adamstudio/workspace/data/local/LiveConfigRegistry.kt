package com.adamstudio.workspace.data.local

import android.content.Context
import com.adamstudio.workspace.data.model.LiveAppCatalogConfig
import com.adamstudio.workspace.data.model.LiveIceServerSpec
import com.adamstudio.workspace.data.model.LiveLexiconConfig
import com.adamstudio.workspace.data.model.LiveModelSpec
import com.adamstudio.workspace.data.model.LiveModelsConfig
import com.adamstudio.workspace.data.model.LiveNetworkProtocolConfig
import com.adamstudio.workspace.data.model.LivePersonasConfig
import com.adamstudio.workspace.data.model.LivePrivacyPolicyConfig
import com.adamstudio.workspace.data.model.LiveRuntimeConfigOverride
import com.adamstudio.workspace.data.model.LiveTuningConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.Locale

/**
 * Thread-safe, zero-rebuild, runtime-overridable single source of truth for all Gemini Live
 * configuration (models, voices, transports, tuning bounds, personas, network endpoints, ICE/TURN,
 * privacy policy, app aliases, and bilingual lexicons).
 *
 * Defaults load lazily from bundled JSON resources under `resources/live/` (works identically on
 * Android devices, Robolectric, and pure JVM unit tests). Any subsystem can be updated at runtime
 * via [applyOverrideJson], [loadOverrideFile], or domain-specific helpers without editing Kotlin
 * code or rebuilding the APK.
 */
object LiveConfigRegistry {
    const val OVERRIDE_FILE_NAME = "live_config_override.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private fun readBundledResource(relativePath: String): String {
        val clean = relativePath.trimStart('/')
        val stream = LiveConfigRegistry::class.java.classLoader
            ?.getResourceAsStream("live/$clean")
            ?: error("Missing Live config resource: live/$clean")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private val defaultModels: LiveModelsConfig by lazy {
        json.decodeFromString<LiveModelsConfig>(readBundledResource("models_catalog.json"))
    }
    private val defaultPersonas: LivePersonasConfig by lazy {
        json.decodeFromString<LivePersonasConfig>(readBundledResource("personas.json"))
    }
    private val defaultNetworkProtocol: LiveNetworkProtocolConfig by lazy {
        json.decodeFromString<LiveNetworkProtocolConfig>(readBundledResource("network_protocol.json"))
    }
    private val defaultPrivacyPolicy: LivePrivacyPolicyConfig by lazy {
        json.decodeFromString<LivePrivacyPolicyConfig>(readBundledResource("privacy_policy.json"))
    }
    private val defaultAppCatalog: LiveAppCatalogConfig by lazy {
        json.decodeFromString<LiveAppCatalogConfig>(readBundledResource("app_catalog.json"))
    }
    private val defaultLexicon: LiveLexiconConfig by lazy {
        json.decodeFromString<LiveLexiconConfig>(readBundledResource("lexicon.json"))
    }

    @Volatile private var modelsOverride: LiveModelsConfig? = null
    @Volatile private var personasOverride: LivePersonasConfig? = null
    @Volatile private var networkOverride: LiveNetworkProtocolConfig? = null
    @Volatile private var privacyOverride: LivePrivacyPolicyConfig? = null
    @Volatile private var appCatalogOverride: LiveAppCatalogConfig? = null
    @Volatile private var lexiconOverride: LiveLexiconConfig? = null
    @Volatile private var userNameOverride: String? = null
    @Volatile private var assistantNameOverride: String? = null
    @Volatile private var appNameOverride: String? = null
    @Volatile private var languageCodesOverride: List<String>? = null
    @Volatile private var changeVersion: Long = 0L

    val modelsConfig: LiveModelsConfig get() = modelsOverride ?: defaultModels
    val personasConfig: LivePersonasConfig get() = personasOverride ?: defaultPersonas
    val networkConfig: LiveNetworkProtocolConfig get() = networkOverride ?: defaultNetworkProtocol
    val privacyConfig: LivePrivacyPolicyConfig get() = privacyOverride ?: defaultPrivacyPolicy
    val appCatalogConfig: LiveAppCatalogConfig get() = appCatalogOverride ?: defaultAppCatalog
    val lexiconConfig: LiveLexiconConfig get() = lexiconOverride ?: defaultLexicon
    val tuning: LiveTuningConfig get() = modelsConfig.tuning

    val userName: String
        get() = userNameOverride?.takeIf { it.isNotBlank() } ?: personasConfig.defaultUserName

    val assistantName: String
        get() = assistantNameOverride?.takeIf { it.isNotBlank() } ?: personasConfig.defaultAssistantName

    val appName: String
        get() = appNameOverride?.takeIf { it.isNotBlank() } ?: personasConfig.defaultAppName

    val version: Long get() = changeVersion

    fun resolveLanguageCodes(
        preferredLocale: Locale? = null,
        explicitCodes: List<String>? = null,
    ): List<String> {
        val cleanExplicit = explicitCodes?.map { it.trim() }?.filter { it.isNotEmpty() }
        if (!cleanExplicit.isNullOrEmpty()) return cleanExplicit.distinct()
        val override = languageCodesOverride?.map { it.trim() }?.filter { it.isNotEmpty() }
        if (!override.isNullOrEmpty()) return override.distinct()
        val base = networkConfig.defaultLanguageCodes.map { it.trim() }.filter { it.isNotEmpty() }
        if (preferredLocale != null || networkConfig.useDeviceLocaleWhenAvailable) {
            val tag = (preferredLocale ?: Locale.getDefault()).toLanguageTag()
                .takeIf { it.isNotBlank() && it != "und" }
            if (tag != null) {
                return (listOf(tag) + base).distinct()
            }
        }
        return base.ifEmpty { listOf(Locale.getDefault().toLanguageTag().ifBlank { "en-US" }) }
    }

    fun applyPersonaTokens(template: String): String {
        val u = userName
        val a = assistantName
        val app = appName
        return template
            .replace("{{USER_NAME_UPPER}}", u.uppercase(Locale.ROOT))
            .replace("{{USER_NAME}}", u)
            .replace("{{ASSISTANT_NAME}}", a)
            .replace("{{APP_NAME}}", app)
    }

    fun areAppAliasesEquivalent(a: String, b: String): Boolean {
        val la = a.trim().lowercase(Locale.ROOT)
        val lb = b.trim().lowercase(Locale.ROOT)
        if (la.isEmpty() || lb.isEmpty()) return false
        if (la == lb) return true
        return appCatalogConfig.appAliasGroups.any { group ->
            group.any { it.trim().equals(la, ignoreCase = true) } &&
                group.any { it.trim().equals(lb, ignoreCase = true) }
        }
    }

    fun appAliasCandidates(query: String): List<String> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val out = linkedSetOf(q)
        for (group in appCatalogConfig.appAliasGroups) {
            if (group.any { it.trim().equals(q, ignoreCase = true) }) {
                group.map { it.trim().lowercase(Locale.ROOT) }
                    .filter { it.isNotEmpty() }
                    .forEach { out.add(it) }
            }
        }
        return out.toList()
    }

    /** Dynamic filler prefixes including configured [userName] and [assistantName] tokens. */
    fun effectiveFillerPrefixes(): List<String> {
        val dynamic = listOf(
            assistantName.lowercase(Locale.ROOT).replace(".", ""),
            assistantName.lowercase(Locale.ROOT),
            userName.lowercase(Locale.ROOT),
        ).filter { it.isNotBlank() }
        return (lexiconConfig.fillerPrefixes + dynamic).distinct()
    }

    fun buildFillerPrefixRegex(): Regex {
        val escaped = effectiveFillerPrefixes()
            .filter { it.isNotBlank() }
            .sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }
        if (escaped.isEmpty()) return NEVER_MATCH_REGEX
        return Regex("""^(?:$escaped)\s+""", RegexOption.IGNORE_CASE)
    }

    fun buildFillerSuffixRegex(): Regex {
        val escaped = lexiconConfig.fillerSuffixes
            .filter { it.isNotBlank() }
            .sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }
        if (escaped.isEmpty()) return NEVER_MATCH_REGEX
        return Regex("""\s+(?:$escaped)$""", RegexOption.IGNORE_CASE)
    }

    @Synchronized
    fun registerModel(spec: LiveModelSpec) {
        val cleanId = spec.id.trim()
        if (cleanId.isEmpty()) return
        val normalized = spec.copy(id = cleanId)
        val cur = modelsConfig
        val filtered = cur.models.filterNot { it.id.equals(cleanId, ignoreCase = true) }
        modelsOverride = cur.copy(models = filtered + normalized)
        changeVersion += 1L
    }

    @Synchronized
    fun setIceServers(servers: List<LiveIceServerSpec>) {
        networkOverride = networkConfig.copy(iceServers = servers)
        changeVersion += 1L
    }

    @Synchronized
    fun setIdentity(
        userName: String? = null,
        assistantName: String? = null,
        appName: String? = null,
    ) {
        if (userName != null) userNameOverride = userName.trim().ifBlank { null }
        if (assistantName != null) assistantNameOverride = assistantName.trim().ifBlank { null }
        if (appName != null) appNameOverride = appName.trim().ifBlank { null }
        changeVersion += 1L
    }

    @Synchronized
    fun setLanguageCodes(codes: List<String>?) {
        languageCodesOverride = codes?.map { it.trim() }?.filter { it.isNotEmpty() }?.ifEmpty { null }
        changeVersion += 1L
    }

    @Synchronized
    fun overridePrivacyPolicy(policy: LivePrivacyPolicyConfig) {
        privacyOverride = policy
        changeVersion += 1L
    }

    @Synchronized
    fun overrideLexicon(lexicon: LiveLexiconConfig) {
        lexiconOverride = lexicon
        changeVersion += 1L
    }

    @Synchronized
    fun overrideModels(config: LiveModelsConfig) {
        modelsOverride = config
        changeVersion += 1L
    }

    @Synchronized
    fun overrideNetworkProtocol(config: LiveNetworkProtocolConfig) {
        networkOverride = config
        changeVersion += 1L
    }

    @Synchronized
    fun overrideAppCatalog(config: LiveAppCatalogConfig) {
        appCatalogOverride = config
        changeVersion += 1L
    }

    @Synchronized
    fun overridePersonas(config: LivePersonasConfig) {
        personasOverride = config
        changeVersion += 1L
    }

    private val NEVER_MATCH_REGEX = Regex("(?!)")

    private fun deepMergeJson(base: JsonObject, patch: JsonObject): JsonObject {
        val merged = base.toMutableMap()
        for ((key, patchValue) in patch) {
            if (patchValue is JsonNull) continue
            val baseValue = merged[key]
            merged[key] = if (baseValue is JsonObject && patchValue is JsonObject) {
                deepMergeJson(baseValue, patchValue)
            } else {
                patchValue
            }
        }
        return JsonObject(merged)
    }

    @Synchronized
    fun applyOverrideJson(rawJson: String): Result<Unit> = runCatching {
        val cleanRaw = rawJson.removePrefix("\uFEFF").trim()
        require(cleanRaw.isNotEmpty()) { "Live override JSON is empty." }
        val rootPatch = json.parseToJsonElement(cleanRaw).jsonObject
        val parsedTop = json.decodeFromJsonElement<LiveRuntimeConfigOverride>(rootPatch)

        // Decode all patched nested domains via deep merge first so failure is 100% atomic.
        val nextModels = (rootPatch["models"] as? JsonObject)?.let { patch ->
            val merged = deepMergeJson(json.encodeToJsonElement(modelsConfig).jsonObject, patch)
            json.decodeFromJsonElement<LiveModelsConfig>(merged)
        }
        val nextPersonas = (rootPatch["personas"] as? JsonObject)?.let { patch ->
            val merged = deepMergeJson(json.encodeToJsonElement(personasConfig).jsonObject, patch)
            json.decodeFromJsonElement<LivePersonasConfig>(merged)
        }
        val nextNetwork = (rootPatch["networkProtocol"] as? JsonObject)?.let { patch ->
            val merged = deepMergeJson(json.encodeToJsonElement(networkConfig).jsonObject, patch)
            json.decodeFromJsonElement<LiveNetworkProtocolConfig>(merged)
        }
        val nextPrivacy = (rootPatch["privacyPolicy"] as? JsonObject)?.let { patch ->
            val merged = deepMergeJson(json.encodeToJsonElement(privacyConfig).jsonObject, patch)
            json.decodeFromJsonElement<LivePrivacyPolicyConfig>(merged)
        }
        val nextAppCatalog = (rootPatch["appCatalog"] as? JsonObject)?.let { patch ->
            val merged = deepMergeJson(json.encodeToJsonElement(appCatalogConfig).jsonObject, patch)
            json.decodeFromJsonElement<LiveAppCatalogConfig>(merged)
        }
        val nextLexicon = (rootPatch["lexicon"] as? JsonObject)?.let { patch ->
            val merged = deepMergeJson(json.encodeToJsonElement(lexiconConfig).jsonObject, patch)
            json.decodeFromJsonElement<LiveLexiconConfig>(merged)
        }

        if (rootPatch.containsKey("userName")) {
            userNameOverride = parsedTop.userName?.trim()?.ifBlank { null }
        }
        if (rootPatch.containsKey("assistantName")) {
            assistantNameOverride = parsedTop.assistantName?.trim()?.ifBlank { null }
        }
        if (rootPatch.containsKey("appName")) {
            appNameOverride = parsedTop.appName?.trim()?.ifBlank { null }
        }
        if (rootPatch.containsKey("languageCodes")) {
            languageCodesOverride = parsedTop.languageCodes
                ?.map { c -> c.trim() }
                ?.filter { c -> c.isNotEmpty() }
                ?.ifEmpty { null }
        }
        nextModels?.let { modelsOverride = it }
        nextPersonas?.let { personasOverride = it }
        nextNetwork?.let { networkOverride = it }
        nextPrivacy?.let { privacyOverride = it }
        nextAppCatalog?.let { appCatalogOverride = it }
        nextLexicon?.let { lexiconOverride = it }
        changeVersion += 1L
    }

    fun loadOverrideFromAppFilesDir(context: Context): Boolean {
        val file = File(context.filesDir, OVERRIDE_FILE_NAME)
        if (!file.exists() || !file.isFile) return false
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        return applyOverrideJson(text).isSuccess
    }

    @Synchronized
    fun resetToDefaults() {
        modelsOverride = null
        personasOverride = null
        networkOverride = null
        privacyOverride = null
        appCatalogOverride = null
        lexiconOverride = null
        userNameOverride = null
        assistantNameOverride = null
        appNameOverride = null
        languageCodesOverride = null
        changeVersion += 1L
    }
}
