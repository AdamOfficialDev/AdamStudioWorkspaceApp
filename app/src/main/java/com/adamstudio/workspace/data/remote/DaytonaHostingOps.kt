package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder

internal enum class WorkspaceRuntimeTopology {
    STATIC,
    VITE_SPA,
    FULLSTACK_VITE_EXPRESS,
    MULTI_FOLDER_FULLSTACK,
    NEXTJS,
    ASTRO,
    NODE_API,
    PYTHON_FASTAPI,
}

internal data class DetectedTopologySpec(
    val topology: WorkspaceRuntimeTopology,
    val frontendDir: String = ".",
    val backendDir: String? = null,
    val backendEntry: String? = null,
    val isPolyglotPythonBackend: Boolean = false,
    val hasFrontend: Boolean = true,
    val hasBackend: Boolean = false,
    val summary: String,
)

internal fun detectWorkspaceTopology(files: List<Pair<String, String>>): DetectedTopologySpec {
    val normFiles = files.map { it.first.replace('\\', '/').trimStart('/') to it.second }
    val fileMap = normFiles.toMap()
    val paths = normFiles.map { it.first }

    val rootPkg = fileMap["package.json"].orEmpty()
    val rootReq = fileMap["requirements.txt"].orEmpty()

    val feDir = listOf("frontend", "client", "web").firstOrNull { dir ->
        paths.any { it == "$dir/package.json" || it == "$dir/index.html" }
    }
    val beDir = listOf("backend", "server", "api").firstOrNull { dir ->
        paths.any {
            it == "$dir/package.json" ||
                it == "$dir/requirements.txt" ||
                it == "$dir/main.py" ||
                it == "$dir/app/main.py"
        }
    }
    val hasRootFrontend = hasViteToolchainReference(rootPkg) || "index.html" in paths
    val effectiveFeDir = feDir ?: if (beDir != null && hasRootFrontend && !hasPackageDependency(rootPkg, "next") && !hasPackageDependency(rootPkg, "astro")) "." else null

    if (effectiveFeDir != null && beDir != null) {
        val bePkg = fileMap["$beDir/package.json"].orEmpty()
        val beReq = fileMap["$beDir/requirements.txt"].orEmpty()
        val isPyBe = beReq.isNotBlank() ||
            paths.any { it == "$beDir/main.py" || it == "$beDir/app/main.py" } ||
            (bePkg.isBlank() && paths.any { it.startsWith("$beDir/") && it.endsWith(".py", ignoreCase = true) })
        val beEntry = detectBackendEntry(paths, beDir, bePkg, isPyBe, fileMap)
        val feLabel = if (effectiveFeDir == ".") "root" else effectiveFeDir
        val label = if (isPyBe) "Multi-folder ($feLabel Vite + $beDir Python/FastAPI)" else "Multi-folder ($feLabel + $beDir Node)"
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK,
            frontendDir = effectiveFeDir,
            backendDir = beDir,
            backendEntry = beEntry,
            isPolyglotPythonBackend = isPyBe,
            hasFrontend = true,
            hasBackend = true,
            summary = label,
        )
    }

    if (feDir != null && beDir == null) {
        val fePkg = fileMap["$feDir/package.json"].orEmpty()
        val rootBeEntry = detectBackendEntry(paths, ".", rootPkg, isPython = false, fileMap = fileMap)
        val hasDedicatedBackendFolder = paths.any { it.startsWith("server/") || it.startsWith("backend/") }
        if (rootBeEntry != null && (hasNodeServerDependency(rootPkg) || hasDedicatedBackendFolder)) {
            return DetectedTopologySpec(
                topology = WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK,
                frontendDir = feDir,
                backendDir = ".",
                backendEntry = rootBeEntry,
                isPolyglotPythonBackend = false,
                hasFrontend = true,
                hasBackend = true,
                summary = "Multi-folder ($feDir + root Node API)",
            )
        }
        if ("index.html" !in paths && !hasViteToolchainReference(rootPkg) && hasViteToolchainReference(fePkg)) {
            return DetectedTopologySpec(
                topology = WorkspaceRuntimeTopology.VITE_SPA,
                frontendDir = feDir,
                hasFrontend = true,
                hasBackend = false,
                summary = "Vite React/SPA ($feDir)",
            )
        }
    }

    val isPyRoot = rootPkg.isBlank() && (rootReq.isNotBlank() || paths.any { it.endsWith(".py", ignoreCase = true) })
    if (isPyRoot) {
        val entry = if ("app/main.py" in paths) "app.main:app" else "main:app"
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.PYTHON_FASTAPI,
            frontendDir = ".",
            backendDir = ".",
            backendEntry = entry,
            isPolyglotPythonBackend = true,
            hasFrontend = false,
            hasBackend = true,
            summary = "Python FastAPI ($entry)",
        )
    }

    if (rootPkg.contains("\"next\"")) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.NEXTJS,
            frontendDir = ".",
            hasFrontend = true,
            hasBackend = paths.any { it.startsWith("app/api/") || it.startsWith("pages/api/") || it.startsWith("src/app/api/") },
            summary = "Next.js Fullstack",
        )
    }

    if (rootPkg.contains("\"astro\"")) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.ASTRO,
            frontendDir = ".",
            hasFrontend = true,
            hasBackend = rootPkg.contains("\"@astrojs/node\""),
            summary = "Astro App",
        )
    }

    val hasNodeServerDep = hasNodeServerDependency(rootPkg)
    val rootBeEntry = detectBackendEntry(paths, ".", rootPkg, isPython = false, fileMap = fileMap)
    val hasDedicatedServerDir = paths.any { it.startsWith("server/") || it.startsWith("backend/") }
    val hasVite = hasViteToolchainReference(rootPkg)
    val hasConcurrentlyFullstack = rootPkg.contains("concurrently") && hasPackageScript(rootPkg, "dev")

    if (hasVite && (hasConcurrentlyFullstack || (rootBeEntry != null && (hasNodeServerDep || hasDedicatedServerDir || rootBeEntry.startsWith("server/") || rootBeEntry.contains("server"))))) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
            frontendDir = ".",
            backendDir = ".",
            backendEntry = rootBeEntry,
            hasFrontend = true,
            hasBackend = true,
            summary = "Fullstack Vite + Node API",
        )
    }

    if (!hasVite && (hasNodeServerDep || (rootPkg.isNotBlank() && rootBeEntry != null && !rootPkg.contains("\"react\"")))) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.NODE_API,
            frontendDir = ".",
            backendDir = ".",
            backendEntry = rootBeEntry ?: "index.js",
            hasFrontend = false,
            hasBackend = true,
            summary = "Node.js Backend API",
        )
    }

    val isServePkg = rootPkg.contains("\"npx -y serve") || rootPkg.contains("\"npx serve")
    if (!isServePkg && hasVite) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.VITE_SPA,
            frontendDir = ".",
            hasFrontend = true,
            hasBackend = false,
            summary = "Vite React/SPA",
        )
    }

    return DetectedTopologySpec(
        topology = WorkspaceRuntimeTopology.STATIC,
        frontendDir = ".",
        hasFrontend = true,
        hasBackend = false,
        summary = "Static Web",
    )
}

private fun hasNodeServerDependency(pkgContent: String): Boolean =
    listOf(
        "\"express\"", "\"fastify\"", "\"hono\"", "\"koa\"",
        "\"@nestjs/core\"", "\"@hono/node-server\"", "\"socket.io\"", "\"ws\"",
    ).any { pkgContent.contains(it) }

private fun isLikelyBackendServerFile(content: String?): Boolean {
    if (content.isNullOrBlank()) return false
    return listOf(
        ".listen(",
        "createServer(",
        "new Hono(",
        "express(",
        "fastify(",
        "NestFactory",
        "WebSocketServer",
    ).any { content.contains(it) }
}

internal fun detectBackendEntry(
    paths: List<String>,
    dir: String,
    pkgContent: String,
    isPython: Boolean,
    fileMap: Map<String, String> = emptyMap(),
): String? {
    val prefix = if (dir == ".") "" else "$dir/"
    if (isPython) {
        return when {
            "${prefix}app/main.py" in paths -> "app.main:app"
            "${prefix}main.py" in paths -> "main:app"
            "${prefix}server.py" in paths -> "server:app"
            else -> "main:app"
        }
    }
    val dedicatedCandidates = listOf(
        "server/index.ts", "server/index.mts", "server/index.js", "server/index.mjs",
        "server/src/index.ts", "server/src/index.mts", "server/src/index.js", "server/src/index.mjs",
        "server/src/server.ts", "server/src/server.mts", "server/src/server.js", "server/src/server.mjs",
        "server/src/app.ts", "server/src/app.js",
        "server/app.ts", "server/app.js", "server/server.ts", "server/server.js",
        "backend/index.ts", "backend/index.js", "backend/server.ts", "backend/server.js",
        "backend/src/index.ts", "backend/src/index.mts", "backend/src/index.js", "backend/src/index.mjs",
        "backend/src/server.ts", "backend/src/server.js",
        "src/backend/index.ts", "src/backend/index.js", "src/backend/server.ts", "src/backend/server.js",
        "src/server.ts", "src/server.mts", "src/server.js", "src/server.mjs",
        "server.ts", "server.mts", "server.mjs", "server.js",
    )
    for (c in dedicatedCandidates) {
        val full = "$prefix$c"
        if (full in paths) return c
    }
    val hasServerDeps = hasNodeServerDependency(pkgContent)
    val genericCandidates = listOf(
        "src/index.ts", "src/index.js",
        "app.ts", "app.js", "index.ts", "index.js",
    )
    for (c in genericCandidates) {
        val full = "$prefix$c"
        if (full in paths && (dir != "." || hasServerDeps || isLikelyBackendServerFile(fileMap[full]))) {
            return c
        }
    }
    if (dir != "." && pkgContent.isNotBlank()) {
        val mainMatch = Regex(""""main"\s*:\s*"([^"]+)"""").find(pkgContent)?.groupValues?.getOrNull(1)
        if (!mainMatch.isNullOrBlank()) return mainMatch
    }
    return null
}

internal fun detectPreferredBackendPort(
    files: List<Pair<String, String>>,
    spec: DetectedTopologySpec,
    frontendPort: Int = 5173,
): Int {
    val defaultPort = if (frontendPort == 3001) 3002 else 3001
    if (!spec.hasBackend) return defaultPort
    val normMap = files.associate { it.first.replace('\\', '/').trimStart('/') to it.second }
    val beRelEntry = spec.backendEntry?.let { entry ->
        val dir = spec.backendDir
        if (dir.isNullOrBlank() || dir == ".") entry else "$dir/$entry"
    }
    val beContent = beRelEntry?.let { normMap[it] }.orEmpty()
    val envOverridable = beContent.contains("process.env.PORT") ||
        beContent.contains("process.env.API_PORT") ||
        beContent.contains("os.environ") ||
        beContent.contains("os.getenv")

    if (beContent.isNotBlank() && !envOverridable) {
        val hardcoded = Regex("""(?:\.listen\s*\(\s*|PORT\s*=\s*|port\s*=\s*)(\d{4,5})\b""")
            .find(beContent)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        if (hardcoded != null && hardcoded in 1024..65535 && hardcoded != frontendPort) {
            return hardcoded
        }
    }

    val feDirPrefix = if (spec.frontendDir == ".") "" else "${spec.frontendDir}/"
    val viteConfigContent = listOf("vite.config.ts", "vite.config.js", "vite.config.mts", "vite.config.mjs")
        .firstNotNullOfOrNull { normMap["$feDirPrefix$it"] }
        .orEmpty()
    if (viteConfigContent.isNotBlank()) {
        val apiProxyPort = Regex("""(?:/api|/ws|/socket\.io|/auth|/graphql)[^}]{0,250}?(?:localhost|127\.0\.0\.1|0\.0\.0\.0):(\d{4,5})""")
            .find(viteConfigContent)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: Regex("""target\s*:\s*['"`]https?://(?:localhost|127\.0\.0\.1|0\.0\.0\.0):(\d{4,5})""")
                .find(viteConfigContent)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
        if (apiProxyPort != null && apiProxyPort in 1024..65535 && apiProxyPort != frontendPort) {
            return apiProxyPort
        }
    }

    return defaultPort
}

internal fun buildSafeEnvLoaderSnippet(backendDir: String? = null): String {
    val subEnv = backendDir?.takeIf { it.isNotBlank() && it != "." }
        ?.let { " \"${'$'}HOME/adam-app/$it/.env\" \"${'$'}HOME/adam-app/$it/.env.local\"" }
        .orEmpty()
    return """
for _adam_ef in "${'$'}HOME/adam-app/.env" "${'$'}HOME/adam-app/.env.local"$subEnv; do
  if [ -f "${'$'}_adam_ef" ]; then
    while IFS= read -r _adam_line || [ -n "${'$'}_adam_line" ]; do
      _adam_line="${'$'}{_adam_line%${'$'}'\r'}"
      case "${'$'}_adam_line" in
        ''|\#*) continue ;;
        export\ *) _adam_line="${'$'}{_adam_line#export }" ;;
      esac
      case "${'$'}_adam_line" in
        *=*)
          _adam_k="${'$'}{_adam_line%%=*}"
          _adam_v="${'$'}{_adam_line#*=}"
          _adam_k="${'$'}{_adam_k#"${'$'}{_adam_k%%[![:space:]]*}"}"
          _adam_k="${'$'}{_adam_k%"${'$'}{_adam_k##*[![:space:]]}"}"
          case "${'$'}_adam_v" in
            \"*\") _adam_v="${'$'}{_adam_v#\"}"; _adam_v="${'$'}{_adam_v%\"}" ;;
            \'*\') _adam_v="${'$'}{_adam_v#\'}"; _adam_v="${'$'}{_adam_v%\'}" ;;
          esac
          case "${'$'}_adam_k" in
            [A-Za-z_][A-Za-z0-9_]*) export "${'$'}_adam_k=${'$'}_adam_v" ;;
          esac
          ;;
      esac
    done < "${'$'}_adam_ef"
  fi
done
""".trimIndent()
}

internal const val VM_PATH_BOOTSTRAP =
    "export PATH=\"/usr/local/bin:\${HOME}/.local/bin:\${HOME}/.volta/bin:\${HOME}/.fnm/current/bin:\${HOME}/.npm-global/bin:\${PATH}\"; " +
        "if ! command -v node >/dev/null 2>&1; then for _nvm in \"\${HOME}/.nvm/nvm.sh\" \"/usr/local/nvm/nvm.sh\" \"/root/.nvm/nvm.sh\"; do if [ -s \"\$_nvm\" ]; then . \"\$_nvm\" >/dev/null 2>&1 || true; break; fi; done; fi"

internal suspend fun DaytonaClient.installDependenciesForTopology(
    sandboxId: String,
    toolboxBaseUrl: String,
    spec: DetectedTopologySpec,
    files: List<Pair<String, String>>,
    apiKey: String,
    apiUrl: String?,
): Pair<Boolean, String> {
    var tb = toolboxBaseUrl
    val logs = StringBuilder()
    val normPaths = files.map { it.first.replace('\\', '/').trimStart('/') }.toSet()

    val normFileMap = files.associate { it.first.replace('\\', '/').trimStart('/') to it.second }

    suspend fun installNodeDir(relDir: String, label: String): Boolean {
        val dirPath = if (relDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$relDir"
        val pkgPath = if (relDir == ".") "package.json" else "$relDir/package.json"
        val pkgJson = normFileMap[pkgPath].orEmpty()
        val expectsVite = hasViteToolchainReference(pkgJson) ||
            (spec.topology == WorkspaceRuntimeTopology.VITE_SPA && relDir == spec.frontendDir)
        val expectsNext = hasPackageDependency(pkgJson, "next") ||
            (spec.topology == WorkspaceRuntimeTopology.NEXTJS && relDir == spec.frontendDir)
        val expectsAstro = hasPackageDependency(pkgJson, "astro") ||
            (spec.topology == WorkspaceRuntimeTopology.ASTRO && relDir == spec.frontendDir)
        val expectsTs = hasPackageDependency(pkgJson, "typescript")

        val extraIntegrityChecks = buildString {
            if (expectsVite) {
                appendLine("  if [ ! -f node_modules/vite/bin/vite.js ] && [ ! -f ../node_modules/vite/bin/vite.js ]; then NEED_INSTALL=1; fi")
            }
            if (expectsNext) {
                appendLine("  if [ ! -d node_modules/next ] && [ ! -d ../node_modules/next ]; then NEED_INSTALL=1; fi")
            }
            if (expectsAstro) {
                appendLine("  if [ ! -d node_modules/astro ] && [ ! -d ../node_modules/astro ]; then NEED_INSTALL=1; fi")
            }
            if (expectsTs) {
                appendLine("  if [ ! -d node_modules/typescript ] && [ ! -d ../node_modules/typescript ]; then NEED_INSTALL=1; fi")
            }
        }.trimEnd()

        val ensureViteSnippet = if (expectsVite) {
            """
  if [ ! -f node_modules/vite/bin/vite.js ] && [ ! -f ../node_modules/vite/bin/vite.js ]; then
    NODE_ENV=development npm install --include=dev --no-audit --no-fund --legacy-peer-deps 2>&1 || true
    if [ ! -f node_modules/vite/bin/vite.js ] && [ ! -f ../node_modules/vite/bin/vite.js ]; then
      NODE_ENV=development npm install --no-save --include=dev --no-audit --no-fund --legacy-peer-deps vite@^6.2.0 2>&1 || true
    fi
  fi
""".trimEnd()
        } else {
            ""
        }

        val cmd = """
$VM_PATH_BOOTSTRAP
unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
export npm_config_update_notifier=false
cd "$dirPath" || exit 1
if [ -f package.json ]; then
  NEW_HASH="${'$'}(sha256sum package.json 2>/dev/null | awk '{print ${'$'}1}')"
  OLD_HASH="${'$'}(cat .adam-pkg-hash 2>/dev/null || echo '')"
  NEED_INSTALL=0
  if [ ! -d node_modules ] || [ ! -d node_modules/.bin ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    NEED_INSTALL=1
  fi
  if [ -d node_modules/.bin ]; then
    for _bin in node_modules/.bin/*; do
      if [ -e "${'$'}_bin" ] && [ ! -L "${'$'}_bin" ] && grep -qE "\.\./(dist|lib|bin|cli|src|build)/" "${'$'}_bin" 2>/dev/null; then
        rm -rf node_modules/.bin
        NEED_INSTALL=1
        break
      fi
    done
  fi
${if (extraIntegrityChecks.isNotBlank()) extraIntegrityChecks else "  :"}
  if [ "${'$'}NEED_INSTALL" = "1" ]; then
    (NODE_ENV=development npm install --include=dev --no-audit --no-fund --prefer-offline 2>&1 || NODE_ENV=development npm install --include=dev --no-audit --no-fund --legacy-peer-deps 2>&1) || exit 1
$ensureViteSnippet
    printf '%s' "${'$'}NEW_HASH" > .adam-pkg-hash
  else
    echo "[$label] node_modules cache up-to-date."
  fi
else
  echo "[$label] Error: package.json tidak ditemukan di $dirPath (sinkronisasi file VM belum lengkap)." >&2
  exit 1
fi
""".trimIndent()
        val res = execCommandResilient(sandboxId, tb, cmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
        tb = res.toolboxBaseUrl
        if (res.output.isNotBlank()) logs.appendLine(res.output)
        return res.exitCode == 0
    }

    suspend fun installPythonDir(relDir: String, label: String): Boolean {
        val dirPath = if (relDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$relDir"
        val cmd = """
$VM_PATH_BOOTSTRAP
cd "$dirPath" || exit 1
if [ -f requirements.txt ]; then
  NEW_HASH="${'$'}(sha256sum requirements.txt 2>/dev/null | awk '{print ${'$'}1}')"
  OLD_HASH="${'$'}(cat .adam-req-hash 2>/dev/null || echo '')"
  if [ ! -d .venv ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    if command -v python3 >/dev/null 2>&1; then
      (python3 -m venv .venv && .venv/bin/pip install --no-cache-dir -r requirements.txt 2>&1) || pip3 install --no-cache-dir -r requirements.txt 2>&1 || exit 1
      printf '%s' "${'$'}NEW_HASH" > .adam-req-hash
    else
      echo "[$label] python3 tidak ditemukan di Daytona VM" && exit 1
    fi
  else
    echo "[$label] Python .venv cache up-to-date."
  fi
else
  echo "[$label] Error: requirements.txt tidak ditemukan di $dirPath (sinkronisasi file VM belum lengkap)." >&2
  exit 1
fi
""".trimIndent()
        val res = execCommandResilient(sandboxId, tb, cmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
        tb = res.toolboxBaseUrl
        if (res.output.isNotBlank()) logs.appendLine(res.output)
        return res.exitCode == 0
    }

    when (spec.topology) {
        WorkspaceRuntimeTopology.STATIC -> Unit
        WorkspaceRuntimeTopology.PYTHON_FASTAPI -> {
            if ("requirements.txt" in normPaths && !installPythonDir(".", "python")) {
                return false to logs.toString()
            }
        }
        WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK -> {
            if ("package.json" in normPaths && !installNodeDir(".", "root")) {
                return false to logs.toString()
            }
            if (spec.frontendDir != "." && "${spec.frontendDir}/package.json" in normPaths && !installNodeDir(spec.frontendDir, spec.frontendDir)) {
                return false to logs.toString()
            }
            val beDir = spec.backendDir
            if (beDir != null) {
                if (spec.isPolyglotPythonBackend) {
                    if ("$beDir/requirements.txt" in normPaths && !installPythonDir(beDir, beDir)) {
                        return false to logs.toString()
                    }
                } else if ("$beDir/package.json" in normPaths && !installNodeDir(beDir, beDir)) {
                    return false to logs.toString()
                }
            }
        }
        else -> {
            if ("package.json" in normPaths && !installNodeDir(".", "root")) {
                return false to logs.toString()
            }
            if (spec.frontendDir != "." && "${spec.frontendDir}/package.json" in normPaths && !installNodeDir(spec.frontendDir, spec.frontendDir)) {
                return false to logs.toString()
            }
        }
    }

    val needsTsx = spec.hasBackend &&
        !spec.isPolyglotPythonBackend &&
        spec.backendEntry?.let { it.endsWith(".ts", true) || it.endsWith(".mts", true) } == true
    if (needsTsx) {
        val beDir = spec.backendDir?.takeIf { it.isNotBlank() && it != "." }
        val bePath = if (beDir != null) "\$HOME/adam-app/$beDir" else "\$HOME/adam-app"
        val tsxCmd = """
$VM_PATH_BOOTSTRAP
cd "$bePath" || exit 0
if [ ! -x ./node_modules/.bin/tsx ] && [ ! -x ../node_modules/.bin/tsx ] && ! command -v tsx >/dev/null 2>&1; then
  (npm install --no-save --no-audit --no-fund tsx 2>&1 || npm install -g --no-audit --no-fund tsx 2>&1 || true)
fi
""".trimIndent()
        val tsxRes = execCommand(sandboxId, tb, tsxCmd, timeoutSec = 120, apiKey = apiKey, apiUrl = apiUrl)
        tb = tsxRes.toolboxBaseUrl
        if (tsxRes.output.isNotBlank()) logs.appendLine(tsxRes.output)
    }

    return true to logs.toString()
}

internal fun hasPackageDependency(pkgJson: String, depName: String): Boolean {
    if (pkgJson.isBlank()) return false
    return runCatching {
        val obj = JSONObject(pkgJson)
        listOf("dependencies", "devDependencies", "peerDependencies").any { section ->
            obj.optJSONObject(section)?.has(depName) == true
        }
    }.getOrDefault(pkgJson.contains("\"$depName\""))
}

internal fun hasViteToolchainReference(pkgJson: String): Boolean {
    if (pkgJson.isBlank()) return false
    return runCatching {
        val obj = JSONObject(pkgJson)
        val hasViteDep = listOf("dependencies", "devDependencies", "peerDependencies").any { section ->
            val deps = obj.optJSONObject(section) ?: return@any false
            deps.has("vite") ||
                deps.has("@vitejs/plugin-react") ||
                deps.has("@vitejs/plugin-react-swc") ||
                deps.has("@vitejs/plugin-vue") ||
                deps.has("@tailwindcss/vite")
        }
        if (hasViteDep) return@runCatching true
        val scripts = obj.optJSONObject("scripts") ?: return@runCatching false
        val viteWordRx = Regex("""\bvite\b""", RegexOption.IGNORE_CASE)
        val keys = scripts.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (viteWordRx.containsMatchIn(scripts.optString(k))) return@runCatching true
        }
        false
    }.getOrDefault(Regex("""\bvite\b""", RegexOption.IGNORE_CASE).containsMatchIn(pkgJson))
}

private fun hasPackageScript(pkgJson: String, scriptName: String): Boolean {
    if (pkgJson.isBlank()) return false
    return runCatching {
        val scripts = JSONObject(pkgJson).optJSONObject("scripts") ?: return@runCatching false
        scripts.optString(scriptName).isNotBlank()
    }.getOrDefault(false)
}

private fun buildProxyServerMjs(): String = """
import http from 'node:http';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import os from 'node:os';
import { spawn, spawnSync } from 'node:child_process';

const port = Number(process.env.HOST_PORT || process.env.PORT || 5173);
const apiPort = process.env.API_PORT ? Number(process.env.API_PORT) : null;
const distDir = path.resolve(process.env.DIST_DIR || 'dist');
const appDir = (() => {
  if (process.env.APP_DIR) return path.resolve(process.env.APP_DIR);
  if (fs.existsSync(path.join(distDir, 'src/remotion/index.ts'))) return distDir;
  const parent = path.dirname(distDir);
  if (fs.existsSync(path.join(parent, 'src/remotion/index.ts')) || fs.existsSync(path.join(parent, 'package.json'))) return parent;
  return process.cwd();
})();
const defaultPrefixes = ['/api', '/ws', '/socket.io', '/auth', '/graphql', '/health', '/webhooks', '/trpc', '/uploads'];
const apiPrefixes = (process.env.API_PREFIXES || '')
  .split(',')
  .map((s) => s.trim())
  .filter(Boolean);
const activePrefixes = apiPrefixes.length ? apiPrefixes : defaultPrefixes;

const mimeTypes = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.txt': 'text/plain; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
  '.wav': 'audio/wav',
  '.mp3': 'audio/mpeg',
  '.m4a': 'audio/mp4',
  '.ogg': 'audio/ogg',
  '.aac': 'audio/aac',
  '.flac': 'audio/flac',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.mov': 'video/quicktime',
};

let activeRenderChild = null;
let renderCancelRequested = false;
let renderJob = {
  status: 'idle',
  progress: 0,
  stage: '',
  error: null,
  clipId: null,
  latest: null,
  output: null,
  rendersByClip: {},
  updatedAt: 0,
};

function sanitizeRenderSlug(raw) {
  return String(raw || '')
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48);
}

function readExistingRendersByClip(pubRendersDir) {
  try {
    const metaPath = path.join(pubRendersDir, 'latest.json');
    if (!fs.existsSync(metaPath)) return {};
    const parsed = JSON.parse(fs.readFileSync(metaPath, 'utf8'));
    if (!parsed || typeof parsed.rendersByClip !== 'object' || !parsed.rendersByClip) return {};
    return Object.fromEntries(Object.entries(parsed.rendersByClip).slice(-50));
  } catch {
    return {};
  }
}

function sendJson(res, statusCode, data) {
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
  });
  res.end(JSON.stringify(data));
}

function readJsonBody(req, maxBytes = 512 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > maxBytes) {
        reject(new Error('Payload too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      try {
        const raw = Buffer.concat(chunks).toString('utf8').trim();
        resolve(raw ? JSON.parse(raw) : {});
      } catch (e) {
        reject(e);
      }
    });
    req.on('error', reject);
  });
}

const REMOTION_CHUNK_SIZE = 300;
const REMOTION_SUB_CHUNK_SIZE = 150;

function canonicalizeJson(value) {
  if (value === null || value === undefined) return 'null';
  if (Array.isArray(value)) return '[' + value.map(canonicalizeJson).join(',') + ']';
  if (typeof value === 'object') {
    return '{' + Object.keys(value).sort().map((k) => JSON.stringify(k) + ':' + canonicalizeJson(value[k])).join(',') + '}';
  }
  return JSON.stringify(value);
}

function computeRemotionSourceHash(rootDir) {
  try {
    const h = crypto.createHash('sha256');
    const skipDirs = new Set(['renders', '.adam-media', 'raw', 'node_modules', '.git', '.remotion', 'out', 'dist']);
    const SAMPLE = 65536;
    const walk = (rel) => {
      const full = path.join(rootDir, rel);
      if (!fs.existsSync(full)) return;
      const st = fs.statSync(full);
      if (st.isDirectory()) {
        for (const name of fs.readdirSync(full).sort()) {
          if (!skipDirs.has(name)) walk(path.join(rel, name));
        }
      } else if (st.size > 2 * 1024 * 1024) {
        h.update(`${'$'}{rel}:${'$'}{st.size}:`);
        const fd = fs.openSync(full, 'r');
        try {
          const head = Buffer.alloc(Math.min(SAMPLE, st.size));
          fs.readSync(fd, head, 0, head.length, 0);
          h.update(head);
          if (st.size > SAMPLE) {
            const tailLen = Math.min(SAMPLE, st.size - SAMPLE);
            const tail = Buffer.alloc(tailLen);
            fs.readSync(fd, tail, 0, tailLen, st.size - tailLen);
            h.update(tail);
          }
        } finally { fs.closeSync(fd); }
        h.update('\n');
      } else {
        h.update(`${'$'}{rel}:${'$'}{st.size}:`);
        h.update(fs.readFileSync(full));
        h.update('\n');
      }
    };
    ['package.json', 'remotion.config.ts', 'remotion.config.mjs', 'src', 'public'].forEach(walk);
    return h.digest('hex');
  } catch { return ''; }
}

function computeSafeRemotionConcurrency(rootDir) {
  try {
    for (const cfg of ['remotion.config.ts', 'remotion.config.mjs']) {
      const p = path.join(rootDir, cfg);
      if (fs.existsSync(p) && /setConcurrency\s*\(/.test(fs.readFileSync(p, 'utf8'))) return null;
    }
    let memMb = Math.floor(os.totalmem() / (1024 * 1024));
    if (fs.existsSync('/sys/fs/cgroup/memory.max')) {
      const raw = fs.readFileSync('/sys/fs/cgroup/memory.max', 'utf8').trim();
      const cgMb = /^\d+${'$'}/.test(raw) ? Math.floor(Number(raw) / (1024 * 1024)) : 0;
      if (cgMb > 0 && (memMb <= 0 || cgMb < memMb)) memMb = cgMb;
    }
    if (memMb > 0 && memMb < 9216) return 1;
    return Math.min(2, Math.max(1, os.cpus().length || 2));
  } catch { return 1; }
}

function getDiskFreeMb(dir) {
  try {
    const r = spawnSync('df', ['-Pm', dir], { encoding: 'utf8' });
    if (r.status !== 0 || !r.stdout) return 0;
    const lines = r.stdout.trim().split('\n');
    const val = lines.length >= 2 ? Number(lines[1].trim().split(/\s+/)[3] || '0') : 0;
    return Number.isFinite(val) ? val : 0;
  } catch { return 0; }
}

function hasFfmpegBin() {
  try { return spawnSync('ffmpeg', ['-version'], { stdio: 'ignore' }).status === 0; } catch { return false; }
}

function fileHasAudioStream(filePath) {
  try {
    const r = spawnSync('ffprobe', ['-v', 'error', '-select_streams', 'a', '-show_entries', 'stream=codec_type', '-of', 'csv=p=0', filePath], { encoding: 'utf8' });
    return r.status === 0 && /audio/i.test(r.stdout || '');
  } catch { return false; }
}

function readStaticCompositionFrames(rootDir, compId) {
  try {
    for (const rel of ['src/remotion/Root.tsx', 'src/remotion/Root.jsx']) {
      const p = path.join(rootDir, rel);
      if (!fs.existsSync(p)) continue;
      const tags = fs.readFileSync(p, 'utf8').match(/<Composition\b[\s\S]*?\/>/g) || [];
      for (const tag of tags) {
        const idM = /\bid\s*=\s*["']([^"']+)["']/.exec(tag);
        if (idM && idM[1] === compId) {
          const dM = /\bdurationInFrames\s*=\s*\{(\d+)\}/.exec(tag);
          if (dM && Number(dM[1]) > 0) return Number(dM[1]);
        }
      }
    }
  } catch {}
  return 0;
}

function cleanTempRemotionDirs() {
  try {
    const tmp = os.tmpdir();
    for (const entry of fs.readdirSync(tmp)) {
      if (entry.startsWith('remotion-') || entry.startsWith('react-motion-render')) {
        fs.rmSync(path.join(tmp, entry), { recursive: true, force: true });
      }
    }
  } catch {}
}

function isNonEmptyFile(p) {
  try { return fs.existsSync(p) && fs.statSync(p).size > 0; } catch { return false; }
}

function readTrimmed(p) {
  try { return fs.existsSync(p) ? fs.readFileSync(p, 'utf8').trim() : ''; } catch { return ''; }
}

function writeAtomic(p, txt) {
  const tmp = `${'$'}{p}.tmp`;
  fs.writeFileSync(tmp, txt, 'utf8');
  fs.renameSync(tmp, p);
}

function runRenderCli(cmd, args, onLog) {
  return new Promise((resolve) => {
    if (renderCancelRequested) { resolve({ code: -1, stdout: '', tailErr: 'cancelled' }); return; }
    const child = spawn(cmd, args, {
      cwd: appDir,
      env: { ...process.env, CI: 'true' },
      detached: process.platform !== 'win32',
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    activeRenderChild = child;
    let stdout = '';
    let tailErr = '';
    child.stdout.on('data', (buf) => {
      const txt = buf.toString('utf8');
      stdout = (stdout + txt).slice(-8000);
      if (onLog) onLog(txt);
    });
    child.stderr.on('data', (buf) => {
      const txt = buf.toString('utf8');
      tailErr = (tailErr + txt).slice(-2000);
      if (onLog) onLog(txt);
    });
    child.on('error', (err) => {
      if (activeRenderChild === child) activeRenderChild = null;
      resolve({ code: -1, stdout, tailErr: err.message || 'Spawn error' });
    });
    child.on('close', (code) => {
      if (activeRenderChild === child) activeRenderChild = null;
      resolve({ code: code ?? 1, stdout, tailErr });
    });
  });
}

function resetCancelledRenderJob() {
  renderJob = {
    status: 'idle', progress: 0, stage: 'Render dibatalkan', error: null,
    clipId: null, latest: renderJob.latest, output: renderJob.output,
    rendersByClip: renderJob.rendersByClip, updatedAt: Date.now(),
  };
}

function failRenderJob(stage, error, clipId) {
  renderJob = {
    status: 'error', progress: 0, stage, error, clipId,
    latest: renderJob.latest, output: renderJob.output,
    rendersByClip: renderJob.rendersByClip, updatedAt: Date.now(),
  };
}

function startRemotionRenderJob(payload) {
  if (renderJob.status === 'rendering') {
    return { started: false, alreadyRunning: true, job: renderJob };
  }
  const compId = String(payload?.compositionId || 'MainVideo').replace(/[^A-Za-z0-9_-]/g, '') || 'MainVideo';
  const codecRaw = String(payload?.codec || 'h264').toLowerCase();
  const codec = codecRaw === 'vp8' || codecRaw === 'webm' ? 'vp8' : 'h264';
  const ext = codec === 'vp8' ? 'webm' : 'mp4';
  const mime = codec === 'vp8' ? 'video/webm' : 'video/mp4';
  const rawProps = (payload && typeof payload.props === 'object' && payload.props) ? payload.props : {};
  const inputProps = { ...rawProps, useProxy: false };
  const clipIdRaw = String(payload?.clipId || inputProps.activeClipId || '').trim();
  const clipId = clipIdRaw.length > 0 ? clipIdRaw : null;
  const safeSlug = sanitizeRenderSlug(payload?.outputSlug || clipIdRaw);
  const mutedFlag = Boolean(inputProps.muted);
  const outName = safeSlug ? `clip-${'$'}{safeSlug}.${'$'}{ext}` : `mainvideo-custom.${'$'}{ext}`;
  const outDir = path.join(appDir, 'out');
  const pubRendersDir = path.join(appDir, 'public', 'renders');
  const distRendersDir = path.join(distDir, 'renders');
  fs.mkdirSync(outDir, { recursive: true });
  fs.mkdirSync(pubRendersDir, { recursive: true });

  const propsPath = '/tmp/adam_web_preview_props.json';
  fs.writeFileSync(propsPath, JSON.stringify(inputProps), 'utf8');
  const cleanupProps = () => { try { if (fs.existsSync(propsPath)) fs.unlinkSync(propsPath); } catch {} };

  const outFile = path.join(outDir, outName);
  const pubFile = path.join(pubRendersDir, outName);

  renderCancelRequested = false;
  renderJob = {
    status: 'rendering',
    progress: 4,
    stage: clipId ? `Menyiapkan render klip ${'$'}{clipId}…` : 'Menyiapkan render Remotion di VM…',
    error: null,
    clipId,
    latest: renderJob.latest,
    output: renderJob.output,
    rendersByClip: renderJob.rendersByClip,
    updatedAt: Date.now(),
  };

  const makeLogHandler = (basePct, spanPct, label) => (txt) => {
    const rM = /Rendered\s+(\d+)\s*\/\s*(\d+)/i.exec(txt);
    const eM = /Encoded\s+(\d+)\s*\/\s*(\d+)/i.exec(txt);
    if (rM) {
      const done = Number(rM[1]) || 0;
      const tot = Math.max(1, Number(rM[2]) || 1);
      renderJob.progress = Math.min(95, Math.round(basePct + (done / tot) * spanPct));
      renderJob.stage = `${'$'}{label} • frame ${'$'}{done}/${'$'}{tot}`;
      renderJob.updatedAt = Date.now();
    } else if (eM) {
      const done = Number(eM[1]) || 0;
      const tot = Math.max(1, Number(eM[2]) || 1);
      renderJob.stage = `${'$'}{label} • encode ${'$'}{done}/${'$'}{tot}`;
      renderJob.updatedAt = Date.now();
    }
  };

  (async () => {
    try {
      cleanTempRemotionDirs();
      const freeMbStart = getDiskFreeMb(appDir);
      if (freeMbStart > 0 && freeMbStart < 1536) {
        try { fs.rmSync(path.join(os.homedir(), '.cache', 'npm'), { recursive: true, force: true }); } catch {}
      }
      const bundleDir = path.join(appDir, '.remotion', 'bundle');
      const hashFile = path.join(bundleDir, '.adam-hash');
      const srcHash = computeRemotionSourceHash(appDir);
      let entrySrc = 'src/remotion/index.ts';
      if (srcHash && fs.existsSync(path.join(bundleDir, 'index.html')) && readTrimmed(hashFile) === srcHash) {
        entrySrc = bundleDir;
      } else {
        renderJob.stage = 'Bundling komposisi Remotion…';
        renderJob.progress = 7;
        renderJob.updatedAt = Date.now();
        const bRes = await runRenderCli('npx', ['remotion', 'bundle', 'src/remotion/index.ts', '--out-dir=.remotion/bundle']);
        if (renderCancelRequested) { resetCancelledRenderJob(); return; }
        if (bRes.code === 0 && fs.existsSync(path.join(bundleDir, 'index.html'))) {
          entrySrc = bundleDir;
          if (srcHash) { try { fs.writeFileSync(hashFile, srcHash, 'utf8'); } catch {} }
        }
      }

      const safeConc = computeSafeRemotionConcurrency(appDir);
      const concArgs = safeConc !== null ? [`--concurrency=${'$'}{safeConc}`] : [];
      const retryConcArgs = ['--concurrency=1'];
      const commonArgs = ['--gl=swangle', '--enable-multi-process-on-linux', '--image-format=jpeg', '--jpeg-quality=85', '--overwrite'];
      if (codec === 'h264') commonArgs.push('--x264-preset=veryfast', '--crf=18', '--pixel-format=yuv420p');

      let totalFrames = 0;
      const hasFfmpeg = hasFfmpegBin();
      if (codec === 'h264' && hasFfmpeg) {
        renderJob.stage = 'Membaca durasi komposisi…';
        renderJob.progress = 9;
        renderJob.updatedAt = Date.now();
        const cRes = await runRenderCli('npx', ['remotion', 'compositions', entrySrc, `--props=${'$'}{propsPath}`, '--gl=swangle', '--enable-multi-process-on-linux']);
        if (renderCancelRequested) { resetCancelledRenderJob(); return; }
        const rawOut = `${'$'}{cRes.stdout}\n${'$'}{cRes.tailErr}`.replace(new RegExp(String.fromCharCode(27) + '\\[[0-9;]*[A-Za-z]', 'g'), '');
        const escId = compId.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&');
        const idRx = new RegExp(`(?:^|[^a-z0-9_-])${'$'}{escId}(?:[^a-z0-9_-]|${'$'})`, 'i');
        for (const line of rawOut.split(/\r?\n/)) {
          if (!idRx.test(line)) continue;
          const f1 = /(\d+)\s*frames?\b/i.exec(line);
          const f2 = /(\d+)\s*\(\s*\d+(?:\.\d+)?\s*(?:sec|s)\b/i.exec(line);
          const f3 = /\b\d+\s*x\s*\d+\s+(\d+)(?![\d.]|\s*(?:sec|s|fps|ms)\b)/i.exec(line);
          const fpsM = /\b(\d+(?:\.\d+)?)\s*fps\b/i.exec(line);
          const secM = /\b(\d+(?:\.\d+)?)\s*(?:sec|s)\b/i.exec(line);
          if (f1 && Number(f1[1]) > 0) { totalFrames = Number(f1[1]); break; }
          if (f2 && Number(f2[1]) > 0) { totalFrames = Number(f2[1]); break; }
          if (f3 && Number(f3[1]) > 0) { totalFrames = Number(f3[1]); break; }
          if (fpsM && secM) {
            const est = Math.round(Number(fpsM[1]) * Number(secM[1]));
            if (est > 0) { totalFrames = est; break; }
          }
        }
        if (totalFrames <= 0) totalFrames = readStaticCompositionFrames(appDir, compId);
      }

      if (codec === 'h264' && hasFfmpeg && totalFrames > REMOTION_CHUNK_SIZE) {
        const totalChunks = Math.ceil(totalFrames / REMOTION_CHUNK_SIZE);
        const propsHash = crypto.createHash('sha256').update(canonicalizeJson(inputProps)).digest('hex');
        const ckptKey = crypto.createHash('sha256')
          .update([srcHash || 'nosrc', compId, totalFrames, codec, mutedFlag, REMOTION_CHUNK_SIZE, propsHash].join('|'))
          .digest('hex').slice(0, 16);
        const ckptRoot = path.join(outDir, '.adam_ckpt');
        const ckptDir = path.join(ckptRoot, ckptKey);
        fs.mkdirSync(ckptRoot, { recursive: true });
        const keepSibs = getDiskFreeMb(appDir) > 0 && getDiskFreeMb(appDir) < 2048 ? 0 : 2;
        const sibs = fs.readdirSync(ckptRoot).filter((e) => e !== ckptKey).map((e) => {
          const full = path.join(ckptRoot, e);
          try { const st = fs.statSync(full); return st.isDirectory() ? { full, mtimeMs: st.mtimeMs } : null; } catch { return null; }
        }).filter(Boolean).sort((a, b) => b.mtimeMs - a.mtimeMs);
        sibs.slice(keepSibs).forEach(({ full }) => { try { fs.rmSync(full, { recursive: true, force: true }); } catch {} });
        fs.mkdirSync(ckptDir, { recursive: true });
        try { const now = new Date(); fs.utimesSync(ckptDir, now, now); } catch {}

        const concatLines = [];
        const spanPct = 76 / Math.max(1, totalChunks);
        const segFiles = [];
        const buildSegArgs = (target, tag, extraConc) => {
          const args = ['remotion', 'render', entrySrc, compId, target, '--codec=h264', `--frames=${'$'}{tag}`, `--props=${'$'}{propsPath}`, ...extraConc, ...commonArgs];
          if (mutedFlag) args.push('--muted');
          return args;
        };

        for (let idx = 0; idx < totalChunks; idx += 1) {
          if (renderCancelRequested) { resetCancelledRenderJob(); return; }
          const chunkNum = idx + 1;
          const curS = idx * REMOTION_CHUNK_SIZE;
          const curE = Math.min(totalFrames - 1, curS + REMOTION_CHUNK_SIZE - 1);
          const tag = `${'$'}{curS}-${'$'}{curE}`;
          const segFile = path.join(ckptDir, `seg_${'$'}{chunkNum}.mp4`);
          const doneMarker = path.join(ckptDir, `seg_${'$'}{chunkNum}.done`);
          const basePct = 10 + idx * spanPct;
          const label = `Chunk ${'$'}{chunkNum}/${'$'}{totalChunks} (${'$'}{tag})`;

          if (isNonEmptyFile(segFile) && readTrimmed(doneMarker) === tag) {
            renderJob.progress = Math.round(basePct + spanPct);
            renderJob.stage = `${'$'}{label} • resume checkpoint`;
            renderJob.updatedAt = Date.now();
          } else {
            if (fs.existsSync(doneMarker)) fs.unlinkSync(doneMarker);
            renderJob.progress = Math.round(basePct);
            renderJob.stage = `${'$'}{label}…`;
            renderJob.updatedAt = Date.now();
            const onLog = makeLogHandler(basePct, spanPct * 0.96, label);
            let segRes = await runRenderCli('npx', buildSegArgs(segFile, tag, concArgs), onLog);
            if (renderCancelRequested) { resetCancelledRenderJob(); return; }
            let segOk = segRes.code === 0 && isNonEmptyFile(segFile);
            if (!segOk) {
              cleanTempRemotionDirs();
              segRes = await runRenderCli('npx', buildSegArgs(segFile, tag, retryConcArgs), onLog);
              if (renderCancelRequested) { resetCancelledRenderJob(); return; }
              segOk = segRes.code === 0 && isNonEmptyFile(segFile);
            }
            if (!segOk && (curE - curS + 1) > REMOTION_SUB_CHUNK_SIZE) {
              const subLines = [];
              const subClean = [];
              let subOkAll = true;
              let subIdx = 0;
              for (let s = curS; s <= curE; s += REMOTION_SUB_CHUNK_SIZE) {
                if (renderCancelRequested) { resetCancelledRenderJob(); return; }
                subIdx += 1;
                const e = Math.min(curE, s + REMOTION_SUB_CHUNK_SIZE - 1);
                const subTag = `${'$'}{s}-${'$'}{e}`;
                const subFile = path.join(ckptDir, `sub_${'$'}{chunkNum}_${'$'}{subIdx}.mp4`);
                const subDone = path.join(ckptDir, `sub_${'$'}{chunkNum}_${'$'}{subIdx}.done`);
                subClean.push(subFile, subDone);
                if (!(isNonEmptyFile(subFile) && readTrimmed(subDone) === subTag)) {
                  if (fs.existsSync(subDone)) fs.unlinkSync(subDone);
                  const subRes = await runRenderCli('npx', buildSegArgs(subFile, subTag, retryConcArgs), makeLogHandler(basePct, spanPct * 0.96, `Sub-chunk ${'$'}{chunkNum}.${'$'}{subIdx} (${'$'}{subTag})`));
                  if (renderCancelRequested) { resetCancelledRenderJob(); return; }
                  if (subRes.code !== 0 || !isNonEmptyFile(subFile)) { subOkAll = false; segRes = subRes; break; }
                  writeAtomic(subDone, subTag);
                  cleanTempRemotionDirs();
                }
                subLines.push(`file '${'$'}{subFile.replace(/'/g, "'\\''")}'`);
              }
              if (subOkAll) {
                const subList = path.join(ckptDir, `sub_${'$'}{chunkNum}.txt`);
                fs.writeFileSync(subList, subLines.join('\n') + '\n', 'utf8');
                const subMp4s = subClean.filter((f) => f.endsWith('.mp4'));
                const subHaveAudio = !mutedFlag && subMp4s.length > 0 && subMp4s.every(fileHasAudioStream);
                const subConcatArgs = subHaveAudio
                  ? ['-y', '-f', 'concat', '-safe', '0', '-i', subList, '-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', segFile]
                  : ['-y', '-f', 'concat', '-safe', '0', '-i', subList, '-c:v', 'copy', segFile];
                const subConcat = await runRenderCli('ffmpeg', subConcatArgs);
                if (subConcat.code === 0 && isNonEmptyFile(segFile)) {
                  segOk = true;
                  [...subClean, subList].forEach((f) => { try { if (fs.existsSync(f)) fs.unlinkSync(f); } catch {} });
                } else { segRes = subConcat; }
              }
            }
            if (!segOk) {
              failRenderJob(`Chunk ${'$'}{chunkNum}/${'$'}{totalChunks} gagal (checkpoint tersimpan untuk resume)`, segRes.tailErr.trim() || `exit ${'$'}{segRes.code}`, clipId);
              return;
            }
            writeAtomic(doneMarker, tag);
            cleanTempRemotionDirs();
          }
          segFiles.push(segFile);
          concatLines.push(`file '${'$'}{segFile.replace(/'/g, "'\\''")}'`);
        }

        const concatPath = path.join(ckptDir, 'concat.txt');
        fs.writeFileSync(concatPath, concatLines.join('\n') + '\n', 'utf8');
        const allHaveAudio = !mutedFlag && segFiles.length > 0 && segFiles.every(fileHasAudioStream);
        let audioReady = false;
        const audioFile = path.join(ckptDir, 'audio.m4a');
        const audioDone = path.join(ckptDir, 'audio.done');
        if (!mutedFlag && !allHaveAudio) {
          if (isNonEmptyFile(audioFile) && readTrimmed(audioDone) === 'ok') { audioReady = true; }
          else {
            renderJob.progress = 89;
            renderJob.stage = 'Merender trek audio…';
            renderJob.updatedAt = Date.now();
            const aRes = await runRenderCli('npx', ['remotion', 'render', entrySrc, compId, audioFile, '--codec=aac', '--image-format=none', `--frames=0-${'$'}{totalFrames - 1}`, `--props=${'$'}{propsPath}`, '--overwrite']);
            if (renderCancelRequested) { resetCancelledRenderJob(); return; }
            if (aRes.code === 0 && isNonEmptyFile(audioFile)) { writeAtomic(audioDone, 'ok'); audioReady = true; }
          }
        }
        renderJob.progress = 94;
        renderJob.stage = 'Menggabungkan chunk video & audio…';
        renderJob.updatedAt = Date.now();
        const muxArgs = allHaveAudio
          ? ['-y', '-f', 'concat', '-safe', '0', '-i', concatPath, '-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart', outFile]
          : audioReady
            ? ['-y', '-f', 'concat', '-safe', '0', '-i', concatPath, '-i', audioFile, '-map', '0:v:0', '-map', '1:a:0', '-c:v', 'copy', '-c:a', 'copy', '-shortest', '-movflags', '+faststart', outFile]
            : ['-y', '-f', 'concat', '-safe', '0', '-i', concatPath, '-c:v', 'copy', ...(mutedFlag ? ['-an'] : []), '-movflags', '+faststart', outFile];
        const muxRes = await runRenderCli('ffmpeg', muxArgs);
        if (renderCancelRequested) { resetCancelledRenderJob(); return; }
        if (muxRes.code !== 0 || !isNonEmptyFile(outFile)) {
          failRenderJob('Gagal menggabungkan chunk video', muxRes.tailErr.trim() || `ffmpeg exit ${'$'}{muxRes.code}`, clipId);
          return;
        }
        try { fs.rmSync(ckptDir, { recursive: true, force: true }); } catch {}
        cleanTempRemotionDirs();
      } else {
        const buildSingle = (extraConc) => {
          const args = ['remotion', 'render', entrySrc, compId, outFile, `--codec=${'$'}{codec}`, `--props=${'$'}{propsPath}`, ...extraConc, ...commonArgs];
          if (mutedFlag) args.push('--muted');
          return args;
        };
        let res = await runRenderCli('npx', buildSingle(concArgs), makeLogHandler(10, 82, 'Merender'));
        if (renderCancelRequested) { resetCancelledRenderJob(); return; }
        if (res.code !== 0 || !isNonEmptyFile(outFile)) {
          res = await runRenderCli('npx', buildSingle(retryConcArgs), makeLogHandler(10, 82, 'Retry render'));
          if (renderCancelRequested) { resetCancelledRenderJob(); return; }
        }
        if (res.code !== 0 || !isNonEmptyFile(outFile)) {
          failRenderJob('Render gagal', res.tailErr.trim() || `npx remotion exited with code ${'$'}{res.code}`, clipId);
          return;
        }
      }

      try { if (fs.existsSync(pubFile)) fs.unlinkSync(pubFile); fs.renameSync(outFile, pubFile); }
      catch { fs.copyFileSync(outFile, pubFile); try { fs.unlinkSync(outFile); } catch {} }
      const st = fs.statSync(pubFile);
      const kb = st.size / 1024;
      const sizeLabel = kb >= 1024 ? `${'$'}{(kb / 1024).toFixed(2)} MB` : `${'$'}{Math.max(1, Math.round(kb))} KB`;
      const latest = {
        fileName: outName,
        publicUrl: `/renders/${'$'}{outName}?v=${'$'}{Date.now()}`,
        sizeBytes: st.size, sizeLabel, compositionId: compId, clipId,
        codec, renderType: 'video', mimeType: mime, renderedAt: Date.now(), renderedProps: inputProps,
      };
      const mergedByClip = { ...readExistingRendersByClip(pubRendersDir), ...renderJob.rendersByClip };
      if (clipId) mergedByClip[clipId] = { ...latest };
      const trimmedByClip = Object.fromEntries(Object.entries(mergedByClip).slice(-50));
      const latestJson = JSON.stringify({ ...latest, rendersByClip: trimmedByClip }, null, 2);
      fs.writeFileSync(path.join(pubRendersDir, 'latest.json'), latestJson, 'utf8');
      if (fs.existsSync(distDir)) {
        fs.mkdirSync(distRendersDir, { recursive: true });
        const distOut = path.join(distRendersDir, outName);
        try { if (fs.existsSync(distOut)) fs.unlinkSync(distOut); } catch {}
        try { fs.linkSync(pubFile, distOut); } catch { fs.copyFileSync(pubFile, distOut); }
        fs.writeFileSync(path.join(distRendersDir, 'latest.json'), latestJson, 'utf8');
      }
      renderJob = {
        status: 'done', progress: 100, stage: 'Selesai', error: null, clipId,
        latest, output: latest, rendersByClip: trimmedByClip, updatedAt: Date.now(),
      };
    } catch (err) {
      failRenderJob('Gagal menyimpan output render', err?.message || 'Render pipeline error', clipId);
    } finally {
      cleanupProps();
    }
  })();

  return { started: true, alreadyRunning: false, job: renderJob };
}

function cancelRemotionRenderJob() {
  if (renderJob.status === 'rendering' && activeRenderChild) {
    renderCancelRequested = true;
    try {
      if (process.platform !== 'win32' && activeRenderChild.pid) {
        process.kill(-activeRenderChild.pid, 'SIGTERM');
      } else {
        activeRenderChild.kill('SIGTERM');
      }
    } catch {}
    return { ok: true, cancelled: true, job: renderJob };
  }
  return { ok: true, cancelled: false, job: renderJob };
}

function isApiPath(urlPath) {
  if (!apiPort) return false;
  const p = (urlPath || '/').split('?')[0];
  return activePrefixes.some((pref) => p === pref || p.startsWith(pref.endsWith('/') ? pref : `${'$'}{pref}/`));
}

function proxyHttp(req, res) {
  const remoteIp = req.socket?.remoteAddress || '127.0.0.1';
  const prevFwd = req.headers['x-forwarded-for'];
  const fwdFor = prevFwd ? `${'$'}{prevFwd}, ${'$'}{remoteIp}` : remoteIp;
  const fwdHost = req.headers['x-forwarded-host'] || req.headers.host || `127.0.0.1:${'$'}{port}`;
  const fwdProto = req.headers['x-forwarded-proto'] || (req.socket?.encrypted ? 'https' : 'http');
  const proxyReq = http.request({
    hostname: '127.0.0.1',
    port: apiPort,
    path: req.url,
    method: req.method,
    headers: {
      ...req.headers,
      host: `127.0.0.1:${'$'}{apiPort}`,
      'x-forwarded-for': fwdFor,
      'x-forwarded-host': fwdHost,
      'x-forwarded-proto': fwdProto,
    },
  }, (proxyRes) => {
    proxyRes.on('error', () => { if (!res.destroyed) res.destroy(); });
    res.writeHead(proxyRes.statusCode || 502, proxyRes.headers);
    proxyRes.pipe(res, { end: true });
  });
  proxyReq.on('error', (err) => {
    if (!res.headersSent) {
      res.writeHead(502, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'Backend upstream unavailable', detail: err.message }));
    } else if (!res.destroyed) {
      res.destroy();
    }
  });
  req.on('error', () => { if (!proxyReq.destroyed) proxyReq.destroy(); });
  req.pipe(proxyReq, { end: true });
}

function serveStatic(req, res) {
  let urlPath = '/';
  try {
    urlPath = decodeURIComponent((req.url || '/').split('?')[0]);
  } catch {
    res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Bad Request');
    return;
  }
  const cleanRel = urlPath.replace(/^\/+/, '');
  let target = path.resolve(distDir, cleanRel || 'index.html');
  if (target !== distDir && !target.startsWith(distDir + path.sep)) {
    res.writeHead(403);
    res.end('Forbidden');
    return;
  }
  if (cleanRel.startsWith('renders/') || cleanRel.startsWith('clips/')) {
    const publicMediaCandidate = path.resolve(appDir, 'public', cleanRel);
    const pubBase = path.resolve(appDir, 'public');
    if (publicMediaCandidate.startsWith(pubBase + path.sep) && fs.existsSync(publicMediaCandidate) && fs.statSync(publicMediaCandidate).isFile()) {
      target = publicMediaCandidate;
    }
  }
  if (fs.existsSync(target) && fs.statSync(target).isDirectory()) {
    target = path.join(target, 'index.html');
  }
  const accept = String(req.headers.accept || '');
  const prefersJsonOnly = accept.includes('application/json') && !accept.includes('text/html');
  if (!fs.existsSync(target) || !fs.statSync(target).isFile()) {
    const ext = path.extname(urlPath);
    if (!prefersJsonOnly && (!ext || ext === '.html')) {
      const fallback = path.join(distDir, 'index.html');
      if (fs.existsSync(fallback)) {
        target = fallback;
      }
    }
  }
  if (!fs.existsSync(target) || !fs.statSync(target).isFile()) {
    if (prefersJsonOnly) {
      res.writeHead(404, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ error: 'Not Found', path: urlPath }));
      return;
    }
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Not Found');
    return;
  }
  const ext = path.extname(target).toLowerCase();
  const ctype = mimeTypes[ext] || 'application/octet-stream';
  const stat = fs.statSync(target);
  const total = stat.size;
  const isHashed = /[.-][a-f0-9]{8,}\.[a-z0-9]+$/i.test(path.basename(target)) || /\/_next\/static\//.test(urlPath);
  const cacheCtl = (ext === '.html' || cleanRel.startsWith('renders/'))
    ? 'no-cache, no-store, must-revalidate'
    : (isHashed ? 'public, max-age=31536000, immutable' : 'public, max-age=60, must-revalidate');
  const commonHeaders = {
    'Content-Type': ctype,
    'Cache-Control': cacheCtl,
    'Accept-Ranges': 'bytes',
  };

  const rangeHeader = req.headers.range;
  if (rangeHeader && typeof rangeHeader === 'string' && rangeHeader.startsWith('bytes=')) {
    const m = /^bytes=(\d*)-(\d*)$/.exec(rangeHeader.trim());
    if (!m) {
      res.writeHead(416, { ...commonHeaders, 'Content-Range': `bytes */${'$'}{total}` });
      res.end();
      return;
    }
    let start = m[1] ? parseInt(m[1], 10) : 0;
    let end = m[2] ? parseInt(m[2], 10) : total - 1;
    if (!m[1] && m[2]) {
      const suffix = parseInt(m[2], 10);
      start = Math.max(0, total - suffix);
      end = total - 1;
    }
    if (Number.isNaN(start) || Number.isNaN(end) || start > end || start >= total) {
      res.writeHead(416, { ...commonHeaders, 'Content-Range': `bytes */${'$'}{total}` });
      res.end();
      return;
    }
    end = Math.min(end, total - 1);
    const chunkLen = end - start + 1;
    res.writeHead(206, {
      ...commonHeaders,
      'Content-Range': `bytes ${'$'}{start}-${'$'}{end}/${'$'}{total}`,
      'Content-Length': String(chunkLen),
    });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    const stream = fs.createReadStream(target, { start, end });
    stream.on('error', (err) => {
      if (!res.headersSent) {
        res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Read Error');
      } else if (!res.destroyed) {
        res.destroy(err);
      }
    });
    res.on('close', () => { if (!stream.destroyed) stream.destroy(); });
    stream.pipe(res);
    return;
  }

  res.writeHead(200, { ...commonHeaders, 'Content-Length': String(total) });
  if (req.method === 'HEAD') {
    res.end();
    return;
  }
  const stream = fs.createReadStream(target);
  stream.on('error', (err) => {
    if (!res.headersSent) {
      res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Read Error');
    } else if (!res.destroyed) {
      res.destroy(err);
    }
  });
  res.on('close', () => { if (!stream.destroyed) stream.destroy(); });
  stream.pipe(res);
}

const server = http.createServer(async (req, res) => {
  res.on('error', () => {});
  const urlPath = (req.url || '/').split('?')[0];
  if (!apiPort && urlPath === '/api/remotion-render' && req.method === 'POST') {
    try {
      const payload = await readJsonBody(req);
      const outcome = startRemotionRenderJob(payload);
      return sendJson(res, outcome.alreadyRunning ? 202 : 202, outcome);
    } catch (err) {
      return sendJson(res, 400, { error: err?.message || 'Invalid JSON body' });
    }
  }
  if (!apiPort && urlPath === '/api/remotion-render/cancel' && req.method === 'POST') {
    return sendJson(res, 200, cancelRemotionRenderJob());
  }
  if (!apiPort && urlPath === '/api/remotion-render/status' && req.method === 'GET') {
    return sendJson(res, 200, renderJob);
  }
  if (isApiPath(req.url)) return proxyHttp(req, res);
  if (apiPort && !fs.existsSync(path.join(distDir, 'index.html'))) return proxyHttp(req, res);
  return serveStatic(req, res);
});

server.on('upgrade', (req, socket, head) => {
  if (!apiPort) {
    socket.destroy();
    return;
  }
  const upstream = net.connect(apiPort, '127.0.0.1', () => {
    const hdrLines = [`${'$'}{req.method} ${'$'}{req.url} HTTP/${'$'}{req.httpVersion}`];
    for (const [k, v] of Object.entries(req.headers)) {
      if (v !== undefined) hdrLines.push(`${'$'}{k}: ${'$'}{Array.isArray(v) ? v.join(', ') : v}`);
    }
    upstream.write(hdrLines.join('\r\n') + '\r\n\r\n');
    if (head && head.length) upstream.write(head);
    upstream.pipe(socket);
    socket.pipe(upstream);
  });
  upstream.on('error', () => socket.destroy());
  socket.on('error', () => upstream.destroy());
});

let fallbackTried = false;
server.on('error', (err) => {
  if (!fallbackTried && (err.code === 'EAFNOSUPPORT' || err.code === 'EINVAL' || err.code === 'EADDRNOTAVAIL')) {
    fallbackTried = true;
    server.listen(port, '0.0.0.0', () => {
      console.log(`Adam Production Host listening on 0.0.0.0:${'$'}{port}` + (apiPort ? ` (API proxy -> 127.0.0.1:${'$'}{apiPort})` : ''));
    });
    return;
  }
  console.error('Adam Production Host server error:', err);
  process.exit(1);
});

try {
  server.listen({ port, host: '::', ipv6Only: false }, () => {
    console.log(`Adam Production Host listening on [::]:${'$'}{port}` + (apiPort ? ` (API proxy -> 127.0.0.1:${'$'}{apiPort})` : ''));
  });
} catch {
  fallbackTried = true;
  server.listen(port, '0.0.0.0', () => {
    console.log(`Adam Production Host listening on 0.0.0.0:${'$'}{port}` + (apiPort ? ` (API proxy -> 127.0.0.1:${'$'}{apiPort})` : ''));
  });
}
""".trimIndent()

internal suspend fun DaytonaClient.getSignedPreviewUrlImpl(
    sandboxId: String,
    port: Int = 5173,
    expiresInSeconds: Int = 3600,
    apiKey: String,
    apiUrl: String? = null,
): Result<Pair<String, String?>> = suspendRunCatching {
    val base = normalizeBaseUrl(apiUrl)
    val encId = URLEncoder.encode(sandboxId, "UTF-8")
    val safeExp = expiresInSeconds.coerceIn(60, 86_400)
    val body = JSONObject().put("expiresInSeconds", safeExp).toString()
    val candidates = listOf(
        "$base/sandbox/$encId/ports/$port/signed-preview-url" to body,
        "$base/sandbox/$encId/ports/$port/signed-preview-url?expiresInSeconds=$safeExp" to "{}",
    )
    for ((url, payload) in candidates) {
        val (code, raw) = daytonaRequest(url, apiKey, method = "POST", bodyJson = payload)
        if (code in 200..299) {
            val obj = JSONObject(raw)
            val signedUrl = obj.optString("url").ifBlank { obj.optString("previewUrl") }
            val token = obj.optString("token").ifBlank { obj.optString("accessToken") }.ifBlank { null }
            if (signedUrl.isNotBlank()) return@suspendRunCatching signedUrl to token
        } else if (code != 404 && code != 405 && code != 400 && code != 422) {
            error(extractErrorMessage(raw, code))
        }
    }
    // Fallback for self-hosted Daytona deployments without signed-preview-url endpoint
    getPreviewUrlImpl(sandboxId, port, apiKey, apiUrl)
}

internal suspend fun DaytonaClient.deployProductionHostImpl(
    sandboxId: String?,
    projectId: String = "",
    files: List<Pair<String, String>>,
    deletedPaths: List<String> = emptyList(),
    port: Int = 5173,
    apiPort: Int? = null,
    alwaysOn: Boolean = true,
    makePublic: Boolean = true,
    startTunnel: Boolean = false,
    tunnelToken: String? = null,
    tunnelPublicUrl: String? = null,
    allowFallbackTunnel: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaHostingStatus {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        if (alwaysOn) {
            setAutoStopInterval(sbId, 0, apiKey, apiUrl)
        }
        setSandboxPublic(sbId, makePublic, apiKey, apiUrl)

        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        if (files.isNotEmpty() || deletedPaths.isNotEmpty()) {
            tb = syncFiles(sbId, tb, files, deletedPaths, allowEmpty = deletedPaths.isNotEmpty(), projectId = projectId, apiKey = apiKey, apiUrl = apiUrl)
        }

        val spec = detectWorkspaceTopology(files)
        val (criticalOk, verifiedTb, criticalNote) = ensureCriticalVmFilesSynced(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            spec = spec,
            files = files,
            deletedPaths = deletedPaths,
            projectId = projectId,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        tb = verifiedTb
        if (!criticalOk) {
            return@suspendRunCatching DaytonaHostingStatus(
                ok = false,
                sandboxId = sbId,
                mode = "production",
                port = port,
                stackSummary = spec.summary,
                alwaysOnEnabled = alwaysOn,
                isPublic = makePublic,
                message = "File proyek penting tidak lengkap di Daytona VM sebelum hosting.",
                output = criticalNote,
            )
        }
        val effectiveApiPort = apiPort ?: detectPreferredBackendPort(files, spec, port)
        val (instOk, installLog) = installDependenciesForTopology(sbId, tb, spec, files, apiKey, apiUrl)
        if (!instOk) {
            return@suspendRunCatching DaytonaHostingStatus(
                ok = false,
                sandboxId = sbId,
                mode = "production",
                port = port,
                stackSummary = spec.summary,
                alwaysOnEnabled = alwaysOn,
                isPublic = makePublic,
                message = "Install dependencies gagal saat menyiapkan Production Host.",
                output = listOf(criticalNote, installLog).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }

        val normPaths = files.map { it.first.replace('\\', '/').trimStart('/') }.toSet()
        val fePkg = files.firstOrNull {
            it.first.replace('\\', '/').trimStart('/') == (if (spec.frontendDir == ".") "package.json" else "${spec.frontendDir}/package.json")
        }?.second.orEmpty()
        val rootPkg = files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == "package.json" }?.second.orEmpty()
        val bePkg = when (val b = spec.backendDir) {
            null, "." -> rootPkg
            else -> files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == "$b/package.json" }?.second.orEmpty()
        }

        val buildOutput = StringBuilder()
        if (spec.topology in setOf(
                WorkspaceRuntimeTopology.VITE_SPA,
                WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
                WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK,
                WorkspaceRuntimeTopology.NEXTJS,
                WorkspaceRuntimeTopology.ASTRO,
            )
        ) {
            val fePath = if (spec.frontendDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/${spec.frontendDir}"
            val buildSnippet = when {
                spec.topology == WorkspaceRuntimeTopology.NEXTJS ->
                    "if [ -f next.config.ts ] || [ -f next.config.mjs ] || [ -f next.config.js ]; then if [ -x ./node_modules/.bin/next ]; then ./node_modules/.bin/next build 2>&1; else npx --yes next build 2>&1; fi; else npm run build 2>&1; fi"
                spec.topology == WorkspaceRuntimeTopology.ASTRO ->
                    "if [ -x ./node_modules/.bin/astro ]; then ./node_modules/.bin/astro build 2>&1; else npx --yes astro build 2>&1; fi"
                hasPackageScript(fePkg, "build") ->
                    "npm run build 2>&1"
                else ->
                    "if [ -f ./node_modules/vite/bin/vite.js ]; then node ./node_modules/vite/bin/vite.js build 2>&1; " +
                        "elif [ -L ./node_modules/.bin/vite ] && [ -x ./node_modules/.bin/vite ]; then ./node_modules/.bin/vite build 2>&1; " +
                        "elif [ -f ../node_modules/vite/bin/vite.js ]; then node ../node_modules/vite/bin/vite.js build 2>&1; " +
                        "elif [ -L ../node_modules/.bin/vite ] && [ -x ../node_modules/.bin/vite ]; then ../node_modules/.bin/vite build 2>&1; " +
                        "else npm_config_update_notifier=false npx --yes vite@^6.2.0 build 2>&1; fi"
            }
            val buildCmd = """
$VM_PATH_BOOTSTRAP
cd "$fePath" || exit 1
$buildSnippet
""".trimIndent()
            val buildRes = execCommandResilient(sbId, tb, buildCmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
            tb = buildRes.toolboxBaseUrl
            buildOutput.appendLine(buildRes.output)
            if (buildRes.exitCode != 0) {
                return@suspendRunCatching DaytonaHostingStatus(
                    ok = false,
                    sandboxId = sbId,
                    mode = "production",
                    port = port,
                    stackSummary = spec.summary,
                    alwaysOnEnabled = alwaysOn,
                    isPublic = makePublic,
                    message = "Production build gagal. Perbaiki error build sebelum hosting.",
                    output = listOf(installLog, buildRes.output).filter { it.isNotBlank() }.joinToString("\n"),
                )
            }
        }

        val shouldBuildBackend = (spec.topology == WorkspaceRuntimeTopology.NODE_API && hasPackageScript(rootPkg, "build")) ||
            (spec.topology == WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK &&
                !spec.isPolyglotPythonBackend &&
                !spec.backendDir.isNullOrBlank() &&
                hasPackageScript(bePkg, "build") &&
                spec.backendEntry?.let { !it.endsWith(".ts", true) && !it.endsWith(".mts", true) } == true)
        if (shouldBuildBackend) {
            val bePath = if (spec.backendDir == null || spec.backendDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/${spec.backendDir}"
            val beBuildCmd = """
$VM_PATH_BOOTSTRAP
cd "$bePath" || exit 1
npm run build 2>&1
""".trimIndent()
            val beBuildRes = execCommand(sbId, tb, beBuildCmd, timeoutSec = 180, apiKey = apiKey, apiUrl = apiUrl)
            tb = beBuildRes.toolboxBaseUrl
            if (beBuildRes.output.isNotBlank()) buildOutput.appendLine(beBuildRes.output)
            if (beBuildRes.exitCode != 0) {
                return@suspendRunCatching DaytonaHostingStatus(
                    ok = false,
                    sandboxId = sbId,
                    mode = "production",
                    port = port,
                    stackSummary = spec.summary,
                    alwaysOnEnabled = alwaysOn,
                    isPublic = makePublic,
                    message = "Backend build gagal. Perbaiki error build server sebelum hosting.",
                    output = listOf(installLog, buildOutput.toString()).filter { it.isNotBlank() }.joinToString("\n"),
                )
            }
        }

        val hostDir = "\$HOME/adam-app/.adam-host"
        val distDirRel = if (spec.topology == WorkspaceRuntimeTopology.STATIC) "." else if (spec.frontendDir == ".") "dist" else "${spec.frontendDir}/dist"
        val backendRunLine = buildBackendLaunchLine(spec, normPaths, effectiveApiPort, bePkg, rootPkg.contains("\"vite\""))
        val serviceScript = buildProductionServiceScript(spec, port, effectiveApiPort, distDirRel, backendRunLine, rootPkg)
        val supervisorScript = """
#!/usr/bin/env bash
HOST_DIR="${'$'}HOME/adam-app/.adam-host"
mkdir -p "${'$'}HOST_DIR"
echo "${'$'}${'$'}" > "${'$'}HOST_DIR/supervisor.pid"
rm -f "${'$'}HOST_DIR/stop.flag"
[ -f "${'$'}HOST_DIR/restarts.count" ] || echo "0" > "${'$'}HOST_DIR/restarts.count"
RAPID_CRASHES=0
BACKOFF=2
trim_host_log() {
  if [ -f "${'$'}HOST_DIR/host.log" ]; then
    SZ="${'$'}(wc -c < "${'$'}HOST_DIR/host.log" 2>/dev/null || echo 0)"
    if [ "${'$'}SZ" -gt 524288 ]; then
      tail -n 1000 "${'$'}HOST_DIR/host.log" > "${'$'}HOST_DIR/host.log.tmp" 2>/dev/null && mv "${'$'}HOST_DIR/host.log.tmp" "${'$'}HOST_DIR/host.log"
    fi
  fi
}
while [ ! -f "${'$'}HOST_DIR/stop.flag" ]; do
  trim_host_log
  STARTED_AT=${'$'}(date +%s)
  echo "[adam-host ${'$'}(date -u +%H:%M:%S)] Starting supervised service (${spec.summary}) on :$port"
  bash "${'$'}HOST_DIR/run-service.sh" &
  CHILD_PID=${'$'}!
  echo "${'$'}CHILD_PID" > "${'$'}HOST_DIR/app.pid"
  echo "${'$'}CHILD_PID" > /tmp/adam-dev.pid
  wait "${'$'}CHILD_PID"
  EC=${'$'}?
  if [ -f "${'$'}HOST_DIR/stop.flag" ]; then
    break
  fi
  ELAPSED=${'$'}(( ${'$'}(date +%s) - STARTED_AT ))
  if [ "${'$'}ELAPSED" -ge 30 ]; then
    RAPID_CRASHES=0
    BACKOFF=2
  else
    RAPID_CRASHES=${'$'}((RAPID_CRASHES + 1))
  fi
  CNT="${'$'}(cat "${'$'}HOST_DIR/restarts.count" 2>/dev/null || echo 0)"
  CNT=${'$'}((CNT + 1))
  echo "${'$'}CNT" > "${'$'}HOST_DIR/restarts.count"
  if [ "${'$'}RAPID_CRASHES" -ge 8 ]; then
    echo "[adam-host ${'$'}(date -u +%H:%M:%S)] Circuit breaker: service crash berulang (${'$'}RAPID_CRASHES x dalam <30s, code=${'$'}EC). Supervisor berhenti."
    rm -f "${'$'}HOST_DIR/app.pid" /tmp/adam-dev.pid "${'$'}HOST_DIR/supervisor.pid"
    exit 1
  fi
  echo "[adam-host ${'$'}(date -u +%H:%M:%S)] Service exited (code=${'$'}EC, uptime=${'$'}{ELAPSED}s). Auto-restarting (#${'$'}CNT) in ${'$'}{BACKOFF}s..."
  sleep "${'$'}BACKOFF"
  BACKOFF=${'$'}((BACKOFF * 2))
  [ "${'$'}BACKOFF" -gt 30 ] && BACKOFF=30
done
""".trimIndent()

        val killPortSnippet = buildKillPortSnippet(port, if (spec.hasBackend && spec.hasFrontend) effectiveApiPort else null)
        val startHostScript = """
#!/usr/bin/env bash
$VM_PATH_BOOTSTRAP
HOST_DIR="${'$'}HOME/adam-app/.adam-host"
mkdir -p "${'$'}HOST_DIR"
touch "${'$'}HOST_DIR/stop.flag"
for pf in "${'$'}HOST_DIR/supervisor.pid" "${'$'}HOST_DIR/app.pid" /tmp/adam-dev.pid; do
  if [ -f "${'$'}pf" ]; then
    OP="${'$'}(cat "${'$'}pf" 2>/dev/null || true)"
    if [ -n "${'$'}OP" ]; then
      pkill -TERM -P "${'$'}OP" >/dev/null 2>&1 || true
      kill -TERM -"${'$'}OP" "${'$'}OP" >/dev/null 2>&1 || true
      sleep 0.2
      pkill -KILL -P "${'$'}OP" >/dev/null 2>&1 || true
      kill -KILL -"${'$'}OP" "${'$'}OP" >/dev/null 2>&1 || true
    fi
    rm -f "${'$'}pf"
  fi
done
$killPortSnippet
sleep 0.2
rm -f "${'$'}HOST_DIR/stop.flag" "${'$'}HOST_DIR/host.log" /tmp/adam-dev.log
echo "0" > "${'$'}HOST_DIR/restarts.count"
echo "production" > "${'$'}HOST_DIR/mode"
echo "$port" > "${'$'}HOST_DIR/port"
${if (spec.hasBackend && spec.hasFrontend) "echo \"$effectiveApiPort\" > \"\$HOST_DIR/api_port\"" else "rm -f \"\$HOST_DIR/api_port\""}
printf '%s' ${shellQuote(spec.summary)} > "${'$'}HOST_DIR/stack"
touch "${'$'}HOST_DIR/host.log"
ln -sf "${'$'}HOST_DIR/host.log" /tmp/adam-dev.log
if command -v setsid >/dev/null 2>&1; then
  setsid nohup bash "${'$'}HOST_DIR/supervisor.sh" >> "${'$'}HOST_DIR/host.log" 2>&1 < /dev/null &
else
  nohup bash "${'$'}HOST_DIR/supervisor.sh" >> "${'$'}HOST_DIR/host.log" 2>&1 < /dev/null &
fi
""".trimIndent()

        val bePortCheckSnippet = if (spec.hasBackend && spec.hasFrontend) {
            """
      BE_UP=0
      for bi in 1 2 3 4 5 6; do
        if ss -tln 2>/dev/null | grep -qE ":$effectiveApiPort\b"; then
          BE_UP=1
          break
        fi
        sleep 0.5
      done
      echo "__ADAM_BE_UP__=${'$'}BE_UP"
""".trimIndent()
        } else {
            "      echo \"__ADAM_BE_UP__=1\""
        }
        val probeExpr = buildLocalHttpProbe(port)
        val deployHostCmd = """
$VM_PATH_BOOTSTRAP
mkdir -p "$hostDir"
printf '%s' '${toB64(buildProxyServerMjs())}' | base64 -d > "$hostDir/proxy.mjs"
printf '%s' '${toB64(serviceScript)}' | base64 -d > "$hostDir/run-service.sh"
printf '%s' '${toB64(supervisorScript)}' | base64 -d > "$hostDir/supervisor.sh"
printf '%s' '${toB64(startHostScript)}' | base64 -d > "$hostDir/start-host.sh"
chmod +x "$hostDir/run-service.sh" "$hostDir/supervisor.sh" "$hostDir/start-host.sh"
bash "$hostDir/start-host.sh"
for i in ${'$'}(seq 1 80); do
  if ($probeExpr) >/dev/null 2>&1; then
    sleep 1.5
    SUP_PID="${'$'}(cat "$hostDir/supervisor.pid" 2>/dev/null || echo '')"
    APP_PID="${'$'}(cat "$hostDir/app.pid" 2>/dev/null || echo '')"
    if ($probeExpr) >/dev/null 2>&1 && [ -n "${'$'}SUP_PID" ] && kill -0 "${'$'}SUP_PID" 2>/dev/null && [ -n "${'$'}APP_PID" ] && kill -0 "${'$'}APP_PID" 2>/dev/null; then
$bePortCheckSnippet
      PORTS="${'$'}(ss -tln 2>/dev/null | awk 'NR>1 {print ${'$'}4}' | sed -E 's/.*:([0-9]+)$/\1/' | sort -nu | tr '\n' ',')"
      echo "__ADAM_HOST_READY__=1"
      echo "__ADAM_SUP_PID__=${'$'}SUP_PID"
      echo "__ADAM_PORTS__=${'$'}PORTS"
      tail -n 25 "$hostDir/host.log" 2>/dev/null || true
      exit 0
    fi
    echo "Service tidak stabil setelah start di :$port:"
    tail -n 35 "$hostDir/host.log" 2>/dev/null || true
    exit 1
  fi
  sleep 0.4
done
echo "Timeout menunggu Production Host di :$port:"
tail -n 35 "$hostDir/host.log" 2>/dev/null || true
exit 1
""".trimIndent()

        val hostRes = execCommand(sbId, tb, deployHostCmd, timeoutSec = 90, apiKey = apiKey, apiUrl = apiUrl)
        tb = hostRes.toolboxBaseUrl
        if (hostRes.exitCode != 0 || !hostRes.output.contains("__ADAM_HOST_READY__=1")) {
            return@suspendRunCatching DaytonaHostingStatus(
                ok = false,
                sandboxId = sbId,
                mode = "production",
                port = port,
                apiPort = if (spec.hasBackend && spec.hasFrontend) effectiveApiPort else null,
                stackSummary = spec.summary,
                alwaysOnEnabled = alwaysOn,
                isPublic = makePublic,
                message = "Production Host gagal start di port $port.",
                output = listOf(installLog, buildOutput.toString(), hostRes.output).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }

        val backendWarning = spec.hasBackend && spec.hasFrontend && hostRes.output.contains("__ADAM_BE_UP__=0")
        val supPid = hostRes.output.lineSequence()
            .firstOrNull { it.startsWith("__ADAM_SUP_PID__=") }
            ?.removePrefix("__ADAM_SUP_PID__=")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val listeningPorts = hostRes.output.lineSequence()
            .firstOrNull { it.startsWith("__ADAM_PORTS__=") }
            ?.removePrefix("__ADAM_PORTS__=")
            ?.split(',')
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.filter { it in 1024..65535 }
            ?.distinct()
            ?.sorted()
            ?: listOf(port)

        val (previewUrl, previewToken) = getPreviewUrl(sbId, port, apiKey, apiUrl)
        val tunnelRes = if (startTunnel) {
            startQuickTunnelDetailedImpl(
                sandboxId = sbId,
                port = port,
                tunnelToken = tunnelToken,
                customPublicUrl = tunnelPublicUrl,
                allowFallbackTunnel = allowFallbackTunnel,
                apiKey = apiKey,
                apiUrl = apiUrl,
            ).getOrNull()
        } else {
            null
        }

        val statusMessage = if (backendWarning) {
            "Frontend aktif di :$port, namun backend API (:$effectiveApiPort) belum merespons — cek Host Logs / .env"
        } else {
            "Production Host aktif (${spec.summary}) di :$port"
        }

        DaytonaHostingStatus(
            ok = true,
            sandboxId = sbId,
            mode = "production",
            port = port,
            apiPort = if (spec.hasBackend && spec.hasFrontend) effectiveApiPort else null,
            hostingUrl = previewUrl,
            previewToken = previewToken,
            tunnelUrl = tunnelRes?.url,
            tunnelProvider = tunnelRes?.provider,
            supervisorAlive = true,
            pid = supPid,
            restartCount = 0,
            stackSummary = spec.summary,
            listeningPorts = listeningPorts,
            autoStartOnBoot = true,
            alwaysOnEnabled = alwaysOn,
            isPublic = makePublic,
            message = statusMessage,
            output = listOf(installLog, buildOutput.toString(), hostRes.output).filter { it.isNotBlank() }.joinToString("\n"),
        )
    }.getOrElse { e ->
        DaytonaHostingStatus(
            ok = false,
            sandboxId = ensuredSbId,
            mode = "production",
            port = port,
            alwaysOnEnabled = alwaysOn,
            isPublic = makePublic,
            message = e.message ?: "Gagal menjalankan Production Host di Daytona.",
        )
    }
}

private fun buildKillPortSnippet(port: Int, apiPort: Int?): String {
    val ssPattern = if (apiPort != null) ":$port\\b|:$apiPort\\b" else ":$port\\b"
    return """
if command -v fuser >/dev/null 2>&1; then
  fuser -k $port/tcp >/dev/null 2>&1 || true
  ${if (apiPort != null) "fuser -k $apiPort/tcp >/dev/null 2>&1 || true" else ""}
elif command -v lsof >/dev/null 2>&1; then
  lsof -ti tcp:$port | xargs -r kill -9 >/dev/null 2>&1 || true
  ${if (apiPort != null) "lsof -ti tcp:$apiPort | xargs -r kill -9 >/dev/null 2>&1 || true" else ""}
elif command -v ss >/dev/null 2>&1; then
  ss -tlnp 2>/dev/null | grep -E "$ssPattern" | sed -n 's/.*pid=\([0-9]\+\).*/\1/p' | xargs -r kill -9 >/dev/null 2>&1 || true
fi
""".trimIndent()
}

private fun buildBackendLaunchLine(
    spec: DetectedTopologySpec,
    normPaths: Set<String>,
    apiPort: Int,
    bePkg: String = "",
    rootHasVite: Boolean = false,
): String? {
    if (!spec.hasBackend) return null
    val beDir = spec.backendDir ?: "."
    val cdPart = if (beDir == ".") "cd \"\$HOME/adam-app\"" else "cd \"\$HOME/adam-app/$beDir\""
    if (spec.isPolyglotPythonBackend) {
        val pyMod = spec.backendEntry ?: "main:app"
        return "$cdPart && if [ -x ./.venv/bin/uvicorn ]; then exec ./.venv/bin/uvicorn $pyMod --host 127.0.0.1 --port $apiPort; " +
            "else exec python3 -m uvicorn $pyMod --host 127.0.0.1 --port $apiPort; fi"
    }
    val entry = spec.backendEntry ?: "server/index.js"
    val isTs = entry.endsWith(".ts", ignoreCase = true) || entry.endsWith(".mts", ignoreCase = true)
    val startScriptCmd = runCatching {
        JSONObject(bePkg).optJSONObject("scripts")?.optString("start").orEmpty()
    }.getOrDefault("")
    val hasSafePkgStart = startScriptCmd.isNotBlank() &&
        !(beDir == "." && rootHasVite && (startScriptCmd.contains("vite") || startScriptCmd.contains("react-scripts")))
    return when {
        isTs ->
            "$cdPart && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production sh -c " +
                "'if [ -x ./node_modules/.bin/tsx ]; then exec ./node_modules/.bin/tsx \"\$1\"; " +
                "elif [ -x ../node_modules/.bin/tsx ]; then exec ../node_modules/.bin/tsx \"\$1\"; " +
                "elif command -v tsx >/dev/null 2>&1; then exec tsx \"\$1\"; " +
                "else exec npx --yes tsx \"\$1\"; fi' _ $entry"
        (entry.endsWith(".js", true) || entry.endsWith(".mjs", true) || entry.endsWith(".cjs", true)) && (beDir == "." || !hasSafePkgStart) ->
            "$cdPart && [ -f $entry ] && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec node $entry"
        beDir != "." && hasSafePkgStart ->
            "$cdPart && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec npm run start"
        else ->
            "$cdPart && if [ -f $entry ]; then PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec node $entry; " +
                (if (hasSafePkgStart) "else PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec npm run start; fi" else "else echo \"Backend entry $entry tidak ditemukan\"; exit 1; fi")
    }
}

private fun buildProductionServiceScript(
    spec: DetectedTopologySpec,
    port: Int,
    apiPort: Int,
    distDirRel: String,
    backendRunLine: String?,
    rootPkg: String,
): String {
    val feBaseDir = if (spec.frontendDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/${spec.frontendDir}"
    val resolveDistSnippet = if (spec.topology == WorkspaceRuntimeTopology.STATIC) {
        "RESOLVED_DIST=\"\$HOME/adam-app\""
    } else {
        """
if [ -f "$feBaseDir/dist/index.html" ]; then
  RESOLVED_DIST="$feBaseDir/dist"
elif [ -f "$feBaseDir/dist/public/index.html" ]; then
  RESOLVED_DIST="$feBaseDir/dist/public"
elif [ -f "$feBaseDir/dist/client/index.html" ]; then
  RESOLVED_DIST="$feBaseDir/dist/client"
elif [ -f "$feBaseDir/build/index.html" ]; then
  RESOLVED_DIST="$feBaseDir/build"
elif [ -f "$feBaseDir/out/index.html" ]; then
  RESOLVED_DIST="$feBaseDir/out"
else
  RESOLVED_DIST="${'$'}HOME/adam-app/$distDirRel"
fi
""".trimIndent()
    }

    val body = when (spec.topology) {
        WorkspaceRuntimeTopology.NEXTJS -> """
cd "${'$'}HOME/adam-app"
if [ -f ./out/index.html ]; then
  HOST_PORT=$port DIST_DIR="${'$'}HOME/adam-app/out" exec node "${'$'}HOME/adam-app/.adam-host/proxy.mjs"
elif [ -f ./.next/standalone/server.js ]; then
  PORT=$port HOSTNAME=0.0.0.0 NODE_ENV=production exec node ./.next/standalone/server.js
elif [ -x ./node_modules/.bin/next ]; then
  PORT=$port HOST=0.0.0.0 NODE_ENV=production exec ./node_modules/.bin/next start -H 0.0.0.0 -p $port
else
  PORT=$port HOST=0.0.0.0 NODE_ENV=production exec npx --yes next start -H 0.0.0.0 -p $port
fi
""".trimIndent()
        WorkspaceRuntimeTopology.ASTRO -> """
cd "${'$'}HOME/adam-app"
if [ -f ./dist/server/entry.mjs ]; then
  PORT=$port HOST=0.0.0.0 NODE_ENV=production exec node ./dist/server/entry.mjs
else
  HOST_PORT=$port DIST_DIR="${'$'}HOME/adam-app/dist" exec node "${'$'}HOME/adam-app/.adam-host/proxy.mjs"
fi
""".trimIndent()
        WorkspaceRuntimeTopology.PYTHON_FASTAPI -> {
            val pyMod = spec.backendEntry ?: "main:app"
            "cd \"\$HOME/adam-app\" && if [ -x ./.venv/bin/uvicorn ]; then exec ./.venv/bin/uvicorn $pyMod --host 0.0.0.0 --port $port; " +
                "else exec python3 -m uvicorn $pyMod --host 0.0.0.0 --port $port; fi"
        }
        WorkspaceRuntimeTopology.NODE_API -> {
            val beCmd = if (hasPackageScript(rootPkg, "start")) {
                "PORT=$port HOST=0.0.0.0 NODE_ENV=production exec npm run start"
            } else {
                backendRunLine?.replace("127.0.0.1", "0.0.0.0")?.replace("--port $apiPort", "--port $port")
                    ?.replace("PORT=$apiPort", "PORT=$port")
                    ?.replace("API_PORT=$apiPort", "API_PORT=$port")
                    ?: "PORT=$port HOST=0.0.0.0 NODE_ENV=production exec node ${spec.backendEntry ?: "index.js"}"
            }
            "cd \"\$HOME/adam-app\" && $beCmd"
        }
        WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
        WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK -> """
$resolveDistSnippet
HOST_DIR="${'$'}HOME/adam-app/.adam-host"
(
  BE_BACKOFF=2
  BE_CRASHES=0
  while [ ! -f "${'$'}HOST_DIR/stop.flag" ]; do
    BE_START=${'$'}(date +%s)
    (${backendRunLine ?: "sleep infinity"}) &
    BE_PID=${'$'}!
    wait "${'$'}BE_PID"
    BE_EC=${'$'}?
    [ -f "${'$'}HOST_DIR/stop.flag" ] && break
    BE_UP=${'$'}(( ${'$'}(date +%s) - BE_START ))
    if [ "${'$'}BE_UP" -ge 30 ]; then
      BE_CRASHES=0
      BE_BACKOFF=2
    else
      BE_CRASHES=${'$'}((BE_CRASHES + 1))
    fi
    echo "[adam-backend ${'$'}(date -u +%H:%M:%S)] Backend exited (code=${'$'}BE_EC, uptime=${'$'}{BE_UP}s). Frontend tetap aktif; restart backend #${'$'}BE_CRASHES in ${'$'}{BE_BACKOFF}s..."
    if [ "${'$'}BE_CRASHES" -ge 8 ]; then
      echo "[adam-backend ${'$'}(date -u +%H:%M:%S)] Backend circuit breaker aktif; hanya static/SPA frontend yang tetap dilayani."
      break
    fi
    sleep "${'$'}BE_BACKOFF"
    BE_BACKOFF=${'$'}((BE_BACKOFF * 2))
    [ "${'$'}BE_BACKOFF" -gt 30 ] && BE_BACKOFF=30
  done
) &
BE_SUP_PID=${'$'}!
HOST_PORT=$port API_PORT=$apiPort DIST_DIR="${'$'}RESOLVED_DIST" node "${'$'}HOME/adam-app/.adam-host/proxy.mjs" &
FE_PID=${'$'}!
trap 'pkill -P ${'$'}BE_SUP_PID >/dev/null 2>&1 || true; kill ${'$'}BE_SUP_PID ${'$'}FE_PID >/dev/null 2>&1 || true; exit 0' TERM INT
wait "${'$'}FE_PID"
FE_EC=${'$'}?
pkill -P "${'$'}BE_SUP_PID" >/dev/null 2>&1 || true
kill "${'$'}BE_SUP_PID" >/dev/null 2>&1 || true
exit ${'$'}{FE_EC:-1}
""".trimIndent()
        WorkspaceRuntimeTopology.VITE_SPA,
        WorkspaceRuntimeTopology.STATIC -> """
$resolveDistSnippet
cd "${'$'}HOME/adam-app" && HOST_PORT=$port DIST_DIR="${'$'}RESOLVED_DIST" exec node "${'$'}HOME/adam-app/.adam-host/proxy.mjs"
""".trimIndent()
    }

    val safeEnvLoader = buildSafeEnvLoaderSnippet(spec.backendDir)
    return """
#!/usr/bin/env bash
$VM_PATH_BOOTSTRAP
$safeEnvLoader
$body
""".trimIndent()
}

internal fun buildLocalHttpProbe(port: Int): String =
    "if command -v curl >/dev/null 2>&1; then " +
        "ST=\"\$(curl -sS -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:$port 2>/dev/null || echo 000)\"; " +
        "[ \"\$ST\" != \"000\" ] && [ \"\$ST\" -lt 500 ]; " +
        "elif command -v wget >/dev/null 2>&1; then wget -qO- http://127.0.0.1:$port >/dev/null 2>&1; " +
        "elif command -v node >/dev/null 2>&1; then node -e \"fetch('http://127.0.0.1:$port').then(r=>process.exit(r.ok||r.status<500?0:1)).catch(()=>process.exit(1))\"; " +
        "else python3 -c \"import urllib.request; urllib.request.urlopen('http://127.0.0.1:$port')\"; fi"

internal suspend fun DaytonaClient.restartHostingServiceImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaHostingStatus = suspendRunCatching {
    val activeId = ensureSandbox(sandboxId, "", apiKey, apiUrl).getOrThrow()
    val hostDir = "\$HOME/adam-app/.adam-host"
    val cmd = """
$VM_PATH_BOOTSTRAP
if [ ! -x "$hostDir/start-host.sh" ]; then
  echo "__NO_HOST_CONFIG__"
  exit 2
fi
TARGET_PORT=$port
if [ "${'$'}TARGET_PORT" = "5173" ] && [ -f "$hostDir/port" ]; then
  SAVED_PORT="${'$'}(cat "$hostDir/port" 2>/dev/null | tr -dc '0-9')"
  [ -n "${'$'}SAVED_PORT" ] && TARGET_PORT="${'$'}SAVED_PORT"
fi
_adam_probe_port() {
  P="${'$'}1"
  if command -v curl >/dev/null 2>&1; then
    ST="${'$'}(curl -sS -m 3 -o /dev/null -w '%{http_code}' "http://127.0.0.1:${'$'}P" 2>/dev/null || echo 000)"
    [ "${'$'}ST" != "000" ] && [ "${'$'}ST" -lt 500 ]
  elif command -v wget >/dev/null 2>&1; then
    wget -qO- "http://127.0.0.1:${'$'}P" >/dev/null 2>&1
  elif command -v node >/dev/null 2>&1; then
    node -e "fetch('http://127.0.0.1:${'$'}P').then(r=>process.exit(r.ok||r.status<500?0:1)).catch(()=>process.exit(1))"
  else
    python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:${'$'}P')"
  fi
}
bash "$hostDir/start-host.sh"
for i in ${'$'}(seq 1 60); do
  if _adam_probe_port "${'$'}TARGET_PORT" >/dev/null 2>&1; then
    sleep 1.5
    SUP_PID="${'$'}(cat "$hostDir/supervisor.pid" 2>/dev/null || echo '')"
    APP_PID="${'$'}(cat "$hostDir/app.pid" 2>/dev/null || echo '')"
    if _adam_probe_port "${'$'}TARGET_PORT" >/dev/null 2>&1 && [ -n "${'$'}SUP_PID" ] && kill -0 "${'$'}SUP_PID" 2>/dev/null && [ -n "${'$'}APP_PID" ] && kill -0 "${'$'}APP_PID" 2>/dev/null; then
      STACK_NAME="${'$'}(cat "$hostDir/stack" 2>/dev/null || echo '')"
      API_PORT_V="${'$'}(cat "$hostDir/api_port" 2>/dev/null || echo '')"
      TUNNEL_V=""
      TUNNEL_PROV=""
      if [ -f "$hostDir/tunnel.url" ] && [ -f /tmp/adam-tunnel.pid ]; then
        TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || echo '')"
        if [ -n "${'$'}TP" ] && kill -0 "${'$'}TP" 2>/dev/null; then
          TUNNEL_V="${'$'}(cat "$hostDir/tunnel.url" 2>/dev/null || echo '')"
          TUNNEL_PROV="${'$'}(cat "$hostDir/tunnel.provider" 2>/dev/null || echo '')"
        fi
      fi
      echo "__ADAM_HOST_READY__=1"
      echo "__ADAM_PORT__=${'$'}TARGET_PORT"
      echo "__ADAM_SUP_PID__=${'$'}SUP_PID"
      echo "__ADAM_STACK__=${'$'}STACK_NAME"
      echo "__ADAM_API_PORT__=${'$'}API_PORT_V"
      echo "__ADAM_TUNNEL_URL__=${'$'}TUNNEL_V"
      echo "__ADAM_TUNNEL_PROVIDER__=${'$'}TUNNEL_PROV"
      exit 0
    fi
    echo "Service tidak stabil setelah restart di :${'$'}TARGET_PORT"
    tail -n 25 "$hostDir/host.log" 2>/dev/null || true
    exit 1
  fi
  sleep 0.4
done
echo "Timeout restart service di :${'$'}TARGET_PORT"
tail -n 25 "$hostDir/host.log" 2>/dev/null || true
exit 1
""".trimIndent()
    val res = execCommand(activeId, null, cmd, timeoutSec = 60, apiKey = apiKey, apiUrl = apiUrl)
    if (res.output.contains("__NO_HOST_CONFIG__")) {
        return@suspendRunCatching DaytonaHostingStatus(
            ok = false,
            sandboxId = sandboxId,
            port = port,
            message = "Belum ada konfigurasi Production Host di VM. Jalankan Host Production dulu.",
        )
    }
    if (res.exitCode != 0 || (!res.output.contains("__ADAM_HOST_READY__=1") && !res.output.contains("__ADAM_RESTART_READY__=1"))) {
        return@suspendRunCatching DaytonaHostingStatus(
            ok = false,
            sandboxId = activeId,
            port = port,
            message = "Restart service hosting gagal di port $port.",
            output = res.output,
        )
    }
    fun tagVal(prefix: String): String? = res.output.lineSequence()
        .firstOrNull { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.trim()
        ?.takeIf { it.isNotBlank() }

    val activePort = tagVal("__ADAM_PORT__=")?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: port
    val supPid = tagVal("__ADAM_SUP_PID__=")
    val stackSummary = tagVal("__ADAM_STACK__=").orEmpty()
    val apiPortVal = tagVal("__ADAM_API_PORT__=")?.toIntOrNull()
    val tunnelVal = sanitizeExternalTunnelUrl(tagVal("__ADAM_TUNNEL_URL__="))
    val tunnelProv = tagVal("__ADAM_TUNNEL_PROVIDER__=")
    val summary = runCatching { getSandboxSummary(activeId, apiKey, apiUrl).getOrNull() }.getOrNull()
    val (url, token) = getPreviewUrl(activeId, activePort, apiKey, apiUrl)
    DaytonaHostingStatus(
        ok = true,
        sandboxId = activeId,
        mode = "production",
        port = activePort,
        apiPort = apiPortVal,
        hostingUrl = url,
        previewToken = token,
        tunnelUrl = tunnelVal,
        tunnelProvider = tunnelProv,
        supervisorAlive = true,
        pid = supPid,
        stackSummary = stackSummary,
        listeningPorts = listOfNotNull(activePort, apiPortVal).distinct(),
        alwaysOnEnabled = summary?.autoStopInterval == 0,
        isPublic = summary?.isPublic ?: true,
        message = "Production Host berhasil di-restart di :$activePort",
        output = res.output,
    )
}.getOrElse { e ->
    DaytonaHostingStatus(ok = false, sandboxId = sandboxId, port = port, message = e.message ?: "Gagal restart hosting service")
}

internal suspend fun DaytonaClient.stopHostingServiceImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaHostingStatus = suspendRunCatching {
    val hostDir = "\$HOME/adam-app/.adam-host"
    val cmd = """
$VM_PATH_BOOTSTRAP
mkdir -p "$hostDir"
touch "$hostDir/stop.flag"
API_PORT_V="${'$'}(cat "$hostDir/api_port" 2>/dev/null || echo '')"
for pf in "$hostDir/supervisor.pid" "$hostDir/app.pid" /tmp/adam-dev.pid /tmp/adam-tunnel.pid; do
  if [ -f "${'$'}pf" ]; then
    OP="${'$'}(cat "${'$'}pf" 2>/dev/null || true)"
    if [ -n "${'$'}OP" ]; then
      pkill -TERM -P "${'$'}OP" >/dev/null 2>&1 || true
      kill -TERM -"${'$'}OP" "${'$'}OP" >/dev/null 2>&1 || true
      sleep 0.2
      pkill -KILL -P "${'$'}OP" >/dev/null 2>&1 || true
      kill -KILL -"${'$'}OP" "${'$'}OP" >/dev/null 2>&1 || true
    fi
    rm -f "${'$'}pf"
  fi
done
pkill -x cloudflared >/dev/null 2>&1 || true
if command -v fuser >/dev/null 2>&1; then
  fuser -k $port/tcp >/dev/null 2>&1 || true
  [ -n "${'$'}API_PORT_V" ] && fuser -k "${'$'}API_PORT_V"/tcp >/dev/null 2>&1 || true
elif command -v lsof >/dev/null 2>&1; then
  lsof -ti tcp:$port | xargs -r kill -9 >/dev/null 2>&1 || true
  [ -n "${'$'}API_PORT_V" ] && lsof -ti tcp:"${'$'}API_PORT_V" | xargs -r kill -9 >/dev/null 2>&1 || true
elif command -v ss >/dev/null 2>&1; then
  ss -tlnp 2>/dev/null | grep -E ":$port\b" | sed -n 's/.*pid=\([0-9]\+\).*/\1/p' | xargs -r kill -9 >/dev/null 2>&1 || true
  [ -n "${'$'}API_PORT_V" ] && ss -tlnp 2>/dev/null | grep -E ":${'$'}API_PORT_V\b" | sed -n 's/.*pid=\([0-9]\+\).*/\1/p' | xargs -r kill -9 >/dev/null 2>&1 || true
fi
echo "stopped" > "$hostDir/mode"
rm -f "$hostDir/tunnel.url" "$hostDir/tunnel.enabled" "$hostDir/tunnel.provider" "$hostDir/tunnel.mode"
echo "__ADAM_HOST_STOPPED__=1"
""".trimIndent()
    val res = execCommand(sandboxId, null, cmd, timeoutSec = 30, apiKey = apiKey, apiUrl = apiUrl)
    val ok = res.exitCode == 0 && res.output.contains("__ADAM_HOST_STOPPED__=1")
    DaytonaHostingStatus(
        ok = ok,
        sandboxId = sandboxId,
        mode = "stopped",
        port = port,
        supervisorAlive = false,
        message = if (ok) "Service hosting dihentikan (VM tetap aktif)" else "Gagal menghentikan service hosting",
        output = res.output,
    )
}.getOrElse { e ->
    DaytonaHostingStatus(ok = false, sandboxId = sandboxId, mode = "stopped", port = port, message = e.message ?: "Gagal menghentikan service hosting")
}

internal fun buildStartQuickTunnelShellScript(
    port: Int,
    tunnelToken: String? = null,
    customPublicUrl: String? = null,
    allowFallbackTunnel: Boolean = true,
): String {
    val hostDir = "\$HOME/adam-app/.adam-host"
    val cleanToken = tunnelToken?.trim().orEmpty()
    val sanitizedCustomUrl = sanitizeExternalTunnelUrl(customPublicUrl)
        ?.takeIf { !it.startsWith("cloudflare-named://") }
        .orEmpty()

    val namedBlock = if (cleanToken.isNotBlank()) {
        val tokB64 = java.util.Base64.getEncoder().encodeToString(cleanToken.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
        val quotedNamedUrl = "'${sanitizedCustomUrl.replace("'", "'\\''")}'"
        """
printf '%s' '$tokB64' | base64 -d > "$hostDir/tunnel.token"
chmod 600 "$hostDir/tunnel.token"
NAMED_URL=$quotedNamedUrl
rm -f /tmp/adam-tunnel.log /tmp/adam-tunnel.pid
CF_NAMED_OPTS="${'$'}CF_PROTO"
[ -n "${'$'}CF_EDGE" ] && CF_NAMED_OPTS="${'$'}CF_NAMED_OPTS ${'$'}CF_EDGE"
launch_named_cf() {
  ENV_MODE="${'$'}1"
  rm -f /tmp/adam-tunnel.log /tmp/adam-tunnel.pid
  if [ "${'$'}ENV_MODE" = "http1" ]; then
    GODEBUG=http2client=0 nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; TOK="$(cat "$1" 2>/dev/null)"; exec cloudflared tunnel --no-autoupdate $2 run --token "${'$'}TOK"' _ "$hostDir/tunnel.token" "${'$'}CF_NAMED_OPTS" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
  else
    nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; TOK="$(cat "$1" 2>/dev/null)"; exec cloudflared tunnel --no-autoupdate $2 run --token "${'$'}TOK"' _ "$hostDir/tunnel.token" "${'$'}CF_NAMED_OPTS" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
  fi
  for i in ${'$'}(seq 1 30); do
    TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || echo '')"
    if [ "${'$'}i" -ge 3 ] && [ -n "${'$'}TP" ] && ! kill -0 "${'$'}TP" 2>/dev/null; then
      return 1
    fi
    if grep -qiE 'unauthorized|invalid tunnel token|provided tunnel token is not valid|failed to get tunnel' /tmp/adam-tunnel.log 2>/dev/null; then
      return 1
    fi
    if grep -qiE 'Registered tunnel connection|Connection .* registered' /tmp/adam-tunnel.log 2>/dev/null || \
       ([ "${'$'}i" -ge 8 ] && [ -n "${'$'}TP" ] && kill -0 "${'$'}TP" 2>/dev/null && ! grep -qiE 'connection reset by peer|ERR .*tunnel' /tmp/adam-tunnel.log 2>/dev/null); then
      OUT_URL="${'$'}NAMED_URL"
      if [ -z "${'$'}OUT_URL" ]; then
        OUT_URL="cloudflare-named://active"
      fi
      printf '%s' "${'$'}OUT_URL" > "$hostDir/tunnel.url"
      printf '%s' "cloudflare-named" > "$hostDir/tunnel.provider"
      echo "1" > "$hostDir/tunnel.enabled"
      echo "named" > "$hostDir/tunnel.mode"
      echo "__ADAM_TUNNEL_PROVIDER__=cloudflare-named"
      echo "__ADAM_TUNNEL_URL__=${'$'}OUT_URL"
      return 0
    fi
    sleep 0.5
  done
  if [ -f /tmp/adam-tunnel.pid ]; then
    TP_STOP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || true)"
    [ -n "${'$'}TP_STOP" ] && kill -TERM "${'$'}TP_STOP" >/dev/null 2>&1 || true
  fi
  pkill -x cloudflared >/dev/null 2>&1 || true
  return 1
}
if launch_named_cf "default" || { sleep 1; launch_named_cf "http1"; }; then
  exit 0
fi
echo "__ADAM_NAMED_TUNNEL_FAIL__=1"
tail -n 25 /tmp/adam-tunnel.log 2>/dev/null || true
exit 1
"""
    } else {
        val fallbackBlock = if (allowFallbackTunnel) {
            """
if command -v ssh >/dev/null 2>&1; then
  launch_ssh_fallback() {
    PROV="${'$'}1"
    rm -f /tmp/adam-tunnel.log /tmp/adam-tunnel.pid
    if [ "${'$'}PROV" = "localhost.run" ]; then
      nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; exec ssh -T -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o BatchMode=yes -o ConnectTimeout=10 -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -R 80:127.0.0.1:'"$port"' nokey@localhost.run' > /tmp/adam-tunnel.log 2>&1 < /dev/null &
      REGEX='https://[a-zA-Z0-9-]+\.(lhr\.life|localhost\.run)'
    else
      nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; exec ssh -T -p 443 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o BatchMode=yes -o ConnectTimeout=10 -o ServerAliveInterval=30 -R0:127.0.0.1:'"$port"' a.pinggy.io' > /tmp/adam-tunnel.log 2>&1 < /dev/null &
      REGEX='https://[a-zA-Z0-9-]+(\.a)?\.(free\.)?pinggy\.(link|io)'
    fi
    for i in ${'$'}(seq 1 24); do
      URL="${'$'}(grep -oE "${'$'}REGEX" /tmp/adam-tunnel.log 2>/dev/null | tail -n 1 || true)"
      if [ -n "${'$'}URL" ]; then
        printf '%s' "${'$'}URL" > "$hostDir/tunnel.url"
        printf '%s' "${'$'}PROV" > "$hostDir/tunnel.provider"
        echo "1" > "$hostDir/tunnel.enabled"
        echo "fallback" > "$hostDir/tunnel.mode"
        echo "__ADAM_TUNNEL_PROVIDER__=${'$'}PROV"
        echo "__ADAM_TUNNEL_URL__=${'$'}URL"
        return 0
      fi
      TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || echo '')"
      if [ "${'$'}i" -ge 3 ] && [ -n "${'$'}TP" ] && ! kill -0 "${'$'}TP" 2>/dev/null; then
        break
      fi
      sleep 0.5
    done
    if [ -f /tmp/adam-tunnel.pid ]; then
      TP_STOP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || true)"
      [ -n "${'$'}TP_STOP" ] && kill -TERM "${'$'}TP_STOP" >/dev/null 2>&1 || true
    fi
    return 1
  }
  if launch_ssh_fallback "localhost.run" || launch_ssh_fallback "pinggy"; then
    exit 0
  fi
fi
"""
        } else {
            ""
        }
        """
launch_cf_tunnel() {
  ENV_MODE="${'$'}1"
  CF_OPTS="${'$'}2"
  rm -f /tmp/adam-tunnel.log /tmp/adam-tunnel.pid
  if [ "${'$'}ENV_MODE" = "http1" ]; then
    GODEBUG=http2client=0 nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; exec cloudflared tunnel --no-autoupdate $1 --url "$2"' _ "${'$'}CF_OPTS" "http://127.0.0.1:$port" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
  else
    nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; exec cloudflared tunnel --no-autoupdate $1 --url "$2"' _ "${'$'}CF_OPTS" "http://127.0.0.1:$port" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
  fi
  for i in ${'$'}(seq 1 36); do
    URL="${'$'}(grep -oE 'https://[a-zA-Z0-9-]+\.trycloudflare\.com' /tmp/adam-tunnel.log 2>/dev/null | grep -Ev '^https://(api|www|update|cdn|dash|developers|blog|support)\.trycloudflare\.com${'$'}' | tail -n 1 || true)"
    if [ -n "${'$'}URL" ]; then
      printf '%s' "${'$'}URL" > "$hostDir/tunnel.url"
      printf '%s' "cloudflare" > "$hostDir/tunnel.provider"
      echo "1" > "$hostDir/tunnel.enabled"
      echo "quick" > "$hostDir/tunnel.mode"
      echo "__ADAM_TUNNEL_PROVIDER__=cloudflare"
      echo "__ADAM_TUNNEL_URL__=${'$'}URL"
      return 0
    fi
    if [ "${'$'}i" -ge 3 ] && grep -qiE 'failed to request quick Tunnel|connection reset by peer|Too Many Requests|429 Too Many' /tmp/adam-tunnel.log 2>/dev/null; then
      break
    fi
    TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || echo '')"
    if [ "${'$'}i" -ge 3 ] && [ -n "${'$'}TP" ] && ! kill -0 "${'$'}TP" 2>/dev/null; then
      break
    fi
    sleep 0.5
  done
  if [ -f /tmp/adam-tunnel.pid ]; then
    TP_STOP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || true)"
    [ -n "${'$'}TP_STOP" ] && kill -TERM "${'$'}TP_STOP" >/dev/null 2>&1 || true
  fi
  pkill -x cloudflared >/dev/null 2>&1 || true
  return 1
}
CF_BASE_OPTS="${'$'}CF_PROTO"
[ -n "${'$'}CF_EDGE" ] && CF_BASE_OPTS="${'$'}CF_BASE_OPTS ${'$'}CF_EDGE"
if launch_cf_tunnel "default" "${'$'}CF_BASE_OPTS"; then
  exit 0
fi
sleep 1
if launch_cf_tunnel "http1" "${'$'}CF_BASE_OPTS"; then
  exit 0
fi
if [ -n "${'$'}CF_PROTO" ]; then
  sleep 1
  CF_QUIC_OPTS="--protocol quic"
  [ -n "${'$'}CF_EDGE" ] && CF_QUIC_OPTS="${'$'}CF_QUIC_OPTS ${'$'}CF_EDGE"
  if launch_cf_tunnel "http1" "${'$'}CF_QUIC_OPTS"; then
    exit 0
  fi
fi
sleep 1
if launch_cf_tunnel "http1" "${'$'}CF_EDGE"; then
  exit 0
fi
$fallbackBlock
echo "__ADAM_CF_FAIL__=1"
tail -n 25 /tmp/adam-tunnel.log 2>/dev/null || true
exit 1
"""
    }

    return """
$VM_PATH_BOOTSTRAP
mkdir -p "${'$'}HOME/.local/bin" "$hostDir"
if ! command -v cloudflared >/dev/null 2>&1 || ! cloudflared --version >/dev/null 2>&1; then
  ARCH="${'$'}(uname -m 2>/dev/null || echo x86_64)"
  case "${'$'}ARCH" in
    aarch64|arm64) CF_BIN="cloudflared-linux-arm64" ;;
    *) CF_BIN="cloudflared-linux-amd64" ;;
  esac
  CF_TMP="${'$'}HOME/.local/bin/.cloudflared.tmp.${'$'}${'$'}"
  CF_DST="${'$'}HOME/.local/bin/cloudflared"
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL --retry 2 --connect-timeout 15 --max-time 60 "https://github.com/cloudflare/cloudflared/releases/latest/download/${'$'}CF_BIN" -o "${'$'}CF_TMP"
  elif command -v wget >/dev/null 2>&1; then
    wget -qT 60 -O "${'$'}CF_TMP" "https://github.com/cloudflare/cloudflared/releases/latest/download/${'$'}CF_BIN"
  else
    echo "curl/wget tidak tersedia untuk mengunduh cloudflared" && exit 1
  fi
  if [ -s "${'$'}CF_TMP" ] && ! head -c 128 "${'$'}CF_TMP" 2>/dev/null | grep -qiE '<html|<!doctype'; then
    chmod +x "${'$'}CF_TMP" && mv -f "${'$'}CF_TMP" "${'$'}CF_DST"
  else
    rm -f "${'$'}CF_TMP"
    echo "Gagal mengunduh binary cloudflared (file kosong/tidak valid)" && exit 1
  fi
  cloudflared --version >/dev/null 2>&1 || { echo "Binary cloudflared tidak valid"; exit 1; }
fi
if [ -f /tmp/adam-tunnel.pid ]; then
  TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || true)"
  if [ -n "${'$'}TP" ]; then
    pkill -TERM -P "${'$'}TP" >/dev/null 2>&1 || true
    kill -TERM -"${'$'}TP" "${'$'}TP" >/dev/null 2>&1 || true
  fi
  rm -f /tmp/adam-tunnel.pid
fi
pkill -x cloudflared >/dev/null 2>&1 || true
sleep 0.2
rm -f /tmp/adam-tunnel.log "$hostDir/tunnel.url" "$hostDir/tunnel.provider" "$hostDir/tunnel.mode"
PORT_UP=0
if ss -tln 2>/dev/null | grep -qE ":$port\b"; then
  PORT_UP=1
elif command -v curl >/dev/null 2>&1 && curl -sS -m 2 -o /dev/null "http://127.0.0.1:$port" 2>/dev/null; then
  PORT_UP=1
fi
[ "${'$'}PORT_UP" = "0" ] && echo "__ADAM_LOCAL_PORT_DOWN__=1"
CF_PROTO=""
if cloudflared tunnel --help 2>&1 | grep -q -- '--protocol'; then
  CF_PROTO="--protocol http2"
fi
CF_EDGE=""
if cloudflared tunnel --help 2>&1 | grep -q -- '--edge-ip-version'; then
  CF_EDGE="--edge-ip-version 4"
fi
$namedBlock
""".trimIndent()
}

private fun formatTunnelFailureMessage(
    output: String,
    port: Int,
    usedNamedToken: Boolean,
): String {
    val cleanLines = output.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() && !it.startsWith("__ADAM_") }
        .toList()
    val portDown = output.contains("__ADAM_LOCAL_PORT_DOWN__=1")
    val portHint = if (portDown) " Port lokal :$port juga terdeteksi belum aktif." else ""
    val lower = output.lowercase()
    return when {
        usedNamedToken && (lower.contains("unauthorized") || lower.contains("invalid tunnel token")) ->
            "Token Cloudflare Named Tunnel tidak valid atau kedaluwarsa. Periksa Tunnel Token di Konfigurasi Tunnel."
        lower.contains("connection reset by peer") ->
            "Koneksi ke api.trycloudflare.com di-reset oleh jaringan VM/firewall (connection reset by peer) setelah retry HTTP/1.1 & QUIC.$portHint Gunakan Named Tunnel Token (Zero Trust) di tombol Konfigurasi Tunnel agar stabil 100%."
        lower.contains("too many requests") || lower.contains("429") ->
            "Cloudflare Quick Tunnel sedang rate-limit (429 Too Many Requests).$portHint Coba lagi beberapa saat atau gunakan Named Tunnel Token."
        lower.contains("context deadline exceeded") || lower.contains("timeout") ->
            "Timeout menghubungi endpoint Cloudflare Tunnel dari Daytona VM.$portHint"
        cleanLines.isNotEmpty() -> {
            val tail = cleanLines.takeLast(4).joinToString(" | ").take(320)
            "Gagal membuka Tunnel:$portHint $tail"
        }
        else -> "Gagal membuka Cloudflare Tunnel di port $port.$portHint"
    }
}

internal suspend fun DaytonaClient.startQuickTunnelDetailedImpl(
    sandboxId: String,
    port: Int = 5173,
    tunnelToken: String? = null,
    customPublicUrl: String? = null,
    allowFallbackTunnel: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): Result<DaytonaTunnelResult> = suspendRunCatching {
    val activeId = ensureSandbox(sandboxId, "", apiKey, apiUrl).getOrThrow()
    val cmd = buildStartQuickTunnelShellScript(
        port = port,
        tunnelToken = tunnelToken,
        customPublicUrl = customPublicUrl,
        allowFallbackTunnel = allowFallbackTunnel,
    )
    val res = execCommandResilient(activeId, null, cmd, timeoutSec = 135, apiKey = apiKey, apiUrl = apiUrl)
    val rawUrl = res.output.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_TUNNEL_URL__=") }
        ?.removePrefix("__ADAM_TUNNEL_URL__=")
        ?.trim()
    val rawProvider = res.output.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_TUNNEL_PROVIDER__=") }
        ?.removePrefix("__ADAM_TUNNEL_PROVIDER__=")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: if (!tunnelToken.isNullOrBlank()) "cloudflare-named" else "cloudflare"
    val url = sanitizeExternalTunnelUrl(rawUrl)
    if (res.exitCode != 0 || url.isNullOrBlank()) {
        error(formatTunnelFailureMessage(res.output, port, !tunnelToken.isNullOrBlank()))
    }
    DaytonaTunnelResult(url = url, provider = rawProvider)
}

internal suspend fun DaytonaClient.startQuickTunnelImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = startQuickTunnelDetailedImpl(
    sandboxId = sandboxId,
    port = port,
    apiKey = apiKey,
    apiUrl = apiUrl,
).map { it.url }

internal suspend fun DaytonaClient.stopQuickTunnelImpl(
    sandboxId: String,
    apiKey: String,
    apiUrl: String? = null,
): Result<Unit> = suspendRunCatching {
    val activeId = ensureSandbox(sandboxId, "", apiKey, apiUrl).getOrThrow()
    val hostDir = "\$HOME/adam-app/.adam-host"
    val cmd = """
$VM_PATH_BOOTSTRAP
mkdir -p "$hostDir"
if [ -f /tmp/adam-tunnel.pid ]; then
  TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || true)"
  if [ -n "${'$'}TP" ]; then
    pkill -TERM -P "${'$'}TP" >/dev/null 2>&1 || true
    kill -TERM -"${'$'}TP" "${'$'}TP" >/dev/null 2>&1 || true
    sleep 0.2
    pkill -KILL -P "${'$'}TP" >/dev/null 2>&1 || true
    kill -KILL -"${'$'}TP" "${'$'}TP" >/dev/null 2>&1 || true
  fi
  rm -f /tmp/adam-tunnel.pid
fi
pkill -x cloudflared >/dev/null 2>&1 || true
rm -f "$hostDir/tunnel.url" "$hostDir/tunnel.enabled" "$hostDir/tunnel.provider" "$hostDir/tunnel.mode" /tmp/adam-tunnel.log
echo "__ADAM_TUNNEL_STOPPED__=1"
""".trimIndent()
    val res = execCommand(activeId, null, cmd, timeoutSec = 25, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0 && !res.output.contains("__ADAM_TUNNEL_STOPPED__=1")) {
        error(res.output.ifBlank { "Gagal menghentikan tunnel" })
    }
}

internal suspend fun DaytonaClient.checkHostingHealthImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Result<DaytonaHostingHealth> = suspendRunCatching {
    val activeId = ensureSandbox(sandboxId, "", apiKey, apiUrl).getOrThrow()
    val cmd = """
$VM_PATH_BOOTSTRAP
LISTENING=0
if ss -tln 2>/dev/null | grep -qE ":$port\b"; then
  LISTENING=1
fi
HTTP_CODE=000
LAT_MS=0
if command -v curl >/dev/null 2>&1; then
  OUT="${'$'}(curl -sS -m 5 -o /dev/null -w '%{http_code}:%{time_total}' "http://127.0.0.1:$port" 2>/dev/null || echo '000:0')"
  HTTP_CODE="${'$'}{OUT%%:*}"
  LAT_SEC="${'$'}{OUT##*:}"
  LAT_MS="${'$'}(awk -v t="${'$'}LAT_SEC" 'BEGIN { printf "%d", t * 1000 }' 2>/dev/null || echo 0)"
elif command -v node >/dev/null 2>&1; then
  OUT="${'$'}(node -e "const t=Date.now();fetch('http://127.0.0.1:$port').then(r=>console.log(r.status+':'+(Date.now()-t))).catch(()=>console.log('000:0'))" 2>/dev/null || echo '000:0')"
  HTTP_CODE="${'$'}{OUT%%:*}"
  LAT_MS="${'$'}{OUT##*:}"
fi
echo "__HEALTH_LISTENING__=${'$'}LISTENING"
echo "__HEALTH_HTTP__=${'$'}HTTP_CODE"
echo "__HEALTH_LAT_MS__=${'$'}LAT_MS"
""".trimIndent()
    val res = execCommand(activeId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
    fun tag(name: String): String? = res.output.lineSequence()
        .firstOrNull { it.startsWith(name) }
        ?.removePrefix(name)
        ?.trim()
    val listening = tag("__HEALTH_LISTENING__=") == "1"
    val httpStatus = tag("__HEALTH_HTTP__=")?.toIntOrNull() ?: 0
    val latencyMs = tag("__HEALTH_LAT_MS__=")?.toLongOrNull() ?: 0L
    val ok = listening && httpStatus in 100..499
    val detail = when {
        ok -> "HTTP $httpStatus (${latencyMs}ms) di :$port"
        listening && httpStatus == 0 -> "Port :$port aktif tapi HTTP timeout"
        listening -> "Port :$port merespons HTTP $httpStatus (${latencyMs}ms)"
        else -> "Port :$port tidak merespons (server belum menyala)"
    }
    DaytonaHostingHealth(
        ok = ok,
        sandboxId = activeId,
        port = port,
        httpStatus = httpStatus,
        latencyMs = latencyMs,
        listening = listening,
        detail = detail,
    )
}

internal fun sanitizeQuickTunnelUrl(raw: String?): String? {
    val trimmed = raw?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return null
    val match = Regex("""^https://([a-zA-Z0-9-]+)\.trycloudflare\.com$""", RegexOption.IGNORE_CASE)
        .matchEntire(trimmed)
        ?: return null
    val sub = match.groupValues[1].lowercase()
    if (sub in setOf("api", "www", "update", "cdn", "dash", "developers", "blog", "support")) {
        return null
    }
    return "https://${match.groupValues[1]}.trycloudflare.com"
}

internal fun sanitizeExternalTunnelUrl(raw: String?): String? {
    val trimmed = raw?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return null
    if (trimmed == "cloudflare-named://active") return trimmed
    sanitizeQuickTunnelUrl(trimmed)?.let { return it }
    if (!trimmed.startsWith("https://", ignoreCase = true)) return null
    val host = trimmed.removePrefix("https://").removePrefix("HTTPS://").substringBefore('/').substringBefore(':').lowercase()
    if (host.isBlank() || !host.contains('.')) return null
    val blockedCfHosts = setOf(
        "api.trycloudflare.com",
        "www.trycloudflare.com",
        "update.trycloudflare.com",
        "cdn.trycloudflare.com",
        "dash.trycloudflare.com",
        "developers.trycloudflare.com",
        "blog.trycloudflare.com",
        "support.trycloudflare.com",
        "developers.cloudflare.com",
    )
    if (host in blockedCfHosts) return null
    val hostRegex = Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$""")
    if (!hostRegex.matches(host)) return null
    return "https://$host${trimmed.substring(8).substringAfter(host, "")}"
}

internal suspend fun DaytonaClient.resumeHostingOnBootIfConfiguredImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Boolean {
    val hostDir = "\$HOME/adam-app/.adam-host"
    val probeExpr = buildLocalHttpProbe(port)
    val checkCmd = """
$VM_PATH_BOOTSTRAP
if [ ! -x "$hostDir/start-host.sh" ]; then
  echo "__NO_RESUME__"
  exit 0
fi
MODE="${'$'}(cat "$hostDir/mode" 2>/dev/null || echo 'production')"
if [ "${'$'}MODE" != "production" ]; then
  echo "__NO_RESUME__"
  exit 0
fi
SUP_PID="${'$'}(cat "$hostDir/supervisor.pid" 2>/dev/null || echo '')"
if [ -n "${'$'}SUP_PID" ] && kill -0 "${'$'}SUP_PID" 2>/dev/null && ($probeExpr) >/dev/null 2>&1; then
  echo "__ALREADY_RUNNING__"
  exit 0
fi
rm -f /tmp/adam-tunnel.pid /tmp/adam-tunnel.log
pkill -x cloudflared >/dev/null 2>&1 || true
TARGET_PORT="${'$'}(cat "$hostDir/port" 2>/dev/null || echo '$port')"
[ -z "${'$'}TARGET_PORT" ] && TARGET_PORT="$port"
_adam_probe_port() {
  P="${'$'}1"
  if command -v curl >/dev/null 2>&1; then
    ST="${'$'}(curl -sS -m 3 -o /dev/null -w '%{http_code}' "http://127.0.0.1:${'$'}P" 2>/dev/null || echo 000)"
    [ "${'$'}ST" != "000" ] && [ "${'$'}ST" -lt 500 ]
  elif command -v wget >/dev/null 2>&1; then
    wget -qO- "http://127.0.0.1:${'$'}P" >/dev/null 2>&1
  elif command -v node >/dev/null 2>&1; then
    node -e "fetch('http://127.0.0.1:${'$'}P').then(r=>process.exit(r.ok||r.status<500?0:1)).catch(()=>process.exit(1))"
  else
    python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:${'$'}P')"
  fi
}
bash "$hostDir/start-host.sh"
READY=0
for i in ${'$'}(seq 1 50); do
  if _adam_probe_port "${'$'}TARGET_PORT" >/dev/null 2>&1; then
    READY=1
    break
  fi
  sleep 0.4
done
if [ "${'$'}READY" = "1" ]; then
  if [ "${'$'}(cat "$hostDir/tunnel.enabled" 2>/dev/null || echo '0')" = "1" ] && command -v cloudflared >/dev/null 2>&1; then
    CF_PROTO=""
    if cloudflared tunnel --help 2>&1 | grep -q -- '--protocol'; then
      CF_PROTO="--protocol http2"
    fi
    CF_EDGE=""
    if cloudflared tunnel --help 2>&1 | grep -q -- '--edge-ip-version'; then
      CF_EDGE="--edge-ip-version 4"
    fi
    T_MODE="${'$'}(cat "$hostDir/tunnel.mode" 2>/dev/null || echo 'quick')"
    if [ "${'$'}T_MODE" = "named" ] && [ -s "$hostDir/tunnel.token" ]; then
      GODEBUG=http2client=0 nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; TOK="$(cat "$1" 2>/dev/null)"; exec cloudflared tunnel --no-autoupdate $2 run --token "${'$'}TOK"' _ "$hostDir/tunnel.token" "${'$'}CF_PROTO ${'$'}CF_EDGE" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
    else
      rm -f "$hostDir/tunnel.url"
      GODEBUG=http2client=0 nohup bash -c 'echo $$ > /tmp/adam-tunnel.pid; exec cloudflared tunnel --no-autoupdate $1 --url "$2"' _ "${'$'}CF_PROTO ${'$'}CF_EDGE" "http://127.0.0.1:${'$'}TARGET_PORT" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
      for j in ${'$'}(seq 1 30); do
        TURL="${'$'}(grep -oE 'https://[a-zA-Z0-9-]+\.trycloudflare\.com' /tmp/adam-tunnel.log 2>/dev/null | grep -Ev '^https://(api|www|update|cdn|dash|developers|blog|support)\.trycloudflare\.com${'$'}' | tail -n 1 || true)"
        if [ -n "${'$'}TURL" ]; then
          printf '%s' "${'$'}TURL" > "$hostDir/tunnel.url"
          printf '%s' "cloudflare" > "$hostDir/tunnel.provider"
          break
        fi
        TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || echo '')"
        if [ "${'$'}j" -ge 3 ] && [ -n "${'$'}TP" ] && ! kill -0 "${'$'}TP" 2>/dev/null; then
          break
        fi
        sleep 0.5
      done
    fi
  fi
  echo "__RESUMED__"
  exit 0
fi
exit 1
""".trimIndent()
    val res = runCatching { execCommand(sandboxId, null, checkCmd, timeoutSec = 65, apiKey = apiKey, apiUrl = apiUrl) }.getOrNull()
        ?: return false
    return res.output.contains("__RESUMED__") || res.output.contains("__ALREADY_RUNNING__")
}
