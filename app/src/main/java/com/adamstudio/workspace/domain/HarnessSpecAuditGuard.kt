package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.WorkspaceFile
import org.json.JSONArray
import org.json.JSONObject

data class HarnessAuditReport(
    val ok: Boolean,
    val score: Int,
    val blockingIssues: List<String>,
    val advisories: List<String>,
    val checksRun: List<String>,
    val hasWebUi: Boolean,
    val isSpecOnly: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ok", ok)
        .put("score", score)
        .put("hasWebUi", hasWebUi)
        .put("isSpecOnly", isSpecOnly)
        .put("blockingCount", blockingIssues.size)
        .put("blockingIssues", JSONArray(blockingIssues))
        .put("advisoryCount", advisories.size)
        .put("advisories", JSONArray(advisories))
        .put("checksRun", JSONArray(checksRun))
}

/**
 * Deterministic static contract validator for Mode Harness Builder.
 * Separates hard blocking defects (missing loop bounds, hardcoded secrets,
 * TODO placeholders in runtime source, missing AGENT_HARNESS.md, missing dry-run
 * for runnable projects, empty catch/except blocks) from non-blocking advisories.
 */
object HarnessSpecAuditGuard {

    private val RUNTIME_EXT_RX = Regex("""\.(ts|tsx|js|jsx|mjs|cjs|py|kt|java|go|rs)$""", RegexOption.IGNORE_CASE)
    private val WEB_UI_EXT_RX = Regex("""\.(tsx|jsx|css|scss|vue|svelte)$""", RegexOption.IGNORE_CASE)
    private val TEST_OR_FIXTURE_PATH_RX = Regex(
        """(^|/)(tests?|__tests__|fixtures?|mocks?|evals?)/|(\.test\.|\.spec\.|_test\.|Test\.(kt|java)$|test_[^/]+\.py$)""",
        RegexOption.IGNORE_CASE,
    )
    private val SPEC_DOC_RX = Regex("""(^|/)AGENT_HARNESS\.md$""", RegexOption.IGNORE_CASE)

    private val LOOP_BOUND_RX = Regex(
        """\b(maxRounds|max_rounds|MAX_ROUNDS|maxIterations|max_iterations|MAX_ITERATIONS|maxSteps|max_steps|MAX_STEPS|maxTurns|max_turns|MAX_TURNS)\b""",
    )
    private val LOOP_CONSTRUCT_RX = Regex("""\b(while|for|repeat)\s*(\(|[a-zA-Z_])""")
    private val STOP_CONDITION_RX = Regex(
        """\b(stopReason|stop_reason|finishReason|finish_reason|done|completed|terminated|doomLoop|doom_loop)\b""",
    )

    private val TOOL_REGISTRY_RX = Regex(
        """\b(toolRegistry|ToolRegistry|TOOL_REGISTRY|registerTool|register_tool|allTools|all_tools|HarnessTool|tools\s*[:=]\s*[\[{]|functionDeclarations|function_declarations)\b""",
    )
    private val RW_CLASSIFICATION_RX = Regex(
        """\b(isReadOnly|is_read_only|readOnly|read_only|isMutating|is_mutating|mutating|sideEffect|side_effect|parallelizable)\b""",
    )
    private val SCHEMA_VALIDATION_RX = Regex(
        """\b(inputSchema|input_schema|parameters|required|zod|z\.object|BaseModel|pydantic|jsonschema|validateArgs|validate_args|validateInput|validate_input)\b""",
    )

    private val EMPTY_CATCH_JS_KT_RX = Regex("""catch\s*(\([^)]*\))?\s*\{\s*\}""")
    private val EMPTY_EXCEPT_PY_RX = Regex("""(?m)^\s*except\b[^:\n]*:\s*(?:#[^\n]*)?\n\s*pass\b""")

    private val SECRET_KEY_RX = Regex(
        """(?<![A-Za-z0-9_])(AIza[0-9A-Za-z\-_]{35}|sk-[A-Za-z0-9]{20,}|ghp_[A-Za-z0-9]{30,}|xox[baprs]-[A-Za-z0-9-]{20,})""",
    )
    private val PLACEHOLDER_COMMENT_RX = Regex(
        """(?m)(//|#)\s*(TODO|FIXME|HACK)\b|\b(TODO|FIXME)\s*:|//\s*\.\.\.\s*$|#\s*\.\.\.\s*$""",
    )
    private val DRY_RUN_PATH_RX = Regex(
        """(dry[-_]?run|smoke[-_]?test|eval[-_]?scenarios?\.json|test_dry_run|harness\.test\.|__tests__/|/tests?/)""",
        RegexOption.IGNORE_CASE,
    )
    private val SPEC_HEADING_ROLE_RX = Regex("""(?i)\b(system\s+prompt|peran|role|misi|mission|persona)\b""")
    private val SPEC_HEADING_LOOP_RX = Regex("""(?i)\b(workflow|alur|loop|pipeline|siklus|orchestr)\b""")
    private val SPEC_HEADING_TOOL_RX = Regex("""(?i)\b(tool|tools|alat|schema|skema|kontrak|contract)\b""")
    private val SPEC_HEADING_GUARD_RX = Regex("""(?i)\b(guard|guardrail|safety|keamanan|error|fallback|batas)\b""")
    private val WEB_UI_PROMPT_RX = Regex(
        """\b(dashboard|web\s*ui|ui\s*web|halaman\s*web|frontend|react|vue|svelte|tailwind|landing\s*page|admin\s*panel|browser\s*ui|tampilan\s*web|kontrol\s*panel\s*web)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val BACKTICK_TOOL_RX = Regex("""`([a-z][a-z0-9]*(?:_[a-z0-9]+){1,4})`""")
    private val TOOL_NAME_DECL_RX = Regex("""(?:name\s*[:=]\s*|["']name["']\s*:\s*)["']([a-z][a-z0-9]*(?:_[a-z0-9]+){1,4})["']""")

    fun hasDetectedWebUi(
        files: Map<String, WorkspaceFile>,
        vmFileTree: List<String> = emptyList(),
        userPrompt: String = "",
    ): Boolean {
        val allPaths = buildSet {
            addAll(files.keys)
            addAll(vmFileTree)
        }
        val hasFrontendFile = allPaths.any { raw ->
            val norm = raw.trim().replace('\\', '/').lowercase()
            norm == "index.html" || norm.endsWith("/index.html") || WEB_UI_EXT_RX.containsMatchIn(norm)
        }
        if (hasFrontendFile) return true
        val pkgJson = files["package.json"]?.content
            ?: files.entries.firstOrNull { it.key.endsWith("/package.json") }?.value?.content
            ?: ""
        if (pkgJson.contains("\"react\"") || pkgJson.contains("\"vue\"") || pkgJson.contains("\"svelte\"") || pkgJson.contains("\"next\"")) {
            return true
        }
        return WEB_UI_PROMPT_RX.containsMatchIn(userPrompt)
    }

    fun auditWorkspace(
        files: Map<String, WorkspaceFile>,
        vmFileTree: List<String> = emptyList(),
        userPrompt: String = "",
    ): HarnessAuditReport {
        val checksRun = listOf(
            "portable_spec",
            "github_readme",
            "loop_termination",
            "tool_registry_and_rw_separation",
            "error_honesty",
            "security_secrets",
            "zero_placeholder",
            "dry_run_script",
            "prompt_tool_parity",
        )
        val hasWebUi = hasDetectedWebUi(files, vmFileTree, userPrompt)
        if (files.isEmpty()) {
            return HarnessAuditReport(
                ok = false,
                score = 0,
                blockingIssues = listOf("Workspace masih kosong — belum ada kode harness maupun AGENT_HARNESS.md."),
                advisories = emptyList(),
                checksRun = checksRun,
                hasWebUi = hasWebUi,
                isSpecOnly = true,
            )
        }

        val blocking = mutableListOf<String>()
        val advisories = mutableListOf<String>()
        var deductions = 0

        val runtimeFiles = files.filterKeys { path ->
            RUNTIME_EXT_RX.containsMatchIn(path) && !TEST_OR_FIXTURE_PATH_RX.containsMatchIn(path)
        }
        val isSpecOnly = runtimeFiles.isEmpty()

        // 1. Portable specification check (AGENT_HARNESS.md) & GitHub README check
        val specEntry = files.entries.firstOrNull { SPEC_DOC_RX.containsMatchIn(it.key) }
        val specContent = specEntry?.value?.content.orEmpty()
        if (specEntry == null || specContent.isBlank()) {
            blocking += "File spesifikasi portabel `AGENT_HARNESS.md` belum ditemukan atau masih kosong."
            deductions += 25
        } else {
            val missingSections = buildList {
                if (!SPEC_HEADING_ROLE_RX.containsMatchIn(specContent)) add("peran/system prompt")
                if (!SPEC_HEADING_LOOP_RX.containsMatchIn(specContent)) add("alur/loop eksekusi")
                if (!SPEC_HEADING_TOOL_RX.containsMatchIn(specContent)) add("kontrak/skema tool")
                if (!SPEC_HEADING_GUARD_RX.containsMatchIn(specContent)) add("guardrails/penanganan error")
            }
            if (missingSections.isNotEmpty()) {
                advisories += "`AGENT_HARNESS.md` dapat dilengkapi bagian: ${missingSections.joinToString(", ")}."
                deductions += 5
            }
        }
        val hasReadme = files.keys.any { it.equals("README.md", ignoreCase = true) || it.endsWith("/README.md", ignoreCase = true) } ||
            vmFileTree.any { it.equals("README.md", ignoreCase = true) || it.endsWith("/README.md", ignoreCase = true) }
        if (!hasReadme) {
            advisories += "Tambahkan `README.md` (arsitektur, struktur folder, quickstart & env) agar repositori langsung siap di-push ke GitHub."
            deductions += 5
        }

        // 2. Runtime checks (skip code-only blockers when spec-only workspace)
        if (!isSpecOnly) {
            val combinedRuntime = runtimeFiles.values.joinToString("\n") { it.content }

            // Loop termination & iteration bound
            val hasLoop = LOOP_CONSTRUCT_RX.containsMatchIn(combinedRuntime)
            val hasBound = LOOP_BOUND_RX.containsMatchIn(combinedRuntime)
            val hasStop = STOP_CONDITION_RX.containsMatchIn(combinedRuntime)
            if (hasLoop && !hasBound) {
                blocking += "Loop orkestrasi agen terdeteksi tanpa batas iterasi eksplisit (mis. `maxRounds`, `max_rounds`, atau `maxIterations`)."
                deductions += 20
            } else if (!hasBound && !hasStop) {
                advisories += "Pertimbangkan menambahkan batas iterasi (`maxRounds`) dan `stopReason` eksplisit pada loop utama."
                deductions += 5
            }

            // Tool registry & read/write separation
            val hasRegistry = TOOL_REGISTRY_RX.containsMatchIn(combinedRuntime)
            val hasRw = RW_CLASSIFICATION_RX.containsMatchIn(combinedRuntime)
            val hasSchema = SCHEMA_VALIDATION_RX.containsMatchIn(combinedRuntime)
            if (!hasRegistry) {
                advisories += "Belum terdeteksi registry tool terpusat (`toolRegistry` / `registerTool`)."
                deductions += 5
            }
            if (hasRegistry && !hasRw) {
                advisories += "Pertimbangkan memisahkan klasifikasi `readOnly` / `mutating` pada setiap tool agar eksekusi paralel aman."
                deductions += 5
            }
            if (hasRegistry && !hasSchema) {
                advisories += "Pertimbangkan menambahkan validasi skema input (`inputSchema` / `zod` / `pydantic`) pada eksekusi tool."
                deductions += 5
            }

            // Error honesty (empty catch / except: pass)
            runtimeFiles.forEach { (path, file) ->
                val content = file.content
                if (EMPTY_CATCH_JS_KT_RX.containsMatchIn(content) || EMPTY_EXCEPT_PY_RX.containsMatchIn(content)) {
                    blocking += "Blok `catch {}` / `except: pass` kosong ditemukan di `$path` — error wajib dilaporkan atau ditangani jujur."
                    deductions += 15
                }
            }

            // Secret key scan (non-test, non-doc)
            runtimeFiles.forEach { (path, file) ->
                if (SECRET_KEY_RX.containsMatchIn(file.content)) {
                    blocking += "Terdeteksi pola API key/token hardcoded di `$path` — wajib gunakan environment variable."
                    deductions += 30
                }
            }

            // Zero-placeholder rule (non-test, non-doc)
            runtimeFiles.forEach { (path, file) ->
                if (PLACEHOLDER_COMMENT_RX.containsMatchIn(file.content)) {
                    blocking += "Placeholder `TODO`/`FIXME`/`...` ditemukan di `$path` — selesaikan implementasi secara utuh."
                    deductions += 15
                }
            }

            // Dry-run / test runner presence
            val hasDryRun = files.keys.any { DRY_RUN_PATH_RX.containsMatchIn(it) } ||
                vmFileTree.any { DRY_RUN_PATH_RX.containsMatchIn(it) }
            if (!hasDryRun) {
                blocking += "Belum ada skrip dry-run atau test harness (mis. `src/dry-run.ts`, `tests/test_dry_run.py`, atau `*.test.ts`)."
                deductions += 15
            }

            // Prompt/spec <-> tool name parity (advisory)
            if (specContent.isNotBlank()) {
                val declaredTools = runtimeFiles.values
                    .flatMap { f -> TOOL_NAME_DECL_RX.findAll(f.content).map { it.groupValues[1] }.toList() }
                    .toSet()
                if (declaredTools.isNotEmpty()) {
                    val specTokens = BACKTICK_TOOL_RX.findAll(specContent).map { it.groupValues[1] }.toSet()
                    val undocumented = declaredTools.filterNot { it in specTokens }.sorted()
                    if (undocumented.isNotEmpty()) {
                        advisories += "Tool berikut belum tercantum di `AGENT_HARNESS.md`: ${undocumented.take(8).joinToString(", ")}."
                    }
                }
            }
        } else {
            // Spec-only workspace: still verify secret safety in JSON/YAML/MD configs and check schema manifest
            files.forEach { (path, file) ->
                if (!TEST_OR_FIXTURE_PATH_RX.containsMatchIn(path) && SECRET_KEY_RX.containsMatchIn(file.content)) {
                    blocking += "Terdeteksi pola API key/token hardcoded di `$path` — wajib gunakan placeholder env."
                    deductions += 30
                }
            }
            val hasSchemaJson = files.keys.any {
                it.endsWith("schema.json", ignoreCase = true) || it.endsWith("manifest.json", ignoreCase = true)
            }
            if (!hasSchemaJson) {
                advisories += "Opsional: tambahkan `harness.schema.json` atau `tools.manifest.json` agar spesifikasi mudah divalidasi otomatis."
            }
        }

        val score = (100 - deductions).coerceIn(0, 100)
        return HarnessAuditReport(
            ok = blocking.isEmpty(),
            score = score,
            blockingIssues = blocking,
            advisories = advisories,
            checksRun = checksRun,
            hasWebUi = hasWebUi,
            isSpecOnly = isSpecOnly,
        )
    }
}
