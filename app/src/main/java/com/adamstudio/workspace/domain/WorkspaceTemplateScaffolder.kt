package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile

internal data class DesignArchetypePreset(
    val id: String,
    val googleFontsHref: String,
    val displayFontCss: String,
    val sansFontCss: String,
    val nextDisplayImport: String,
    val nextSansImport: String,
    val lightBg: String,
    val lightSurface: String,
    val lightSurfaceElevated: String,
    val lightSurfaceSubtle: String,
    val lightInk: String,
    val lightInkMuted: String,
    val lightAccent: String,
    val lightAccentForeground: String,
    val lightAccentSoft: String,
    val lightBorder: String,
    val lightRing: String,
    val darkBg: String,
    val darkSurface: String,
    val darkSurfaceElevated: String,
    val darkSurfaceSubtle: String,
    val darkInk: String,
    val darkInkMuted: String,
    val darkAccent: String,
    val darkAccentForeground: String,
    val darkAccentSoft: String,
    val darkBorder: String,
    val darkRing: String,
    val radiusControl: String,
    val radiusCard: String,
)

internal fun resolveDesignArchetypePreset(raw: String): DesignArchetypePreset {
    val norm = when (raw.trim().lowercase()) {
        "editorial-serif", "editorial", "serif", "magazine", "creative-studio" -> "editorial-serif"
        "precision-saas", "saas", "developer", "ai-product", "product" -> "precision-saas"
        "warm-organic", "organic", "warm", "culinary", "umkm", "lifestyle" -> "warm-organic"
        "swiss-grid", "swiss", "brutalist", "architectural", "portfolio" -> "swiss-grid"
        "fintech-dark", "fintech", "finance", "crypto", "dark-luxury" -> "fintech-dark"
        "playful-consumer", "playful", "consumer", "edtech", "gaming" -> "playful-consumer"
        else -> "neutral"
    }
    return when (norm) {
        "editorial-serif" -> DesignArchetypePreset(
            id = "editorial-serif",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,500;9..144,600;9..144,700&family=JetBrains+Mono:wght@400;500&family=Plus+Jakarta+Sans:wght@400;500;600;700&display=swap",
            displayFontCss = "'Fraunces', Georgia, serif",
            sansFontCss = "'Plus Jakarta Sans', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Fraunces",
            nextSansImport = "Plus_Jakarta_Sans",
            lightBg = "#fbf9f5",
            lightSurface = "#ffffff",
            lightSurfaceElevated = "#f5f0e6",
            lightSurfaceSubtle = "#ebe3d5",
            lightInk = "#171512",
            lightInkMuted = "#5f584e",
            lightAccent = "#8b3d22",
            lightAccentForeground = "#fbf9f5",
            lightAccentSoft = "rgba(139, 61, 34, 0.10)",
            lightBorder = "rgba(23, 21, 18, 0.12)",
            lightRing = "rgba(139, 61, 34, 0.28)",
            darkBg = "#11100e",
            darkSurface = "#191714",
            darkSurfaceElevated = "#221f1a",
            darkSurfaceSubtle = "#2c2822",
            darkInk = "#f5f1e8",
            darkInkMuted = "#aba294",
            darkAccent = "#e08b67",
            darkAccentForeground = "#11100e",
            darkAccentSoft = "rgba(224, 139, 103, 0.14)",
            darkBorder = "rgba(245, 241, 232, 0.13)",
            darkRing = "rgba(224, 139, 103, 0.30)",
            radiusControl = "0.5rem",
            radiusCard = "0.875rem",
        )
        "precision-saas" -> DesignArchetypePreset(
            id = "precision-saas",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Space+Grotesk:wght@500;600;700&display=swap",
            displayFontCss = "'Space Grotesk', 'Inter', system-ui, -apple-system, sans-serif",
            sansFontCss = "'Inter', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Space_Grotesk",
            nextSansImport = "Inter",
            lightBg = "#f8fafc",
            lightSurface = "#ffffff",
            lightSurfaceElevated = "#f1f5f9",
            lightSurfaceSubtle = "#e2e8f0",
            lightInk = "#0f172a",
            lightInkMuted = "#475569",
            lightAccent = "#2563eb",
            lightAccentForeground = "#ffffff",
            lightAccentSoft = "rgba(37, 99, 235, 0.10)",
            lightBorder = "rgba(15, 23, 42, 0.10)",
            lightRing = "rgba(37, 99, 235, 0.28)",
            darkBg = "#070b14",
            darkSurface = "#0d1322",
            darkSurfaceElevated = "#141d33",
            darkSurfaceSubtle = "#1c2845",
            darkInk = "#f8fafc",
            darkInkMuted = "#94a3b8",
            darkAccent = "#60a5fa",
            darkAccentForeground = "#070b14",
            darkAccentSoft = "rgba(96, 165, 250, 0.15)",
            darkBorder = "rgba(248, 250, 252, 0.11)",
            darkRing = "rgba(96, 165, 250, 0.30)",
            radiusControl = "0.625rem",
            radiusCard = "0.875rem",
        )
        "warm-organic" -> DesignArchetypePreset(
            id = "warm-organic",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=DM+Sans:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500&family=Lora:wght@500;600;700&display=swap",
            displayFontCss = "'Lora', Georgia, serif",
            sansFontCss = "'DM Sans', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Lora",
            nextSansImport = "DM_Sans",
            lightBg = "#f9f6f0",
            lightSurface = "#fffdf9",
            lightSurfaceElevated = "#f1ebe0",
            lightSurfaceSubtle = "#e5dccb",
            lightInk = "#1f241d",
            lightInkMuted = "#575e51",
            lightAccent = "#2f5d3a",
            lightAccentForeground = "#f9f6f0",
            lightAccentSoft = "rgba(47, 93, 58, 0.11)",
            lightBorder = "rgba(31, 36, 29, 0.11)",
            lightRing = "rgba(47, 93, 58, 0.26)",
            darkBg = "#111510",
            darkSurface = "#181e17",
            darkSurfaceElevated = "#21291f",
            darkSurfaceSubtle = "#2b3529",
            darkInk = "#f3efe6",
            darkInkMuted = "#a8b2a2",
            darkAccent = "#7ec28b",
            darkAccentForeground = "#111510",
            darkAccentSoft = "rgba(126, 194, 139, 0.14)",
            darkBorder = "rgba(243, 239, 230, 0.12)",
            darkRing = "rgba(126, 194, 139, 0.28)",
            radiusControl = "0.875rem",
            radiusCard = "1.375rem",
        )
        "swiss-grid" -> DesignArchetypePreset(
            id = "swiss-grid",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Syne:wght@600;700;800&display=swap",
            displayFontCss = "'Syne', 'Inter', system-ui, sans-serif",
            sansFontCss = "'Inter', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Syne",
            nextSansImport = "Inter",
            lightBg = "#f5f5f4",
            lightSurface = "#ffffff",
            lightSurfaceElevated = "#e7e5e4",
            lightSurfaceSubtle = "#d6d3d1",
            lightInk = "#111111",
            lightInkMuted = "#525252",
            lightAccent = "#dc2626",
            lightAccentForeground = "#ffffff",
            lightAccentSoft = "rgba(220, 38, 38, 0.10)",
            lightBorder = "rgba(17, 17, 17, 0.18)",
            lightRing = "rgba(220, 38, 38, 0.28)",
            darkBg = "#0c0c0c",
            darkSurface = "#141414",
            darkSurfaceElevated = "#1e1e1e",
            darkSurfaceSubtle = "#282828",
            darkInk = "#fafaf9",
            darkInkMuted = "#a3a3a3",
            darkAccent = "#f87171",
            darkAccentForeground = "#0c0c0c",
            darkAccentSoft = "rgba(248, 113, 113, 0.15)",
            darkBorder = "rgba(250, 250, 249, 0.18)",
            darkRing = "rgba(248, 113, 113, 0.30)",
            radiusControl = "0.25rem",
            radiusCard = "0.375rem",
        )
        "fintech-dark" -> DesignArchetypePreset(
            id = "fintech-dark",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Manrope:wght@500;600;700;800&display=swap",
            displayFontCss = "'Manrope', 'Inter', system-ui, -apple-system, sans-serif",
            sansFontCss = "'Inter', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Manrope",
            nextSansImport = "Inter",
            lightBg = "#f6f8f7",
            lightSurface = "#ffffff",
            lightSurfaceElevated = "#ecf1ee",
            lightSurfaceSubtle = "#dce5e0",
            lightInk = "#0a1410",
            lightInkMuted = "#4b5d54",
            lightAccent = "#059669",
            lightAccentForeground = "#ffffff",
            lightAccentSoft = "rgba(5, 150, 105, 0.10)",
            lightBorder = "rgba(10, 20, 16, 0.11)",
            lightRing = "rgba(5, 150, 105, 0.26)",
            darkBg = "#060b09",
            darkSurface = "#0b1410",
            darkSurfaceElevated = "#111f19",
            darkSurfaceSubtle = "#182b23",
            darkInk = "#ecfdf5",
            darkInkMuted = "#8ca89a",
            darkAccent = "#34d399",
            darkAccentForeground = "#060b09",
            darkAccentSoft = "rgba(52, 211, 153, 0.14)",
            darkBorder = "rgba(236, 253, 245, 0.12)",
            darkRing = "rgba(52, 211, 153, 0.30)",
            radiusControl = "0.625rem",
            radiusCard = "1rem",
        )
        "playful-consumer" -> DesignArchetypePreset(
            id = "playful-consumer",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=Bricolage+Grotesque:opsz,wght@12..96,500;12..96,600;12..96,700&family=JetBrains+Mono:wght@400;500&family=Plus+Jakarta+Sans:wght@400;500;600;700&display=swap",
            displayFontCss = "'Bricolage Grotesque', 'Plus Jakarta Sans', system-ui, sans-serif",
            sansFontCss = "'Plus Jakarta Sans', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Bricolage_Grotesque",
            nextSansImport = "Plus_Jakarta_Sans",
            lightBg = "#fdfaf6",
            lightSurface = "#ffffff",
            lightSurfaceElevated = "#f5efe6",
            lightSurfaceSubtle = "#ebe0d2",
            lightInk = "#181326",
            lightInkMuted = "#5b536e",
            lightAccent = "#6d28d9",
            lightAccentForeground = "#ffffff",
            lightAccentSoft = "rgba(109, 40, 217, 0.10)",
            lightBorder = "rgba(24, 19, 38, 0.11)",
            lightRing = "rgba(109, 40, 217, 0.26)",
            darkBg = "#0f0b18",
            darkSurface = "#171224",
            darkSurfaceElevated = "#211a33",
            darkSurfaceSubtle = "#2b2242",
            darkInk = "#f8f5ff",
            darkInkMuted = "#afa7c7",
            darkAccent = "#a78bfa",
            darkAccentForeground = "#0f0b18",
            darkAccentSoft = "rgba(167, 139, 250, 0.15)",
            darkBorder = "rgba(248, 245, 255, 0.12)",
            darkRing = "rgba(167, 139, 250, 0.30)",
            radiusControl = "1rem",
            radiusCard = "1.5rem",
        )
        else -> DesignArchetypePreset(
            id = "neutral",
            googleFontsHref = "https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=JetBrains+Mono:wght@400;500;600&family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap",
            displayFontCss = "'Plus Jakarta Sans', 'Inter', system-ui, -apple-system, sans-serif",
            sansFontCss = "'Inter', 'Plus Jakarta Sans', system-ui, -apple-system, sans-serif",
            nextDisplayImport = "Plus_Jakarta_Sans",
            nextSansImport = "Inter",
            lightBg = "#fafafa",
            lightSurface = "#ffffff",
            lightSurfaceElevated = "#f4f4f5",
            lightSurfaceSubtle = "#e4e4e7",
            lightInk = "#09090b",
            lightInkMuted = "#52525b",
            lightAccent = "#18181b",
            lightAccentForeground = "#ffffff",
            lightAccentSoft = "rgba(24, 24, 27, 0.08)",
            lightBorder = "rgba(9, 9, 11, 0.10)",
            lightRing = "rgba(24, 24, 27, 0.24)",
            darkBg = "#09090b",
            darkSurface = "#111114",
            darkSurfaceElevated = "#18181d",
            darkSurfaceSubtle = "#27272a",
            darkInk = "#fafafa",
            darkInkMuted = "#a1a1aa",
            darkAccent = "#f4f4f5",
            darkAccentForeground = "#09090b",
            darkAccentSoft = "rgba(244, 244, 245, 0.12)",
            darkBorder = "rgba(255, 255, 255, 0.10)",
            darkRing = "rgba(244, 244, 245, 0.28)",
            radiusControl = "0.75rem",
            radiusCard = "1rem",
        )
    }
}

internal fun defaultFaviconSvg(title: String, designArchetype: String = "neutral"): String {
    val preset = resolveDesignArchetypePreset(designArchetype)
    val letter = title.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "A"
    return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" width="64" height="64">
  <rect width="64" height="64" rx="16" fill="${preset.lightAccent}"/>
  <rect x="3" y="3" width="58" height="58" rx="13" fill="none" stroke="${preset.lightAccentForeground}" stroke-opacity="0.22" stroke-width="1.5"/>
  <text x="32" y="42" text-anchor="middle" font-family="system-ui, -apple-system, sans-serif" font-size="30" font-weight="700" fill="${preset.lightAccentForeground}">$letter</text>
</svg>
"""
}

internal const val ANTI_FOUC_THEME_SCRIPT: String =
    "(function(){try{var t=localStorage.getItem('theme');var d=t==='dark'||(t!=='light'&&window.matchMedia('(prefers-color-scheme: dark)').matches);var r=document.documentElement;r.classList.toggle('dark',d);r.classList.toggle('light',!d);r.setAttribute('data-theme',d?'dark':'light');}catch(_){}})();"

internal fun resolveHtmlLang(rawLang: String?, fallbackPrompt: String = ""): String {
    val clean = rawLang?.trim().orEmpty()
    if (clean.matches(Regex("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,4})?$"))) {
        return clean.lowercase()
    }
    val low = fallbackPrompt.lowercase()
    if (low.isNotBlank()) {
        val hasIndonesian = Regex("""\b(buat|buatin|buatkan|bikin|tolong|saya|gua|gue|aku|untuk|yang|dengan|dan|toko|kopi|halaman|pakai|aplikasi|daftar|website|situs|beranda|tentang|kontak|produk|layanan)\b""").containsMatchIn(low)
        val englishHits = Regex("""\b(build|create|make|design|landing|page|for|with|the|app|dashboard|modern|store|shop|portfolio|agency|pricing|features|about|contact|dark|light)\b""").findAll(low).count()
        if (!hasIndonesian && englishHits >= 2) return "en"
    }
    return "id"
}

internal fun modernIndexHtml(
    title: String,
    description: String,
    mountId: String = "root",
    entryScriptTag: String = """<script type="module" src="/src/main.tsx"></script>""",
    faviconHref: String = "/favicon.svg",
    extraHeadTag: String = "",
    bodyClass: String = "antialiased",
    bodyContent: String? = null,
    designArchetype: String = "neutral",
    htmlLang: String = "id",
): String {
    val preset = resolveDesignArchetypePreset(designArchetype)
    val safeLang = resolveHtmlLang(htmlLang)
    val escTitle = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    val attrTitle = escTitle.replace("\"", "&quot;")
    val attrDesc = description.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    val classAttr = if (bodyClass.isNotBlank()) """ class="$bodyClass"""" else ""
    val bodyInner = bodyContent ?: """    <div id="$mountId"></div>
    $entryScriptTag"""
    val extraHead = if (extraHeadTag.isNotBlank()) "\n    $extraHeadTag" else ""
    return """<!doctype html>
<html lang="$safeLang">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <script>$ANTI_FOUC_THEME_SCRIPT</script>
    <meta name="description" content="$attrDesc" />
    <meta property="og:type" content="website" />
    <meta property="og:title" content="$attrTitle" />
    <meta property="og:description" content="$attrDesc" />
    <meta name="twitter:card" content="summary_large_image" />
    <link rel="icon" type="image/svg+xml" href="$faviconHref" />
    <link rel="preconnect" href="https://fonts.googleapis.com" />
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
    <link href="${preset.googleFontsHref}" rel="stylesheet" />
    <title>$escTitle</title>$extraHead
  </head>
  <body$classAttr>
$bodyInner
  </body>
</html>
"""
}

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
            id.includes('/node_modules/@base-ui-components/') ||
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

internal fun semanticCssRoot(designArchetype: String = "neutral"): String {
    val preset = resolveDesignArchetypePreset(designArchetype)
    return """:root {
  /* Semantic design tokens (archetype: ${preset.id}) — light & dark adaptive */
  --bg: ${preset.lightBg};
  --surface: ${preset.lightSurface};
  --surface-elevated: ${preset.lightSurfaceElevated};
  --surface-subtle: ${preset.lightSurfaceSubtle};
  --ink: ${preset.lightInk};
  --ink-muted: ${preset.lightInkMuted};
  --accent: ${preset.lightAccent};
  --accent-foreground: ${preset.lightAccentForeground};
  --accent-soft: ${preset.lightAccentSoft};
  --border: ${preset.lightBorder};
  --ring: ${preset.lightRing};
  --font-display: ${preset.displayFontCss};
  --font-sans: ${preset.sansFontCss};
  --font-mono: 'JetBrains Mono', ui-monospace, SFMono-Regular, monospace;
  --scrollbar-thumb: rgba(113, 113, 122, 0.34);
  --scrollbar-thumb-hover: rgba(82, 82, 91, 0.56);
  --radius-control: ${preset.radiusControl};
  --radius-card: ${preset.radiusCard};
  --shadow-soft: 0 1px 2px rgba(9, 9, 11, 0.04), 0 10px 28px -14px rgba(9, 9, 11, 0.12);
  color-scheme: light dark;
}
:root.dark,
[data-theme="dark"] {
  --bg: ${preset.darkBg};
  --surface: ${preset.darkSurface};
  --surface-elevated: ${preset.darkSurfaceElevated};
  --surface-subtle: ${preset.darkSurfaceSubtle};
  --ink: ${preset.darkInk};
  --ink-muted: ${preset.darkInkMuted};
  --accent: ${preset.darkAccent};
  --accent-foreground: ${preset.darkAccentForeground};
  --accent-soft: ${preset.darkAccentSoft};
  --border: ${preset.darkBorder};
  --ring: ${preset.darkRing};
  --scrollbar-thumb: rgba(161, 161, 170, 0.28);
  --scrollbar-thumb-hover: rgba(161, 161, 170, 0.48);
  --shadow-soft: 0 1px 2px rgba(0, 0, 0, 0.35), 0 14px 32px -14px rgba(0, 0, 0, 0.65);
}
@media (prefers-color-scheme: dark) {
  :root:not(.light):not([data-theme="light"]) {
    --bg: ${preset.darkBg};
    --surface: ${preset.darkSurface};
    --surface-elevated: ${preset.darkSurfaceElevated};
    --surface-subtle: ${preset.darkSurfaceSubtle};
    --ink: ${preset.darkInk};
    --ink-muted: ${preset.darkInkMuted};
    --accent: ${preset.darkAccent};
    --accent-foreground: ${preset.darkAccentForeground};
    --accent-soft: ${preset.darkAccentSoft};
    --border: ${preset.darkBorder};
    --ring: ${preset.darkRing};
    --scrollbar-thumb: rgba(161, 161, 170, 0.28);
    --scrollbar-thumb-hover: rgba(161, 161, 170, 0.48);
    --shadow-soft: 0 1px 2px rgba(0, 0, 0, 0.35), 0 14px 32px -14px rgba(0, 0, 0, 0.65);
  }
}"""
}

internal fun modernBaseStylesCss(
    includeTailwindDirectives: Boolean = true,
    useTailwindV4: Boolean = true,
    designArchetype: String = "neutral",
): String {
    val twPrefix = if (includeTailwindDirectives) {
        if (useTailwindV4) {
            """@import "tailwindcss";
@custom-variant dark (&:where(.dark, .dark *, [data-theme="dark"], [data-theme="dark"] *));

@theme inline {
  --color-bg: var(--bg);
  --color-surface: var(--surface);
  --color-surface-elevated: var(--surface-elevated);
  --color-surface-subtle: var(--surface-subtle);
  --color-ink: var(--ink);
  --color-ink-muted: var(--ink-muted);
  --color-accent: var(--accent);
  --color-accent-foreground: var(--accent-foreground);
  --color-accent-soft: var(--accent-soft);
  --color-border: var(--border);
  --color-ring: var(--ring);
  --radius-control: var(--radius-control);
  --radius-card: var(--radius-card);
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
    return """${twPrefix}${semanticCssRoot(designArchetype)}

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
  sm: 'min-h-[44px] sm:min-h-[38px] px-3 py-1.5 text-xs',
  md: 'min-h-[44px] px-4 py-2 text-sm',
  lg: 'min-h-[46px] px-5 py-2.5 text-sm',
  icon: 'min-h-[44px] min-w-[44px] p-2',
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
        'adam-interactive inline-flex items-center justify-center gap-2 rounded-[var(--radius-control)] font-semibold tracking-tight disabled:pointer-events-none disabled:opacity-50',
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
          'w-full min-h-[44px] rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] transition-colors focus:border-[var(--accent)] focus:outline-none',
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
      const width = Math.min(rect.width, Math.max(160, window.innerWidth - 16));
      const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8));
      setCoords({
        top: placeAbove ? rect.top - 6 : rect.bottom + 6,
        left,
        width,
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
    if (!open) {
      setQuery('');
      setActiveIndex(0);
      return;
    }
    function handleOutside(event: MouseEvent) {
      const target = event.target as Node;
      if (rootRef.current?.contains(target) || menuRef.current?.contains(target)) return;
      setOpen(false);
    }
    document.addEventListener('mousedown', handleOutside);
    return () => document.removeEventListener('mousedown', handleOutside);
  }, [open]);

  function handleKeyDown(e: React.KeyboardEvent<HTMLElement>) {
    if (e.key === 'Escape') {
      setOpen(false);
      triggerRef.current?.focus();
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
      triggerRef.current?.focus();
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
    >
      <div className="animate-pop overflow-hidden rounded-[var(--radius-card)] border border-[var(--border)] bg-[var(--surface)] p-1.5 shadow-soft">
        {options.length > 6 ? (
          <div className="relative mb-1.5">
            <Search className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ink-muted)]" />
            <input
              type="text"
              aria-label="Cari opsi"
              value={query}
              onKeyDown={handleKeyDown}
              onChange={(e) => {
                setQuery(e.target.value);
                setActiveIndex(0);
              }}
              placeholder="Cari..."
              className="w-full min-h-[44px] sm:min-h-[36px] rounded-lg border border-[var(--border)] bg-[var(--surface-elevated)] pl-8 pr-2.5 text-xs text-[var(--ink)] focus:outline-none"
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
                  'flex min-h-[40px] cursor-pointer items-center justify-between gap-2 rounded-lg px-2.5 py-2 text-sm transition-colors',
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
        className="adam-interactive flex w-full min-h-[44px] items-center justify-between gap-2 rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-left text-sm text-[var(--ink)] hover:bg-[var(--surface-elevated)]"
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
              'adam-interactive min-h-[44px] sm:min-h-[36px] rounded-lg px-3 py-1.5 text-xs font-semibold',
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
    "src/components/ui/Textarea.tsx" to """'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface TextareaProps extends React.TextareaHTMLAttributes<HTMLTextAreaElement> {
  label?: string;
  error?: string;
}

export function Textarea({ label, error, id, className, rows = 4, ...props }: TextareaProps) {
  const inputId = id || React.useId();
  return (
    <div className="space-y-1.5 w-full">
      {label ? (
        <label htmlFor={inputId} className="block text-xs font-medium text-[var(--ink-muted)]">
          {label}
        </label>
      ) : null}
      <textarea
        id={inputId}
        rows={rows}
        {...props}
        className={cn(
          'w-full min-h-[96px] rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2.5 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] transition-colors focus:border-[var(--accent)] focus:outline-none',
          error ? 'border-rose-500' : '',
          className,
        )}
      />
      {error ? <p className="text-xs text-rose-600 dark:text-rose-400">{error}</p> : null}
    </div>
  );
}
""",
    "src/components/ui/Switch.tsx" to """'use client';

import React from 'react';
import { cn } from '@/lib/cn';

export interface SwitchProps {
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  label?: string;
  disabled?: boolean;
  className?: string;
}

export function Switch({ checked, onCheckedChange, label, disabled = false, className }: SwitchProps) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label || 'Toggle'}
      disabled={disabled}
      onClick={() => onCheckedChange(!checked)}
      className={cn(
        'adam-interactive inline-flex min-h-[44px] items-center gap-2.5 disabled:pointer-events-none disabled:opacity-50',
        className,
      )}
    >
      <span
        className={cn(
          'relative inline-flex h-6 w-11 shrink-0 items-center rounded-full border transition-colors',
          checked
            ? 'border-transparent bg-[var(--accent)]'
            : 'border-[var(--border)] bg-[var(--surface-elevated)]',
        )}
      >
        <span
          className={cn(
            'inline-block h-4.5 w-4.5 rounded-full bg-white shadow-sm transition-transform duration-150',
            checked ? 'translate-x-5' : 'translate-x-0.5',
          )}
        />
      </span>
      {label ? <span className="text-sm text-[var(--ink)]">{label}</span> : null}
    </button>
  );
}
""",
    "src/components/ui/Skeleton.tsx" to """import React from 'react';
import { cn } from '@/lib/cn';

export function Skeleton({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return (
    <div
      aria-hidden="true"
      className={cn('animate-shimmer rounded-[var(--radius-control)] bg-[var(--surface-subtle)]', className)}
      {...props}
    />
  );
}
""",
    "src/components/ui/Dialog.tsx" to """'use client';

import React, { useEffect } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import { cn } from '@/lib/cn';

export interface DialogProps {
  open: boolean;
  onClose: () => void;
  title?: string;
  description?: string;
  children: React.ReactNode;
  className?: string;
}

export function Dialog({ open, onClose, title, description, children, className }: DialogProps) {
  useEffect(() => {
    if (!open) return;
    function onKey(e: KeyboardEvent) {
      if (e.key === 'Escape') onClose();
    }
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    document.addEventListener('keydown', onKey);
    return () => {
      document.body.style.overflow = prevOverflow;
      document.removeEventListener('keydown', onKey);
    };
  }, [open, onClose]);

  if (!open || typeof document === 'undefined') return null;

  return createPortal(
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-xs"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label={title || 'Dialog'}
        className={cn(
          'animate-pop relative w-full max-w-lg rounded-[var(--radius-card)] border border-[var(--border)] bg-[var(--surface)] p-6 text-[var(--ink)] shadow-soft',
          className,
        )}
      >
        <div className="mb-4 flex items-start justify-between gap-4">
          <div className="space-y-1">
            {title ? <h2 className="text-lg font-semibold tracking-tight">{title}</h2> : null}
            {description ? <p className="text-sm text-[var(--ink-muted)]">{description}</p> : null}
          </div>
          <button
            type="button"
            aria-label="Tutup dialog"
            onClick={onClose}
            className="adam-interactive inline-flex min-h-[44px] min-w-[44px] -mr-2 -mt-2 items-center justify-center rounded-lg text-[var(--ink-muted)] hover:bg-[var(--surface-elevated)] hover:text-[var(--ink)]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        {children}
      </div>
    </div>,
    document.body,
  );
}
""",
)

internal fun modernThemeHookTs(): String = """'use client';

import { useCallback, useEffect, useState } from 'react';

export type ThemePreference = 'light' | 'dark' | 'system';

function getSystemDark(): boolean {
  if (typeof window === 'undefined') return false;
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function applyThemeToDom(pref: ThemePreference): 'light' | 'dark' {
  const resolved: 'light' | 'dark' = pref === 'system' ? (getSystemDark() ? 'dark' : 'light') : pref;
  if (typeof document !== 'undefined') {
    const root = document.documentElement;
    root.classList.toggle('dark', resolved === 'dark');
    root.classList.toggle('light', resolved === 'light');
    root.setAttribute('data-theme', resolved);
  }
  return resolved;
}

export function useTheme() {
  const [theme, setThemeState] = useState<ThemePreference>(() => {
    if (typeof window === 'undefined') return 'system';
    try {
      const saved = localStorage.getItem('theme');
      if (saved === 'light' || saved === 'dark' || saved === 'system') return saved;
    } catch {}
    return 'system';
  });
  const [resolvedTheme, setResolvedTheme] = useState<'light' | 'dark'>(() => {
    if (typeof document !== 'undefined') {
      return document.documentElement.classList.contains('dark') ? 'dark' : 'light';
    }
    return 'light';
  });

  useEffect(() => {
    setResolvedTheme(applyThemeToDom(theme));
    try {
      localStorage.setItem('theme', theme);
    } catch {}
  }, [theme]);

  useEffect(() => {
    if (theme !== 'system' || typeof window === 'undefined') return;
    const mq = window.matchMedia('(prefers-color-scheme: dark)');
    const onChange = () => setResolvedTheme(applyThemeToDom('system'));
    mq.addEventListener('change', onChange);
    return () => mq.removeEventListener('change', onChange);
  }, [theme]);

  const setTheme = useCallback((next: ThemePreference) => setThemeState(next), []);

  const toggleTheme = useCallback(() => {
    const next: ThemePreference = resolvedTheme === 'dark' ? 'light' : 'dark';
    const doc = typeof document !== 'undefined' ? (document as Document & { startViewTransition?: (cb: () => void) => void }) : null;
    if (doc?.startViewTransition) {
      doc.startViewTransition(() => setThemeState(next));
    } else {
      setThemeState(next);
    }
  }, [resolvedTheme]);

  return { theme, resolvedTheme, setTheme, toggleTheme };
}
"""
