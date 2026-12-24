package com.adamstudio.workspace.domain

import android.util.Base64
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object WorkspaceEngine {
    fun detectLanguageFromPath(filePath: String): String {
        val lower = filePath.lowercase()
        return when {
            lower.endsWith(".tsx") -> "tsx"
            lower.endsWith(".ts") -> "typescript"
            lower.endsWith(".jsx") -> "jsx"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "javascript"
            lower.endsWith(".css") -> "css"
            lower.endsWith(".html") || lower.endsWith(".htm") -> "html"
            lower.endsWith(".json") -> "json"
            lower.endsWith(".md") -> "markdown"
            lower.endsWith(".svg") -> "svg"
            lower.endsWith(".kt") -> "kotlin"
            lower.endsWith(".py") -> "python"
            lower.endsWith(".sh") -> "shell"
            lower.endsWith(".yml") || lower.endsWith(".yaml") -> "yaml"
            lower.endsWith(".toml") -> "toml"
            lower.endsWith(".sql") -> "sql"
            else -> "text"
        }
    }

    private val multiSlashRegex = Regex("/{2,}")

    fun isSafeWorkspacePath(rawPath: String): Boolean {
        if (rawPath.isBlank() || rawPath.indexOf('\u0000') >= 0) return false
        var cleaned = rawPath.trim().replace('\\', '/')
        while (cleaned.startsWith("./")) cleaned = cleaned.removePrefix("./")
        cleaned = cleaned.trimStart('/').trimEnd('/')
        if (cleaned.isEmpty()) return false
        val segments = cleaned.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") return false
            if (seg.equals(".git", ignoreCase = true)) return false
        }
        return true
    }

    fun normalizeWorkspacePath(rawPath: String): String {
        if (rawPath.isBlank() || rawPath.indexOf('\u0000') >= 0) return ""
        var cleaned = rawPath.trim().replace('\\', '/')
        while (cleaned.startsWith("./")) cleaned = cleaned.removePrefix("./")
        cleaned = cleaned.trimStart('/').replace(multiSlashRegex, "/").trimEnd('/')
        if (cleaned.isEmpty()) return ""
        return if (isSafeWorkspacePath(cleaned)) cleaned else ""
    }

    fun generateWorkspaceProjectId(): String {
        return "ws-${System.currentTimeMillis().toString(36)}-${(1000..9999).random()}"
    }

    fun createEmptyWorkspace(): VirtualWorkspace {
        return VirtualWorkspace(
            projectId = generateWorkspaceProjectId(),
            files = emptyMap(),
            activePath = "",
            entryPath = "",
            lastBuildError = null,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun pickEntryPath(files: Map<String, WorkspaceFile>, currentEntry: String? = null): String {
        val keys = files.keys
        if (keys.isEmpty()) return ""
        if (!currentEntry.isNullOrBlank() && files.containsKey(currentEntry)) return currentEntry
        val priority = listOf(
            "src/App.tsx", "src/App.jsx", "App.tsx", "App.jsx",
            "src/app/page.tsx", "app/page.tsx", "src/pages/index.tsx",
            "src/main.tsx", "src/main.ts", "index.html",
            "server/index.ts", "src/server.ts", "app/main.py", "main.py",
            "app.js", "index.js",
        )
        priority.firstOrNull { files.containsKey(it) }?.let { return it }
        return keys.firstOrNull { Regex("\\.(html|tsx|jsx)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            ?: keys.firstOrNull { !it.startsWith(".adam/") && !it.endsWith(".md", ignoreCase = true) && it != ".cursorrules" && it != ".gitignore" }
            ?: keys.first()
    }

    fun detectAllNodeRootDirs(
        files: Map<String, WorkspaceFile>,
        vmFileTree: List<String> = emptyList(),
    ): List<String> {
        val allPaths = (files.keys + vmFileTree)
            .map { normalizeWorkspacePath(it) }
            .filter { it.isNotBlank() }
            .toSet()
        val roots = linkedSetOf<String>()
        if ("package.json" in allPaths) roots.add(".")
        val preferredOrder = listOf("frontend", "client", "web", "app", "backend", "server", "api")
        preferredOrder.forEach { dir ->
            if ("$dir/package.json" in allPaths) roots.add(dir)
        }
        allPaths.filter { p ->
            p.endsWith("/package.json") && p.count { ch -> ch == '/' } == 1
        }.map { it.substringBefore('/') }
            .sorted()
            .forEach { roots.add(it) }
        return roots.toList()
    }

    fun detectAllPythonRootDirs(
        files: Map<String, WorkspaceFile>,
        vmFileTree: List<String> = emptyList(),
    ): List<String> {
        val allPaths = (files.keys + vmFileTree)
            .map { normalizeWorkspacePath(it) }
            .filter { it.isNotBlank() }
            .toSet()
        val roots = linkedSetOf<String>()
        if ("requirements.txt" in allPaths || "pyproject.toml" in allPaths) roots.add(".")
        val preferredOrder = listOf("backend", "server", "api", "app")
        preferredOrder.forEach { dir ->
            if ("$dir/requirements.txt" in allPaths || "$dir/pyproject.toml" in allPaths) roots.add(dir)
        }
        allPaths.filter { p ->
            p.count { ch -> ch == '/' } == 1 &&
                (p.endsWith("/requirements.txt") || p.endsWith("/pyproject.toml"))
        }.map { it.substringBefore('/') }
            .sorted()
            .forEach { roots.add(it) }
        return roots.toList()
    }

    fun detectPrimaryNodeRootDir(files: Map<String, WorkspaceFile>): String? {
        if (files.containsKey("package.json")) return "."
        val preferredSubfolders = listOf("frontend", "client", "web", "app")
        preferredSubfolders.firstOrNull { dir -> files.containsKey("$dir/package.json") }?.let { return it }
        return files.keys
            .filter { it.endsWith("/package.json") && it.count { ch -> ch == '/' } == 1 }
            .map { it.substringBefore('/') }
            .sorted()
            .firstOrNull()
    }

    fun detectPrimaryPythonRootDir(files: Map<String, WorkspaceFile>): String? {
        if (files.containsKey("requirements.txt") || files.containsKey("pyproject.toml")) return "."
        val preferredSubfolders = listOf("backend", "server", "api", "app")
        preferredSubfolders.firstOrNull { dir ->
            files.containsKey("$dir/requirements.txt") || files.containsKey("$dir/pyproject.toml")
        }?.let { return it }
        return files.keys
            .filter {
                it.count { ch -> ch == '/' } == 1 &&
                    (it.endsWith("/requirements.txt") || it.endsWith("/pyproject.toml"))
            }
            .map { it.substringBefore('/') }
            .sorted()
            .firstOrNull()
    }

    fun upsertWorkspaceFile(
        workspace: VirtualWorkspace?,
        filePath: String,
        content: String,
    ): VirtualWorkspace {
        val base = workspace ?: createEmptyWorkspace()
        val cleanPath = normalizeWorkspacePath(filePath)
        if (cleanPath.isBlank()) return base

        val file = WorkspaceFile(
            path = cleanPath,
            content = content,
            language = detectLanguageFromPath(cleanPath),
            updatedAt = System.currentTimeMillis(),
        )
        val nextFiles = base.files.toMutableMap().apply { put(cleanPath, file) }
        val nextDeleted = base.deletedPaths.filterNot { it == cleanPath }
        val nextVmTree = if (base.vmFileTree.isNotEmpty() && !base.vmFileTree.contains(cleanPath)) {
            (base.vmFileTree + cleanPath).sorted()
        } else {
            base.vmFileTree
        }
        return base.copy(
            projectId = base.projectId ?: generateWorkspaceProjectId(),
            files = nextFiles,
            activePath = if (base.activePath.isNotBlank() && nextFiles.containsKey(base.activePath)) base.activePath else cleanPath,
            entryPath = pickEntryPath(nextFiles, base.entryPath),
            lastBuildError = null,
            vmFileTree = nextVmTree,
            deletedPaths = nextDeleted,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun mergeWorkspaceFiles(
        workspace: VirtualWorkspace?,
        entries: List<Pair<String, String>>,
        clearDeletedPaths: Boolean = false,
        replaceProjectFiles: Boolean = false,
    ): VirtualWorkspace {
        val base = workspace ?: createEmptyWorkspace()
        if (entries.isEmpty()) {
            return if (clearDeletedPaths && base.deletedPaths.isNotEmpty()) {
                base.copy(deletedPaths = emptyList(), updatedAt = System.currentTimeMillis())
            } else {
                base
            }
        }
        val now = System.currentTimeMillis()
        val nextFiles = if (replaceProjectFiles) {
            base.files.filterKeys { k ->
                k.startsWith(".adam/") || k == "ADAM.md" || k == ".cursorrules"
            }.toMutableMap()
        } else {
            base.files.toMutableMap()
        }
        val nextVmTreeSet = if (!replaceProjectFiles && base.vmFileTree.isNotEmpty()) {
            LinkedHashSet(base.vmFileTree)
        } else {
            null
        }
        var firstAddedPath: String? = null
        val addedCleanPaths = HashSet<String>(entries.size * 2)
        for ((rawPath, content) in entries) {
            val cleanPath = normalizeWorkspacePath(rawPath)
            if (cleanPath.isBlank()) continue
            if (firstAddedPath == null) firstAddedPath = cleanPath
            addedCleanPaths.add(cleanPath)
            nextFiles[cleanPath] = WorkspaceFile(
                path = cleanPath,
                content = content,
                language = detectLanguageFromPath(cleanPath),
                updatedAt = now,
            )
            nextVmTreeSet?.add(cleanPath)
        }
        val nextDeleted = if (clearDeletedPaths) {
            emptyList()
        } else {
            base.deletedPaths.filterNot { it in addedCleanPaths }
        }
        val entryPath = pickEntryPath(nextFiles, if (replaceProjectFiles) "" else base.entryPath)
        val activePath = if (!replaceProjectFiles && base.activePath.isNotBlank() && nextFiles.containsKey(base.activePath)) {
            base.activePath
        } else {
            entryPath.ifBlank { firstAddedPath.orEmpty() }
        }
        return base.copy(
            projectId = base.projectId ?: generateWorkspaceProjectId(),
            files = nextFiles,
            activePath = activePath,
            entryPath = entryPath,
            lastBuildError = null,
            vmFileTree = nextVmTreeSet?.sorted() ?: if (replaceProjectFiles) emptyList() else base.vmFileTree,
            deletedPaths = nextDeleted,
            updatedAt = now,
        )
    }

    fun removeWorkspaceFile(workspace: VirtualWorkspace?, filePath: String): VirtualWorkspace {
        if (workspace == null) return createEmptyWorkspace()
        val cleanPath = normalizeWorkspacePath(filePath)
        if (cleanPath.isBlank()) return workspace
        val nextFiles = workspace.files.toMutableMap().apply { remove(cleanPath) }
        val isVm = workspace.vmBacked || workspace.vmFileTree.isNotEmpty()
        val nextDeleted = if (isVm) (workspace.deletedPaths + cleanPath).distinct() else workspace.deletedPaths
        val nextVmTree = workspace.vmFileTree.filterNot { it == cleanPath }
        return workspace.copy(
            files = nextFiles,
            activePath = if (workspace.activePath == cleanPath) nextFiles.keys.firstOrNull().orEmpty() else workspace.activePath,
            entryPath = pickEntryPath(nextFiles, workspace.entryPath),
            vmFileTree = nextVmTree,
            deletedPaths = nextDeleted,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun updateWorkspacePlan(workspace: VirtualWorkspace?, plan: EmergentPlan): VirtualWorkspace {
        val base = workspace ?: createEmptyWorkspace()
        return base.copy(
            projectId = base.projectId ?: generateWorkspaceProjectId(),
            plan = plan,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun scaffoldRunnableProjectFiles(
        rawFiles: Map<String, WorkspaceFile>,
        projectTitle: String?,
        port: Int = 5173,
        designArchetype: String = "neutral",
        htmlLang: String = "id",
    ): List<Pair<String, String>> {
        val safePort = port.coerceIn(1024, 65535)
        val resultMap = LinkedHashMap<String, String>()
        rawFiles.values.forEach { resultMap[it.path] = it.content }
        val keys = resultMap.keys.toList()
        val pkgRaw = resultMap["package.json"].orEmpty()
        val pkgDeps = runCatching {
            val obj = org.json.JSONObject(pkgRaw)
            buildSet {
                listOf("dependencies", "devDependencies", "peerDependencies").forEach { sec ->
                    obj.optJSONObject(sec)?.keys()?.forEach { add(it) }
                }
            }
        }.getOrDefault(emptySet())
        val hasSubfolderPkg = keys.any {
            it.endsWith("/package.json") && it.count { ch -> ch == '/' } == 1
        }
        val pkgExists = resultMap.containsKey("package.json")
        val hasTailwindV3Deps = "tailwindcss" in pkgDeps && "@tailwindcss/vite" !in pkgDeps && "autoprefixer" in pkgDeps
        val hasReact = keys.any { Regex("\\.(tsx|jsx)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val isNextJs = "next" in pkgDeps ||
            listOf("next.config.mjs", "next.config.ts", "next.config.js", "next.config.cjs").any { resultMap.containsKey(it) } ||
            listOf("src/app/layout.tsx", "app/layout.tsx", "src/pages/_app.tsx", "pages/_app.tsx").any { resultMap.containsKey(it) }
        val isAstro = "astro" in pkgDeps ||
            listOf("astro.config.mjs", "astro.config.ts", "astro.config.js").any { resultMap.containsKey(it) }
        val isPythonProject = resultMap.containsKey("requirements.txt") ||
            resultMap.containsKey("pyproject.toml") ||
            (!hasReact && !pkgExists && !hasSubfolderPkg && keys.any { it.endsWith(".py", ignoreCase = true) })
        val isNodeBackendOnly = !hasReact && !resultMap.containsKey("index.html") && (
            "express" in pkgDeps || "fastify" in pkgDeps || "hono" in pkgDeps ||
                listOf("src/server.ts", "server/index.ts", "src/server.js", "server.ts", "server.js").any { resultMap.containsKey(it) }
            )
        val slug = (projectTitle ?: "adam-emergent-app")
            .lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
            .trim('-')
            .ifBlank { "adam-emergent-app" }

        if (!pkgExists && hasSubfolderPkg) {
            // Multi-folder monorepo (e.g. frontend/package.json + server/package.json): never fabricate a fake root SPA
        } else if (isNextJs) {
            if (!resultMap.containsKey("package.json")) {
                resultMap["package.json"] = """{
  "name": "$slug",
  "private": true,
  "version": "0.1.0",
  "scripts": {
    "dev": "next dev -H 0.0.0.0 -p $safePort",
    "build": "next build",
    "start": "next start -H 0.0.0.0 -p $safePort"
  },
  "dependencies": {
    "next": "^15.1.7",
    "react": "^19.0.0",
    "react-dom": "^19.0.0",
    "lucide-react": "^0.475.0",
    "clsx": "^2.1.1",
    "tailwind-merge": "^3.0.1"
  },
  "devDependencies": {
    "@tailwindcss/postcss": "^4.1.0",
    "@types/node": "^22.10.0",
    "@types/react": "^19.0.0",
    "@types/react-dom": "^19.0.0",
    "tailwindcss": "^4.1.0",
    "typescript": "^5.7.2"
  }
}
"""
            }
        } else if (hasReact && !isAstro) {
            val useTailwindV4 = !pkgExists || !hasTailwindV3Deps
            if (!resultMap.containsKey("package.json")) {
                resultMap["package.json"] = """
{
  "name": "$slug",
  "private": true,
  "version": "0.1.0",
  "type": "module",
  "scripts": {
    "dev": "vite --host 0.0.0.0 --port $safePort",
    "build": "tsc --noEmit && vite build",
    "preview": "vite preview --host 0.0.0.0 --port $safePort"
  },
  "dependencies": {
    "react": "^19.0.0",
    "react-dom": "^19.0.0",
    "lucide-react": "^0.475.0",
    "clsx": "^2.1.1",
    "tailwind-merge": "^3.0.1"
  },
  "devDependencies": {
    "@tailwindcss/vite": "^4.1.0",
    "@types/node": "^22.10.0",
    "@types/react": "^19.0.0",
    "@types/react-dom": "^19.0.0",
    "@vitejs/plugin-react": "^4.3.4",
    "tailwindcss": "^4.1.0",
    "typescript": "^5.7.2",
    "vite": "^6.2.0"
  }
}
""".trimIndent() + "\n"
            }
            val hasViteConfig = listOf("vite.config.ts", "vite.config.js", "vite.config.mts", "vite.config.mjs", "vite.config.cjs").any { resultMap.containsKey(it) }
            if (!hasViteConfig) {
                resultMap["vite.config.ts"] = modernViteReactConfigTs(safePort, useTailwindVitePlugin = useTailwindV4)
            }
            if (!resultMap.containsKey("tsconfig.json") && !resultMap.containsKey("tsconfig.app.json")) {
                resultMap["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2022",
    "useDefineForClassFields": true,
    "lib": ["ES2022", "DOM", "DOM.Iterable"],
    "module": "ESNext",
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "resolveJsonModule": true,
    "isolatedModules": true,
    "noEmit": true,
    "jsx": "react-jsx",
    "strict": true,
    "baseUrl": ".",
    "paths": {
      "@/*": ["./src/*"]
    }
  },
  "include": ["src", "App.tsx", "App.jsx"]
}
"""
            }
            val shouldScaffoldTailwindV3 = hasTailwindV3Deps
            val hasTailwindConfig = listOf("tailwind.config.js", "tailwind.config.ts", "tailwind.config.mjs", "tailwind.config.cjs").any { resultMap.containsKey(it) }
            if (shouldScaffoldTailwindV3 && !hasTailwindConfig) {
                resultMap["tailwind.config.js"] = modernTailwindConfigJs("'./index.html', './*.{js,ts,jsx,tsx}', './src/**/*.{js,ts,jsx,tsx}'")
            }
            val hasPostcssConfig = listOf("postcss.config.js", "postcss.config.cjs", "postcss.config.mjs").any { resultMap.containsKey(it) }
            if (shouldScaffoldTailwindV3 && !hasPostcssConfig) {
                resultMap["postcss.config.js"] = """export default {
  plugins: {
    tailwindcss: {},
    autoprefixer: {},
  },
};
"""
            }
            if (!pkgExists && !resultMap.containsKey("src/index.css") && !resultMap.containsKey("src/styles.css") && !resultMap.containsKey("index.css")) {
                resultMap["src/index.css"] = modernBaseStylesCss(
                    includeTailwindDirectives = true,
                    useTailwindV4 = useTailwindV4,
                    designArchetype = designArchetype,
                )
            }
            val canScaffoldCnHelper = (!pkgExists || ("clsx" in pkgDeps && "tailwind-merge" in pkgDeps)) &&
                !resultMap.containsKey("src/lib/cn.ts") &&
                !resultMap.containsKey("src/lib/utils.ts")
            if (canScaffoldCnHelper) {
                resultMap["src/lib/cn.ts"] = modernCnHelperTs()
            }
            if (!resultMap.containsKey("public/favicon.svg") && !resultMap.containsKey("public/favicon.ico")) {
                resultMap["public/favicon.svg"] = defaultFaviconSvg(projectTitle ?: "Emergent App", designArchetype)
            }
            if (!resultMap.containsKey("index.html")) {
                val safeDesc = (projectTitle ?: "Emergent App") + " — website modern dengan UI presisi, UX responsif, dan performa tinggi."
                resultMap["index.html"] = modernIndexHtml(
                    title = projectTitle ?: "Emergent App",
                    description = safeDesc,
                    mountId = "root",
                    entryScriptTag = """<script type="module" src="/src/main.tsx"></script>""",
                    designArchetype = designArchetype,
                    htmlLang = htmlLang,
                )
            }
            val hasAnyEntry = listOf(
                "src/main.tsx", "src/main.jsx", "src/main.ts", "src/main.js",
                "src/index.tsx", "src/index.jsx", "src/index.ts", "src/index.js",
            ).any { resultMap.containsKey(it) }
            if (!hasAnyEntry) {
                val appImport = when {
                    resultMap.containsKey("src/App.tsx") || resultMap.containsKey("src/App.jsx") -> "./App"
                    else -> "../App"
                }
                val cssImport = when {
                    resultMap.containsKey("src/index.css") -> "import './index.css';\n"
                    resultMap.containsKey("src/styles.css") -> "import './styles.css';\n"
                    resultMap.containsKey("index.css") -> "import '../index.css';\n"
                    else -> ""
                }
                resultMap["src/main.tsx"] = """import React from 'react';
import ReactDOM from 'react-dom/client';
${cssImport}import App from '$appImport';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
"""
            }
        } else if (!isAstro && !isPythonProject && !isNodeBackendOnly && !pkgExists) {
            val hasStaticHtml = keys.any {
                it.endsWith(".html", ignoreCase = true) || it.endsWith(".htm", ignoreCase = true)
            }
            if (hasStaticHtml) {
                resultMap["package.json"] = """{"name":"$slug","private":true,"version":"0.1.0","scripts":{"dev":"npx -y serve -l tcp://0.0.0.0:$safePort .","build":"echo 'Static HTML ready'"}}""" + "\n"
            }
        }

        val isSpecOnlyHarness = !pkgExists && !hasSubfolderPkg && !hasReact && !isNextJs && !isAstro &&
            !isPythonProject && !isNodeBackendOnly &&
            keys.none { it.endsWith(".html", ignoreCase = true) || it.endsWith(".htm", ignoreCase = true) } &&
            (resultMap.containsKey("AGENT_HARNESS.md") ||
                resultMap.containsKey("harness.schema.json") ||
                resultMap.containsKey("tools.manifest.json") ||
                resultMap.containsKey("eval-scenarios.json"))

        if (!resultMap.containsKey("README.md") && !isSpecOnlyHarness) {
            val runCmd = if (isPythonProject) {
                "pip install -r requirements.txt\nuvicorn app.main:app --host 0.0.0.0 --port $safePort --reload"
            } else {
                "npm install\nnpm run dev"
            }
            resultMap["README.md"] = "# ${projectTitle ?: "Emergent App"}\n\nDibangun dengan Adam Studio Android (Emergent E1).\n\n```bash\n$runCmd\n```\n"
        }

        return resultMap.entries.sortedBy { it.key }.map { it.key to it.value }
    }

    fun buildProjectZipBytes(
        files: Map<String, WorkspaceFile>,
        projectTitle: String?,
    ): ByteArray {
        val entries = scaffoldRunnableProjectFiles(files, projectTitle)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                val lowerExt = path.substringAfterLast('.', "").lowercase()
                val isBinaryDataUri = (
                    (lowerExt in setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "ico") &&
                        content.startsWith("data:image/", ignoreCase = true)) ||
                    (lowerExt in setOf("wav", "mp3", "ogg", "m4a", "aac", "flac", "webm") &&
                        content.startsWith("data:audio/", ignoreCase = true))
                    ) && content.contains(";base64,", ignoreCase = true)
                val entryBytes = if (isBinaryDataUri) {
                    val b64Payload = content.substringAfter(";base64,", "")
                    runCatching { Base64.decode(b64Payload, Base64.DEFAULT) }
                        .getOrElse { content.toByteArray(StandardCharsets.UTF_8) }
                } else {
                    content.toByteArray(StandardCharsets.UTF_8)
                }
                zos.write(entryBytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    fun initProjectTemplate(
        ws: VirtualWorkspace,
        template: String,
        projectTitle: String?,
        port: Int = 5173,
        extraDependencies: List<String> = emptyList(),
        overwrite: Boolean = false,
        designArchetype: String = "neutral",
        htmlLang: String = "id",
    ): Pair<VirtualWorkspace, List<String>> =
        initProjectTemplateImpl(ws, template, projectTitle, port, extraDependencies, overwrite, designArchetype, htmlLang)

    internal fun normalizeTemplateId(raw: String): String = when (raw.trim().lowercase()) {
        "ts-agent-harness", "ts-harness", "node-harness", "typescript-harness", "agent-harness-ts" -> "ts-agent-harness"
        "python-agent-harness", "py-harness", "python-harness", "agent-harness-py", "agent-harness-python" -> "python-agent-harness"
        "spec-only-harness", "spec-harness", "harness-spec", "portable-spec" -> "spec-only-harness"
        "remotion", "remotion-video", "remotion-studio", "reanimate", "remotion-app" -> "remotion"
        "vite-vanilla-ts", "vite-ts", "vanilla-ts" -> "vite-vanilla-ts"
        "nextjs-app", "nextjs", "next", "next-app" -> "nextjs-app"
        "fullstack-vite-sqlite", "fullstack-sqlite", "sqlite-fullstack", "vite-express-sqlite" -> "fullstack-vite-sqlite"
        "fullstack-vite-express", "fullstack", "vite-express", "react-express", "fullstack-ts" -> "fullstack-vite-express"
        "node-express-api", "express", "node-api", "express-api", "node" -> "node-express-api"
        "python-fastapi", "fastapi", "python", "py-fastapi", "py" -> "python-fastapi"
        "static-html", "html", "vanilla", "static" -> "static-html"
        else -> "vite-react-ts"
    }

    internal fun isBackendOnlyTemplate(raw: String): Boolean =
        normalizeTemplateId(raw) in setOf(
            "node-express-api",
            "python-fastapi",
            "ts-agent-harness",
            "python-agent-harness",
            "spec-only-harness",
        )

    internal fun parseNpmPackageSpec(spec: String): Pair<String, String> {
        val trimmed = spec.trim()
        if (trimmed.isBlank()) return "" to ""
        val atIdx = trimmed.lastIndexOf('@')
        return if (atIdx > 0) {
            trimmed.substring(0, atIdx).trim() to trimmed.substring(atIdx + 1).trim().ifBlank { "latest" }
        } else {
            trimmed to "latest"
        }
    }
}
