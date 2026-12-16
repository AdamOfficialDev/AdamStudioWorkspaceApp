package com.adamstudio.workspace.domain

import kotlin.math.abs

/**
 * Generates clean, layered, domain-adapted SVG visual assets (hero illustrations,
 * logos, favicons, avatars, icons, patterns) directly into the project workspace
 * so web apps never ship broken <img> links or blank 0px <svg> stubs.
 */
object WebAssetGenerator {

    private val SAFE_HEX_REGEX = Regex("^#[0-9A-Fa-f]{3,8}$")

    fun normalizeHex(raw: String?, fallback: String): String {
        val trimmed = raw?.trim().orEmpty()
        return if (SAFE_HEX_REGEX.matches(trimmed)) trimmed else fallback
    }

    fun normalizeAssetPath(rawPath: String?, kind: String, ext: String): String {
        val cleanExt = ext.trim().lowercase().trimStart('.').ifBlank { "svg" }
        val normalized = rawPath?.let { WorkspaceEngine.normalizeWorkspacePath(it) }.orEmpty()
        if (normalized.isNotBlank()) {
            val currentExt = normalized.substringAfterLast('.', "").lowercase()
            return if (currentExt == cleanExt) {
                normalized
            } else if (currentExt in setOf("svg", "png", "jpg", "jpeg", "webp")) {
                normalized.substringBeforeLast('.') + ".$cleanExt"
            } else {
                "$normalized.$cleanExt"
            }
        }
        val safeKind = kind.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "").ifBlank { "illustration" }
        return "public/assets/$safeKind.$cleanExt"
    }

    private fun escapeXml(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun extractMonogram(title: String, prompt: String): String {
        val source = title.ifBlank { prompt }.trim()
        val words = source.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotBlank() }
        return when {
            words.size >= 2 -> "${words[0].first().uppercaseChar()}${words[1].first().uppercaseChar()}"
            words.size == 1 && words[0].length >= 2 -> words[0].take(2).uppercase()
            words.size == 1 -> words[0].take(1).uppercase()
            else -> "AS"
        }
    }

    private fun resolveDimensions(kind: String, aspectRatio: String): Pair<Int, Int> {
        val normKind = kind.trim().lowercase()
        if (normKind in setOf("logo", "icon", "favicon", "avatar")) {
            return if (normKind == "favicon") 64 to 64 else 256 to 256
        }
        return when (aspectRatio.trim()) {
            "1:1" -> 640 to 640
            "4:3" -> 800 to 600
            "3:2" -> 900 to 600
            else -> 960 to 540
        }
    }

    fun buildBespokeSvg(
        kind: String,
        prompt: String,
        title: String = "",
        primaryColor: String? = null,
        secondaryColor: String? = null,
        bgColor: String? = null,
        aspectRatio: String = "16:9",
        allowGradients: Boolean = false,
    ): String {
        val cleanKind = kind.trim().lowercase().ifBlank { "illustration" }
        val c1 = normalizeHex(primaryColor, "#0EA5E9")
        val c2 = normalizeHex(secondaryColor, "#10B981")
        val bg = normalizeHex(bgColor, "#0B1120")
        val (w, h) = resolveDimensions(cleanKind, aspectRatio)
        val safeTitle = escapeXml(title.ifBlank { prompt.take(60) }.ifBlank { "Generated $cleanKind" })
        val seed = abs((prompt + title + cleanKind).hashCode())
        val uid = "adam_${(seed % 9000) + 1000}"

        return when (cleanKind) {
            "favicon", "logo", "icon" -> buildEmblemSvg(w, h, c1, c2, bg, safeTitle, extractMonogram(title, prompt), uid, isFavicon = cleanKind == "favicon", allowGradients = allowGradients)
            "avatar" -> buildAvatarSvg(w, h, c1, c2, bg, safeTitle, uid, allowGradients = allowGradients)
            "pattern" -> buildPatternSvg(w, h, c1, c2, bg, safeTitle, uid, allowGradients = allowGradients)
            else -> buildHeroOrIllustrationSvg(w, h, c1, c2, bg, safeTitle, prompt, uid, seed, allowGradients = allowGradients)
        }
    }

    private fun buildEmblemSvg(
        w: Int,
        h: Int,
        c1: String,
        c2: String,
        bg: String,
        title: String,
        monogram: String,
        uid: String,
        isFavicon: Boolean,
        allowGradients: Boolean,
    ): String {
        val rx = if (isFavicon) 16 else 56
        val fontSize = if (isFavicon) 26 else 96
        if (!allowGradients) {
            return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <rect x="0" y="0" width="$w" height="$h" rx="$rx" fill="$bg" />
  <rect x="${w * 0.08}" y="${h * 0.08}" width="${w * 0.84}" height="${h * 0.84}" rx="${rx * 0.82}" fill="$c1" />
  <rect x="${w * 0.14}" y="${h * 0.14}" width="${w * 0.72}" height="${h * 0.72}" rx="${rx * 0.65}" fill="none" stroke="#FFFFFF" stroke-opacity="0.24" stroke-width="2" />
  <circle cx="${w * 0.78}" cy="${h * 0.24}" r="${w * 0.07}" fill="$c2" />
  <text x="50%" y="55%" dominant-baseline="middle" text-anchor="middle" fill="#FFFFFF" font-family="system-ui, -apple-system, sans-serif" font-weight="800" font-size="$fontSize" letter-spacing="-0.03em">${escapeXml(monogram)}</text>
</svg>
""".trimIndent() + "\n"
        }
        return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <linearGradient id="${uid}_grad" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="$c1" />
      <stop offset="100%" stop-color="$c2" />
    </linearGradient>
    <radialGradient id="${uid}_glow" cx="30%" cy="25%" r="75%">
      <stop offset="0%" stop-color="#FFFFFF" stop-opacity="0.28" />
      <stop offset="100%" stop-color="#FFFFFF" stop-opacity="0" />
    </radialGradient>
  </defs>
  <rect x="0" y="0" width="$w" height="$h" rx="$rx" fill="$bg" />
  <rect x="${w * 0.08}" y="${h * 0.08}" width="${w * 0.84}" height="${h * 0.84}" rx="${rx * 0.82}" fill="url(#${uid}_grad)" />
  <rect x="${w * 0.08}" y="${h * 0.08}" width="${w * 0.84}" height="${h * 0.84}" rx="${rx * 0.82}" fill="url(#${uid}_glow)" />
  <circle cx="${w * 0.78}" cy="${h * 0.24}" r="${w * 0.07}" fill="#FFFFFF" fill-opacity="0.85" />
  <text x="50%" y="55%" dominant-baseline="middle" text-anchor="middle" fill="#FFFFFF" font-family="system-ui, -apple-system, sans-serif" font-weight="800" font-size="$fontSize" letter-spacing="-0.03em">${escapeXml(monogram)}</text>
</svg>
""".trimIndent() + "\n"
    }

    private fun buildAvatarSvg(
        w: Int,
        h: Int,
        c1: String,
        c2: String,
        bg: String,
        title: String,
        uid: String,
        allowGradients: Boolean,
    ): String {
        if (!allowGradients) {
            return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <clipPath id="${uid}_clip">
      <circle cx="${w / 2}" cy="${h / 2}" r="${(w * 0.48).toInt()}" />
    </clipPath>
  </defs>
  <circle cx="${w / 2}" cy="${h / 2}" r="${(w * 0.48).toInt()}" fill="$bg" />
  <g clip-path="url(#${uid}_clip)">
    <circle cx="${(w * 0.25).toInt()}" cy="${(h * 0.22).toInt()}" r="${(w * 0.45).toInt()}" fill="$c2" fill-opacity="0.18" />
    <circle cx="${w / 2}" cy="${(h * 0.39).toInt()}" r="${(w * 0.19).toInt()}" fill="$c1" />
    <path d="M ${(w * 0.18).toInt()} ${(h * 0.96).toInt()} C ${(w * 0.18).toInt()} ${(h * 0.68).toInt()}, ${(w * 0.82).toInt()} ${(h * 0.68).toInt()}, ${(w * 0.82).toInt()} ${(h * 0.96).toInt()} Z" fill="$c1" />
  </g>
</svg>
""".trimIndent() + "\n"
        }
        return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <linearGradient id="${uid}_av" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="$c1" />
      <stop offset="100%" stop-color="$c2" />
    </linearGradient>
    <clipPath id="${uid}_clip">
      <circle cx="${w / 2}" cy="${h / 2}" r="${(w * 0.48).toInt()}" />
    </clipPath>
  </defs>
  <circle cx="${w / 2}" cy="${h / 2}" r="${(w * 0.48).toInt()}" fill="$bg" />
  <g clip-path="url(#${uid}_clip)">
    <circle cx="${(w * 0.25).toInt()}" cy="${(h * 0.22).toInt()}" r="${(w * 0.45).toInt()}" fill="$c1" fill-opacity="0.22" />
    <circle cx="${w / 2}" cy="${(h * 0.39).toInt()}" r="${(w * 0.19).toInt()}" fill="url(#${uid}_av)" />
    <path d="M ${(w * 0.18).toInt()} ${(h * 0.96).toInt()} C ${(w * 0.18).toInt()} ${(h * 0.68).toInt()}, ${(w * 0.82).toInt()} ${(h * 0.68).toInt()}, ${(w * 0.82).toInt()} ${(h * 0.96).toInt()} Z" fill="url(#${uid}_av)" fill-opacity="0.92" />
  </g>
</svg>
""".trimIndent() + "\n"
    }

    private fun buildPatternSvg(
        w: Int,
        h: Int,
        c1: String,
        c2: String,
        bg: String,
        title: String,
        uid: String,
        allowGradients: Boolean,
    ): String {
        if (!allowGradients) {
            return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <pattern id="${uid}_grid" width="40" height="40" patternUnits="userSpaceOnUse">
      <path d="M 40 0 L 0 0 0 40" fill="none" stroke="$c1" stroke-opacity="0.16" stroke-width="1" />
      <circle cx="0" cy="0" r="1.8" fill="$c2" fill-opacity="0.35" />
    </pattern>
  </defs>
  <rect width="$w" height="$h" fill="$bg" />
  <rect width="$w" height="$h" fill="url(#${uid}_grid)" />
  <circle cx="${w / 2}" cy="${h / 2}" r="${(h * 0.32).toInt()}" fill="none" stroke="$c1" stroke-opacity="0.18" stroke-width="1.5" />
</svg>
""".trimIndent() + "\n"
        }
        return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <pattern id="${uid}_grid" width="40" height="40" patternUnits="userSpaceOnUse">
      <path d="M 40 0 L 0 0 0 40" fill="none" stroke="$c1" stroke-opacity="0.16" stroke-width="1" />
      <circle cx="0" cy="0" r="1.8" fill="$c2" fill-opacity="0.35" />
    </pattern>
    <radialGradient id="${uid}_fade" cx="50%" cy="50%" r="65%">
      <stop offset="0%" stop-color="$c1" stop-opacity="0.22" />
      <stop offset="100%" stop-color="$bg" stop-opacity="0" />
    </radialGradient>
  </defs>
  <rect width="$w" height="$h" fill="$bg" />
  <rect width="$w" height="$h" fill="url(#${uid}_grid)" />
  <ellipse cx="${w / 2}" cy="${h / 2}" rx="${(w * 0.42).toInt()}" ry="${(h * 0.38).toInt()}" fill="url(#${uid}_fade)" />
</svg>
""".trimIndent() + "\n"
    }

    private fun pickHeroMotif(prompt: String, seed: Int): String {
        val low = prompt.lowercase()
        return when {
            Regex("""\b(fintech|banking|bank|wallet|ledger|crypto|payment|invoice|treasury|trading|finance|keuangan)\b""").containsMatchIn(low) -> "fintech"
            Regex("""\b(workflow|automation|pipeline|agent|node|integration|crm|devops|orchestr)\b""").containsMatchIn(low) -> "saas_workflow"
            Regex("""\b(store|shop|commerce|ecommerce|catalog|marketplace|product|retail|sneaker|brand|checkout)\b""").containsMatchIn(low) -> "commerce"
            Regex("""\b(editorial|journal|magazine|architecture|architect|fashion|studio|portfolio|minimal|gallery|serif)\b""").containsMatchIn(low) -> "editorial"
            Regex("""\b(coffee|cafe|food|kuliner|umkm|wellness|spa|skincare|organic|nature|botanical|travel|craft)\b""").containsMatchIn(low) -> "organic"
            Regex("""\b(analytics|dashboard|telemetry|chart|metric|cloud|monitoring|ai|ops|saas|bento|landing)\b""").containsMatchIn(low) -> "telemetry"
            else -> listOf("editorial", "organic", "bento", "telemetry", "fintech", "saas_workflow", "commerce")[seed % 7]
        }
    }

    private fun isLightHex(hex: String): Boolean {
        val clean = hex.trim().removePrefix("#")
        val (r, g, b) = when (clean.length) {
            3 -> Triple(
                clean.substring(0, 1).repeat(2).toIntOrNull(16) ?: return false,
                clean.substring(1, 2).repeat(2).toIntOrNull(16) ?: return false,
                clean.substring(2, 3).repeat(2).toIntOrNull(16) ?: return false,
            )
            6, 8 -> Triple(
                clean.substring(0, 2).toIntOrNull(16) ?: return false,
                clean.substring(2, 4).toIntOrNull(16) ?: return false,
                clean.substring(4, 6).toIntOrNull(16) ?: return false,
            )
            else -> return false
        }
        val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return lum > 0.52
    }

    private fun buildHeroOrIllustrationSvg(
        w: Int,
        h: Int,
        c1: String,
        c2: String,
        bg: String,
        title: String,
        prompt: String,
        uid: String,
        seed: Int,
        allowGradients: Boolean,
    ): String {
        val motif = pickHeroMotif(prompt, seed)
        val isLight = isLightHex(bg)
        val cardBg = if (isLight) "#FFFFFF" else "#0F172A"
        val cardBgAlt = if (isLight) "#F1F5F9" else "#1E293B"
        val inkStrong = if (isLight) "#0F172A" else "#F8FAFC"
        val inkSoft = if (isLight) "#334155" else "#E2E8F0"
        val inkMuted = if (isLight) "#64748B" else "#94A3B8"
        val frameStroke = if (isLight) "#0F172A" else "#FFFFFF"
        val frameStrokeOp = if (isLight) "0.10" else "0.14"
        val defs = buildString {
            appendLine("""    <pattern id="${uid}_dots" width="28" height="28" patternUnits="userSpaceOnUse">""")
            appendLine("""      <circle cx="2" cy="2" r="1.2" fill="$inkMuted" fill-opacity="${if (isLight) "0.22" else "0.18"}" />""")
            appendLine("""    </pattern>""")
            if (allowGradients) {
                appendLine("""    <linearGradient id="${uid}_accent" x1="0%" y1="0%" x2="100%" y2="100%">""")
                appendLine("""      <stop offset="0%" stop-color="$c1" />""")
                appendLine("""      <stop offset="100%" stop-color="$c2" />""")
                appendLine("""    </linearGradient>""")
                appendLine("""    <radialGradient id="${uid}_orb" cx="50%" cy="50%" r="50%">""")
                appendLine("""      <stop offset="0%" stop-color="$c1" stop-opacity="${if (isLight) "0.18" else "0.28"}" />""")
                appendLine("""      <stop offset="100%" stop-color="$c1" stop-opacity="0" />""")
                appendLine("""    </radialGradient>""")
            }
        }.trimEnd()
        val accentFill = if (allowGradients) "url(#${uid}_accent)" else c1
        val orbFill = if (allowGradients) "url(#${uid}_orb)" else c1
        val orbOpacity = if (allowGradients) "1" else "0.14"
        val bodyMarkup = when (motif) {
            "fintech" -> """
  <circle cx="${(w * 0.78).toInt()}" cy="${(h * 0.28).toInt()}" r="${(h * 0.34).toInt()}" fill="$orbFill" fill-opacity="$orbOpacity" />
  <circle cx="${(w * 0.22).toInt()}" cy="${(h * 0.76).toInt()}" r="${(h * 0.24).toInt()}" fill="$c2" fill-opacity="0.12" />
  <g transform="translate(${(w * 0.08).toInt()}, ${(h * 0.14).toInt()})">
    <rect x="0" y="0" width="${(w * 0.52).toInt()}" height="${(h * 0.72).toInt()}" rx="22" fill="$cardBg" fill-opacity="0.94" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
    <rect x="28" y="28" width="96" height="12" rx="6" fill="$inkMuted" fill-opacity="0.38" />
    <rect x="28" y="54" width="${(w * 0.24).toInt()}" height="26" rx="10" fill="$accentFill" />
    <path d="M 28 ${(h * 0.52).toInt()} L ${(w * 0.12).toInt()} ${(h * 0.44).toInt()} L ${(w * 0.22).toInt()} ${(h * 0.48).toInt()} L ${(w * 0.34).toInt()} ${(h * 0.30).toInt()} L ${(w * 0.46).toInt()} ${(h * 0.35).toInt()}" fill="none" stroke="$accentFill" stroke-width="4" stroke-linecap="round" stroke-linejoin="round" />
    <circle cx="${(w * 0.34).toInt()}" cy="${(h * 0.30).toInt()}" r="6" fill="$c2" />
    <rect x="${(w * 0.55).toInt()}" y="0" width="${(w * 0.29).toInt()}" height="${(h * 0.34).toInt()}" rx="20" fill="$cardBgAlt" stroke="$c1" stroke-opacity="0.45" stroke-width="1.5" />
    <rect x="${(w * 0.58).toInt()}" y="28" width="44" height="28" rx="8" fill="$c1" fill-opacity="0.85" />
    <rect x="${(w * 0.58).toInt()}" y="74" width="${(w * 0.18).toInt()}" height="10" rx="5" fill="$inkStrong" fill-opacity="0.72" />
    <rect x="${(w * 0.55).toInt()}" y="${(h * 0.38).toInt()}" width="${(w * 0.29).toInt()}" height="${(h * 0.34).toInt()}" rx="20" fill="$cardBg" fill-opacity="0.94" stroke="$c2" stroke-opacity="0.4" stroke-width="1.5" />
    <circle cx="${(w * 0.62).toInt()}" cy="${(h * 0.55).toInt()}" r="22" fill="$c2" fill-opacity="0.22" stroke="$c2" stroke-width="2" />
    <path d="M ${(w * 0.61).toInt()} ${(h * 0.55).toInt()} l 6 6 l 12 -14" fill="none" stroke="$c2" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" />
    <rect x="${(w * 0.68).toInt()}" y="${(h * 0.49).toInt()}" width="${(w * 0.12).toInt()}" height="10" rx="5" fill="$inkStrong" fill-opacity="0.82" />
    <rect x="${(w * 0.68).toInt()}" y="${(h * 0.56).toInt()}" width="${(w * 0.09).toInt()}" height="8" rx="4" fill="$inkMuted" fill-opacity="0.45" />
  </g>
""".trimIndent()
            "saas_workflow" -> """
  <circle cx="${(w * 0.50).toInt()}" cy="${(h * 0.48).toInt()}" r="${(h * 0.38).toInt()}" fill="$orbFill" fill-opacity="$orbOpacity" />
  <g stroke="$c1" stroke-opacity="0.48" stroke-width="2.5" fill="none">
    <path d="M ${(w * 0.26).toInt()} ${(h * 0.32).toInt()} C ${(w * 0.38).toInt()} ${(h * 0.32).toInt()}, ${(w * 0.38).toInt()} ${(h * 0.50).toInt()}, ${(w * 0.48).toInt()} ${(h * 0.50).toInt()}" />
    <path d="M ${(w * 0.26).toInt()} ${(h * 0.68).toInt()} C ${(w * 0.38).toInt()} ${(h * 0.68).toInt()}, ${(w * 0.38).toInt()} ${(h * 0.50).toInt()}, ${(w * 0.48).toInt()} ${(h * 0.50).toInt()}" />
    <path d="M ${(w * 0.62).toInt()} ${(h * 0.50).toInt()} L ${(w * 0.74).toInt()} ${(h * 0.50).toInt()}" stroke="$c2" />
  </g>
  <rect x="${(w * 0.08).toInt()}" y="${(h * 0.20).toInt()}" width="${(w * 0.20).toInt()}" height="${(h * 0.24).toInt()}" rx="16" fill="$cardBg" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
  <rect x="${(w * 0.11).toInt()}" y="${(h * 0.26).toInt()}" width="36" height="10" rx="5" fill="$c1" />
  <rect x="${(w * 0.11).toInt()}" y="${(h * 0.33).toInt()}" width="${(w * 0.12).toInt()}" height="8" rx="4" fill="$inkMuted" fill-opacity="0.5" />
  <rect x="${(w * 0.08).toInt()}" y="${(h * 0.56).toInt()}" width="${(w * 0.20).toInt()}" height="${(h * 0.24).toInt()}" rx="16" fill="$cardBg" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
  <rect x="${(w * 0.11).toInt()}" y="${(h * 0.62).toInt()}" width="36" height="10" rx="5" fill="$c2" />
  <rect x="${(w * 0.11).toInt()}" y="${(h * 0.69).toInt()}" width="${(w * 0.12).toInt()}" height="8" rx="4" fill="$inkMuted" fill-opacity="0.5" />
  <rect x="${(w * 0.46).toInt()}" y="${(h * 0.34).toInt()}" width="${(w * 0.18).toInt()}" height="${(h * 0.32).toInt()}" rx="20" fill="$cardBgAlt" stroke="$c1" stroke-width="2" />
  <circle cx="${(w * 0.55).toInt()}" cy="${(h * 0.47).toInt()}" r="22" fill="$accentFill" />
  <rect x="${(w * 0.49).toInt()}" y="${(h * 0.58).toInt()}" width="${(w * 0.12).toInt()}" height="9" rx="4.5" fill="$inkStrong" fill-opacity="0.86" />
  <rect x="${(w * 0.72).toInt()}" y="${(h * 0.26).toInt()}" width="${(w * 0.20).toInt()}" height="${(h * 0.48).toInt()}" rx="18" fill="$cardBg" stroke="$c2" stroke-opacity="0.5" stroke-width="1.5" />
  <rect x="${(w * 0.75).toInt()}" y="${(h * 0.34).toInt()}" width="${(w * 0.12).toInt()}" height="12" rx="6" fill="$c2" />
  <rect x="${(w * 0.75).toInt()}" y="${(h * 0.44).toInt()}" width="${(w * 0.14).toInt()}" height="10" rx="5" fill="$inkSoft" fill-opacity="0.7" />
  <rect x="${(w * 0.75).toInt()}" y="${(h * 0.52).toInt()}" width="${(w * 0.10).toInt()}" height="10" rx="5" fill="$inkMuted" fill-opacity="0.45" />
""".trimIndent()
            "commerce" -> """
  <circle cx="${(w * 0.74).toInt()}" cy="${(h * 0.38).toInt()}" r="${(h * 0.35).toInt()}" fill="$orbFill" fill-opacity="$orbOpacity" />
  <g transform="translate(${(w * 0.10).toInt()}, ${(h * 0.14).toInt()})">
    <rect x="0" y="0" width="${(w * 0.46).toInt()}" height="${(h * 0.72).toInt()}" rx="24" fill="$cardBg" fill-opacity="0.94" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
    <rect x="24" y="24" width="${(w * 0.40).toInt()}" height="${(h * 0.38).toInt()}" rx="18" fill="$cardBgAlt" />
    <circle cx="${(w * 0.23).toInt()}" cy="${(h * 0.24).toInt()}" r="${(h * 0.14).toInt()}" fill="$accentFill" fill-opacity="0.92" />
    <rect x="24" y="${(h * 0.47).toInt()}" width="${(w * 0.26).toInt()}" height="14" rx="7" fill="$inkStrong" fill-opacity="0.9" />
    <rect x="24" y="${(h * 0.55).toInt()}" width="${(w * 0.16).toInt()}" height="10" rx="5" fill="$inkMuted" fill-opacity="0.5" />
    <rect x="${(w * 0.28).toInt()}" y="${(h * 0.53).toInt()}" width="${(w * 0.12).toInt()}" height="28" rx="14" fill="$c2" />
    <rect x="${(w * 0.50).toInt()}" y="28" width="${(w * 0.30).toInt()}" height="${(h * 0.26).toInt()}" rx="18" fill="$cardBg" fill-opacity="0.94" stroke="$c1" stroke-opacity="0.45" stroke-width="1.5" />
    <rect x="${(w * 0.53).toInt()}" y="52" width="64" height="12" rx="6" fill="$c1" />
    <rect x="${(w * 0.53).toInt()}" y="76" width="${(w * 0.20).toInt()}" height="10" rx="5" fill="$inkSoft" fill-opacity="0.68" />
    <rect x="${(w * 0.50).toInt()}" y="${(h * 0.38).toInt()}" width="${(w * 0.30).toInt()}" height="${(h * 0.30).toInt()}" rx="18" fill="$cardBg" fill-opacity="0.94" stroke="$c2" stroke-opacity="0.4" stroke-width="1.5" />
    <circle cx="${(w * 0.56).toInt()}" cy="${(h * 0.53).toInt()}" r="18" fill="$c2" fill-opacity="0.86" />
    <rect x="${(w * 0.62).toInt()}" y="${(h * 0.48).toInt()}" width="${(w * 0.13).toInt()}" height="10" rx="5" fill="$inkStrong" fill-opacity="0.78" />
    <rect x="${(w * 0.62).toInt()}" y="${(h * 0.55).toInt()}" width="${(w * 0.09).toInt()}" height="8" rx="4" fill="$inkMuted" fill-opacity="0.48" />
  </g>
""".trimIndent()
            "editorial" -> """
  <circle cx="${(w * 0.72).toInt()}" cy="${(h * 0.42).toInt()}" r="${(h * 0.34).toInt()}" fill="${if (allowGradients) "url(#${uid}_orb)" else c1}" fill-opacity="${if (allowGradients) "1" else "0.14"}" />
  <g stroke="$inkMuted" stroke-opacity="0.24" stroke-width="1.2" fill="none">
    <line x1="${(w * 0.08).toInt()}" y1="${(h * 0.18).toInt()}" x2="${(w * 0.92).toInt()}" y2="${(h * 0.18).toInt()}" />
    <line x1="${(w * 0.08).toInt()}" y1="${(h * 0.82).toInt()}" x2="${(w * 0.92).toInt()}" y2="${(h * 0.82).toInt()}" />
    <line x1="${(w * 0.48).toInt()}" y1="${(h * 0.12).toInt()}" x2="${(w * 0.48).toInt()}" y2="${(h * 0.88).toInt()}" />
  </g>
  <rect x="${(w * 0.10).toInt()}" y="${(h * 0.25).toInt()}" width="${(w * 0.32).toInt()}" height="${(h * 0.50).toInt()}" rx="140" fill="none" stroke="$c1" stroke-width="2.5" stroke-opacity="0.72" />
  <rect x="${(w * 0.16).toInt()}" y="${(h * 0.33).toInt()}" width="${(w * 0.20).toInt()}" height="${(h * 0.34).toInt()}" rx="90" fill="$accentFill" fill-opacity="0.86" />
  <rect x="${(w * 0.54).toInt()}" y="${(h * 0.27).toInt()}" width="${(w * 0.34).toInt()}" height="18" rx="9" fill="$inkStrong" fill-opacity="0.88" />
  <rect x="${(w * 0.54).toInt()}" y="${(h * 0.35).toInt()}" width="${(w * 0.24).toInt()}" height="12" rx="6" fill="$inkMuted" fill-opacity="0.45" />
  <rect x="${(w * 0.54).toInt()}" y="${(h * 0.48).toInt()}" width="${(w * 0.34).toInt()}" height="${(h * 0.26).toInt()}" rx="16" fill="$cardBg" fill-opacity="0.90" stroke="$c2" stroke-opacity="0.45" stroke-width="1.5" />
  <circle cx="${(w * 0.62).toInt()}" cy="${(h * 0.61).toInt()}" r="24" fill="$c2" fill-opacity="0.85" />
  <rect x="${(w * 0.69).toInt()}" y="${(h * 0.56).toInt()}" width="${(w * 0.15).toInt()}" height="10" rx="5" fill="$inkSoft" fill-opacity="0.7" />
  <rect x="${(w * 0.69).toInt()}" y="${(h * 0.63).toInt()}" width="${(w * 0.10).toInt()}" height="8" rx="4" fill="$inkMuted" fill-opacity="0.45" />
""".trimIndent()
            "organic" -> """
  <circle cx="${(w * 0.24).toInt()}" cy="${(h * 0.30).toInt()}" r="${(h * 0.30).toInt()}" fill="$c1" fill-opacity="0.16" />
  <circle cx="${(w * 0.78).toInt()}" cy="${(h * 0.68).toInt()}" r="${(h * 0.34).toInt()}" fill="$c2" fill-opacity="0.16" />
  <path d="M 0 ${(h * 0.72).toInt()} C ${(w * 0.28).toInt()} ${(h * 0.48).toInt()}, ${(w * 0.60).toInt()} ${(h * 0.88).toInt()}, $w ${(h * 0.54).toInt()} L $w $h L 0 $h Z" fill="$accentFill" fill-opacity="0.24" />
  <path d="M 0 ${(h * 0.80).toInt()} C ${(w * 0.34).toInt()} ${(h * 0.94).toInt()}, ${(w * 0.68).toInt()} ${(h * 0.58).toInt()}, $w ${(h * 0.76).toInt()}" fill="none" stroke="$c2" stroke-width="3" stroke-opacity="0.7" />
  <g transform="translate(${(w * 0.18).toInt()}, ${(h * 0.20).toInt()})">
    <rect width="${(w * 0.64).toInt()}" height="${(h * 0.58).toInt()}" rx="28" fill="$cardBg" fill-opacity="0.90" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
    <circle cx="${(w * 0.20).toInt()}" cy="${(h * 0.29).toInt()}" r="${(h * 0.16).toInt()}" fill="$accentFill" fill-opacity="0.9" />
    <circle cx="${(w * 0.26).toInt()}" cy="${(h * 0.26).toInt()}" r="${(h * 0.10).toInt()}" fill="$frameStroke" fill-opacity="${if (isLight) "0.08" else "0.18"}" />
    <rect x="${(w * 0.34).toInt()}" y="${(h * 0.18).toInt()}" width="${(w * 0.22).toInt()}" height="14" rx="7" fill="$inkStrong" fill-opacity="0.86" />
    <rect x="${(w * 0.34).toInt()}" y="${(h * 0.26).toInt()}" width="${(w * 0.17).toInt()}" height="10" rx="5" fill="$inkMuted" fill-opacity="0.45" />
    <rect x="${(w * 0.34).toInt()}" y="${(h * 0.36).toInt()}" width="${(w * 0.12).toInt()}" height="26" rx="13" fill="$c2" fill-opacity="0.88" />
  </g>
""".trimIndent()
            "bento" -> """
  <circle cx="${(w * 0.18).toInt()}" cy="${(h * 0.22).toInt()}" r="${(h * 0.28).toInt()}" fill="$c1" fill-opacity="0.13" />
  <circle cx="${(w * 0.84).toInt()}" cy="${(h * 0.76).toInt()}" r="${(h * 0.26).toInt()}" fill="$c2" fill-opacity="0.13" />
  <g transform="translate(${(w * 0.10).toInt()}, ${(h * 0.14).toInt()})">
    <rect x="0" y="0" width="${(w * 0.44).toInt()}" height="${(h * 0.72).toInt()}" rx="20" fill="$cardBg" fill-opacity="0.92" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
    <rect x="24" y="24" width="${(w * 0.16).toInt()}" height="24" rx="12" fill="$accentFill" />
    <rect x="24" y="68" width="${(w * 0.32).toInt()}" height="14" rx="7" fill="$inkStrong" fill-opacity="0.88" />
    <rect x="24" y="94" width="${(w * 0.24).toInt()}" height="10" rx="5" fill="$inkMuted" fill-opacity="0.42" />
    <rect x="24" y="${(h * 0.34).toInt()}" width="${(w * 0.38).toInt()}" height="${(h * 0.28).toInt()}" rx="14" fill="$cardBgAlt" stroke="$c1" stroke-opacity="0.4" />
    <circle cx="${(w * 0.11).toInt()}" cy="${(h * 0.48).toInt()}" r="28" fill="$c2" fill-opacity="0.85" />
    <rect x="${(w * 0.47).toInt()}" y="0" width="${(w * 0.33).toInt()}" height="${(h * 0.34).toInt()}" rx="20" fill="$cardBg" fill-opacity="0.92" stroke="$c2" stroke-opacity="0.35" stroke-width="1.5" />
    <rect x="${(w * 0.50).toInt()}" y="26" width="${(w * 0.18).toInt()}" height="12" rx="6" fill="$c2" />
    <rect x="${(w * 0.50).toInt()}" y="52" width="${(w * 0.25).toInt()}" height="10" rx="5" fill="$inkMuted" fill-opacity="0.45" />
    <rect x="${(w * 0.47).toInt()}" y="${(h * 0.38).toInt()}" width="${(w * 0.33).toInt()}" height="${(h * 0.34).toInt()}" rx="20" fill="$cardBg" fill-opacity="0.92" stroke="$c1" stroke-opacity="0.35" stroke-width="1.5" />
    <path d="M ${(w * 0.51).toInt()} ${(h * 0.62).toInt()} Q ${(w * 0.59).toInt()} ${(h * 0.48).toInt()}, ${(w * 0.66).toInt()} ${(h * 0.56).toInt()} T ${(w * 0.76).toInt()} ${(h * 0.46).toInt()}" fill="none" stroke="$accentFill" stroke-width="4" stroke-linecap="round" />
  </g>
""".trimIndent()
            else -> {
                val bar1 = 42 + (seed % 34)
                val bar2 = 58 + ((seed / 3) % 30)
                val bar3 = 36 + ((seed / 7) % 48)
                """
  <circle cx="${(w * 0.20).toInt()}" cy="${(h * 0.24).toInt()}" r="${(h * 0.28).toInt()}" fill="${if (allowGradients) "url(#${uid}_orb)" else c1}" fill-opacity="${if (allowGradients) "1" else "0.10"}" />
  <circle cx="${(w * 0.82).toInt()}" cy="${(h * 0.74).toInt()}" r="${(h * 0.25).toInt()}" fill="$c2" fill-opacity="0.10" />
  <g transform="translate(${(w * 0.12).toInt()}, ${(h * 0.16).toInt()})">
    <rect width="${(w * 0.76).toInt()}" height="${(h * 0.68).toInt()}" rx="20" fill="$cardBg" fill-opacity="0.92" stroke="$frameStroke" stroke-opacity="$frameStrokeOp" stroke-width="1.5" />
    <rect x="28" y="30" width="52" height="10" rx="5" fill="$c1" fill-opacity="0.7" />
    <rect x="28" y="54" width="${(w * 0.28).toInt()}" height="14" rx="7" fill="$accentFill" />
    <rect x="28" y="80" width="${(w * 0.42).toInt()}" height="10" rx="5" fill="$inkMuted" fill-opacity="0.32" />
    <rect x="28" y="${(h * 0.28).toInt()}" width="${(w * 0.30).toInt()}" height="${(h * 0.30).toInt()}" rx="14" fill="$cardBgAlt" stroke="$c1" stroke-opacity="0.4" />
    <path d="M ${(w * 0.05).toInt()} ${(h * 0.52).toInt()} Q ${(w * 0.13).toInt()} ${(h * 0.36).toInt()}, ${(w * 0.20).toInt()} ${(h * 0.44).toInt()} T ${(w * 0.31).toInt()} ${(h * 0.33).toInt()}" fill="none" stroke="$accentFill" stroke-width="4" stroke-linecap="round" />
    <rect x="${(w * 0.36).toInt()}" y="${(h * 0.28).toInt()}" width="${(w * 0.35).toInt()}" height="${(h * 0.30).toInt()}" rx="14" fill="$cardBgAlt" stroke="$frameStroke" stroke-opacity="${if (isLight) "0.08" else "0.1"}" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.34).toInt()}" width="${(w * 0.27 * bar1 / 100.0).toInt()}" height="10" rx="5" fill="$c1" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.41).toInt()}" width="${(w * 0.27 * bar2 / 100.0).toInt()}" height="10" rx="5" fill="$c2" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.48).toInt()}" width="${(w * 0.27 * bar3 / 100.0).toInt()}" height="10" rx="5" fill="$c1" fill-opacity="0.65" />
  </g>
""".trimIndent()
            }
        }
        return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
$defs
  </defs>
  <rect width="$w" height="$h" rx="24" fill="$bg" />
  <rect width="$w" height="$h" rx="24" fill="url(#${uid}_dots)" />
$bodyMarkup
</svg>
""".trimIndent() + "\n"
    }
}
