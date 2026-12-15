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
            else -> buildHeroOrIllustrationSvg(w, h, c1, c2, bg, safeTitle, uid, seed, allowGradients = allowGradients)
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

    private fun buildHeroOrIllustrationSvg(
        w: Int,
        h: Int,
        c1: String,
        c2: String,
        bg: String,
        title: String,
        uid: String,
        seed: Int,
        allowGradients: Boolean,
    ): String {
        val bar1 = 42 + (seed % 34)
        val bar2 = 58 + ((seed / 3) % 30)
        val bar3 = 36 + ((seed / 7) % 48)
        if (!allowGradients) {
            return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <pattern id="${uid}_dots" width="28" height="28" patternUnits="userSpaceOnUse">
      <circle cx="2" cy="2" r="1.2" fill="#94A3B8" fill-opacity="0.2" />
    </pattern>
  </defs>
  <rect width="$w" height="$h" rx="24" fill="$bg" />
  <rect width="$w" height="$h" rx="24" fill="url(#${uid}_dots)" />
  <circle cx="${(w * 0.20).toInt()}" cy="${(h * 0.24).toInt()}" r="${(h * 0.28).toInt()}" fill="$c1" fill-opacity="0.09" />
  <circle cx="${(w * 0.82).toInt()}" cy="${(h * 0.74).toInt()}" r="${(h * 0.25).toInt()}" fill="$c2" fill-opacity="0.09" />
  <g transform="translate(${(w * 0.12).toInt()}, ${(h * 0.16).toInt()})">
    <rect width="${(w * 0.76).toInt()}" height="${(h * 0.68).toInt()}" rx="20" fill="#0F172A" stroke="#FFFFFF" stroke-opacity="0.14" stroke-width="1.5" />
    <circle cx="28" cy="24" r="5" fill="#F87171" />
    <circle cx="46" cy="24" r="5" fill="#FBBF24" />
    <circle cx="64" cy="24" r="5" fill="#34D399" />
    <rect x="28" y="54" width="${(w * 0.28).toInt()}" height="14" rx="7" fill="$c1" />
    <rect x="28" y="80" width="${(w * 0.42).toInt()}" height="10" rx="5" fill="#94A3B8" fill-opacity="0.32" />
    <rect x="28" y="${(h * 0.28).toInt()}" width="${(w * 0.30).toInt()}" height="${(h * 0.30).toInt()}" rx="14" fill="#1E293B" stroke="$c1" stroke-opacity="0.4" />
    <path d="M ${(w * 0.05).toInt()} ${(h * 0.52).toInt()} Q ${(w * 0.13).toInt()} ${(h * 0.36).toInt()}, ${(w * 0.20).toInt()} ${(h * 0.44).toInt()} T ${(w * 0.31).toInt()} ${(h * 0.33).toInt()}" fill="none" stroke="$c2" stroke-width="4" stroke-linecap="round" />
    <rect x="${(w * 0.36).toInt()}" y="${(h * 0.28).toInt()}" width="${(w * 0.35).toInt()}" height="${(h * 0.30).toInt()}" rx="14" fill="#1E293B" stroke="#FFFFFF" stroke-opacity="0.1" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.34).toInt()}" width="${(w * 0.27 * bar1 / 100.0).toInt()}" height="10" rx="5" fill="$c1" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.41).toInt()}" width="${(w * 0.27 * bar2 / 100.0).toInt()}" height="10" rx="5" fill="$c2" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.48).toInt()}" width="${(w * 0.27 * bar3 / 100.0).toInt()}" height="10" rx="5" fill="#38BDF8" fill-opacity="0.75" />
  </g>
</svg>
""".trimIndent() + "\n"
        }
        return """
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="$title">
  <title>$title</title>
  <defs>
    <linearGradient id="${uid}_bg" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="$bg" />
      <stop offset="100%" stop-color="#111827" />
    </linearGradient>
    <linearGradient id="${uid}_accent" x1="0%" y1="0%" x2="100%" y2="0%">
      <stop offset="0%" stop-color="$c1" />
      <stop offset="100%" stop-color="$c2" />
    </linearGradient>
    <radialGradient id="${uid}_orb1" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="$c1" stop-opacity="0.34" />
      <stop offset="100%" stop-color="$c1" stop-opacity="0" />
    </radialGradient>
    <radialGradient id="${uid}_orb2" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="$c2" stop-opacity="0.28" />
      <stop offset="100%" stop-color="$c2" stop-opacity="0" />
    </radialGradient>
    <pattern id="${uid}_dots" width="28" height="28" patternUnits="userSpaceOnUse">
      <circle cx="2" cy="2" r="1.2" fill="#94A3B8" fill-opacity="0.22" />
    </pattern>
  </defs>
  <rect width="$w" height="$h" rx="24" fill="url(#${uid}_bg)" />
  <rect width="$w" height="$h" rx="24" fill="url(#${uid}_dots)" />
  <circle cx="${(w * 0.22).toInt()}" cy="${(h * 0.26).toInt()}" r="${(h * 0.48).toInt()}" fill="url(#${uid}_orb1)" />
  <circle cx="${(w * 0.80).toInt()}" cy="${(h * 0.72).toInt()}" r="${(h * 0.44).toInt()}" fill="url(#${uid}_orb2)" />
  <g transform="translate(${(w * 0.12).toInt()}, ${(h * 0.16).toInt()})">
    <rect width="${(w * 0.76).toInt()}" height="${(h * 0.68).toInt()}" rx="20" fill="#0F172A" fill-opacity="0.82" stroke="#FFFFFF" stroke-opacity="0.14" stroke-width="1.5" />
    <circle cx="28" cy="24" r="5" fill="#F87171" fill-opacity="0.85" />
    <circle cx="46" cy="24" r="5" fill="#FBBF24" fill-opacity="0.85" />
    <circle cx="64" cy="24" r="5" fill="#34D399" fill-opacity="0.85" />
    <rect x="28" y="54" width="${(w * 0.28).toInt()}" height="14" rx="7" fill="url(#${uid}_accent)" />
    <rect x="28" y="80" width="${(w * 0.42).toInt()}" height="10" rx="5" fill="#94A3B8" fill-opacity="0.32" />
    <rect x="28" y="${(h * 0.28).toInt()}" width="${(w * 0.30).toInt()}" height="${(h * 0.30).toInt()}" rx="14" fill="#1E293B" stroke="$c1" stroke-opacity="0.35" />
    <path d="M ${(w * 0.05).toInt()} ${(h * 0.52).toInt()} Q ${(w * 0.13).toInt()} ${(h * 0.36).toInt()}, ${(w * 0.20).toInt()} ${(h * 0.44).toInt()} T ${(w * 0.31).toInt()} ${(h * 0.33).toInt()}" fill="none" stroke="url(#${uid}_accent)" stroke-width="4" stroke-linecap="round" />
    <rect x="${(w * 0.36).toInt()}" y="${(h * 0.28).toInt()}" width="${(w * 0.35).toInt()}" height="${(h * 0.30).toInt()}" rx="14" fill="#1E293B" stroke="#FFFFFF" stroke-opacity="0.1" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.34).toInt()}" width="${(w * 0.27 * bar1 / 100.0).toInt()}" height="10" rx="5" fill="$c1" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.41).toInt()}" width="${(w * 0.27 * bar2 / 100.0).toInt()}" height="10" rx="5" fill="$c2" />
    <rect x="${(w * 0.39).toInt()}" y="${(h * 0.48).toInt()}" width="${(w * 0.27 * bar3 / 100.0).toInt()}" height="10" rx="5" fill="#38BDF8" fill-opacity="0.7" />
  </g>
</svg>
""".trimIndent() + "\n"
    }
}
