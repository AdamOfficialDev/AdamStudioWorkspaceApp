package com.adamstudio.workspace.domain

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
    val baseElementRules = TemplateResourceLoader.load("web/base-elements.css.tpl")
    val wrappedBase = if (includeTailwindDirectives) {
        "@layer base {\n${baseElementRules.prependIndent("  ")}\n}"
    } else {
        baseElementRules
    }
    val cssUtilities = TemplateResourceLoader.load("web/base-utilities.css.tpl")
    return "${twPrefix}${semanticCssRoot(designArchetype)}\n\n$wrappedBase\n\n$cssUtilities"
}
