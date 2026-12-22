package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.VirtualWorkspace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject

data class SelfReviewReport(
    val ok: Boolean,
    val readinessScore: Int,
    val staticVerifyOk: Boolean,
    val missingContractFiles: List<String>,
    val missingApiRoutes: List<String>,
    val missingPackageDeps: List<String>,
    val unwiredModules: List<String>,
    val blockers: List<String>,
    val warnings: List<String>,
    val suggestions: List<String>,
    val summary: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ok", ok)
        .put("readinessScore", readinessScore)
        .put("staticVerifyOk", staticVerifyOk)
        .put("missingContractFiles", JSONArray(missingContractFiles))
        .put("missingApiRoutes", JSONArray(missingApiRoutes))
        .put("missingPackageDeps", JSONArray(missingPackageDeps))
        .put("unwiredModules", JSONArray(unwiredModules))
        .put("blockers", JSONArray(blockers))
        .put("warnings", JSONArray(warnings))
        .put("suggestions", JSONArray(suggestions))
        .put("summary", summary)
}

object WorkspaceSelfReviewEngine {

    private val apiRouteTokenRegex = Regex(
        """(?i)(?:(?:GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)\s+)?(/(?:api|v[1-9]\d*|auth|health|graphql)(?:/[A-Za-z0-9_:${'$'}{}.,-]+)*)"""
    )
    private val codeFileRegex = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE)
    private val moduleFolderRegex = Regex("""^(?:(?:frontend|client|web|app|backend|server|api)/)?(?:src/|app/)?(components|hooks|pages|routes|controllers|services|middleware|utils|lib|context|store)/.+\.(tsx?|jsx?|ts|js|mjs|py)$""", RegexOption.IGNORE_CASE)
    private val frameworkEntryRegex = Regex("""(^|/)(layout|page|loading|error|not-found|route|middleware|__init__|main|server|app)\.(tsx?|jsx?|mjs|py)$""", RegexOption.IGNORE_CASE)
    private val testFileRegex = Regex("""(\.test\.|\.spec\.|/__tests__/|test_[^/]+\.py$|_test\.py$)""", RegexOption.IGNORE_CASE)
    private val prewiredUiKitPaths = setOf(
        "src/components/ui/Button.tsx",
        "src/components/ui/Card.tsx",
        "src/components/ui/Badge.tsx",
        "src/components/ui/Input.tsx",
        "src/components/ui/Textarea.tsx",
        "src/components/ui/Select.tsx",
        "src/components/ui/Switch.tsx",
        "src/components/ui/Skeleton.tsx",
        "src/components/ui/Dialog.tsx",
        "src/components/ui/Tabs.tsx",
        "src/components/ui/TextField.tsx",
        "src/hooks/useTheme.ts",
    )
    private val pythonThirdPartyHintRegex = Regex("""^\s*(?:from|import)\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val pythonStdlibAndLocalSkip = setOf(
        "__future__", "os", "sys", "json", "re", "math", "cmath", "time", "datetime", "calendar", "zoneinfo",
        "pathlib", "typing", "collections", "functools", "itertools", "operator", "asyncio", "logging",
        "uuid", "hashlib", "hmac", "secrets", "base64", "binascii", "quopri", "urllib", "http", "email",
        "mimetypes", "html", "xml", "ipaddress", "socket", "ssl", "select", "selectors", "signal",
        "socketserver", "wsgiref", "xmlrpc", "webbrowser", "subprocess", "threading", "multiprocessing",
        "concurrent", "queue", "sched", "contextvars", "tempfile", "shutil", "glob", "fnmatch", "stat",
        "filecmp", "fileinput", "io", "dataclasses", "enum", "abc", "contextlib", "sqlite3", "csv",
        "random", "string", "stringprep", "textwrap", "difflib", "unicodedata", "codecs", "struct",
        "ctypes", "copy", "copyreg", "pickle", "shelve", "marshal", "dbm", "decimal", "fractions",
        "statistics", "numbers", "array", "bisect", "heapq", "weakref", "types", "pprint", "reprlib",
        "graphlib", "zlib", "gzip", "bz2", "lzma", "zipfile", "tarfile", "configparser", "tomllib",
        "netrc", "plistlib", "argparse", "getopt", "shlex", "getpass", "locale", "gettext", "warnings",
        "inspect", "traceback", "linecache", "gc", "dis", "ast", "token", "tokenize", "importlib",
        "pkgutil", "modulefinder", "runpy", "sysconfig", "platform", "errno", "atexit", "builtins",
        "faulthandler", "timeit", "trace", "tracemalloc", "cProfile", "profile", "pstats", "pdb",
        "doctest", "unittest", "pytest", "venv", "zipapp", "zipimport",
        "app", "src", "routes", "models", "services", "utils", "config", "db", "core", "api",
    )
    private val pythonImportToPypiNames = mapOf(
        "dotenv" to setOf("python_dotenv"),
        "jwt" to setOf("pyjwt", "python_jose"),
        "jose" to setOf("python_jose"),
        "yaml" to setOf("pyyaml"),
        "pil" to setOf("pillow"),
        "psycopg2" to setOf("psycopg2", "psycopg2_binary"),
        "psycopg" to setOf("psycopg", "psycopg_binary"),
        "bs4" to setOf("beautifulsoup4"),
        "sklearn" to setOf("scikit_learn"),
        "skimage" to setOf("scikit_image"),
        "cv2" to setOf("opencv_python", "opencv_python_headless", "opencv_contrib_python"),
        "multipart" to setOf("python_multipart"),
        "dateutil" to setOf("python_dateutil"),
        "slugify" to setOf("python_slugify"),
        "magic" to setOf("python_magic", "python_magic_bin"),
        "docx" to setOf("python_docx"),
        "pptx" to setOf("python_pptx"),
        "fitz" to setOf("pymupdf"),
        "crypto" to setOf("pycryptodome", "pycryptodomex"),
        "nacl" to setOf("pynacl"),
        "decouple" to setOf("python_decouple"),
        "attr" to setOf("attrs"),
        "websocket" to setOf("websocket_client"),
        "dns" to setOf("dnspython"),
        "git" to setOf("gitpython"),
        "github" to setOf("pygithub"),
        "telegram" to setOf("python_telegram_bot"),
        "discord" to setOf("discord_py"),
        "bson" to setOf("pymongo"),
        "gridfs" to setOf("pymongo"),
        "serial" to setOf("pyserial"),
        "mysqldb" to setOf("mysqlclient"),
        "starlette" to setOf("fastapi", "starlette"),
        "werkzeug" to setOf("flask", "werkzeug"),
        "jinja2" to setOf("fastapi", "flask", "jinja2"),
        "email_validator" to setOf("email_validator", "pydantic"),
        "pkg_resources" to setOf("setuptools"),
    )

    fun analyze(
        ws: VirtualWorkspace,
        vmBuildPassed: Boolean = false,
        allowGradients: Boolean = true,
        forbidGradients: Boolean = false,
        precomputedStaticVerify: Pair<Boolean, Map<String, Any>>? = null,
    ): SelfReviewReport {
        val files = ws.files
        if (files.isEmpty()) {
            return SelfReviewReport(
                ok = false,
                readinessScore = 0,
                staticVerifyOk = false,
                missingContractFiles = emptyList(),
                missingApiRoutes = emptyList(),
                missingPackageDeps = emptyList(),
                unwiredModules = emptyList(),
                blockers = listOf("Workspace masih kosong (belum ada file)."),
                warnings = emptyList(),
                suggestions = emptyList(),
                summary = "Self-review gagal: workspace kosong (skor 0/100)",
            )
        }

        var score = 100
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val suggestions = mutableListOf<String>()

        // 1. Static verifier check
        val (rawStaticOk, staticMap) = precomputedStaticVerify ?: WorkspaceToolHelpers.verifyWorkspaceProject(
            files = files,
            extraKnownPaths = ws.vmFileTree,
            allowGradients = allowGradients,
            forbidGradients = forbidGradients,
        )
        val rawStaticIssues = (staticMap["issues"] as? List<*>)?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }.orEmpty()
        val rawStaticWarnings = (staticMap["warnings"] as? List<*>)?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }.orEmpty()
        val staticIssues = mutableListOf<String>()
        val downgradedStaticWarnings = mutableListOf<String>()
        rawStaticIssues.forEach { msg ->
            val isSoftImportMiss = msg.contains("yang tidak ada di workspace.", ignoreCase = true)
            if (vmBuildPassed && isSoftImportMiss) {
                downgradedStaticWarnings.add("$msg (terverifikasi lolos compiler VM)")
            } else {
                staticIssues.add(msg)
            }
        }
        val staticOk = rawStaticOk || staticIssues.isEmpty()
        if (staticIssues.isNotEmpty()) {
            blockers.addAll(staticIssues)
            score -= minOf(50, staticIssues.size * 22)
        }
        val combinedStaticWarnings = rawStaticWarnings + downgradedStaticWarnings
        if (combinedStaticWarnings.isNotEmpty()) {
            warnings.addAll(combinedStaticWarnings)
            score -= minOf(15, combinedStaticWarnings.size * 4)
        }

        val allKnownPaths = (files.keys + ws.vmFileTree)
            .map { WorkspaceEngine.normalizeWorkspacePath(it) }
            .filter { it.isNotBlank() }
            .toSet()

        // 2. EmergentPlan.filesContract completeness
        val missingContractFiles = mutableListOf<String>()
        ws.plan?.filesContract.orEmpty().forEach { rawContractPath ->
            val norm = WorkspaceEngine.normalizeWorkspacePath(rawContractPath)
            if (norm.isNotBlank() && norm !in allKnownPaths) {
                missingContractFiles.add(norm)
            }
        }
        if (missingContractFiles.isNotEmpty()) {
            blockers.add("File kontrak plan belum dibuat: ${missingContractFiles.joinToString(", ")}")
            score -= minOf(35, missingContractFiles.size * 15)
        }

        // 3. EmergentPlan.apiContract endpoint presence
        val missingApiRoutes = mutableListOf<String>()
        val hasUncachedVmFiles = ws.vmTotalFiles > files.size
        var hasBlockingApiRoutes = false
        val apiContractText = ws.plan?.apiContract.orEmpty()
        if (apiContractText.isNotBlank()) {
            val expectedRoutes = linkedSetOf<String>()
            apiRouteTokenRegex.findAll(apiContractText).forEach { m ->
                val rawRoute = m.groupValues[1].trim().trimEnd(',', '.', ';', ')', '`', '"', '\'')
                if (rawRoute.length >= 4) expectedRoutes.add(rawRoute)
            }
            val codeCorpus = files.entries
                .filter { (p, _) -> codeFileRegex.containsMatchIn(p) || p.endsWith(".py", true) || p.endsWith(".go", true) }
                .joinToString("\n") { (p, wf) ->
                    stripCodeCommentsForContractScan(wf.content, isPython = p.endsWith(".py", true))
                }
            expectedRoutes.forEach { route ->
                val requiredTokens = routeTokensForLookup(route)
                if (requiredTokens.isEmpty()) return@forEach
                val directMatch = requiredTokens.all { tok -> containsRouteTokenWithBoundary(codeCorpus, tok) }
                val splitRouterMatch = if (!directMatch) {
                    val stemParts = requiredTokens.first().split('/').filter { it.isNotBlank() }
                    if (stemParts.size >= 2) {
                        val prefix = "/" + stemParts.dropLast(1).joinToString("/")
                        val leaf = "/" + stemParts.last()
                        val rootPrefix = "/" + stemParts.first()
                        val tail = "/" + stemParts.drop(1).joinToString("/")
                        val mountedMatch = (containsRouteTokenWithBoundary(codeCorpus, prefix) && containsRouteTokenWithBoundary(codeCorpus, leaf)) ||
                            (containsRouteTokenWithBoundary(codeCorpus, rootPrefix) && containsRouteTokenWithBoundary(codeCorpus, tail))
                        mountedMatch && requiredTokens.drop(1).all { tok -> containsRouteTokenWithBoundary(codeCorpus, tok) }
                    } else {
                        false
                    }
                } else {
                    false
                }
                if (!directMatch && !splitRouterMatch) {
                    missingApiRoutes.add(route)
                }
            }
            if (missingApiRoutes.isNotEmpty()) {
                if (hasUncachedVmFiles) {
                    warnings.add("Endpoint pada apiContract belum terlihat di file lokal (sebagian file repo masih di VM): ${missingApiRoutes.joinToString(", ")}")
                    score -= minOf(10, missingApiRoutes.size * 3)
                } else {
                    hasBlockingApiRoutes = true
                    blockers.add("Endpoint pada apiContract belum ditemukan di kode: ${missingApiRoutes.joinToString(", ")}")
                    score -= minOf(25, missingApiRoutes.size * 12)
                }
            }
        }

        // 4. package.json / requirements.txt dependency coverage (multi-folder/monorepo aware) & import graph
        val nodeDepsByRoot = linkedMapOf<String, Set<String>>()
        val allDeclaredNodeDeps = mutableSetOf<String>()
        files.entries
            .filter { (p, _) -> p == "package.json" || (p.endsWith("/package.json") && p.count { it == '/' } == 1) }
            .forEach { (pkgPath, wf) ->
                val root = if (pkgPath == "package.json") "." else pkgPath.substringBefore('/')
                val deps = mutableSetOf<String>()
                runCatching {
                    val pkgObj = Json.parseToJsonElement(wf.content) as? JsonObject
                    listOf("dependencies", "devDependencies", "peerDependencies").forEach { sec ->
                        (pkgObj?.get(sec) as? JsonObject)?.keys?.forEach { dep ->
                            deps.add(dep)
                            allDeclaredNodeDeps.add(dep)
                        }
                    }
                }
                nodeDepsByRoot[root] = deps
            }
        val hasAnyPkgJson = nodeDepsByRoot.isNotEmpty() || allKnownPaths.any { it == "package.json" || (it.endsWith("/package.json") && it.count { ch -> ch == '/' } == 1) }

        val pyDepsByRoot = linkedMapOf<String, Set<String>>()
        files.entries
            .filter { (p, _) -> p == "requirements.txt" || (p.endsWith("/requirements.txt") && p.count { it == '/' } == 1) }
            .forEach { (reqPath, wf) ->
                val root = if (reqPath == "requirements.txt") "." else reqPath.substringBefore('/')
                val deps = mutableSetOf<String>()
                wf.content.lineSequence().forEach { ln ->
                    val clean = ln.substringBefore('#').trim()
                    if (clean.isNotEmpty() && !clean.startsWith("-")) {
                        val pkgName = clean.split(Regex("[=<>!~\\[;]"), limit = 2).first().trim().lowercase().replace('-', '_')
                        if (pkgName.isNotEmpty()) deps.add(pkgName)
                    }
                }
                pyDepsByRoot[root] = deps
            }

        val missingDepsSet = linkedSetOf<String>()
        val incomingEdges = HashMap<String, Int>()
        val uiWithNetworkOrForm = mutableListOf<Pair<String, String>>()
        val tsAliases = WorkspaceToolHelpers.extractTsConfigPathAliases(files)

        fun resolveNodeDepsForFile(filePath: String): Set<String>? {
            val topDir = if ('/' in filePath) filePath.substringBefore('/') else "."
            return nodeDepsByRoot[topDir] ?: nodeDepsByRoot["."]
        }

        fun resolvePyDepsForFile(filePath: String): Set<String>? {
            val topDir = if ('/' in filePath) filePath.substringBefore('/') else "."
            return pyDepsByRoot[topDir] ?: pyDepsByRoot["."]
        }

        for ((path, wf) in files) {
            if (WorkspaceToolHelpers.isBinaryDataUriAsset(path, wf.content)) continue
            val isTest = testFileRegex.containsMatchIn(path)
            if (path.endsWith(".py", true)) {
                val pyCommentFree = stripCodeCommentsForContractScan(wf.content, isPython = true)
                val pyTopDir = if ('/' in path) path.substringBefore('/') else null
                val pyBaseDirs = allKnownPaths.filter { it.endsWith(".py", true) }
                    .flatMap { p ->
                        val rel = if (pyTopDir != null && p.startsWith("$pyTopDir/")) p.removePrefix("$pyTopDir/") else p
                        listOf(
                            p.substringBefore('/').removeSuffix(".py").lowercase(),
                            rel.substringBefore('/').removeSuffix(".py").lowercase(),
                        )
                    }.toSet()
                val declaredPyForFile = resolvePyDepsForFile(path)
                pyCommentFree.lineSequence().forEach { ln ->
                    val pm = pythonThirdPartyHintRegex.find(ln) ?: return@forEach
                    val mod = pm.groupValues[1].trim()
                    val modNorm = mod.lowercase()
                    val isDeclaredPy = declaredPyForFile != null && (
                        modNorm in declaredPyForFile ||
                            pythonImportToPypiNames[modNorm].orEmpty().any { it in declaredPyForFile }
                        )
                    if (declaredPyForFile != null && !isTest && modNorm !in pythonStdlibAndLocalSkip && modNorm !in pyBaseDirs && !isDeclaredPy) {
                        missingDepsSet.add(mod)
                    }
                    allKnownPaths.filter { it.endsWith(".py", true) && it != path && it.contains(mod, ignoreCase = true) }.forEach { target ->
                        incomingEdges[target] = (incomingEdges[target] ?: 0) + 1
                    }
                }
                continue
            }
            if (!codeFileRegex.containsMatchIn(path)) continue
            val commentFreeCode = stripCodeCommentsForContractScan(wf.content, isPython = false)
            if (path.endsWith(".tsx", true) || path.endsWith(".jsx", true)) {
                uiWithNetworkOrForm.add(path to commentFreeCode)
            }

            val declaredForFile = resolveNodeDepsForFile(path)
            WorkspaceToolHelpers.importSpecifierRegex.findAll(commentFreeCode).forEach { m ->
                val spec = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }.trim()
                if (spec.isBlank()) return@forEach
                if (WorkspaceToolHelpers.isLocalOrAliasedImportSpecifier(spec, tsAliases)) {
                    val resolved = WorkspaceToolHelpers.resolveWorkspaceImportPath(path, spec, allKnownPaths, tsAliases)
                    if (resolved != null && resolved != path) {
                        incomingEdges[resolved] = (incomingEdges[resolved] ?: 0) + 1
                    }
                } else if (!spec.startsWith("http://") && !spec.startsWith("https://") && !spec.startsWith("node:")) {
                    val baseUrlResolved = if (tsAliases.baseUrl != null) {
                        WorkspaceToolHelpers.resolveWorkspaceImportPath(path, spec, allKnownPaths, tsAliases)
                    } else {
                        null
                    }
                    if (baseUrlResolved != null) {
                        if (baseUrlResolved != path) {
                            incomingEdges[baseUrlResolved] = (incomingEdges[baseUrlResolved] ?: 0) + 1
                        }
                    } else if (hasAnyPkgJson && declaredForFile != null) {
                        val pkg = WorkspaceToolHelpers.extractPackageName(spec)
                        if (pkg.isNotBlank() && pkg !in WorkspaceToolHelpers.nodeBuiltinModules && pkg !in declaredForFile) {
                            if (!isTest) missingDepsSet.add(pkg)
                        }
                    }
                }
            }
        }

        val missingPackageDeps = missingDepsSet.sorted()
        val hasBlockingMissingDeps = missingPackageDeps.isNotEmpty() && !vmBuildPassed
        if (missingPackageDeps.isNotEmpty()) {
            if (vmBuildPassed) {
                warnings.add("Paket diimpor tetapi belum terdaftar eksplisit di package.json/requirements.txt (terverifikasi lolos compiler VM): ${missingPackageDeps.joinToString(", ")}")
                score -= minOf(10, missingPackageDeps.size * 3)
            } else {
                blockers.add("Paket diimpor tetapi belum terdaftar di package.json/requirements.txt: ${missingPackageDeps.joinToString(", ")}")
                score -= minOf(30, missingPackageDeps.size * 15)
            }
        }

        // 5. Unwired / orphan module detection under modular folders
        val isNextJs = "next" in allDeclaredNodeDeps
        val unwiredModules = files.keys
            .filter { p ->
                moduleFolderRegex.containsMatchIn(p) &&
                    p !in prewiredUiKitPaths &&
                    !(isNextJs && (p.startsWith("src/pages/", ignoreCase = true) || p.startsWith("src/app/", ignoreCase = true) || p.startsWith("app/", ignoreCase = true))) &&
                    !(isNextJs && frameworkEntryRegex.containsMatchIn(p)) &&
                    !testFileRegex.containsMatchIn(p) &&
                    !p.endsWith(".d.ts", ignoreCase = true) &&
                    (incomingEdges[p] ?: 0) == 0
            }
            .sorted()
        if (unwiredModules.isNotEmpty()) {
            warnings.add("Modul belum di-import oleh file lain (potensi orphan): ${unwiredModules.joinToString(", ")}")
            score -= minOf(24, unwiredModules.size * 6)
        }

        // 6. Interactive UI network/form/A11y/perf hygiene
        if (uiWithNetworkOrForm.isNotEmpty()) {
            val allUiText = uiWithNetworkOrForm.joinToString("\n") { it.second }
            val usesNetwork = Regex("""\bfetch\s*\(|axios\.""").containsMatchIn(allUiText)
            if (usesNetwork) {
                val hasErrorHandling = Regex("""\bcatch\s*\(|error|Error|isError|onError""").containsMatchIn(allUiText)
                val hasLoadingState = Regex("""loading|isLoading|pending|isPending|Submitting""", RegexOption.IGNORE_CASE).containsMatchIn(allUiText)
                if (!hasErrorHandling) {
                    suggestions.add("UI melakukan panggilan fetch/API tetapi belum terlihat penanganan error/catch yang jelas.")
                    score -= 4
                }
                if (!hasLoadingState) {
                    suggestions.add("UI melakukan panggilan fetch/API — pertimbangkan indikator status loading/pending untuk UX.")
                    score -= 3
                }
            }
            val pageCount = files.keys.count { Regex("""(?:^|/)(pages|views)/.+\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            if (pageCount >= 4 && !allUiText.contains("React.lazy") && !allUiText.contains("lazy(")) {
                suggestions.add("Aplikasi memiliki $pageCount halaman terpisah tanpa `React.lazy()` — pertimbangkan route code-splitting untuk FCP/LCP lebih cepat.")
                score -= 2
            }
            val hasFormOrDialog = Regex("""<(?:form|input|textarea|select)\b""", RegexOption.IGNORE_CASE).containsMatchIn(allUiText)
            if (hasFormOrDialog) {
                val hasLabelHint = Regex("""<label\b|aria-label|htmlFor=""", RegexOption.IGNORE_CASE).containsMatchIn(allUiText)
                if (!hasLabelHint) {
                    suggestions.add("Komponen form/input sebaiknya terhubung dengan `<label>` atau `aria-label` untuk aksesibilitas.")
                    score -= 2
                }
            }
            val rawSelectCount = Regex("""<select\b""", RegexOption.IGNORE_CASE).findAll(allUiText).count()
            val hasCustomListboxUi = Regex("""role\s*=\s*["']listbox["']|aria-haspopup\s*=\s*["']listbox["']""", RegexOption.IGNORE_CASE).containsMatchIn(allUiText)
            if (rawSelectCount > 0 && !hasCustomListboxUi) {
                suggestions.add("Terdeteksi $rawSelectCount elemen `<select>` HTML native tanpa custom listbox — ganti dengan custom popover dropdown (`role=\"listbox\"`) agar UI modern & interaktif.")
                score -= 2
            }
            if (Regex("""\bwindow\.(?:alert|confirm|prompt)\s*\(""").containsMatchIn(allUiText)) {
                suggestions.add("Hindari `window.alert`/`confirm`/`prompt` bawaan browser — gunakan modal/toast UI non-blocking kustom.")
                score -= 2
            }
            val transitionAllCount = Regex("""\btransition-all\b""").findAll(allUiText).count()
            if (transitionAllCount >= 3) {
                suggestions.add("Gunakan `transition-transform` / `transition-opacity` / `transition-colors` (GPU-friendly) alih-alih `transition-all` ($transitionAllCount×) untuk menjaga animasi 60fps tanpa lag.")
                score -= 1
            }
            val backdropBlurCount = Regex("""\bbackdrop-blur(?:-[a-z0-9\[\]]+)?\b""").findAll(allUiText).count()
            if (backdropBlurCount >= 8) {
                suggestions.add("Pemakaian `backdrop-blur` berulang ($backdropBlurCount×) berisiko membebani FPS scroll — batasi pada header, popover, atau modal saja.")
                score -= 1
            }
            val hasStickyInUi = Regex("""\bsticky\b|position\s*:\s*sticky\b""", RegexOption.IGNORE_CASE).containsMatchIn(allUiText)
            val hasOverflowXHiddenInUi = Regex("""\boverflow-x-hidden\b|overflow-x\s*:\s*hidden\b""", RegexOption.IGNORE_CASE).containsMatchIn(allUiText)
            if (hasStickyInUi && hasOverflowXHiddenInUi) {
                suggestions.add("Terdeteksi `overflow-x-hidden` bersama elemen `sticky` — ganti ke `overflow-x-clip` (`overflow-x: clip`) agar `position: sticky` tetap bekerja.")
                score -= 2
            }
            val unstyledImgCount = Regex("""<img\b([^>]*?)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .findAll(allUiText)
                .count { m ->
                    val attrs = m.groupValues[1]
                    val hasBoxSizing = Regex("""\b(?:aspect-|w-\d|w-\[|h-\d|h-\[|width\s*=|height\s*=)""", RegexOption.IGNORE_CASE).containsMatchIn(attrs)
                    val hasObjectFit = Regex("""\b(?:object-cover|object-contain|object-scale-down|object-fit)\b""", RegexOption.IGNORE_CASE).containsMatchIn(attrs)
                    hasBoxSizing && !hasObjectFit
                }
            if (unstyledImgCount > 0) {
                suggestions.add("Terdeteksi $unstyledImgCount `<img>` berukuran tetap tanpa `object-cover`/`object-contain` — tambahkan `object-cover` agar gambar tidak gepeng/terdistorsi.")
                score -= 2
            }
            val contractRequiresRaster = Regex(
                """visualAssetStyle\s*[:=]\s*["']?raster\b""",
                RegexOption.IGNORE_CASE,
            ).containsMatchIn(ws.plan?.designContract.orEmpty())
            val isRemotionProj = com.adamstudio.workspace.data.remote.hasRemotionProjectManifest(
                files = files,
                vmFileTree = ws.vmFileTree,
            )
            if (contractRequiresRaster && !isRemotionProj) {
                val hasRasterFiles = allKnownPaths.any { p ->
                    val ext = p.substringAfterLast('.', "").lowercase()
                    ext in setOf("webp", "png", "jpg", "jpeg") && !p.contains("favicon", ignoreCase = true)
                }
                val largeInlineSvgCount = Regex("""<svg\b([^>]*)>.*?</svg>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .findAll(allUiText)
                    .count { svgMatch ->
                        val openAttrs = svgMatch.groupValues[1]
                        val viewBoxDims = Regex("""viewBox\s*=\s*["']\s*[-0-9.]+\s+[-0-9.]+\s+([0-9.]+)\s+([0-9.]+)\s*["']""", RegexOption.IGNORE_CASE)
                            .find(openAttrs)
                            ?.let { maxOf(it.groupValues[1].toFloatOrNull() ?: 0f, it.groupValues[2].toFloatOrNull() ?: 0f) }
                        val explicitSize = Regex("""\b(?:width|height)\s*=\s*["'{]?\s*([0-9]+)""", RegexOption.IGNORE_CASE)
                            .findAll(openAttrs)
                            .mapNotNull { it.groupValues[1].toFloatOrNull() }
                            .maxOrNull()
                        val isTinyIcon = (explicitSize != null && explicitSize <= 48f) ||
                            (viewBoxDims != null && viewBoxDims < 80f && explicitSize == null) ||
                            Regex("""\b(?:w|h|size)-(?:[1-9]|1[0-2])\b""").containsMatchIn(openAttrs)
                        if (isTinyIcon) return@count false
                        val svgBlock = svgMatch.value
                        val shapeCount = Regex("""<(?:path|circle|ellipse|rect|polygon)\b""", RegexOption.IGNORE_CASE)
                            .findAll(svgBlock)
                            .count()
                        shapeCount >= 5
                    }
                if (!hasRasterFiles || largeInlineSvgCount > 0) {
                    warnings.add(
                        "Kontrak desain memilih `visualAssetStyle: raster` (Gambar Asli / Foto AI), namun terdeteksi " +
                            (if (!hasRasterFiles) "belum ada file gambar raster (.webp/.png/.jpg)" else "$largeInlineSvgCount ilustrasi `<svg>` multi-bentuk besar") +
                            " — panggil `generate_web_asset(format=\"raster\")` dan tampilkan via `<img src=\"/assets/...\" />`.",
                    )
                    score -= 4
                }
            }
        }

        val cssFiles = files.entries.filter { (p, _) -> p.endsWith(".css", true) || p.endsWith(".scss", true) }
        if (cssFiles.isNotEmpty() && uiWithNetworkOrForm.isNotEmpty()) {
            val cssCorpus = cssFiles.joinToString("\n") { it.value.content }
            if (!cssCorpus.contains("scrollbar-width", ignoreCase = true) && !cssCorpus.contains("-webkit-scrollbar", ignoreCase = true)) {
                suggestions.add("Tambahkan aturan custom thin scrollbar (`scrollbar-width: thin` & `::-webkit-scrollbar`) di CSS agar panel scroll tampil rapi dan menyatu dengan tema.")
                score -= 2
            }
            if (WorkspaceToolHelpers.hasLayoutKeyframeInCss(cssCorpus)) {
                suggestions.add("Terdeteksi `@keyframes` yang menganimasikan properti layout (`width`/`height`/`top`/`left`/`margin`) — ganti ke `transform` & `opacity` agar animasi tetap 60fps tanpa layout thrashing.")
                score -= 2
            }
            val allUiCorpus = uiWithNetworkOrForm.joinToString("\n") { it.second }
            if (Regex("""\bsticky\b|position\s*:\s*sticky\b""", RegexOption.IGNORE_CASE).containsMatchIn(allUiCorpus) &&
                Regex("""overflow-x\s*:\s*hidden\b""", RegexOption.IGNORE_CASE).containsMatchIn(cssCorpus)
            ) {
                suggestions.add("CSS memakai `overflow-x: hidden` bersama komponen `sticky` — ganti ke `overflow-x: clip` agar `position: sticky` berfungsi.")
                score -= 2
            }
            if (forbidGradients || !allowGradients) {
                val gradientHits = WorkspaceToolHelpers.uiGradientUsageRegex.findAll(allUiCorpus).count() +
                    WorkspaceToolHelpers.uiGradientUsageRegex.findAll(cssCorpus).count()
                if (gradientHits > 0) {
                    suggestions.add("Terdeteksi $gradientHits penggunaan warna gradasi/gradient — gunakan palet warna solid sesuai permintaan user.")
                    score -= 3
                }
            } else {
                val garishHits = WorkspaceToolHelpers.countGarishMultiStopGradients(allUiCorpus) +
                    WorkspaceToolHelpers.countGarishMultiStopGradients(cssCorpus)
                if (garishHits > 0) {
                    suggestions.add("Terdeteksi $garishHits gradasi multi-stop (>=3 warna / via-*) yang terlalu ramai — ringkas ke gradien 2 warna yang elegan dan harmonis di light & dark mode.")
                    score -= 3
                }
            }
        }

        // 7. Web head craft hygiene: favicon & Open Graph metadata (non-blocking warnings)
        files["index.html"]?.content?.let { htmlContent ->
            val isFullHtmlDoc = Regex("""<(?:!doctype|html|head)\b""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)
            if (isFullHtmlDoc) {
                val hasIconLink = Regex("""<link\b[^>]*\brel\s*=\s*["'][^"']*\bicon\b[^"']*["']""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)
                val hasFaviconAsset = allKnownPaths.any { p ->
                    p.equals("public/favicon.svg", ignoreCase = true) ||
                        p.equals("favicon.svg", ignoreCase = true) ||
                        p.equals("public/favicon.ico", ignoreCase = true) ||
                        p.equals("favicon.ico", ignoreCase = true) ||
                        p.equals("public/favicon.png", ignoreCase = true)
                }
                if (!hasIconLink && !hasFaviconAsset) {
                    warnings.add("index.html belum memiliki favicon (`<link rel=\"icon\">` / `public/favicon.svg`) — tambahkan ikon tab browser agar terasa siap rilis.")
                    score -= 1
                }
                val hasOgTitle = Regex("""<meta\b[^>]*\bproperty\s*=\s*["']og:title["']""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)
                val hasTwitterCard = Regex("""<meta\b[^>]*\bname\s*=\s*["']twitter:card["']""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)
                if (!hasOgTitle && !hasTwitterCard) {
                    warnings.add("index.html belum menyertakan metadata Open Graph / Twitter Card (`og:title`, `og:description`, `twitter:card`) untuk preview link modern.")
                    score -= 1
                }
            }
        }

        val clampedScore = score.coerceIn(0, 100)
        val ok = staticOk && missingContractFiles.isEmpty() && !hasBlockingApiRoutes && !hasBlockingMissingDeps && blockers.isEmpty()
        val summary = if (ok) {
            if (unwiredModules.isEmpty()) {
                "Self-review lolos sempurna (skor $clampedScore/100)"
            } else {
                "Self-review lolos dengan ${unwiredModules.size} modul orphan (skor $clampedScore/100)"
            }
        } else {
            "Self-review menemukan ${blockers.size} blocker (skor $clampedScore/100)"
        }

        return SelfReviewReport(
            ok = ok,
            readinessScore = clampedScore,
            staticVerifyOk = staticOk,
            missingContractFiles = missingContractFiles,
            missingApiRoutes = missingApiRoutes,
            missingPackageDeps = missingPackageDeps,
            unwiredModules = unwiredModules,
            blockers = blockers,
            warnings = warnings,
            suggestions = suggestions,
            summary = summary,
        )
    }

    private fun routeTokensForLookup(rawRoute: String): List<String> {
        val segments = rawRoute.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return emptyList()
        val staticPrefix = segments.takeWhile { seg ->
            !seg.startsWith(":") && !seg.startsWith("{") && !seg.startsWith("$")
        }
        val stem = "/" + (if (staticPrefix.isNotEmpty()) staticPrefix else segments.take(2)).joinToString("/")
        val tailSegments = segments.drop(staticPrefix.size)
            .filter { seg -> !seg.startsWith(":") && !seg.startsWith("{") && !seg.startsWith("$") && seg.length >= 2 }
        return listOf(stem) + tailSegments
    }

    internal fun containsRouteTokenWithBoundary(corpus: String, token: String): Boolean {
        if (corpus.isBlank() || token.isBlank()) return false
        var startIdx = 0
        while (startIdx <= corpus.length - token.length) {
            val hitIdx = corpus.indexOf(token, startIndex = startIdx, ignoreCase = true)
            if (hitIdx < 0) return false
            val afterIdx = hitIdx + token.length
            val nextChar = corpus.getOrNull(afterIdx)
            val trailingBoundaryOk = nextChar == null || (!nextChar.isLetterOrDigit() && nextChar != '_' && nextChar != '-')
            if (trailingBoundaryOk) return true
            startIdx = hitIdx + 1
        }
        return false
    }

    internal fun stripCodeCommentsForContractScan(source: String, isPython: Boolean = false): String =
        WorkspaceToolHelpers.stripCodeCommentsPreservingLines(source, isPython = isPython)
}
