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
 * TODO placeholders in runtime source, missing AGENT_HARNESS.md, missing/empty
 * dry-run for runnable projects, empty catch/except blocks) from non-blocking advisories.
 */
object HarnessSpecAuditGuard {

    private val RUNTIME_EXT_RX = Regex("""\.(ts|tsx|js|jsx|mjs|cjs|py|kt|java|go|rs)$""", RegexOption.IGNORE_CASE)
    private val WEB_UI_EXT_RX = Regex("""\.(tsx|jsx|css|scss|vue|svelte)$""", RegexOption.IGNORE_CASE)
    private val BINARY_EXT_RX = Regex("""\.(png|jpg|jpeg|gif|webp|ico|woff2?|ttf|otf|mp4|webm|mp3|wav|zip|pdf|lock)$""", RegexOption.IGNORE_CASE)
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

    // Evaluated against comment-and-string-stripped code so `catch (e) { /* ignore */ }` and `except Exception: pass` are caught.
    private val EMPTY_CATCH_JS_KT_RX = Regex("""\bcatch\s*(?:\([^)]*\))?\s*\{\s*\}""")
    private val EMPTY_EXCEPT_PY_RX = Regex(
        """(?m)^\s*except\b[^:\n]*:\s*(?:pass|\.\.\.)\s*(?:;.*)?$|^\s*except\b[^:\n]*:\s*\n\s*(?:pass|\.\.\.)\s*$""",
    )

    // Shared core secret token regex aligned with WorkspaceToolHelpers.SECRET_TOKEN_PATTERN.
    private val SECRET_KEY_RX = Regex(
        """(?<![A-Za-z0-9_])(?:$SECRET_TOKEN_PATTERN)""",
    )

    // Evaluated against string-stripped code so string examples like "TODO: example" don't false-positive, while // TODO does.
    private val PLACEHOLDER_COMMENT_RX = Regex(
        """(?m)(?://|#)\s*(?:TODO|FIXME|HACK)\b|/\*\s*(?:TODO|FIXME|HACK)\b|\b(?:TODO|FIXME)\s*:|//\s*\.\.\.\s*$|#\s*\.\.\.\s*$""",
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
    private val WEB_UI_NEGATION_BEFORE_RX = Regex(
        """(?:\b(?:tanpa|bukan|jangan|tidak\s+perlu|gak\s+perlu|ga\s+perlu|no|without|headless|skip|lewati|bukanlah)\b|non[-_\s]ui)(?:\.(?=\w)|[^.;!?\n]){0,36}$""",
        RegexOption.IGNORE_CASE,
    )
    private val NON_UI_REPO_QUALIFIER_BEFORE_RX = Regex(
        """\b(?:analisis|audit|review|inspeksi|scan|cek|analyz(?:e|ing)|inspect(?:ing)?)\s+(?:repo|repository|proyek|project|codebase|kode)\b(?:\.(?=\w)|[^.;!?\n]){0,36}$""",
        RegexOption.IGNORE_CASE,
    )

    private val FRONTEND_DEPS = setOf("react", "react-dom", "vue", "svelte", "next", "nuxt", "@sveltejs/kit", "solid-js", "tailwindcss")

    private val BACKTICK_TOOL_RX = Regex("""`([a-z][a-z0-9]*(?:_[a-z0-9]+){1,6})`""")
    private val TOOL_NAME_DECL_RX = Regex("""(?:name\s*[:=]\s*|["']name["']\s*:\s*)["']([a-z][a-z0-9]*(?:_[a-z0-9]+){1,6})["']""")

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
        if (pkgJson.isNotBlank() && packageJsonDeclaresFrontendDep(pkgJson)) {
            return true
        }

        return promptRequestsWebUi(userPrompt)
    }

    private fun packageJsonDeclaresFrontendDep(pkgJson: String): Boolean = runCatching {
        val obj = JSONObject(pkgJson)
        val sections = listOf("dependencies", "devDependencies", "peerDependencies")
        sections.any { section ->
            val deps = obj.optJSONObject(section) ?: return@any false
            val keys = deps.keys()
            var found = false
            while (keys.hasNext()) {
                if (keys.next().lowercase() in FRONTEND_DEPS) {
                    found = true
                    break
                }
            }
            found
        }
    }.getOrDefault(false)

    private fun promptRequestsWebUi(userPrompt: String): Boolean {
        if (userPrompt.isBlank()) return false
        return WEB_UI_PROMPT_RX.findAll(userPrompt).any { match ->
            val prefixStart = (match.range.first - 56).coerceAtLeast(0)
            val prefix = userPrompt.substring(prefixStart, match.range.first)
            !WEB_UI_NEGATION_BEFORE_RX.containsMatchIn(prefix) &&
                !NON_UI_REPO_QUALIFIER_BEFORE_RX.containsMatchIn(prefix)
        }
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
        if (files.isEmpty() && vmFileTree.isEmpty()) {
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
        val vmRuntimePaths = vmFileTree.filter { path ->
            RUNTIME_EXT_RX.containsMatchIn(path) && !TEST_OR_FIXTURE_PATH_RX.containsMatchIn(path)
        }
        val isSpecOnly = runtimeFiles.isEmpty() && vmRuntimePaths.isEmpty()

        // 1. Portable specification check (AGENT_HARNESS.md) & GitHub README check
        val specEntry = files.entries.firstOrNull { SPEC_DOC_RX.containsMatchIn(it.key) }
        val specExistsInVmOnly = specEntry == null && vmFileTree.any { SPEC_DOC_RX.containsMatchIn(it) }
        val specContent = specEntry?.value?.content.orEmpty()
        if ((specEntry == null || specContent.isBlank()) && !specExistsInVmOnly) {
            blocking += "File spesifikasi portabel `AGENT_HARNESS.md` belum ditemukan atau masih kosong."
            deductions += 25
        } else if (specExistsInVmOnly) {
            advisories += "`AGENT_HARNESS.md` terdeteksi di VM tetapi isinya belum termuat lokal untuk pemeriksaan bagian."
            deductions += 2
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

        // 2. Security secret scan across ALL non-binary, non-test workspace files (covers .env, .json, .yaml, .toml, .sh, .md, and code)
        files.forEach { (path, file) ->
            if (!TEST_OR_FIXTURE_PATH_RX.containsMatchIn(path) &&
                !BINARY_EXT_RX.containsMatchIn(path) &&
                SECRET_KEY_RX.containsMatchIn(file.content)
            ) {
                blocking += "Terdeteksi pola API key/token hardcoded di `$path` — wajib gunakan environment variable."
                deductions += 30
            }
        }

        // 3. Runtime checks (skip code-only blockers when spec-only workspace)
        if (!isSpecOnly && runtimeFiles.isNotEmpty()) {
            val strippedCodeByPath = runtimeFiles.mapValues { (path, file) ->
                val isPy = path.endsWith(".py", ignoreCase = true)
                stripCommentsAndStrings(file.content, isPython = isPy)
            }
            val commentsOnlyPreservedByPath = runtimeFiles.mapValues { (path, file) ->
                val isPy = path.endsWith(".py", ignoreCase = true)
                stripStringsOnly(file.content, isPython = isPy)
            }
            val combinedStrippedRuntime = strippedCodeByPath.values.joinToString("\n")
            val combinedRawRuntime = runtimeFiles.values.joinToString("\n") { it.content }

            // Loop termination & iteration bound (uses stripped code so comments/strings don't false-positive)
            val hasLoop = LOOP_CONSTRUCT_RX.containsMatchIn(combinedStrippedRuntime)
            val hasBound = LOOP_BOUND_RX.containsMatchIn(combinedRawRuntime)
            val hasStop = STOP_CONDITION_RX.containsMatchIn(combinedRawRuntime)
            if (hasLoop && !hasBound) {
                blocking += "Loop orkestrasi agen terdeteksi tanpa batas iterasi eksplisit (mis. `maxRounds`, `max_rounds`, atau `maxIterations`)."
                deductions += 20
            } else if (!hasBound && !hasStop) {
                advisories += "Pertimbangkan menambahkan batas iterasi (`maxRounds`) dan `stopReason` eksplisit pada loop utama."
                deductions += 5
            }

            // Tool registry & read/write separation
            val hasRegistry = TOOL_REGISTRY_RX.containsMatchIn(combinedRawRuntime)
            val hasRw = RW_CLASSIFICATION_RX.containsMatchIn(combinedRawRuntime)
            val hasSchema = SCHEMA_VALIDATION_RX.containsMatchIn(combinedRawRuntime)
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

            // Error honesty (empty catch / except: pass / except: ... — evaluated on stripped code)
            strippedCodeByPath.forEach { (path, stripped) ->
                if (EMPTY_CATCH_JS_KT_RX.containsMatchIn(stripped) || EMPTY_EXCEPT_PY_RX.containsMatchIn(stripped)) {
                    blocking += "Blok `catch {}` / `except: pass` kosong ditemukan di `$path` — error wajib dilaporkan atau ditangani jujur."
                    deductions += 15
                }
            }

            // Zero-placeholder rule (non-test, non-doc — ignores string literals, catches real comments)
            commentsOnlyPreservedByPath.forEach { (path, codeNoStrings) ->
                if (PLACEHOLDER_COMMENT_RX.containsMatchIn(codeNoStrings)) {
                    blocking += "Placeholder `TODO`/`FIXME`/`...` ditemukan di `$path` — selesaikan implementasi secara utuh."
                    deductions += 15
                }
            }

            // Dry-run / test runner presence + non-trivial content verification when local
            val matchingLocalDryRuns = files.filterKeys { DRY_RUN_PATH_RX.containsMatchIn(it) }
            val hasNonTrivialLocalDryRun = matchingLocalDryRuns.values.any { f ->
                val trimmed = f.content.trim()
                trimmed.length > 24 && trimmed != "{}" && trimmed != "[]"
            }
            val hasVmOnlyDryRun = matchingLocalDryRuns.isEmpty() && vmFileTree.any { DRY_RUN_PATH_RX.containsMatchIn(it) }
            if (!hasNonTrivialLocalDryRun && !hasVmOnlyDryRun) {
                blocking += "Belum ada skrip dry-run atau test harness yang valid (mis. `src/dry-run.ts`, `tests/test_dry_run.py`, atau `*.test.ts` berisi skenario uji)."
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
        } else if (!isSpecOnly && runtimeFiles.isEmpty()) {
            advisories += "File runtime terdeteksi di VM tetapi belum termuat lokal untuk audit mendalam (loop, error honesty, placeholder)."
            deductions += 5
        } else {
            val hasSchemaJson = files.keys.any {
                it.endsWith("schema.json", ignoreCase = true) || it.endsWith("manifest.json", ignoreCase = true)
            } || vmFileTree.any {
                it.endsWith("schema.json", ignoreCase = true) || it.endsWith("manifest.json", ignoreCase = true)
            }
            if (!hasSchemaJson) {
                advisories += "Opsional: tambahkan `harness.schema.json` atau `tools.manifest.json` agar spesifikasi mudah divalidasi otomatis."
            }
            val evalEntry = files.entries.firstOrNull {
                it.key.equals("eval-scenarios.json", ignoreCase = true) ||
                    it.key.endsWith("/eval-scenarios.json", ignoreCase = true)
            }
            evalEntry?.value?.let { evalFile ->
                val validEval = runCatching {
                    val arr = JSONObject(evalFile.content).optJSONArray("scenarios")
                    arr != null && arr.length() > 0
                }.getOrDefault(false)
                if (!validEval) {
                    advisories += "`${evalEntry.key}` belum berisi array `scenarios` JSON valid yang non-kosong."
                }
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

    /**
     * Replaces comments and string literals with whitespace while preserving newlines,
     * keeping line numbers & block structure intact for loop / empty-catch scanning.
     */
    internal fun stripCommentsAndStrings(code: String, isPython: Boolean): String =
        lexSource(code, isPython = isPython, stripComments = true, stripStrings = true)

    /**
     * Replaces string literals with whitespace while preserving comments and newlines,
     * ideal for detecting `// TODO` / `# FIXME` without false-positives on prose inside strings.
     */
    internal fun stripStringsOnly(code: String, isPython: Boolean): String =
        lexSource(code, isPython = isPython, stripComments = false, stripStrings = true)

    private fun lexSource(
        code: String,
        isPython: Boolean,
        stripComments: Boolean,
        stripStrings: Boolean,
    ): String {
        val out = StringBuilder(code.length)
        val n = code.length
        var i = 0
        while (i < n) {
            val c = code[i]
            val next = if (i + 1 < n) code[i + 1] else '\u0000'
            val next2 = if (i + 2 < n) code[i + 2] else '\u0000'

            if (isPython) {
                if (c == '#') {
                    val end = code.indexOf('\n', i).let { if (it == -1) n else it }
                    if (stripComments) out.append(" ".repeat(end - i)) else out.append(code, i, end)
                    i = end
                    continue
                }
                if ((c == '"' || c == '\'') && next == c && next2 == c) {
                    val quote = c
                    var j = i + 3
                    while (j < n) {
                        if (code[j] == '\\' && j + 1 < n) {
                            j += 2
                            continue
                        }
                        if (code[j] == quote && j + 2 < n && code[j + 1] == quote && code[j + 2] == quote) {
                            j += 3
                            break
                        }
                        j++
                    }
                    appendMasked(out, code, i, j, mask = stripStrings)
                    i = j
                    continue
                }
            } else {
                if (c == '/' && next == '/') {
                    val end = code.indexOf('\n', i).let { if (it == -1) n else it }
                    if (stripComments) out.append(" ".repeat(end - i)) else out.append(code, i, end)
                    i = end
                    continue
                }
                if (c == '/' && next == '*') {
                    val close = code.indexOf("*/", i + 2)
                    val end = if (close == -1) n else close + 2
                    appendMasked(out, code, i, end, mask = stripComments)
                    i = end
                    continue
                }
                if (c == '`') {
                    var j = i + 1
                    while (j < n) {
                        if (code[j] == '\\' && j + 1 < n) {
                            j += 2
                            continue
                        }
                        if (code[j] == '`') {
                            j++
                            break
                        }
                        j++
                    }
                    appendMasked(out, code, i, j, mask = stripStrings)
                    i = j
                    continue
                }
            }

            if (c == '"' || c == '\'') {
                val quote = c
                var j = i + 1
                while (j < n) {
                    if (code[j] == '\\' && j + 1 < n) {
                        j += 2
                        continue
                    }
                    if (code[j] == quote) {
                        j++
                        break
                    }
                    if (code[j] == '\n') break
                    j++
                }
                appendMasked(out, code, i, j, mask = stripStrings)
                i = j
                continue
            }

            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun appendMasked(out: StringBuilder, src: String, start: Int, end: Int, mask: Boolean) {
        if (!mask) {
            out.append(src, start, end)
            return
        }
        for (k in start until end) {
            out.append(if (src[k] == '\n') '\n' else ' ')
        }
    }
}
