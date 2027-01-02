package com.adamstudio.workspace.domain

import java.util.Locale
import kotlin.math.pow

/**
 * Single source of truth for built-in CPU-safe Reanimate 3D LUT (.cube) presets,
 * FFmpeg visual FX presets, color looks, and audio FX presets.
 *
 * All LUTs are generated deterministically as valid Adobe IRIDAS `.cube` files
 * (17×17×17 by default) with intensity blending baked directly into the table so
 * FFmpeg applies them in a single fast `lut3d` pass on CPU VMs.
 */
data class RemotionLutPresetSpec(
    val id: String,
    val label: String,
    val mood: String,
    val genres: List<String>,
    val contrast: Double = 1.0,
    val saturation: Double = 1.0,
    val liftR: Double = 0.0,
    val liftG: Double = 0.0,
    val liftB: Double = 0.0,
    val gammaR: Double = 1.0,
    val gammaG: Double = 1.0,
    val gammaB: Double = 1.0,
    val gainR: Double = 1.0,
    val gainG: Double = 1.0,
    val gainB: Double = 1.0,
    val blackFloor: Double = 0.0,
    val whiteCeil: Double = 1.0,
    val sCurve: Double = 0.0,
    val monochrome: Boolean = false,
    val skinProtect: Double = 0.0,
)

object RemotionLutCatalog {
    const val DEFAULT_CUBE_SIZE: Int = 17
    const val BUILTIN_PREFIX: String = "builtin:"

    val PRESETS: List<RemotionLutPresetSpec> = listOf(
        RemotionLutPresetSpec(
            id = "kodak-2383",
            label = "Kodak 2383 Print",
            mood = "Rich cinematic film print with warm highlights and anchored shadows",
            genres = listOf("cinematic", "storytelling", "motivation"),
            contrast = 1.08,
            saturation = 1.08,
            liftR = -0.02, liftG = 0.0, liftB = 0.025,
            gammaR = 1.02, gammaG = 1.0, gammaB = 0.96,
            gainR = 1.04, gainG = 1.01, gainB = 0.94,
            blackFloor = 0.02, whiteCeil = 0.97,
            sCurve = 0.28,
            skinProtect = 0.45,
        ),
        RemotionLutPresetSpec(
            id = "fuji-eternal",
            label = "Fuji Eterna Soft",
            mood = "Gentle cyan-emerald shadows and flattering soft skin tones",
            genres = listOf("documentary", "podcast", "calm-aesthetic"),
            contrast = 1.0,
            saturation = 0.92,
            liftR = -0.015, liftG = 0.018, liftB = 0.022,
            gammaR = 1.01, gammaG = 1.02, gammaB = 0.99,
            gainR = 1.01, gainG = 1.0, gainB = 0.96,
            blackFloor = 0.045, whiteCeil = 0.95,
            sCurve = 0.14,
            skinProtect = 0.55,
        ),
        RemotionLutPresetSpec(
            id = "teal-orange-cinema",
            label = "Teal & Orange Cinema",
            mood = "Blockbuster teal shadows balanced against warm amber highlights",
            genres = listOf("cinematic", "product-promo", "velocity-montage"),
            contrast = 1.12,
            saturation = 1.12,
            liftR = -0.055, liftG = 0.01, liftB = 0.065,
            gammaR = 1.02, gammaG = 0.99, gammaB = 0.97,
            gainR = 1.08, gainG = 1.01, gainB = 0.90,
            blackFloor = 0.015, whiteCeil = 0.98,
            sCurve = 0.30,
            skinProtect = 0.62,
        ),
        RemotionLutPresetSpec(
            id = "moody-noir",
            label = "Moody Noir Ink",
            mood = "Deep crushed shadows, cool slate mids, dramatic contrast",
            genres = listOf("politics-news", "debate", "cinematic"),
            contrast = 1.24,
            saturation = 0.28,
            liftR = -0.03, liftG = -0.01, liftB = 0.025,
            gammaR = 0.94, gammaG = 0.96, gammaB = 1.0,
            gainR = 0.98, gainG = 0.99, gainB = 1.03,
            blackFloor = 0.0, whiteCeil = 0.96,
            sCurve = 0.42,
        ),
        RemotionLutPresetSpec(
            id = "golden-hour",
            label = "Golden Hour Glow",
            mood = "Warm sunset amber lift with gentle nostalgic fade",
            genres = listOf("storytelling", "lifestyle", "motivation"),
            contrast = 1.04,
            saturation = 1.10,
            liftR = 0.025, liftG = 0.01, liftB = -0.02,
            gammaR = 1.06, gammaG = 1.01, gammaB = 0.90,
            gainR = 1.09, gainG = 1.02, gainB = 0.88,
            blackFloor = 0.03, whiteCeil = 0.97,
            sCurve = 0.16,
        ),
        RemotionLutPresetSpec(
            id = "warm-documentary",
            label = "Warm Documentary",
            mood = "Balanced editorial warmth with authentic skin tones",
            genres = listOf("education", "podcast", "vox-visual-essay"),
            contrast = 1.06,
            saturation = 1.02,
            liftR = 0.015, liftG = 0.006, liftB = -0.015,
            gammaR = 1.03, gammaG = 1.01, gammaB = 0.96,
            gainR = 1.03, gainG = 1.01, gainB = 0.96,
            blackFloor = 0.02, whiteCeil = 0.98,
            sCurve = 0.18,
            skinProtect = 0.50,
        ),
        RemotionLutPresetSpec(
            id = "clean-saas-crisp",
            label = "Clean SaaS Crisp",
            mood = "Neutral bright whites, subtle cool precision, sharp midtones",
            genres = listOf("explainer-tech", "dark-saas-motion", "screencast-demo"),
            contrast = 1.10,
            saturation = 1.04,
            liftR = -0.012, liftG = 0.0, liftB = 0.02,
            gammaR = 0.99, gammaG = 1.0, gammaB = 1.02,
            gainR = 1.0, gainG = 1.01, gainB = 1.03,
            blackFloor = 0.005, whiteCeil = 0.995,
            sCurve = 0.15,
        ),
        RemotionLutPresetSpec(
            id = "vintage-polaroid",
            label = "Vintage Polaroid",
            mood = "Faded creamy blacks, nostalgic yellow-warm highlights",
            genres = listOf("meme", "paper-collage", "storytelling"),
            contrast = 0.94,
            saturation = 0.84,
            liftR = 0.035, liftG = 0.03, liftB = 0.015,
            gammaR = 1.04, gammaG = 1.02, gammaB = 0.93,
            gainR = 1.02, gainG = 0.99, gainB = 0.89,
            blackFloor = 0.075, whiteCeil = 0.93,
            sCurve = 0.10,
        ),
        RemotionLutPresetSpec(
            id = "cyber-cool-night",
            label = "Cyber Cool Night",
            mood = "Deep electric blue-cyan shadows with crisp high contrast",
            genres = listOf("dark-parallax-25d", "product-promo", "explainer-tech"),
            contrast = 1.16,
            saturation = 1.14,
            liftR = -0.045, liftG = 0.01, liftB = 0.08,
            gammaR = 0.95, gammaG = 1.0, gammaB = 1.07,
            gainR = 0.98, gainG = 1.02, gainB = 1.09,
            blackFloor = 0.0, whiteCeil = 0.99,
            sCurve = 0.26,
            skinProtect = 0.40,
        ),
        RemotionLutPresetSpec(
            id = "editorial-matte",
            label = "Editorial Matte",
            mood = "Magazine matte tone curve with restrained greens and crisp ink",
            genres = listOf("editorial-poster-cutout", "vox-visual-essay", "podcast"),
            contrast = 1.04,
            saturation = 0.86,
            liftR = 0.01, liftG = 0.01, liftB = 0.012,
            gammaR = 1.01, gammaG = 0.99, gammaB = 0.98,
            gainR = 1.02, gainG = 1.0, gainB = 0.97,
            blackFloor = 0.06, whiteCeil = 0.94,
            sCurve = 0.20,
        ),
        RemotionLutPresetSpec(
            id = "horror-desat-cold",
            label = "Cold Suspense",
            mood = "Desaturated steel teal-green shadows for tension and news",
            genres = listOf("politics-news", "debate", "investigative"),
            contrast = 1.18,
            saturation = 0.62,
            liftR = -0.035, liftG = 0.012, liftB = 0.03,
            gammaR = 0.92, gammaG = 0.99, gammaB = 1.03,
            gainR = 0.92, gainG = 0.98, gainB = 1.01,
            blackFloor = 0.01, whiteCeil = 0.94,
            sCurve = 0.34,
        ),
        RemotionLutPresetSpec(
            id = "bleach-bypass",
            label = "Bleach Bypass",
            mood = "Gritty high-contrast silver retention with muted saturation",
            genres = listOf("cinematic", "motivation", "politics-news"),
            contrast = 1.28,
            saturation = 0.48,
            liftR = -0.01, liftG = -0.01, liftB = 0.0,
            gammaR = 0.96, gammaG = 0.97, gammaB = 0.98,
            gainR = 1.05, gainG = 1.05, gainB = 1.04,
            blackFloor = 0.015, whiteCeil = 0.98,
            sCurve = 0.45,
        ),
        RemotionLutPresetSpec(
            id = "kodak-portra-400",
            label = "Kodak Portra 400",
            mood = "Airy pastel film stock with flattering warm natural skin tones",
            genres = listOf("podcast", "lifestyle", "calm-aesthetic"),
            contrast = 0.98,
            saturation = 0.96,
            liftR = 0.018, liftG = 0.012, liftB = 0.008,
            gammaR = 1.04, gammaG = 1.02, gammaB = 0.98,
            gainR = 1.03, gainG = 1.01, gainB = 0.96,
            blackFloor = 0.04, whiteCeil = 0.96,
            sCurve = 0.12,
            skinProtect = 0.65,
        ),
        RemotionLutPresetSpec(
            id = "fuji-velvia-vivid",
            label = "Fuji Velvia 50 Vivid",
            mood = "Lush saturated slide film with deep greens and vibrant highlights",
            genres = listOf("travel", "storytelling", "product-promo"),
            contrast = 1.16,
            saturation = 1.26,
            liftR = -0.02, liftG = 0.005, liftB = 0.01,
            gammaR = 0.98, gammaG = 1.02, gammaB = 0.99,
            gainR = 1.06, gainG = 1.04, gainB = 1.02,
            blackFloor = 0.01, whiteCeil = 0.99,
            sCurve = 0.24,
            skinProtect = 0.35,
        ),
        RemotionLutPresetSpec(
            id = "cinestill-800t",
            label = "CineStill 800T Night",
            mood = "Tungsten cyan-blue shadows with warm amber-red night highlights",
            genres = listOf("cinematic", "dark-parallax-25d", "velocity-montage"),
            contrast = 1.14,
            saturation = 1.12,
            liftR = -0.05, liftG = 0.015, liftB = 0.075,
            gammaR = 0.99, gammaG = 1.01, gammaB = 1.04,
            gainR = 1.09, gainG = 0.98, gainB = 0.92,
            blackFloor = 0.015, whiteCeil = 0.97,
            sCurve = 0.26,
            skinProtect = 0.45,
        ),
        RemotionLutPresetSpec(
            id = "arri-log-neutral",
            label = "ARRI Clean Rec.709",
            mood = "Balanced cinema neutral transform with smooth highlight roll-off",
            genres = listOf("cinematic", "education", "podcast"),
            contrast = 1.05,
            saturation = 1.0,
            liftR = -0.005, liftG = 0.0, liftB = 0.005,
            gammaR = 1.01, gammaG = 1.01, gammaB = 1.0,
            gainR = 1.01, gainG = 1.01, gainB = 1.0,
            blackFloor = 0.015, whiteCeil = 0.975,
            sCurve = 0.22,
        ),
        RemotionLutPresetSpec(
            id = "fuji-acros-bw",
            label = "Fuji Acros 100 B&W",
            mood = "Refined monochrome film grain curve with deep rich blacks",
            genres = listOf("cinematic", "editorial-poster-cutout", "motivation"),
            contrast = 1.22,
            saturation = 0.0,
            liftR = -0.015, liftG = -0.015, liftB = -0.015,
            gammaR = 0.97, gammaG = 0.97, gammaB = 0.97,
            gainR = 1.04, gainG = 1.04, gainB = 1.04,
            blackFloor = 0.01, whiteCeil = 0.97,
            sCurve = 0.36,
            monochrome = true,
        ),
        RemotionLutPresetSpec(
            id = "wes-pastel",
            label = "Pastel Editorial",
            mood = "Airy warm yellow-pastel highlights with soft matte shadows",
            genres = listOf("paper-collage", "storytelling", "calm-aesthetic"),
            contrast = 0.92,
            saturation = 0.94,
            liftR = 0.03, liftG = 0.028, liftB = 0.018,
            gammaR = 1.05, gammaG = 1.04, gammaB = 0.97,
            gainR = 1.04, gainG = 1.02, gainB = 0.94,
            blackFloor = 0.06, whiteCeil = 0.95,
            sCurve = 0.08,
        ),
        RemotionLutPresetSpec(
            id = "cross-process-y2k",
            label = "Cross Process Y2K",
            mood = "Retro shifted teal shadows and punchy yellow-magenta highlights",
            genres = listOf("meme", "velocity-montage", "paper-collage"),
            contrast = 1.18,
            saturation = 1.18,
            liftR = -0.04, liftG = 0.035, liftB = 0.04,
            gammaR = 1.05, gammaG = 0.98, gammaB = 0.94,
            gainR = 1.08, gainG = 1.02, gainB = 0.86,
            blackFloor = 0.02, whiteCeil = 0.98,
            sCurve = 0.32,
        ),
        RemotionLutPresetSpec(
            id = "cafe-cream-warm",
            label = "Cafe Cream Warm",
            mood = "Cozy lifted shadows and warm espresso-amber midtones",
            genres = listOf("calm-aesthetic", "podcast", "lifestyle"),
            contrast = 0.96,
            saturation = 0.88,
            liftR = 0.028, liftG = 0.02, liftB = 0.005,
            gammaR = 1.04, gammaG = 1.02, gammaB = 0.95,
            gainR = 1.04, gainG = 1.01, gainB = 0.92,
            blackFloor = 0.055, whiteCeil = 0.945,
            sCurve = 0.14,
        ),
        RemotionLutPresetSpec(
            id = "matrix-green-tech",
            label = "Tech Green Grade",
            mood = "Cool phosphor-emerald shadows with crisp cybernetic contrast",
            genres = listOf("dark-saas-motion", "explainer-tech", "screencast-demo"),
            contrast = 1.18,
            saturation = 0.78,
            liftR = -0.04, liftG = 0.03, liftB = -0.01,
            gammaR = 0.92, gammaG = 1.06, gammaB = 0.94,
            gainR = 0.94, gainG = 1.07, gainB = 0.96,
            blackFloor = 0.01, whiteCeil = 0.96,
            sCurve = 0.30,
        ),
        RemotionLutPresetSpec(
            id = "rose-gold-glam",
            label = "Rose Gold Glam",
            mood = "Warm peach-rose highlights and luminous smooth skin contrast",
            genres = listOf("product-promo", "lifestyle", "motivation"),
            contrast = 1.04,
            saturation = 1.06,
            liftR = 0.02, liftG = 0.005, liftB = 0.012,
            gammaR = 1.05, gammaG = 1.0, gammaB = 0.98,
            gainR = 1.08, gainG = 0.99, gainB = 0.96,
            blackFloor = 0.025, whiteCeil = 0.975,
            sCurve = 0.16,
        ),
        RemotionLutPresetSpec(
            id = "arctic-blue-crisp",
            label = "Arctic Blue Crisp",
            mood = "Glacial crisp whites and airy cool blue shadows for tech & travel",
            genres = listOf("explainer-tech", "screencast-demo", "product-promo"),
            contrast = 1.08,
            saturation = 0.96,
            liftR = -0.025, liftG = 0.005, liftB = 0.04,
            gammaR = 0.96, gammaG = 1.0, gammaB = 1.04,
            gainR = 0.96, gainG = 1.01, gainB = 1.06,
            blackFloor = 0.01, whiteCeil = 0.99,
            sCurve = 0.18,
        ),
        RemotionLutPresetSpec(
            id = "sunset-magenta-film",
            label = "Sunset Magenta Film",
            mood = "Deep plum shadows paired with warm coral-magenta sky highlights",
            genres = listOf("velocity-montage", "storytelling", "product-promo"),
            contrast = 1.12,
            saturation = 1.16,
            liftR = 0.015, liftG = -0.025, liftB = 0.035,
            gammaR = 1.04, gammaG = 0.97, gammaB = 1.02,
            gainR = 1.09, gainG = 0.96, gainB = 1.03,
            blackFloor = 0.02, whiteCeil = 0.98,
            sCurve = 0.24,
        ),
    )

    val SUPPORTED_LUT_IDS: List<String> = PRESETS.map { it.id }

    val SUPPORTED_VIDEO_FILTER_PRESETS: List<String> = listOf(
        "none",
        "bw-dramatic",
        "sepia-vintage",
        "high-contrast-news",
        "rgb-split",
        "film-grain",
        "vhs-retro",
        "crisp-sharpen",
        "duotone-cobalt",
        "duotone-crimson",
        "dreamy-soft",
        "vignette-heavy",
        "cool-slate-news",
        "warm-halation",
        "posterize-pop",
        "night-vision",
        "negative-invert",
        "mirror-h",
        "scanline-crt",
        "comic-edge",
        "high-clarity-pop",
    )

    val SUPPORTED_LOOK_PRESETS: List<String> = listOf(
        "none",
        "teal-orange-subtle",
        "clean-editorial-warm",
        "crisp-tech-cool",
        "film-matte",
        "golden-hour-glow",
        "moody-emerald",
        "warm-sepia-matte",
        "high-fashion-bw",
        "tokyo-neon",
        "nordic-cold",
        "sunset-magenta",
        "indie-amber",
        "desert-ochre",
        "velvet-noir",
        "broadcast-neutral",
        "cafe-latte",
    )

    val SUPPORTED_AUDIO_FX_PRESETS: List<String> = listOf(
        "none",
        "radio-eq",
        "dramatic-echo",
        "podcast-warm",
        "deep-voice",
        "chipmunk",
        "megaphone",
        "hall-reverb",
        "underwater-muffled",
        "telephone-old",
        "stadium-pa",
        "vinyl-lofi",
        "studio-broadcast",
        "bass-boost",
        "de-mud-voice",
        "robot-flanger",
        "whisper-soft",
    )

    fun findPreset(rawId: String?): RemotionLutPresetSpec? {
        val clean = normalizeLutId(rawId) ?: return null
        return PRESETS.firstOrNull { it.id == clean }
    }

    fun normalizeLutId(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        val stripped = when {
            trimmed.startsWith(BUILTIN_PREFIX) -> trimmed.removePrefix(BUILTIN_PREFIX)
            trimmed.startsWith("public/luts/") && trimmed.endsWith(".cube") ->
                trimmed.removePrefix("public/luts/").removeSuffix(".cube")
            trimmed.startsWith("luts/") && trimmed.endsWith(".cube") ->
                trimmed.removePrefix("luts/").removeSuffix(".cube")
            else -> trimmed
        }.trim()
        return stripped.takeIf { id -> PRESETS.any { it.id == id } }
    }

    fun toParamsJson(preset: RemotionLutPresetSpec): String {
        return org.json.JSONObject()
            .put("id", preset.id)
            .put("label", preset.label)
            .put("contrast", preset.contrast)
            .put("saturation", preset.saturation)
            .put("lift", org.json.JSONArray(listOf(preset.liftR, preset.liftG, preset.liftB)))
            .put("gamma", org.json.JSONArray(listOf(preset.gammaR, preset.gammaG, preset.gammaB)))
            .put("gain", org.json.JSONArray(listOf(preset.gainR, preset.gainG, preset.gainB)))
            .put("blackFloor", preset.blackFloor)
            .put("whiteCeil", preset.whiteCeil)
            .put("sCurve", preset.sCurve)
            .put("monochrome", preset.monochrome)
            .put("skinProtect", preset.skinProtect)
            .toString()
    }

    private fun clamp01(v: Double): Double = v.coerceIn(0.0, 1.0)

    private fun applySCurve(x: Double, strength: Double): Double {
        if (strength <= 0.0) return x
        val s = x * x * (3.0 - 2.0 * x)
        return x * (1.0 - strength) + s * strength
    }

    fun gradeRgb(
        rIn: Double,
        gIn: Double,
        bIn: Double,
        preset: RemotionLutPresetSpec,
        intensity: Double = 1.0,
    ): Triple<Double, Double, Double> {
        val mix = intensity.coerceIn(0.0, 1.0)
        var r = clamp01(rIn)
        var g = clamp01(gIn)
        var b = clamp01(bIn)

        // Contrast around 0.5 pivot
        r = (r - 0.5) * preset.contrast + 0.5
        g = (g - 0.5) * preset.contrast + 0.5
        b = (b - 0.5) * preset.contrast + 0.5

        // Lift / Gamma / Gain
        r = clamp01(r + preset.liftR)
        g = clamp01(g + preset.liftG)
        b = clamp01(b + preset.liftB)

        r = r.pow(1.0 / preset.gammaR.coerceIn(0.2, 4.0)) * preset.gainR
        g = g.pow(1.0 / preset.gammaG.coerceIn(0.2, 4.0)) * preset.gainG
        b = b.pow(1.0 / preset.gammaB.coerceIn(0.2, 4.0)) * preset.gainB

        r = clamp01(r)
        g = clamp01(g)
        b = clamp01(b)

        // S-curve contrast shaping
        r = applySCurve(r, preset.sCurve)
        g = applySCurve(g, preset.sCurve)
        b = applySCurve(b, preset.sCurve)

        // Saturation / Monochrome
        val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
        val sat = if (preset.monochrome) 0.0 else preset.saturation
        r = luma + (r - luma) * sat
        g = luma + (g - luma) * sat
        b = luma + (b - luma) * sat

        // Floor / ceiling matte range
        val span = (preset.whiteCeil - preset.blackFloor).coerceAtLeast(0.1)
        r = clamp01(preset.blackFloor + clamp01(r) * span)
        g = clamp01(preset.blackFloor + clamp01(g) * span)
        b = clamp01(preset.blackFloor + clamp01(b) * span)

        // HSL Secondary skin-tone protection: preserve natural peach/amber skin hues
        // during strong cinematic teal-orange / cool / cross-process grades.
        if (!preset.monochrome && preset.skinProtect > 0.01) {
            val mask = computeSkinToneMask(rIn, gIn, bIn) * preset.skinProtect.coerceIn(0.0, 1.0) * 0.65
            if (mask > 0.001) {
                r = r * (1.0 - mask) + rIn * mask
                g = g * (1.0 - mask) + gIn * mask
                b = b * (1.0 - mask) + bIn * mask
            }
        }

        // Blend with original by intensity
        return Triple(
            clamp01(rIn * (1.0 - mix) + r * mix),
            clamp01(gIn * (1.0 - mix) + g * mix),
            clamp01(bIn * (1.0 - mix) + b * mix),
        )
    }

    /**
     * Smooth HSL Secondary mask targeting natural human skin-tone hues (~8°–52°)
     * with moderate saturation and mid-luminance so skin never turns neon orange or green.
     */
    internal fun computeSkinToneMask(r: Double, g: Double, b: Double): Double {
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val delta = mx - mn
        if (delta < 0.04) return 0.0
        val l = 0.5 * (mx + mn)
        val sat = if (l > 0.5) delta / (2.0 - mx - mn).coerceAtLeast(1e-6) else delta / (mx + mn).coerceAtLeast(1e-6)
        var hue = when (mx) {
            r -> ((g - b) / delta) % 6.0
            g -> ((b - r) / delta) + 2.0
            else -> ((r - g) / delta) + 4.0
        } * 60.0
        if (hue < 0.0) hue += 360.0
        val hueDist = kotlin.math.abs(hue - 28.0)
        if (hueDist > 26.0) return 0.0
        val hueWeight = (1.0 - hueDist / 26.0).coerceIn(0.0, 1.0)
        val satWeight = (1.0 - kotlin.math.abs(sat - 0.36) / 0.36).coerceIn(0.0, 1.0)
        val lumaWeight = (1.0 - kotlin.math.abs(l - 0.56) / 0.42).coerceIn(0.0, 1.0)
        return hueWeight * hueWeight * satWeight * lumaWeight
    }

    fun generateCubeContent(
        preset: RemotionLutPresetSpec,
        size: Int = DEFAULT_CUBE_SIZE,
        intensity: Double = 1.0,
    ): String {
        val safeSize = size.coerceIn(5, 33)
        val sb = StringBuilder(safeSize * safeSize * safeSize * 28 + 128)
        sb.append("TITLE \"").append(preset.label).append("\"\n")
        sb.append("LUT_3D_SIZE ").append(safeSize).append('\n')
        sb.append("DOMAIN_MIN 0.0 0.0 0.0\n")
        sb.append("DOMAIN_MAX 1.0 1.0 1.0\n")
        val denom = (safeSize - 1).toDouble()
        for (bi in 0 until safeSize) {
            val bIn = bi / denom
            for (gi in 0 until safeSize) {
                val gIn = gi / denom
                for (ri in 0 until safeSize) {
                    val rIn = ri / denom
                    val (r, g, b) = gradeRgb(rIn, gIn, bIn, preset, intensity)
                    sb.append(String.format(Locale.US, "%.6f %.6f %.6f\n", r, g, b))
                }
            }
        }
        return sb.toString()
    }
}
