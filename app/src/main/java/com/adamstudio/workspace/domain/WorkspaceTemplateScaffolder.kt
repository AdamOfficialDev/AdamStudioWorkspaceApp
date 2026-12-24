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
    designArchetype: String = "neutral",
    htmlLang: String = "id",
): Pair<VirtualWorkspace, List<String>> {
    val safeLang = resolveHtmlLang(htmlLang)
    val safePort = port.coerceIn(1024, 65535)
    val normTemplate = WorkspaceEngine.normalizeTemplateId(template)
    val preset = resolveDesignArchetypePreset(designArchetype)
    val title = projectTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Emergent App"
    val slug = title
        .lowercase()
        .replace(Regex("[^a-z0-9-]+"), "-")
        .trim('-')
        .ifBlank { "adam-emergent-app" }
    val safeApiPort = if (safePort == 3001) 3002 else 3001

    val templateFiles = LinkedHashMap<String, String>()
    when (normTemplate) {
        "vite-vanilla-ts" -> {
            val pkg = org.json.JSONObject()
                .put("name", slug)
                .put("private", true)
                .put("version", "0.1.0")
                .put("type", "module")
                .put(
                    "scripts",
                    org.json.JSONObject()
                        .put("dev", "vite --host 0.0.0.0 --port $safePort")
                        .put("build", "tsc --noEmit && vite build")
                        .put("preview", "vite preview --host 0.0.0.0 --port $safePort"),
                )
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@types/node", "^22.10.0")
                        .put("typescript", "^5.7.2")
                        .put("vite", "^6.2.0"),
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
import path from 'path';

export default defineConfig({
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  server: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
  preview: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
});
"""
            templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2022",
    "useDefineForClassFields": true,
    "module": "ESNext",
    "lib": ["ES2022", "DOM", "DOM.Iterable"],
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "isolatedModules": true,
    "noEmit": true,
    "strict": true,
    "baseUrl": ".",
    "paths": {
      "@/*": ["./src/*"]
    }
  },
  "include": ["src"]
}
"""
            templateFiles["index.html"] = modernIndexHtml(
                title = title,
                description = "$title — pengalaman web modern yang cepat, responsif, dan terstruktur.",
                mountId = "app",
                entryScriptTag = """<script type="module" src="/src/main.ts"></script>""",
                bodyClass = "",
                designArchetype = preset.id,
                htmlLang = safeLang,
            )
            templateFiles["public/favicon.svg"] = defaultFaviconSvg(title, preset.id)
            templateFiles["src/style.css"] = modernBaseStylesCss(includeTailwindDirectives = false, designArchetype = preset.id)
            templateFiles["src/main.ts"] = """import './style.css';

const app = document.querySelector<HTMLDivElement>('#app');
if (app) {
  app.innerHTML = `<main style="min-height:100vh;padding:2.5rem 1.5rem;max-width:72rem;margin:0 auto;"><h1>$title</h1></main>`;
}
"""
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }

        "nextjs-app" -> {
            val deps = org.json.JSONObject()
                .put("next", "^15.1.7")
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.469.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^3.0.1")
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
                        .put("@tailwindcss/postcss", "^4.1.0")
                        .put("@types/node", "^22.10.0")
                        .put("@types/react", "^19.0.0")
                        .put("@types/react-dom", "^19.0.0")
                        .put("tailwindcss", "^4.1.0")
                        .put("typescript", "^5.7.2"),
                )
            templateFiles["package.json"] = pkg.toString(2) + "\n"
            templateFiles["next.config.mjs"] = """/** @type {import('next').NextConfig} */
const nextConfig = {
  images: { unoptimized: true },
};
export default nextConfig;
"""
            templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2022",
    "lib": ["dom", "dom.iterable", "esnext"],
    "allowJs": true,
    "skipLibCheck": true,
    "strict": true,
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
            templateFiles["postcss.config.mjs"] = """export default {
  plugins: { '@tailwindcss/postcss': {} },
};
"""
            templateFiles["src/app/globals.css"] = modernBaseStylesCss(includeTailwindDirectives = true, designArchetype = preset.id)
            templateFiles["public/favicon.svg"] = defaultFaviconSvg(title, preset.id)
            val safeNextTitle = title.replace("'", "\\'")
            val quotedThemeScript = org.json.JSONObject.quote(ANTI_FOUC_THEME_SCRIPT)
            templateFiles["src/app/layout.tsx"] = """import type { Metadata } from 'next';
import { ${preset.nextSansImport}, ${preset.nextDisplayImport}, JetBrains_Mono } from 'next/font/google';
import './globals.css';

const bodyFont = ${preset.nextSansImport}({ subsets: ['latin'], display: 'swap', variable: '--font-sans' });
const displayFont = ${preset.nextDisplayImport}({ subsets: ['latin'], display: 'swap', variable: '--font-display' });
const jetbrainsMono = JetBrains_Mono({ subsets: ['latin'], display: 'swap', variable: '--font-mono' });

export const metadata: Metadata = {
  title: '$safeNextTitle',
  description: '$safeNextTitle — dibangun dengan fokus UI, UX, aksesibilitas, dan performa tinggi.',
  icons: {
    icon: '/favicon.svg',
  },
  openGraph: {
    type: 'website',
    title: '$safeNextTitle',
    description: '$safeNextTitle — dibangun dengan fokus UI, UX, aksesibilitas, dan performa tinggi.',
  },
  twitter: {
    card: 'summary_large_image',
    title: '$safeNextTitle',
    description: '$safeNextTitle — dibangun dengan fokus UI, UX, aksesibilitas, dan performa tinggi.',
  },
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="$safeLang" suppressHydrationWarning className={`${'$'}{bodyFont.variable} ${'$'}{displayFont.variable} ${'$'}{jetbrainsMono.variable}`}>
      <head>
        <script dangerouslySetInnerHTML={{ __html: $quotedThemeScript }} />
      </head>
      <body className={`${'$'}{bodyFont.className} bg-[var(--bg)] text-[var(--ink)] antialiased`}>{children}</body>
    </html>
  );
}
"""
            templateFiles["src/app/page.tsx"] = """export default function HomePage() {
  return (
    <main className="min-h-screen p-8 max-w-6xl mx-auto">
      <h1 className="text-3xl font-bold tracking-tight">$title</h1>
    </main>
  );
}
"""
            templateFiles["src/lib/cn.ts"] = modernCnHelperTs()
            templateFiles["src/hooks/useTheme.ts"] = modernThemeHookTs()
            modernUiPrimitivesMap().forEach { (p, c) -> templateFiles[p] = c }
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE + ".next/\nout/\n"
        }

        "fullstack-vite-express" -> {
            val deps = org.json.JSONObject()
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.475.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^3.0.1")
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
                        .put("dev", "concurrently -k -n api,web \"npm:dev:api\" \"npm:dev:web\"")
                        .put("dev:web", "vite --host 0.0.0.0 --port $safePort")
                        .put("dev:api", "tsx watch server/index.ts")
                        .put("build", "tsc --noEmit && vite build")
                        .put("start", "node --import tsx server/index.ts"),
                )
                .put("dependencies", deps)
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@tailwindcss/vite", "^4.1.0")
                        .put("@types/cors", "^2.8.17")
                        .put("@types/express", "^4.17.21")
                        .put("@types/node", "^22.10.0")
                        .put("@types/react", "^19.0.0")
                        .put("@types/react-dom", "^19.0.0")
                        .put("@vitejs/plugin-react", "^4.3.4")
                        .put("concurrently", "^9.1.0")
                        .put("tailwindcss", "^4.1.0")
                        .put("tsx", "^4.19.2")
                        .put("typescript", "^5.7.2")
                        .put("vite", "^6.2.0"),
                )
            templateFiles["package.json"] = pkg.toString(2) + "\n"
            templateFiles["vite.config.ts"] = modernViteReactConfigTs(safePort, safeApiPort)
            templateFiles["src/lib/cn.ts"] = modernCnHelperTs()
            templateFiles["tsconfig.json"] = """{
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
  "include": ["src", "server"]
}
"""
            templateFiles["index.html"] = modernIndexHtml(
                title = title,
                description = "$title — aplikasi web full-stack modern dengan frontend React dan REST API Express.",
                mountId = "root",
                entryScriptTag = """<script type="module" src="/src/main.tsx"></script>""",
                designArchetype = preset.id,
                htmlLang = safeLang,
            )
            templateFiles["public/favicon.svg"] = defaultFaviconSvg(title, preset.id)
            templateFiles["src/index.css"] = modernBaseStylesCss(includeTailwindDirectives = true, designArchetype = preset.id)
            templateFiles["src/main.tsx"] = """import React from 'react';
import ReactDOM from 'react-dom/client';
import './index.css';
import App from './App';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
"""
            templateFiles["src/App.tsx"] = """import React, { useEffect, useState } from 'react';

export default function App() {
  const [status, setStatus] = useState<'loading' | 'ready' | 'error'>('loading');
  const [serviceName, setServiceName] = useState<string>('');

  useEffect(() => {
    fetch('/api/health')
      .then((res) => {
        if (!res.ok) throw new Error('API unavailable');
        return res.json();
      })
      .then((data) => {
        setServiceName(String(data.service || '$slug'));
        setStatus('ready');
      })
      .catch(() => setStatus('error'));
  }, []);

  return (
    <main className="min-h-screen bg-[var(--bg)] text-[var(--ink)] flex items-center justify-center p-6">
      <div className="text-center space-y-2 max-w-xl">
        <h1 className="text-3xl font-bold tracking-tight">$title</h1>
        <p className="text-sm text-[var(--ink-muted)]">
          Full-stack workspace ({status === 'ready' ? `API connected: ${'$'}{serviceName}` : status}).
        </p>
      </div>
    </main>
  );
}
"""
            templateFiles["server/index.ts"] = """import express from 'express';
import cors from 'cors';

const app = express();
const apiPort = Number(process.env.API_PORT || $safeApiPort);

app.use(cors());
app.use(express.json({ limit: '2mb' }));

app.get('/api/health', (_req, res) => {
  res.json({ ok: true, service: '$slug', port: apiPort });
});

app.use((err: unknown, _req: express.Request, res: express.Response, _next: express.NextFunction) => {
  const message = err instanceof Error ? err.message : 'Internal server error';
  res.status(500).json({ ok: false, error: message });
});

app.listen(apiPort, '0.0.0.0', () => {
  console.log('API server listening on http://0.0.0.0:' + apiPort);
});
"""
            templateFiles["src/hooks/useTheme.ts"] = modernThemeHookTs()
            modernUiPrimitivesMap().forEach { (p, c) -> templateFiles[p] = c }
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }

        "fullstack-vite-sqlite" -> {
            val deps = org.json.JSONObject()
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.475.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^3.0.1")
                .put("express", "^4.21.1")
                .put("cors", "^2.8.5")
                .put("better-sqlite3", "^11.7.0")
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
                        .put("dev", "concurrently -k -n api,web \"npm:dev:api\" \"npm:dev:web\"")
                        .put("dev:web", "vite --host 0.0.0.0 --port $safePort")
                        .put("dev:api", "tsx watch server/index.ts")
                        .put("build", "tsc --noEmit && vite build")
                        .put("test", "vitest run")
                        .put("start", "node --import tsx server/index.ts"),
                )
                .put("dependencies", deps)
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@tailwindcss/vite", "^4.1.0")
                        .put("@types/better-sqlite3", "^7.6.12")
                        .put("@types/cors", "^2.8.17")
                        .put("@types/express", "^4.17.21")
                        .put("@types/node", "^22.10.0")
                        .put("@types/react", "^19.0.0")
                        .put("@types/react-dom", "^19.0.0")
                        .put("@vitejs/plugin-react", "^4.3.4")
                        .put("concurrently", "^9.1.0")
                        .put("tailwindcss", "^4.1.0")
                        .put("tsx", "^4.19.2")
                        .put("typescript", "^5.7.2")
                        .put("vite", "^6.2.0")
                        .put("vitest", "^2.1.8"),
                )
            templateFiles["package.json"] = pkg.toString(2) + "\n"
            templateFiles["vite.config.ts"] = modernViteReactConfigTs(safePort, safeApiPort)
            templateFiles["src/lib/cn.ts"] = modernCnHelperTs()
            templateFiles["tsconfig.json"] = """{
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
  "include": ["src", "server"]
}
"""
            templateFiles["index.html"] = modernIndexHtml(
                title = title,
                description = "$title — full-stack React + Express + SQLite persisten siap produksi.",
                mountId = "root",
                entryScriptTag = """<script type="module" src="/src/main.tsx"></script>""",
                designArchetype = preset.id,
                htmlLang = safeLang,
            )
            templateFiles["public/favicon.svg"] = defaultFaviconSvg(title, preset.id)
            templateFiles["src/index.css"] = modernBaseStylesCss(includeTailwindDirectives = true, designArchetype = preset.id)
            templateFiles["src/main.tsx"] = """import React from 'react';
import ReactDOM from 'react-dom/client';
import './index.css';
import App from './App';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
"""
            templateFiles["src/hooks/useTheme.ts"] = modernThemeHookTs()
            modernUiPrimitivesMap().forEach { (p, c) -> templateFiles[p] = c }
            templateFiles["src/components/ui/TextField.tsx"] = """import React from 'react';
import { cn } from '@/lib/cn';

type TextFieldProps = React.InputHTMLAttributes<HTMLInputElement>;

export function TextField({ className, ...props }: TextFieldProps) {
  return (
    <input
      {...props}
      className={cn(
        'w-full min-h-[44px] rounded-xl border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] transition-colors focus:border-[var(--accent)] focus:outline-none',
        className,
      )}
    />
  );
}
"""
            templateFiles["src/App.tsx"] = """import React, { useEffect, useState } from 'react';
import { Button } from '@/components/ui/Button';
import { TextField } from '@/components/ui/TextField';

interface WorkspaceItem {
  id: number;
  title: string;
  createdAt: string;
}

export default function App() {
  const [items, setItems] = useState<WorkspaceItem[]>([]);
  const [titleInput, setTitleInput] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  async function loadItems() {
    try {
      setLoading(true);
      const res = await fetch('/api/items');
      if (!res.ok) throw new Error('Gagal memuat data API');
      const data = await res.json();
      setItems(Array.isArray(data.items) ? data.items : []);
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Terjadi kesalahan');
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void loadItems();
  }, []);

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    const clean = titleInput.trim();
    if (!clean) return;
    const res = await fetch('/api/items', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: clean }),
    });
    if (res.ok) {
      setTitleInput('');
      await loadItems();
    }
  }

  return (
    <main className="min-h-screen bg-[var(--bg)] text-[var(--ink)] p-6 flex justify-center">
      <div className="w-full max-w-xl space-y-5">
        <header>
          <h1 className="text-3xl font-bold tracking-tight">$title</h1>
          <p className="text-sm text-[var(--ink-muted)] mt-1">Express + SQLite persistent storage ready.</p>
        </header>
        <form onSubmit={handleSubmit} className="flex gap-2">
          <div className="flex-1">
            <TextField
              aria-label="Judul item baru"
              value={titleInput}
              onChange={(e) => setTitleInput(e.target.value)}
              placeholder="Tambah item baru..."
            />
          </div>
          <Button type="submit">Simpan</Button>
        </form>
        {loading && <p className="text-sm text-[var(--ink-muted)]">Memuat data…</p>}
        {error && <p className="text-sm text-rose-500">{error}</p>}
        <ul className="space-y-2">
          {items.map((item) => (
            <li key={item.id} className="rounded-xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3 text-sm shadow-soft">
              {item.title}
            </li>
          ))}
        </ul>
      </div>
    </main>
  );
}
"""
            templateFiles["server/db.ts"] = """import Database from 'better-sqlite3';
import fs from 'node:fs';
import path from 'node:path';

export interface ItemRecord {
  id: number;
  title: string;
  createdAt: string;
}

export function createItemStore(dbFile = path.resolve(process.cwd(), 'data/app.db')) {
  if (dbFile !== ':memory:') {
    fs.mkdirSync(path.dirname(dbFile), { recursive: true });
  }
  const db = new Database(dbFile);
  db.exec(`
    CREATE TABLE IF NOT EXISTS items (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      title TEXT NOT NULL,
      created_at TEXT NOT NULL
    )
  `);

  return {
    list(): ItemRecord[] {
      return db.prepare('SELECT id, title, created_at AS createdAt FROM items ORDER BY id DESC').all() as ItemRecord[];
    },
    insert(title: string): ItemRecord {
      const now = new Date().toISOString();
      const info = db.prepare('INSERT INTO items (title, created_at) VALUES (?, ?)').run(title, now);
      return { id: Number(info.lastInsertRowid), title, createdAt: now };
    },
    close() {
      db.close();
    },
  };
}
"""
            templateFiles["server/index.ts"] = """import express from 'express';
import cors from 'cors';
import { createItemStore } from './db';

const app = express();
const apiPort = Number(process.env.API_PORT || $safeApiPort);
const store = createItemStore();

app.use(cors());
app.use(express.json({ limit: '2mb' }));

app.get('/api/health', (_req, res) => {
  res.json({ ok: true, service: '$slug', database: 'sqlite', port: apiPort });
});

app.get('/api/items', (_req, res) => {
  res.json({ ok: true, items: store.list() });
});

app.post('/api/items', (req, res) => {
  const title = String(req.body?.title || '').trim();
  if (!title) return res.status(400).json({ ok: false, error: 'Title wajib diisi' });
  const created = store.insert(title.slice(0, 140));
  return res.status(201).json({ ok: true, item: created });
});

app.use((err: unknown, _req: express.Request, res: express.Response, _next: express.NextFunction) => {
  const message = err instanceof Error ? err.message : 'Internal server error';
  res.status(500).json({ ok: false, error: message });
});

app.listen(apiPort, '0.0.0.0', () => {
  console.log('SQLite API server listening on http://0.0.0.0:' + apiPort);
});
"""
            templateFiles["server/app.test.ts"] = """import { describe, expect, it } from 'vitest';
import { createItemStore } from './db';

describe('SQLite ItemStore', () => {
  it('inserts and lists records cleanly', () => {
    const store = createItemStore(':memory:');
    const created = store.insert('First task');
    expect(created.title).toBe('First task');
    const all = store.list();
    expect(all).toHaveLength(1);
    expect(all[0].title).toBe('First task');
    store.close();
  });
});
"""
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE + "data/\n*.db\n"
        }

        "node-express-api" -> {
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
                        .put("@types/express", "^4.17.21")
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
app.use(express.json({ limit: '2mb' }));

app.get('/health', (_req, res) => {
  res.json({ ok: true, service: '$slug' });
});

app.use((err: unknown, _req: express.Request, res: express.Response, _next: express.NextFunction) => {
  const message = err instanceof Error ? err.message : 'Internal server error';
  res.status(500).json({ ok: false, error: message });
});

app.listen(port, '0.0.0.0', () => {
  console.log('Server listening on http://0.0.0.0:' + port);
});
"""
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }

        "python-fastapi" -> {
            val reqLines = linkedSetOf("fastapi>=0.115.0", "uvicorn[standard]>=0.32.0", "pydantic>=2.9.0")
            extraDependencies.forEach { raw ->
                val clean = raw.trim()
                if (clean.isNotBlank()) reqLines.add(clean)
            }
            templateFiles["requirements.txt"] = reqLines.joinToString("\n") + "\n"
            templateFiles["app/__init__.py"] = ""
            templateFiles["app/main.py"] = """from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

app = FastAPI(title="$title")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


@app.get("/health")
def health_check():
    return {"ok": True, "service": "$slug"}
"""
            templateFiles[".gitignore"] = """.venv/
__pycache__/
*.py[cod]
.pytest_cache/
.env
"""
        }

        "static-html" -> {
            templateFiles["package.json"] = """{"name":"$slug","private":true,"version":"0.1.0","scripts":{"dev":"npx -y serve -l tcp://0.0.0.0:$safePort .","build":"echo 'Static HTML ready'"}}""" + "\n"
            templateFiles["index.html"] = modernIndexHtml(
                title = title,
                description = "$title — antarmuka web modern, cepat, dan responsif.",
                faviconHref = "./favicon.svg",
                extraHeadTag = """<link rel="stylesheet" href="./styles.css" />""",
                bodyClass = "",
                bodyContent = """    <main id="app">
      <h1>$title</h1>
    </main>
    <script src="./app.js"></script>""",
                designArchetype = preset.id,
                htmlLang = safeLang,
            )
            templateFiles["favicon.svg"] = defaultFaviconSvg(title, preset.id)
            templateFiles["styles.css"] = modernBaseStylesCss(includeTailwindDirectives = false, designArchetype = preset.id)
            templateFiles["app.js"] = """document.addEventListener('DOMContentLoaded', () => {
  console.log('$slug initialized');
});
"""
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }

        "ts-agent-harness", "python-agent-harness", "spec-only-harness" -> {
            templateFiles.putAll(
                HarnessStarterTemplates.buildFiles(
                    templateId = normTemplate,
                    title = title,
                    slug = slug,
                ),
            )
            if (extraDependencies.isNotEmpty()) {
                val cleanedExtra = extraDependencies.map { it.trim() }.filter { it.isNotBlank() }.distinct()
                when (normTemplate) {
                    "ts-agent-harness" -> templateFiles["package.json"]?.let { rawPkg ->
                        runCatching {
                            val pkgObj = org.json.JSONObject(rawPkg)
                            val depsObj = pkgObj.optJSONObject("dependencies") ?: org.json.JSONObject()
                            cleanedExtra.forEach { raw ->
                                val (name, ver) = WorkspaceEngine.parseNpmPackageSpec(raw)
                                if (name.isNotBlank()) depsObj.put(name, ver)
                            }
                            if (depsObj.length() > 0) {
                                pkgObj.put("dependencies", depsObj)
                                templateFiles["package.json"] = pkgObj.toString(2) + "\n"
                            }
                        }
                    }
                    "python-agent-harness" -> {
                        val existingReq = templateFiles["requirements.txt"].orEmpty().trimEnd()
                        val existingLines = existingReq.lines()
                            .map { it.trim() }
                            .filter { it.isNotBlank() && !it.startsWith("#") }
                            .toSet()
                        val toAdd = cleanedExtra.filterNot { it in existingLines }
                        if (toAdd.isNotEmpty()) {
                            templateFiles["requirements.txt"] = buildString {
                                if (existingReq.isNotBlank()) appendLine(existingReq)
                                toAdd.forEach { appendLine(it) }
                            }
                        }
                        templateFiles["pyproject.toml"]?.let { rawPyProject ->
                            if (!Regex("""(?m)^\s*dependencies\s*=""").containsMatchIn(rawPyProject)) {
                                val depListLiteral = cleanedExtra.joinToString(", ") { "\"$it\"" }
                                val updated = rawPyProject.replace(
                                    Regex("""(?m)^(requires-python\s*=\s*"[^"]*"\s*)$"""),
                                    "$1\ndependencies = [$depListLiteral]",
                                )
                                templateFiles["pyproject.toml"] = updated
                            }
                        }
                    }
                }
            }
        }

        "remotion" -> {
            templateFiles.putAll(
                remotionTemplateFilesMap(
                    projectTitle = title,
                    port = safePort,
                    designArchetype = preset.id,
                    htmlLang = safeLang,
                    extraDependencies = extraDependencies,
                ),
            )
        }

        else -> {
            // Default: vite-react-ts with React 19, Vite 6, Tailwind CSS v4, Lucide, and @/* alias pre-wired
            val deps = org.json.JSONObject()
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.475.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^3.0.1")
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
    <main className="min-h-screen bg-[var(--bg)] text-[var(--ink)] flex items-center justify-center p-6">
      <div className="text-center space-y-2 max-w-xl">
        <h1 className="text-3xl font-bold tracking-tight">$title</h1>
        <p className="text-sm text-[var(--ink-muted)]">Workspace siap dikembangkan dengan token desain semantik dan performa optimal.</p>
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
                designArchetype = preset.id,
                htmlLang = safeLang,
            )
            baseScaffold.forEach { (p, c) -> templateFiles[p] = c }
            if (templateFiles.keys.none { it.equals("src/hooks/useTheme.ts", ignoreCase = true) }) {
                templateFiles["src/hooks/useTheme.ts"] = modernThemeHookTs()
            }
            modernUiPrimitivesMap().forEach { (p, c) ->
                if (templateFiles.keys.none { it.equals(p, ignoreCase = true) }) {
                    templateFiles[p] = c
                }
            }
            if (extraDependencies.isNotEmpty() && templateFiles.containsKey("package.json")) {
                runCatching {
                    val pkgObj = org.json.JSONObject(templateFiles["package.json"]!!)
                    pkgObj.put("dependencies", deps)
                    templateFiles["package.json"] = pkgObj.toString(2) + "\n"
                }
            }
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }
    }

    if (!templateFiles.containsKey("README.md")) {
        val runBlock = if (normTemplate == "python-fastapi") {
            "```bash\npip install -r requirements.txt\nuvicorn app.main:app --host 0.0.0.0 --port $safePort --reload\n```"
        } else {
            "```bash\nnpm install\nnpm run dev\n```"
        }
        templateFiles["README.md"] = "# $title\n\nDibangun dengan Adam Studio Android.\n\n$runBlock\n"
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


