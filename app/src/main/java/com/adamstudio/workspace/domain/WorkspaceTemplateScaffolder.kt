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
    val normTemplate = WorkspaceEngine.normalizeTemplateId(template)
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
            templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <meta name="description" content="$title — pengalaman web modern yang cepat, responsif, dan terstruktur." />
    <link rel="preconnect" href="https://fonts.googleapis.com" />
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
    <link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
    <title>$title</title>
  </head>
  <body>
    <div id="app"></div>
    <script type="module" src="/src/main.ts"></script>
  </body>
</html>
"""
            templateFiles["src/style.css"] = modernBaseStylesCss(includeTailwindDirectives = false)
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
                .put("tailwind-merge", "^2.5.4")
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
            templateFiles["postcss.config.js"] = """export default {
  plugins: { '@tailwindcss/postcss': {} },
};
"""
            templateFiles["src/app/globals.css"] = modernBaseStylesCss(includeTailwindDirectives = true)
            templateFiles["src/app/layout.tsx"] = """import type { Metadata } from 'next';
import { Inter, JetBrains_Mono, Plus_Jakarta_Sans } from 'next/font/google';
import './globals.css';

const inter = Inter({ subsets: ['latin'], display: 'swap', variable: '--font-sans' });
const plusJakarta = Plus_Jakarta_Sans({ subsets: ['latin'], display: 'swap', variable: '--font-display' });
const jetbrainsMono = JetBrains_Mono({ subsets: ['latin'], display: 'swap', variable: '--font-mono' });

export const metadata: Metadata = {
  title: '$title',
  description: '$title — dibangun dengan fokus UI, UX, aksesibilitas, dan performa tinggi.',
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="id" className={`${'$'}{inter.variable} ${'$'}{plusJakarta.variable} ${'$'}{jetbrainsMono.variable}`}>
      <body className={`${'$'}{inter.className} bg-[var(--bg)] text-[var(--ink)] antialiased`}>{children}</body>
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
            modernUiPrimitivesMap().forEach { (p, c) -> templateFiles[p] = c }
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE + ".next/\nout/\n"
        }

        "fullstack-vite-express" -> {
            val deps = org.json.JSONObject()
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.475.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^2.6.0")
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
                        .put("start", "node --loader tsx server/index.ts"),
                )
                .put("dependencies", deps)
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@tailwindcss/vite", "^4.1.0")
                        .put("@types/cors", "^2.8.17")
                        .put("@types/express", "^5.0.0")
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
            templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <meta name="description" content="$title — aplikasi web full-stack modern dengan frontend React dan REST API Express." />
    <link rel="preconnect" href="https://fonts.googleapis.com" />
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
    <link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
    <title>$title</title>
  </head>
  <body class="antialiased">
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
"""
            templateFiles["src/index.css"] = modernBaseStylesCss(includeTailwindDirectives = true)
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
            modernUiPrimitivesMap().forEach { (p, c) -> templateFiles[p] = c }
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }

        "fullstack-vite-sqlite" -> {
            val deps = org.json.JSONObject()
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.475.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^2.6.0")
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
                        .put("start", "node --loader tsx server/index.ts"),
                )
                .put("dependencies", deps)
                .put(
                    "devDependencies",
                    org.json.JSONObject()
                        .put("@tailwindcss/vite", "^4.1.0")
                        .put("@types/better-sqlite3", "^7.6.12")
                        .put("@types/cors", "^2.8.17")
                        .put("@types/express", "^5.0.0")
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
            templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <meta name="description" content="$title — full-stack React + Express + SQLite persisten siap produksi." />
    <link rel="preconnect" href="https://fonts.googleapis.com" />
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
    <link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
    <title>$title</title>
  </head>
  <body class="antialiased">
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
"""
            templateFiles["src/index.css"] = modernBaseStylesCss(includeTailwindDirectives = true)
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
            modernUiPrimitivesMap().forEach { (p, c) -> templateFiles[p] = c }
            templateFiles["src/components/ui/TextField.tsx"] = """import React from 'react';
import { cn } from '@/lib/cn';

type TextFieldProps = React.InputHTMLAttributes<HTMLInputElement>;

export function TextField({ className, ...props }: TextFieldProps) {
  return (
    <input
      {...props}
      className={cn(
        'w-full min-h-[42px] rounded-xl border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] transition-colors focus:border-[var(--accent)] focus:outline-none',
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
            templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <meta name="description" content="$title — antarmuka web modern, cepat, dan responsif." />
    <link rel="preconnect" href="https://fonts.googleapis.com" />
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
    <link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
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
            templateFiles["styles.css"] = modernBaseStylesCss(includeTailwindDirectives = false)
            templateFiles["app.js"] = """document.addEventListener('DOMContentLoaded', () => {
  console.log('$slug initialized');
});
"""
            templateFiles[".gitignore"] = DEFAULT_NODE_GITIGNORE
        }

        else -> {
            // Default: vite-react-ts with React 19, Vite 6, Tailwind CSS v4, Lucide, and @/* alias pre-wired
            val deps = org.json.JSONObject()
                .put("react", "^19.0.0")
                .put("react-dom", "^19.0.0")
                .put("lucide-react", "^0.475.0")
                .put("clsx", "^2.1.1")
                .put("tailwind-merge", "^2.6.0")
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
            )
            baseScaffold.forEach { (p, c) -> templateFiles[p] = c }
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

internal fun modernViteReactConfigTs(
    port: Int,
    apiProxyPort: Int? = null,
    useTailwindVitePlugin: Boolean = true,
): String {
    val proxyBlock = if (apiProxyPort != null) {
        """,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:$apiProxyPort',
        changeOrigin: true,
      },
    }"""
    } else {
        ""
    }
    val tailwindImport = if (useTailwindVitePlugin) "import tailwindcss from '@tailwindcss/vite';\n" else ""
    val pluginsList = if (useTailwindVitePlugin) "[react(), tailwindcss()]" else "[react()]"
    return """import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
${tailwindImport}import path from 'path';

export default defineConfig({
  plugins: $pluginsList,
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  build: {
    chunkSizeWarningLimit: 850,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes('node_modules')) return;
          if (id.includes('/node_modules/react-dom/') || id.includes('/node_modules/react/') || id.includes('/node_modules/scheduler/')) {
            return 'react-vendor';
          }
          if (id.includes('/node_modules/react-router') || id.includes('/node_modules/@tanstack/react-router') || id.includes('/node_modules/wouter/')) {
            return 'router-vendor';
          }
          if (id.includes('/node_modules/framer-motion/') || id.includes('/node_modules/motion/') || id.includes('/node_modules/gsap/') || id.includes('/node_modules/lenis/')) {
            return 'motion-vendor';
          }
          if (id.includes('/node_modules/recharts/') || id.includes('/node_modules/d3-') || id.includes('/node_modules/echarts/') || id.includes('/node_modules/@tanstack/react-table')) {
            return 'data-vendor';
          }
          if (
            id.includes('/node_modules/@radix-ui/') ||
            id.includes('/node_modules/@base-ui/') ||
            id.includes('/node_modules/react-aria') ||
            id.includes('/node_modules/@ark-ui/') ||
            id.includes('/node_modules/@floating-ui/') ||
            id.includes('/node_modules/cmdk/') ||
            id.includes('/node_modules/vaul/') ||
            id.includes('/node_modules/sonner/')
          ) {
            return 'ui-vendor';
          }
          if (id.includes('/node_modules/embla-carousel') || id.includes('/node_modules/@dnd-kit/')) {
            return 'interaction-vendor';
          }
          if (id.includes('/node_modules/three/') || id.includes('/node_modules/@react-three/')) {
            return 'three-vendor';
          }
          if (id.includes('/node_modules/lucide-react/') || id.includes('/node_modules/@phosphor-icons/') || id.includes('/node_modules/@tabler/icons')) {
            return 'icons-vendor';
          }
        },
      },
    },
  },
  server: {
    host: '0.0.0.0',
    port: $port,
    allowedHosts: true$proxyBlock,
  },
  preview: {
    host: '0.0.0.0',
    port: $port,
    allowedHosts: true,
  },
});
"""
}

internal fun modernCnHelperTs(): String = """import { clsx, type ClassValue } from 'clsx';
import { twMerge } from 'tailwind-merge';

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}
"""

internal fun modernTailwindConfigJs(contentGlobs: String): String = """/** @type {import('tailwindcss').Config} */
export default {
  darkMode: 'class',
  content: [$contentGlobs],
  theme: {
    extend: {
      colors: {
        bg: 'var(--bg)',
        surface: 'var(--surface)',
        'surface-elevated': 'var(--surface-elevated)',
        'surface-subtle': 'var(--surface-subtle)',
        ink: 'var(--ink)',
        'ink-muted': 'var(--ink-muted)',
        accent: 'var(--accent)',
        'accent-foreground': 'var(--accent-foreground)',
        'accent-soft': 'var(--accent-soft)',
        border: 'var(--border)',
      },
      fontFamily: {
        sans: ['var(--font-sans)', 'Inter', 'Plus Jakarta Sans', 'system-ui', 'sans-serif'],
        display: ['var(--font-display)', 'Plus Jakarta Sans', 'Inter', 'system-ui', 'sans-serif'],
        mono: ['var(--font-mono)', 'JetBrains Mono', 'ui-monospace', 'monospace'],
      },
      boxShadow: {
        soft: 'var(--shadow-soft)',
      },
      keyframes: {
        enter: {
          from: { opacity: '0', transform: 'translate3d(0, 8px, 0)' },
          to: { opacity: '1', transform: 'translate3d(0, 0, 0)' },
        },
        pop: {
          from: { opacity: '0', transform: 'translate3d(0, -4px, 0) scale(0.98)' },
          to: { opacity: '1', transform: 'translate3d(0, 0, 0) scale(1)' },
        },
        shimmer: {
          '0%, 100%': { opacity: '0.55' },
          '50%': { opacity: '0.9' },
        },
      },
      animation: {
        enter: 'enter 200ms cubic-bezier(0.22, 1, 0.36, 1) both',
        pop: 'pop 160ms cubic-bezier(0.22, 1, 0.36, 1) both',
        shimmer: 'shimmer 1.6s ease-in-out infinite',
      },
    },
  },
  plugins: [],
};
"""

internal fun semanticCssRoot(): String = """:root {
  /* Neutral monochrome starter tokens — customize brand accent, surface tint & font family per project */
  --bg: #fafafa;
  --surface: #ffffff;
  --surface-elevated: #f4f4f5;
  --surface-subtle: #e4e4e7;
  --ink: #09090b;
  --ink-muted: #52525b;
  --accent: #18181b;
  --accent-foreground: #ffffff;
  --accent-soft: rgba(24, 24, 27, 0.08);
  --border: rgba(9, 9, 11, 0.10);
  --ring: rgba(24, 24, 27, 0.24);
  --font-display: 'Plus Jakarta Sans', 'Inter', system-ui, -apple-system, sans-serif;
  --font-sans: 'Inter', 'Plus Jakarta Sans', system-ui, -apple-system, sans-serif;
  --font-mono: 'JetBrains Mono', ui-monospace, SFMono-Regular, monospace;
  --scrollbar-thumb: rgba(113, 113, 122, 0.34);
  --scrollbar-thumb-hover: rgba(82, 82, 91, 0.56);
  --radius-control: 0.75rem;
  --radius-card: 1rem;
  --shadow-soft: 0 1px 2px rgba(9, 9, 11, 0.04), 0 10px 28px -14px rgba(9, 9, 11, 0.12);
  color-scheme: light dark;
}
:root.dark,
[data-theme="dark"] {
  --bg: #09090b;
  --surface: #111114;
  --surface-elevated: #18181d;
  --surface-subtle: #27272a;
  --ink: #fafafa;
  --ink-muted: #a1a1aa;
  --accent: #f4f4f5;
  --accent-foreground: #09090b;
  --accent-soft: rgba(244, 244, 245, 0.12);
  --border: rgba(255, 255, 255, 0.10);
  --ring: rgba(244, 244, 245, 0.28);
  --scrollbar-thumb: rgba(161, 161, 170, 0.28);
  --scrollbar-thumb-hover: rgba(161, 161, 170, 0.48);
  --shadow-soft: 0 1px 2px rgba(0, 0, 0, 0.35), 0 14px 32px -14px rgba(0, 0, 0, 0.65);
}
@media (prefers-color-scheme: dark) {
  :root:not(.light):not([data-theme="light"]) {
    --bg: #09090b;
    --surface: #111114;
    --surface-elevated: #18181d;
    --surface-subtle: #27272a;
    --ink: #fafafa;
    --ink-muted: #a1a1aa;
    --accent: #f4f4f5;
    --accent-foreground: #09090b;
    --accent-soft: rgba(244, 244, 245, 0.12);
    --border: rgba(255, 255, 255, 0.10);
    --ring: rgba(244, 244, 245, 0.28);
    --scrollbar-thumb: rgba(161, 161, 170, 0.28);
    --scrollbar-thumb-hover: rgba(161, 161, 170, 0.48);
    --shadow-soft: 0 1px 2px rgba(0, 0, 0, 0.35), 0 14px 32px -14px rgba(0, 0, 0, 0.65);
  }
}"""

internal fun modernBaseStylesCss(
    includeTailwindDirectives: Boolean = true,
    useTailwindV4: Boolean = true,
): String {
    val twPrefix = if (includeTailwindDirectives) {
        if (useTailwindV4) {
            """@import "tailwindcss";
@custom-variant dark (&:where(.dark, .dark *, [data-theme="dark"], [data-theme="dark"] *));

@theme {
  --font-sans: var(--font-sans);
  --font-display: var(--font-display);
  --font-mono: var(--font-mono);
  --shadow-soft: var(--shadow-soft);
  --animate-enter: adamEnter 200ms cubic-bezier(0.22, 1, 0.36, 1) both;
  --animate-pop: adamPop 160ms cubic-bezier(0.22, 1, 0.36, 1) both;
  --animate-shimmer: adamShimmer 1.6s ease-in-out infinite;
}

"""
        } else {
            "@tailwind base;\n@tailwind components;\n@tailwind utilities;\n\n"
        }
    } else {
        ""
    }
    val baseElementRules = """* {
  box-sizing: border-box;
  scrollbar-width: thin;
  scrollbar-color: var(--scrollbar-thumb) transparent;
}
*::-webkit-scrollbar {
  width: 6px;
  height: 6px;
}
*::-webkit-scrollbar-track {
  background: transparent;
}
*::-webkit-scrollbar-thumb {
  background-color: var(--scrollbar-thumb);
  border-radius: 9999px;
  border: 1px solid transparent;
}
*::-webkit-scrollbar-thumb:hover {
  background-color: var(--scrollbar-thumb-hover);
}

html {
  scroll-behavior: smooth;
  text-rendering: optimizeLegibility;
}

body {
  margin: 0;
  overflow-x: clip;
  font-family: var(--font-sans);
  background-color: var(--bg);
  color: var(--ink);
  -webkit-font-smoothing: antialiased;
  font-feature-settings: "cv02", "cv03", "cv04", "cv11";
}

h1, h2, h3, .font-display {
  font-family: var(--font-display);
  letter-spacing: -0.025em;
}

code, pre, .font-mono {
  font-family: var(--font-mono);
}

.tabular-nums {
  font-variant-numeric: tabular-nums;
}

::selection {
  background-color: var(--accent-soft);
  color: var(--ink);
}

img {
  max-width: 100%;
  height: auto;
}

a, button, [role="button"], [role="tab"], [role="option"], summary {
  touch-action: manipulation;
  -webkit-tap-highlight-color: transparent;
}

:is(a, button, input, textarea, select, [tabindex]):focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

:is(input:not([type="checkbox"]):not([type="radio"]):not([type="range"]), textarea, select) {
  background-color: var(--surface);
  color: var(--ink);
  border: 1px solid var(--border);
  border-radius: var(--radius-control);
  transition: border-color 160ms ease, box-shadow 160ms ease, background-color 160ms ease;
}

:is(input:not([type="checkbox"]):not([type="radio"]):not([type="range"]), textarea, select):focus {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--ring);
  outline: none;
}

select {
  appearance: none;
  -webkit-appearance: none;
  padding-right: 2.25rem;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='16' height='16' viewBox='0 0 24 24' fill='none' stroke='%2364748b' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='m6 9 6 6 6-6'/%3E%3C/svg%3E");
  background-repeat: no-repeat;
  background-position: right 0.75rem center;
  background-size: 1rem 1rem;
  cursor: pointer;
}"""
    val wrappedBase = if (includeTailwindDirectives) {
        "@layer base {\n${baseElementRules.prependIndent("  ")}\n}"
    } else {
        baseElementRules
    }
    return """${twPrefix}${semanticCssRoot()}

$wrappedBase

.adam-interactive {
  transition: transform 160ms cubic-bezier(0.22, 1, 0.36, 1), opacity 160ms ease, background-color 160ms ease, border-color 160ms ease;
}
.adam-interactive:active {
  transform: scale(0.98);
}
.adam-below-fold {
  content-visibility: auto;
  contain-intrinsic-size: auto 560px;
}

@keyframes adamEnter {
  from { opacity: 0; transform: translate3d(0, 8px, 0); }
  to { opacity: 1; transform: translate3d(0, 0, 0); }
}
@keyframes adamPop {
  from { opacity: 0; transform: translate3d(0, -4px, 0) scale(0.98); }
  to { opacity: 1; transform: translate3d(0, 0, 0) scale(1); }
}
@keyframes adamShimmer {
  0%, 100% { opacity: 0.55; }
  50% { opacity: 0.9; }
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

private const val DEFAULT_NODE_GITIGNORE = """node_modules/
dist/
build/
.env
.env.local
.DS_Store
"""

internal fun modernUiPrimitivesMap(): Map<String, String> = linkedMapOf(
    "src/components/ui/Button.tsx" to """'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'secondary' | 'outline' | 'ghost' | 'danger';
  size?: 'sm' | 'md' | 'lg' | 'icon';
}

const variantStyles: Record<NonNullable<ButtonProps['variant']>, string> = {
  primary: 'bg-[var(--accent)] text-[var(--accent-foreground)] border border-transparent hover:opacity-90 shadow-soft',
  secondary: 'bg-[var(--surface-elevated)] text-[var(--ink)] border border-[var(--border)] hover:bg-[var(--surface-subtle)]',
  outline: 'bg-[var(--surface)] text-[var(--ink)] border border-[var(--border)] hover:bg-[var(--surface-elevated)]',
  ghost: 'bg-transparent text-[var(--ink-muted)] border border-transparent hover:bg-[var(--surface-elevated)] hover:text-[var(--ink)]',
  danger: 'bg-rose-600 text-white border border-transparent hover:bg-rose-700',
};

const sizeStyles: Record<NonNullable<ButtonProps['size']>, string> = {
  sm: 'min-h-[38px] px-3 py-1.5 text-xs',
  md: 'min-h-[42px] px-4 py-2 text-sm',
  lg: 'min-h-[46px] px-5 py-2.5 text-sm',
  icon: 'min-h-[42px] min-w-[42px] p-2',
};

export function Button({
  variant = 'primary',
  size = 'md',
  className,
  children,
  ...props
}: ButtonProps) {
  return (
    <button
      {...props}
      className={cn(
        'adam-interactive inline-flex items-center justify-center gap-2 rounded-[var(--radius-control)] font-semibold tracking-tight transition-colors disabled:pointer-events-none disabled:opacity-50',
        variantStyles[variant],
        sizeStyles[size],
        className,
      )}
    >
      {children}
    </button>
  );
}
""",
    "src/components/ui/Card.tsx" to """import React from 'react';
import { cn } from '@/lib/cn';

export interface CardProps extends React.HTMLAttributes<HTMLDivElement> {
  elevated?: boolean;
}

export function Card({ elevated = false, className, ...props }: CardProps) {
  return (
    <div
      {...props}
      className={cn(
        'rounded-[var(--radius-card)] border border-[var(--border)] p-5 shadow-soft',
        elevated ? 'bg-[var(--surface-elevated)]' : 'bg-[var(--surface)]',
        className,
      )}
    />
  );
}
""",
    "src/components/ui/Badge.tsx" to """import React from 'react';
import { cn } from '@/lib/cn';

export interface BadgeProps extends React.HTMLAttributes<HTMLSpanElement> {
  tone?: 'neutral' | 'accent' | 'success' | 'warning' | 'danger';
}

const toneStyles: Record<NonNullable<BadgeProps['tone']>, string> = {
  neutral: 'bg-[var(--surface-elevated)] text-[var(--ink-muted)] border-[var(--border)]',
  accent: 'bg-[var(--accent-soft)] text-[var(--accent)] border-transparent',
  success: 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-400 border-emerald-500/20',
  warning: 'bg-amber-500/10 text-amber-700 dark:text-amber-400 border-amber-500/20',
  danger: 'bg-rose-500/10 text-rose-700 dark:text-rose-400 border-rose-500/20',
};

export function Badge({ tone = 'neutral', className, ...props }: BadgeProps) {
  return (
    <span
      {...props}
      className={cn(
        'inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium tracking-tight',
        toneStyles[tone],
        className,
      )}
    />
  );
}
""",
    "src/components/ui/Input.tsx" to """'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface InputProps extends React.InputHTMLAttributes<HTMLInputElement> {
  label?: string;
  error?: string;
}

export function Input({ label, error, id, className, ...props }: InputProps) {
  const inputId = id || React.useId();
  return (
    <div className="space-y-1.5 w-full">
      {label ? (
        <label htmlFor={inputId} className="block text-xs font-medium text-[var(--ink-muted)]">
          {label}
        </label>
      ) : null}
      <input
        id={inputId}
        {...props}
        className={cn(
          'w-full min-h-[42px] rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] transition-colors focus:border-[var(--accent)] focus:outline-none',
          error ? 'border-rose-500' : '',
          className,
        )}
      />
      {error ? <p className="text-xs text-rose-600 dark:text-rose-400">{error}</p> : null}
    </div>
  );
}
""",
    "src/components/ui/Select.tsx" to """'use client';

import React, { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Check, ChevronDown, Search } from 'lucide-react';
import { cn } from '@/lib/cn';

export interface SelectOption {
  value: string;
  label: string;
  description?: string;
}

export interface SelectProps {
  value: string;
  onChange: (value: string) => void;
  options: SelectOption[];
  placeholder?: string;
  label?: string;
  className?: string;
}

interface MenuCoords {
  top: number;
  left: number;
  width: number;
  placeAbove: boolean;
}

export function Select({
  value,
  onChange,
  options,
  placeholder = 'Pilih opsi',
  label,
  className,
}: SelectProps) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [activeIndex, setActiveIndex] = useState(0);
  const [coords, setCoords] = useState<MenuCoords | null>(null);
  const rootRef = useRef<HTMLDivElement | null>(null);
  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const menuRef = useRef<HTMLDivElement | null>(null);
  const selected = options.find((o) => o.value === value);

  const filtered = useMemo(() => {
    const clean = query.trim().toLowerCase();
    if (!clean) return options;
    return options.filter((o) => o.label.toLowerCase().includes(clean));
  }, [options, query]);

  useLayoutEffect(() => {
    if (!open) return;
    function updatePosition() {
      const btn = triggerRef.current;
      if (!btn) return;
      const rect = btn.getBoundingClientRect();
      const spaceBelow = window.innerHeight - rect.bottom;
      const placeAbove = spaceBelow < 240 && rect.top > 240;
      setCoords({
        top: placeAbove ? rect.top - 6 : rect.bottom + 6,
        left: rect.left,
        width: rect.width,
        placeAbove,
      });
    }
    updatePosition();
    window.addEventListener('resize', updatePosition);
    window.addEventListener('scroll', updatePosition, true);
    return () => {
      window.removeEventListener('resize', updatePosition);
      window.removeEventListener('scroll', updatePosition, true);
    };
  }, [open]);

  useEffect(() => {
    if (!open) return;
    function handleOutside(event: MouseEvent) {
      const target = event.target as Node;
      if (rootRef.current?.contains(target) || menuRef.current?.contains(target)) return;
      setOpen(false);
    }
    document.addEventListener('mousedown', handleOutside);
    return () => document.removeEventListener('mousedown', handleOutside);
  }, [open]);

  function handleKeyDown(e: React.KeyboardEvent<HTMLButtonElement>) {
    if (e.key === 'Escape') {
      setOpen(false);
      return;
    }
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      if (!open) setOpen(true);
      else setActiveIndex((prev) => Math.min(Math.max(0, filtered.length - 1), prev + 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActiveIndex((prev) => Math.max(0, prev - 1));
    } else if (e.key === 'Enter' && open && filtered[activeIndex]) {
      e.preventDefault();
      onChange(filtered[activeIndex].value);
      setOpen(false);
    }
  }

  const menuContent = open && coords ? (
    <div
      ref={menuRef}
      style={{
        position: 'fixed',
        top: coords.top,
        left: coords.left,
        width: coords.width,
        transform: coords.placeAbove ? 'translateY(-100%)' : undefined,
        zIndex: 9999,
      }}
      className="animate-pop overflow-hidden rounded-[var(--radius-card)] border border-[var(--border)] bg-[var(--surface)] p-1.5 shadow-soft"
    >
      {options.length > 6 ? (
        <div className="relative mb-1.5">
          <Search className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ink-muted)]" />
          <input
            type="text"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setActiveIndex(0);
            }}
            placeholder="Cari..."
            className="w-full min-h-[36px] rounded-lg border border-[var(--border)] bg-[var(--surface-elevated)] pl-8 pr-2.5 text-xs text-[var(--ink)] focus:outline-none"
          />
        </div>
      ) : null}
      <ul role="listbox" className="max-h-56 overflow-y-auto space-y-0.5">
        {filtered.map((opt, idx) => {
          const isSelected = opt.value === value;
          return (
            <li
              key={opt.value}
              role="option"
              aria-selected={isSelected}
              onMouseEnter={() => setActiveIndex(idx)}
              onClick={() => {
                onChange(opt.value);
                setOpen(false);
              }}
              className={cn(
                'flex cursor-pointer items-center justify-between gap-2 rounded-lg px-2.5 py-2 text-sm transition-colors',
                idx === activeIndex || isSelected ? 'bg-[var(--surface-elevated)] text-[var(--ink)]' : 'text-[var(--ink-muted)]',
              )}
            >
              <span className="truncate">{opt.label}</span>
              {isSelected ? <Check className="h-4 w-4 shrink-0 text-[var(--accent)]" /> : null}
            </li>
          );
        })}
        {filtered.length === 0 ? (
          <li className="px-2.5 py-3 text-center text-xs text-[var(--ink-muted)]">Tidak ditemukan</li>
        ) : null}
      </ul>
    </div>
  ) : null;

  return (
    <div ref={rootRef} className={cn('relative w-full space-y-1.5', className)}>
      {label ? <span className="block text-xs font-medium text-[var(--ink-muted)]">{label}</span> : null}
      <button
        ref={triggerRef}
        type="button"
        aria-haspopup="listbox"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        onKeyDown={handleKeyDown}
        className="adam-interactive flex w-full min-h-[42px] items-center justify-between gap-2 rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-left text-sm text-[var(--ink)] hover:bg-[var(--surface-elevated)]"
      >
        <span className={cn('truncate', !selected && 'text-[var(--ink-muted)]')}>
          {selected ? selected.label : placeholder}
        </span>
        <ChevronDown className={cn('h-4 w-4 shrink-0 text-[var(--ink-muted)] transition-transform duration-150', open && 'rotate-180')} />
      </button>

      {menuContent && typeof document !== 'undefined' ? createPortal(menuContent, document.body) : null}
    </div>
  );
}
""",
    "src/components/ui/Tabs.tsx" to """'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface TabItem {
  value: string;
  label: string;
}

export interface TabsProps {
  value: string;
  onChange: (value: string) => void;
  items: TabItem[];
  className?: string;
}

export function Tabs({ value, onChange, items, className }: TabsProps) {
  return (
    <div
      role="tablist"
      className={cn(
        'inline-flex flex-wrap items-center gap-1 rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface-elevated)] p-1',
        className,
      )}
    >
      {items.map((item) => {
        const active = item.value === value;
        return (
          <button
            key={item.value}
            type="button"
            role="tab"
            aria-selected={active}
            onClick={() => onChange(item.value)}
            className={cn(
              'adam-interactive min-h-[36px] rounded-lg px-3 py-1.5 text-xs font-semibold transition-colors',
              active
                ? 'bg-[var(--surface)] text-[var(--ink)] shadow-soft'
                : 'text-[var(--ink-muted)] hover:text-[var(--ink)]',
            )}
          >
            {item.label}
          </button>
        );
      })}
    </div>
  );
}
""",
)
