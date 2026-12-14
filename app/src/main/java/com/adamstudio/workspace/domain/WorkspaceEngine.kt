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

    fun normalizeWorkspacePath(rawPath: String): String {
        return rawPath.trim()
            .replace('\\', '/')
            .removePrefix("./")
            .trimStart('/')
            .replace(Regex("/{2,}"), "/")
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

    fun compileWorkspaceToHtml(workspace: VirtualWorkspace): Pair<String, String> =
        compileWorkspaceHtmlImpl(workspace)

    fun scaffoldRunnableProjectFiles(
        rawFiles: Map<String, WorkspaceFile>,
        projectTitle: String?,
        port: Int = 5173,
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
    "lucide-react": "^0.469.0"
  },
  "devDependencies": {
    "@types/node": "^22.9.0",
    "@types/react": "^19.0.0",
    "@types/react-dom": "^19.0.0",
    "autoprefixer": "^10.4.20",
    "postcss": "^8.4.49",
    "tailwindcss": "^3.4.15",
    "typescript": "^5.6.3"
  }
}
"""
            }
        } else if (hasReact && !isAstro) {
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
    "react": "^18.3.1",
    "react-dom": "^18.3.1",
    "lucide-react": "^0.469.0",
    "clsx": "^2.1.1",
    "tailwind-merge": "^2.5.4"
  },
  "devDependencies": {
    "@types/node": "^22.9.0",
    "@types/react": "^18.3.12",
    "@types/react-dom": "^18.3.1",
    "@vitejs/plugin-react": "^4.3.4",
    "autoprefixer": "^10.4.20",
    "postcss": "^8.4.49",
    "tailwindcss": "^3.4.15",
    "typescript": "^5.6.3",
    "vite": "^5.4.14"
  }
}
""".trimIndent() + "\n"
            }
            val hasViteConfig = listOf("vite.config.ts", "vite.config.js", "vite.config.mts", "vite.config.mjs", "vite.config.cjs").any { resultMap.containsKey(it) }
            if (!hasViteConfig) {
                resultMap["vite.config.ts"] = """import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'path';

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  server: {
    host: '0.0.0.0',
    port: $safePort,
    allowedHosts: true,
  },
  preview: {
    host: '0.0.0.0',
    port: $safePort,
    allowedHosts: true,
  },
});
"""
            }
            if (!resultMap.containsKey("tsconfig.json") && !resultMap.containsKey("tsconfig.app.json")) {
                resultMap["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2020",
    "useDefineForClassFields": true,
    "lib": ["ES2020", "DOM", "DOM.Iterable"],
    "module": "ESNext",
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "resolveJsonModule": true,
    "isolatedModules": true,
    "noEmit": true,
    "jsx": "react-jsx",
    "strict": false,
    "baseUrl": ".",
    "paths": {
      "@/*": ["./src/*"]
    }
  },
  "include": ["src", "App.tsx", "App.jsx"]
}
"""
            }
            val shouldScaffoldTailwind = !pkgExists || hasTailwindV3Deps
            val hasTailwindConfig = listOf("tailwind.config.js", "tailwind.config.ts", "tailwind.config.mjs", "tailwind.config.cjs").any { resultMap.containsKey(it) }
            if (shouldScaffoldTailwind && !hasTailwindConfig) {
                resultMap["tailwind.config.js"] = """/** @type {import('tailwindcss').Config} */
export default {
  content: [
    "./index.html",
    "./*.{js,ts,jsx,tsx}",
    "./src/**/*.{js,ts,jsx,tsx}",
  ],
  theme: {
    extend: {},
  },
  plugins: [],
};
"""
            }
            val hasPostcssConfig = listOf("postcss.config.js", "postcss.config.cjs", "postcss.config.mjs").any { resultMap.containsKey(it) }
            if (shouldScaffoldTailwind && !hasPostcssConfig) {
                resultMap["postcss.config.js"] = """export default {
  plugins: {
    tailwindcss: {},
    autoprefixer: {},
  },
};
"""
            }
            if (!pkgExists && !resultMap.containsKey("src/index.css") && !resultMap.containsKey("src/styles.css") && !resultMap.containsKey("index.css")) {
                resultMap["src/index.css"] = """@tailwind base;
@tailwind components;
@tailwind utilities;

:root {
  --bg: #f8fafc;
  --surface: #ffffff;
  --surface-elevated: #f1f5f9;
  --ink: #0f172a;
  --ink-muted: #475569;
  --accent: #0284c7;
  --border: rgba(15, 23, 42, 0.1);
  color-scheme: light dark;
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #0b0d12;
    --surface: #121621;
    --surface-elevated: #1a2030;
    --ink: #f4f6fb;
    --ink-muted: #9aa4b8;
    --accent: #38bdf8;
    --border: rgba(255, 255, 255, 0.1);
  }
}

html {
  scroll-behavior: smooth;
}

body {
  margin: 0;
  font-family: 'Plus Jakarta Sans', Inter, system-ui, -apple-system, sans-serif;
  background-color: var(--bg);
  color: var(--ink);
  -webkit-font-smoothing: antialiased;
}

img {
  max-width: 100%;
  height: auto;
}

@media (prefers-reduced-motion: reduce) {
  *, *::before, *::after {
    animation-duration: 0.01ms !important;
    transition-duration: 0.01ms !important;
    scroll-behavior: auto !important;
  }
}
"""
            }
            if (!resultMap.containsKey("index.html")) {
                val safeDesc = (projectTitle ?: "Emergent App") + " — website modern dengan UI presisi, UX responsif, dan performa tinggi."
                resultMap["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <meta name="description" content="$safeDesc" />
    <link rel="preconnect" href="https://fonts.googleapis.com" />
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
    <link href="https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
    <title>${projectTitle ?: "Emergent App"}</title>
  </head>
  <body class="antialiased">
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
"""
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
            resultMap["package.json"] = """{"name":"$slug","private":true,"version":"0.1.0","scripts":{"dev":"npx -y serve -l tcp://0.0.0.0:$safePort .","build":"echo 'Static HTML ready'"}}""" + "\n"
        }

        if (!resultMap.containsKey("README.md")) {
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
                val isImageDataUri = lowerExt in setOf("png", "jpg", "jpeg", "webp", "gif") &&
                    content.startsWith("data:image/", ignoreCase = true) &&
                    content.contains(";base64,", ignoreCase = true)
                val entryBytes = if (isImageDataUri) {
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
    ): Pair<VirtualWorkspace, List<String>> =
        initProjectTemplateImpl(ws, template, projectTitle, port, extraDependencies, overwrite)

    internal fun normalizeTemplateId(raw: String): String = when (raw.trim().lowercase()) {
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
        normalizeTemplateId(raw) in setOf("node-express-api", "python-fastapi")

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
