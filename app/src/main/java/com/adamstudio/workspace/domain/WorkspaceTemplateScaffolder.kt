package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile

internal fun initProjectTemplateImpl(
    ws: VirtualWorkspace,
    template: String,
    projectTitle: String?,
    port: Int = 5173,
    extraDependencies: List<String> = emptyList(),
    overwrite: Boolean = false,
): Pair<VirtualWorkspace, List<String>> {
    val safePort = port.coerceIn(1024, 65535)
    val normTemplate = template.trim().lowercase().ifBlank { "vite-react-ts" }
    val title = projectTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Emergent App"
    val slug = title
        .lowercase()
        .replace(Regex("[^a-z0-9-]+"), "-")
        .trim('-')
        .ifBlank { "adam-emergent-app" }

    val templateFiles = LinkedHashMap<String, String>()
    when (normTemplate) {
        "vite-vanilla-ts", "vite-ts", "vanilla-ts" -> {
            val pkg = org.json.JSONObject()
                .put("name", slug)
                .put("private", true)
                .put("version", "0.1.0")
                .put("type", "module")
                .put(
                    "scripts",
                    org.json.JSONObject()
                        .put("dev", "vite --host 0.0.0.0 --port $safePort")
                        .put("build", "tsc && vite build")
                        .put("preview", "vite preview --host 0.0.0.0 --port $safePort"),
                )
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("typescript", "^5.6.3")
                        .put("vite", "^5.4.14"),
                )
            if (extraDependencies.isNotEmpty()) {
                val deps = org.json.JSONObject()
                extraDependencies.forEach { raw ->
                    val (name, ver) = WorkspaceEngine.parseNpmPackageSpec(raw)
                    if (name.isNotBlank()) deps.put(name, ver)
                }
                if (deps.length() > 0) pkg.put("dependencies", deps)
            }
            templateFiles["package.json"] = pkg.toString(2) + "\n"
            templateFiles["vite.config.ts"] = """import { defineConfig } from 'vite';

export default defineConfig({
  server: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
  preview: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
});
"""
            templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2020",
    "useDefineForClassFields": true,
    "module": "ESNext",
    "lib": ["ES2020", "DOM", "DOM.Iterable"],
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "isolatedModules": true,
    "noEmit": true,
    "strict": true
  },
  "include": ["src"]
}
"""
            templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>$title</title>
  </head>
  <body>
    <div id="app"></div>
    <script type="module" src="/src/main.ts"></script>
  </body>
</html>
"""
            templateFiles["src/style.css"] = """* { box-sizing: border-box; }
body { margin: 0; font-family: Inter, system-ui, sans-serif; background: #09090b; color: #f4f4f5; }
"""
            templateFiles["src/main.ts"] = """import './style.css';

const app = document.querySelector<HTMLDivElement>('#app');
if (app) {
  app.innerHTML = `<main style="padding:2rem;"><h1>$title</h1></main>`;
}
"""
        }

        "nextjs-app", "nextjs", "next" -> {
            val deps = org.json.JSONObject()
                .put("next", "^15.1.0")
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.469.0")
            extraDependencies.forEach { raw ->
                val (name, ver) = WorkspaceEngine.parseNpmPackageSpec(raw)
                if (name.isNotBlank()) deps.put(name, ver)
            }
            val pkg = org.json.JSONObject()
                .put("name", slug)
                .put("private", true)
                .put("version", "0.1.0")
                .put(
                    "scripts",
                    org.json.JSONObject()
                        .put("dev", "next dev -H 0.0.0.0 -p $safePort")
                        .put("build", "next build")
                        .put("start", "next start -H 0.0.0.0 -p $safePort"),
                )
                .put("dependencies", deps)
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@types/node", "^22.9.0")
                        .put("@types/react", "^19.0.0")
                        .put("@types/react-dom", "^19.0.0")
                        .put("autoprefixer", "^10.4.20")
                        .put("postcss", "^8.4.49")
                        .put("tailwindcss", "^3.4.15")
                        .put("typescript", "^5.6.3"),
                )
            templateFiles["package.json"] = pkg.toString(2) + "\n"
            templateFiles["next.config.mjs"] = """/** @type {import('next').NextConfig} */
const nextConfig = {};
export default nextConfig;
"""
            templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2017",
    "lib": ["dom", "dom.iterable", "esnext"],
    "allowJs": true,
    "skipLibCheck": true,
    "strict": false,
    "noEmit": true,
    "esModuleInterop": true,
    "module": "esnext",
    "moduleResolution": "bundler",
    "resolveJsonModule": true,
    "isolatedModules": true,
    "jsx": "preserve",
    "incremental": true,
    "plugins": [{ "name": "next" }],
    "paths": { "@/*": ["./src/*"] }
  },
  "include": ["next-env.d.ts", "**/*.ts", "**/*.tsx", ".next/types/**/*.ts"],
  "exclude": ["node_modules"]
}
"""
            templateFiles["tailwind.config.ts"] = """import type { Config } from 'tailwindcss';

const config: Config = {
  content: ['./src/**/*.{js,ts,jsx,tsx,mdx}'],
  theme: { extend: {} },
  plugins: [],
};
export default config;
"""
            templateFiles["postcss.config.js"] = """export default {
  plugins: { tailwindcss: {}, autoprefixer: {} },
};
"""
            templateFiles["src/app/globals.css"] = """@tailwind base;
@tailwind components;
@tailwind utilities;
"""
            templateFiles["src/app/layout.tsx"] = """import type { Metadata } from 'next';
import './globals.css';

export const metadata: Metadata = {
  title: '$title',
  description: 'Built with Adam Studio Workspace',
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="id" className="dark">
      <body className="bg-zinc-950 text-zinc-100 antialiased">{children}</body>
    </html>
  );
}
"""
            templateFiles["src/app/page.tsx"] = """export default function HomePage() {
  return (
    <main className="min-h-screen p-8">
      <h1 className="text-2xl font-bold">$title</h1>
    </main>
  );
}
"""
        }

        "node-express-api", "express", "node-api" -> {
            val deps = org.json.JSONObject()
                .put("express", "^4.21.1")
                .put("cors", "^2.8.5")
            extraDependencies.forEach { raw ->
                val (name, ver) = WorkspaceEngine.parseNpmPackageSpec(raw)
                if (name.isNotBlank()) deps.put(name, ver)
            }
            val pkg = org.json.JSONObject()
                .put("name", slug)
                .put("private", true)
                .put("version", "0.1.0")
                .put("type", "module")
                .put(
                    "scripts",
                    org.json.JSONObject()
                        .put("dev", "tsx watch src/server.ts")
                        .put("build", "tsc")
                        .put("start", "node dist/server.js"),
                )
                .put("dependencies", deps)
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@types/cors", "^2.8.17")
                        .put("@types/express", "^5.0.0")
                        .put("@types/node", "^22.9.0")
                        .put("tsx", "^4.19.2")
                        .put("typescript", "^5.6.3"),
                )
            templateFiles["package.json"] = pkg.toString(2) + "\n"
            templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2022",
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "outDir": "dist",
    "rootDir": "src",
    "strict": true,
    "esModuleInterop": true,
    "skipLibCheck": true
  },
  "include": ["src"]
}
"""
            templateFiles["src/server.ts"] = """import express from 'express';
import cors from 'cors';

const app = express();
const port = Number(process.env.PORT || $safePort);

app.use(cors());
app.use(express.json());

app.get('/health', (_req, res) => {
  res.json({ ok: true, service: '$slug' });
});

app.listen(port, '0.0.0.0', () => {
  console.log('Server listening on http://0.0.0.0:' + port);
});
"""
        }

        "static-html", "html", "vanilla" -> {
            templateFiles["package.json"] = """{"name":"$slug","private":true,"version":"0.1.0","scripts":{"dev":"npx -y serve -l tcp://0.0.0.0:$safePort .","build":"echo 'Static HTML ready'"}}""" + "\n"
            templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>$title</title>
    <link rel="stylesheet" href="./styles.css" />
  </head>
  <body>
    <main id="app">
      <h1>$title</h1>
    </main>
    <script src="./app.js"></script>
  </body>
</html>
"""
            templateFiles["styles.css"] = """* { box-sizing: border-box; }
body { margin: 0; font-family: Inter, system-ui, sans-serif; background: #09090b; color: #f4f4f5; }
"""
            templateFiles["app.js"] = """document.addEventListener('DOMContentLoaded', () => {
  console.log('$slug initialized');
});
"""
        }

        else -> {
            // Default: vite-react-ts with Tailwind & Lucide pre-wired
            val deps = org.json.JSONObject()
                .put("react", "^18.3.1")
                .put("react-dom", "^18.3.1")
                .put("lucide-react", "^0.469.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^2.5.4")
            extraDependencies.forEach { raw ->
                val (name, ver) = WorkspaceEngine.parseNpmPackageSpec(raw)
                if (name.isNotBlank()) deps.put(name, ver)
            }
            val baseScaffold = WorkspaceEngine.scaffoldRunnableProjectFiles(
                rawFiles = mapOf(
                    "src/App.tsx" to WorkspaceFile(
                        path = "src/App.tsx",
                        content = """import React from 'react';

export default function App() {
  return (
    <main className="min-h-screen bg-zinc-950 text-zinc-100 flex items-center justify-center p-6">
      <div className="text-center space-y-2">
        <h1 className="text-2xl font-bold">$title</h1>
        <p className="text-sm text-zinc-400">Vite + React + TypeScript workspace siap dikembangkan.</p>
      </div>
    </main>
  );
}
""",
                        language = "tsx",
                    ),
                ),
                projectTitle = title,
                port = safePort,
            )
            baseScaffold.forEach { (p, c) -> templateFiles[p] = c }
            if (extraDependencies.isNotEmpty() && templateFiles.containsKey("package.json")) {
                runCatching {
                    val pkgObj = org.json.JSONObject(templateFiles["package.json"]!!)
                    pkgObj.put("dependencies", deps)
                    templateFiles["package.json"] = pkgObj.toString(2) + "\n"
                }
            }
        }
    }

    if (!templateFiles.containsKey("README.md")) {
        templateFiles["README.md"] = "# $title\n\nDibangun dengan Adam Studio Android.\n"
    }

    var nextWs = ws
    val addedPaths = mutableListOf<String>()
    for ((rawPath, content) in templateFiles) {
        val clean = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (clean.isBlank()) continue
        if (overwrite || !nextWs.files.containsKey(clean)) {
            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
            addedPaths.add(clean)
        }
    }
    return nextWs to addedPaths
}
