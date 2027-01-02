package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.WorkspaceFile
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max

data class EditorialAuditReport(
    val clipCount: Int,
    val score: Int,
    val advisories: List<String>,
    val checksRun: List<String>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("clipCount", clipCount)
        .put("score", score)
        .put("advisoryCount", advisories.size)
        .put("advisories", JSONArray(advisories))
        .put("checksRun", JSONArray(checksRun))
}

/**
 * Deterministic, non-blocking anti-stagnation editorial guard for Mode Reanimate EDLs.
 * Surfaces craft advisories (long flat spans, repetitive transitions/SFX/titles,
 * unsynced multi-speaker masks, or unpolished long clips) without blocking builds.
 */
object ReanimateEditorialGuard {

    private const val MIN_CLIP_DURATION_FOR_PACING_SEC = 12.0
    private const val FLAT_SPAN_THRESHOLD_SEC = 22.0
    private const val FLAT_SPAN_MEME_SEC = 18.0
    private const val FLAT_SPAN_PODCAST_SEC = 28.0
    private const val FLAT_SPAN_CINEMATIC_SEC = 38.0
    private const val LOW_VARIATION_MIN_DURATION_SEC = 20.0
    private const val LOW_VARIATION_CINEMATIC_MIN_DURATION_SEC = 30.0
    private const val REPEAT_RUN_THRESHOLD = 3

    internal fun flatSpanThresholdForGenre(genre: String?): Double =
        when (genre?.trim()?.lowercase(Locale.US)) {
            "meme" -> FLAT_SPAN_MEME_SEC
            "podcast" -> FLAT_SPAN_PODCAST_SEC
            "cinematic" -> FLAT_SPAN_CINEMATIC_SEC
            "education" -> FLAT_SPAN_THRESHOLD_SEC
            else -> FLAT_SPAN_THRESHOLD_SEC
        }

    val VALID_CUTAWAY_KINDS: Set<String> = setOf(
        "steps",
        "stat",
        "compare",
        "quote",
        "bar-chart",
        "visual-metaphor",
        "ui-mockup",
        "custom",
    )

    private val CLIPS_PROP_RX = Regex("""(?:"clips"|'clips'|\bclips)\s*:\s*\[""")
    private val DEFAULT_EDL_WORD_RX = Regex("""\bDEFAULT_EDL\b""")
    private val GENRE_PROP_RX = Regex("""(?:^|[{,\n\r])\s*(?:["']?genreProfile["']?)\s*:\s*["']([^"']+)["']""")
    private val FIELD_STR_RX_CACHE = mutableMapOf<String, Regex>()
    private val FIELD_NUM_RX_CACHE = mutableMapOf<String, Regex>()
    private val ARRAY_PROP_RX_CACHE = mutableMapOf<String, Regex>()

    private fun fieldStringRegex(field: String): Regex =
        FIELD_STR_RX_CACHE.getOrPut(field) {
            Regex("""(?:["']?$field["']?)\s*:\s*["']([^"']+)["']""")
        }

    private fun fieldNumberRegex(field: String): Regex =
        FIELD_NUM_RX_CACHE.getOrPut(field) {
            Regex("""(?:["']?$field["']?)\s*:\s*(-?\d+(?:\.\d+)?)""")
        }

    private fun arrayPropRegex(field: String): Regex =
        ARRAY_PROP_RX_CACHE.getOrPut(field) {
            Regex("""(?:["']?$field["']?)\s*:\s*\[""")
        }

    fun auditWorkspace(files: Map<String, WorkspaceFile>): EditorialAuditReport {
        val edlContent = files["src/remotion/edl.ts"]?.content
            ?: files.entries.firstOrNull { it.key.endsWith("/src/remotion/edl.ts") }?.value?.content
            ?: return EditorialAuditReport(
                clipCount = 0,
                score = 100,
                advisories = emptyList(),
                checksRun = emptyList(),
            )
        val clipCompositorContent = files["src/remotion/ClipCompositor.tsx"]?.content
            ?: files.entries.firstOrNull { it.key.endsWith("/src/remotion/ClipCompositor.tsx") }?.value?.content
            ?: ""
        return auditEdl(edlContent, clipCompositorContent)
    }

    fun auditEdl(
        edlContent: String,
        clipCompositorContent: String = "",
    ): EditorialAuditReport {
        if (edlContent.isBlank()) {
            return EditorialAuditReport(0, 100, emptyList(), emptyList())
        }
        val checksRun = mutableListOf(
            "flat_span",
            "repeated_transitions",
            "repeated_sfx",
            "repeated_titles",
            "unsynced_grid_mask",
            "low_finishing_variation",
            "strict_color_budget",
        )
        val advisories = mutableListOf<String>()
        var deductions = 0

        val cleanedEdl = stripComments(edlContent)
        val clipBlocks = extractClipBlocks(cleanedEdl)

        if (clipBlocks.isEmpty()) {
            // Legacy/minimal EDL without clips array: still run mask check safely
            if (hasUnsyncedGridMask(cleanedEdl, clipCompositorContent)) {
                advisories.add(
                    "EDL memakai foregroundMaskPath bersama layout grid-2/grid-3, tetapi ClipCompositor.tsx belum menyinkronkan mask dengan renderMaskTile.",
                )
                deductions += 20
            }
            return EditorialAuditReport(
                clipCount = 0,
                score = (100 - deductions).coerceIn(0, 100),
                advisories = advisories,
                checksRun = checksRun,
            )
        }

        val docOutsideClips = extractDefaultEdlOutsideClips(cleanedEdl)
        val hasDocSurfaceTheme = docOutsideClips != null &&
            fieldStringRegex("surfaceTheme").containsMatchIn(docOutsideClips)
        val docLevelGenre = docOutsideClips?.let {
            extractTopLevelStringProperty(it, "genreProfile")
        }?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }

        clipBlocks.forEachIndexed { idx, block ->
            val clipId = fieldStringRegex("id").find(block)?.groupValues?.getOrNull(1)
                ?.takeIf { it.isNotBlank() } ?: "clip_${idx + 1}"
            val clipGenre = extractTopLevelStringProperty(block, "genreProfile")
                ?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
                ?: docLevelGenre
            val flatSpanThreshold = flatSpanThresholdForGenre(clipGenre)
            val lowVariationMinDur = if (clipGenre == "cinematic") {
                LOW_VARIATION_CINEMATIC_MIN_DURATION_SEC
            } else {
                LOW_VARIATION_MIN_DURATION_SEC
            }
            val durationSec = estimateClipDurationSec(block)
            val beatTimes = collectBeatTimestamps(block)

            // 1. Genre-aware long flat span check (respects deliberate stillness on cinematic/podcast)
            if (durationSec >= flatSpanThreshold) {
                val maxGap = computeMaxGapSec(durationSec, beatTimes)
                if (maxGap >= flatSpanThreshold) {
                    val genreLabel = clipGenre ?: "default"
                    advisories.add(
                        "Klip '$clipId' ($genreLabel) memiliki rentang datar ${formatSec(maxGap)} detik tanpa beat visual/kamera/audio (ambang ${flatSpanThreshold.toInt()}s). Tambah cutaway/kinetic title/zoomEvent/videoEffect/SFX hanya bila termotivasi oleh cerita — jika ketenangan/stillness memang disengaja untuk emosi adegan, biarkan tetap tenang.",
                    )
                    deductions += 15
                }
            }

            // 2. Repeated consecutive non-cut segment transitions
            val transitions = extractStringFieldValuesFromArray(block, "segments", "transition")
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotBlank() && it != "cut" }
            findConsecutiveRun(transitions, REPEAT_RUN_THRESHOLD)?.let { (value, count) ->
                advisories.add(
                    "Klip '$clipId' mengulang transisi '$value' sebanyak ${count}× berturut-turut. Variasikan dengan cut/wipe/slide/whip-pan-left/iris-circle/split-curtain/flash-white/glitch-slice/zoom-punch/zoom-through agar ritme tidak monoton.",
                )
                deductions += 10
            }

            // 3. Repeated consecutive SFX sources
            val sfxSources = extractStringFieldValuesFromArray(block, "sfxEvents", "src")
                .map { it.trim() }
                .filter { it.isNotBlank() }
            findConsecutiveRun(sfxSources, REPEAT_RUN_THRESHOLD)?.let { (value, count) ->
                advisories.add(
                    "Klip '$clipId' memakai SFX '$value' sebanyak ${count}× berturut-turut. Campurkan variasi SFX agar desain suara tetap hidup.",
                )
                deductions += 10
            }

            // 4. Repeated consecutive kineticTitles layouts
            val titleLayouts = extractStringFieldValuesFromArray(block, "kineticTitles", "layout")
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotBlank() }
            findConsecutiveRun(titleLayouts, REPEAT_RUN_THRESHOLD)?.let { (value, count) ->
                advisories.add(
                    "Klip '$clipId' mengulang layout kineticTitles '$value' sebanyak ${count}× berturut-turut. Variasikan antara lower-third, hero-stat, slam, split, chapter, atau depth-poster.",
                )
                deductions += 10
            }

            // 6. Low variation on long clip (genre-aware threshold; allows contemplative cinematic cuts)
            if (durationSec >= lowVariationMinDur) {
                val hasLookOrGrade = fieldStringRegex("lookPreset").containsMatchIn(block) ||
                    block.contains("colorGrade") ||
                    fieldStringRegex("surfaceTheme").containsMatchIn(block) ||
                    hasDocSurfaceTheme
                if (!hasLookOrGrade && beatTimes.isEmpty()) {
                    val genreLabel = clipGenre ?: "default"
                    advisories.add(
                        "Klip '$clipId' ($genreLabel) berdurasi ${formatSec(durationSec)} detik tanpa surfaceTheme, lookPreset/colorGrade, maupun beat editorial. Tambahkan polish visual agar tidak terasa mentah (tetap utamakan stillness bila adegan emosional).",
                    )
                    deductions += 15
                }
            }
        }

        // 5. Unsynced multi-speaker foreground mask check (comment-free)
        if (hasUnsyncedGridMask(cleanedEdl, clipCompositorContent)) {
            advisories.add(
                "EDL memakai foregroundMaskPath bersama layout grid-2/grid-3, tetapi ClipCompositor.tsx belum menyinkronkan mask dengan renderMaskTile.",
            )
            deductions += 20
        }

        // 7. Strict 2-stop high-contrast gradient budget check (flags 3+ stop / muddy dark-to-dark gradients)
        val gradientIssues = auditGradientStrings(cleanedEdl)
        if (gradientIssues.isNotEmpty()) {
            gradientIssues.take(3).forEach { msg ->
                advisories.add(msg)
            }
            deductions += (gradientIssues.size * 5).coerceAtMost(15)
        }

        // Guard against noisy pacing false positives on a single very short clip with no grid/gradient issues
        val maxDur = clipBlocks.maxOfOrNull { estimateClipDurationSec(it) } ?: 0.0
        if (clipBlocks.size == 1 && maxDur > 0.0 && maxDur < MIN_CLIP_DURATION_FOR_PACING_SEC &&
            !hasUnsyncedGridMask(cleanedEdl, clipCompositorContent) &&
            gradientIssues.isEmpty()
        ) {
            return EditorialAuditReport(
                clipCount = clipBlocks.size,
                score = 100,
                advisories = emptyList(),
                checksRun = checksRun,
            )
        }

        return EditorialAuditReport(
            clipCount = clipBlocks.size,
            score = (100 - deductions).coerceIn(0, 100),
            advisories = advisories,
            checksRun = checksRun,
        )
    }

    private fun hasUnsyncedGridMask(edlContent: String, clipCompositorContent: String): Boolean {
        if (clipCompositorContent.isBlank()) return false
        val hasMask = edlContent.contains("foregroundMaskPath")
        val hasGrid = edlContent.contains("grid-2") || edlContent.contains("grid-3")
        return hasMask && hasGrid && !clipCompositorContent.contains("renderMaskTile")
    }

    private fun extractClipBlocks(edlContent: String): List<String> {
        val anchor = findDefaultEdlClipsArrayStart(edlContent) ?: return emptyList()
        val arrayBody = extractBalancedContent(edlContent, anchor, '[', ']') ?: return emptyList()
        return extractTopLevelObjects(arrayBody)
    }

    private fun findDefaultEdlClipsArrayStart(src: String): Int? {
        val defaultIdx = DEFAULT_EDL_WORD_RX.find(src)?.range?.first ?: 0
        val match = CLIPS_PROP_RX.find(src, defaultIdx) ?: CLIPS_PROP_RX.find(src) ?: return null
        val bracketIdx = src.indexOf('[', match.range.first)
        return if (bracketIdx >= 0) bracketIdx else null
    }

    /**
     * Returns `DEFAULT_EDL` body text outside its `clips: [...]` array from comment-stripped
     * source, so commented examples or sibling clip fields never leak across clips.
     */
    private fun extractDefaultEdlOutsideClips(cleaned: String): String? {
        val defaultMatch = DEFAULT_EDL_WORD_RX.find(cleaned)
        val searchFrom = defaultMatch?.range?.first ?: 0
        val clipsMatch = CLIPS_PROP_RX.find(cleaned, searchFrom) ?: CLIPS_PROP_RX.find(cleaned) ?: return null
        val anchor = cleaned.indexOf('[', clipsMatch.range.first).takeIf { it >= 0 } ?: return null
        val arrayBody = extractBalancedContent(cleaned, anchor, '[', ']') ?: return null
        val closeIdx = (anchor + arrayBody.length + 2).coerceAtMost(cleaned.length)
        val docScopeStart = if (defaultMatch != null) {
            val eqIdx = cleaned.indexOf('=', defaultMatch.range.last).takeIf { it in 0 until anchor }
                ?: defaultMatch.range.first
            cleaned.indexOf('{', eqIdx).takeIf { it in 0 until anchor } ?: 0
        } else {
            0
        }
        val docScopeEnd = if (defaultMatch != null && docScopeStart >= defaultMatch.range.first && cleaned[docScopeStart] == '{') {
            val docBody = extractBalancedContent(cleaned, docScopeStart, '{', '}')
            if (docBody != null) {
                (docScopeStart + docBody.length + 2).coerceAtMost(cleaned.length)
            } else {
                cleaned.length
            }
        } else {
            cleaned.length
        }
        return buildString {
            if (docScopeStart < anchor) {
                append(cleaned, docScopeStart, anchor)
            }
            if (closeIdx < docScopeEnd) {
                append(cleaned, closeIdx, docScopeEnd)
            }
        }
    }

    /**
     * Extracts a direct string property value at object depth 1 (ignoring nested objects,
     * arrays, and string literals) from a comment-stripped JS/TS object snippet.
     */
    private fun extractTopLevelStringProperty(objSrc: String, key: String): String? {
        val trimmed = objSrc.trim()
        val body = if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            extractBalancedContent(trimmed, 0, '{', '}') ?: return null
        } else {
            trimmed
        }
        var depth = 0
        var i = 0
        var quote: Char? = null
        val topLevel = StringBuilder(body.length)
        while (i < body.length) {
            val c = body[i]
            if (quote != null) {
                if (depth == 0) topLevel.append(c)
                if (c == '\\' && i + 1 < body.length) {
                    if (depth == 0) topLevel.append(body[i + 1])
                    i += 2
                    continue
                }
                if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            when (c) {
                '"', '\'', '`' -> {
                    quote = c
                    if (depth == 0) topLevel.append(c)
                }
                '{', '[' -> {
                    depth++
                    if (depth == 1) topLevel.append(' ')
                }
                '}', ']' -> {
                    if (depth > 0) depth--
                }
                else -> if (depth == 0) topLevel.append(c)
            }
            i++
        }
        val rx = if (key == "genreProfile") GENRE_PROP_RX else fieldStringRegex(key)
        return rx.find(topLevel.toString())?.groupValues?.getOrNull(1)
    }

    private fun stripComments(src: String): String {
        val sb = StringBuilder(src.length)
        var i = 0
        var quote: Char? = null
        while (i < src.length) {
            val c = src[i]
            if (quote != null) {
                sb.append(c)
                if (c == '\\' && i + 1 < src.length) {
                    sb.append(src[i + 1])
                    i += 2
                    continue
                }
                if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            if (c == '/' && i + 1 < src.length) {
                if (src[i + 1] == '/') {
                    val nl = src.indexOf('\n', i + 2)
                    if (nl < 0) break
                    sb.append('\n')
                    i = nl + 1
                    continue
                }
                if (src[i + 1] == '*') {
                    val end = src.indexOf("*/", i + 2)
                    if (end < 0) break
                    sb.append(' ')
                    i = end + 2
                    continue
                }
            }
            if (c == '"' || c == '\'' || c == '`') {
                quote = c
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun extractArrayBody(block: String, arrayField: String): String? {
        val m = arrayPropRegex(arrayField).find(block) ?: return null
        val bracketIdx = block.indexOf('[', m.range.first)
        if (bracketIdx < 0) return null
        return extractBalancedContent(block, bracketIdx, '[', ']')
    }

    private fun extractStringFieldValuesFromArray(
        block: String,
        arrayField: String,
        itemField: String,
    ): List<String> {
        val body = extractArrayBody(block, arrayField) ?: return emptyList()
        val objects = extractTopLevelObjects(body)
        val rx = fieldStringRegex(itemField)
        return objects.mapNotNull { obj -> rx.find(obj)?.groupValues?.getOrNull(1) }
    }

    private fun estimateClipDurationSec(clipBlock: String): Double {
        val segsBody = extractArrayBody(clipBlock, "segments")
        if (segsBody != null) {
            val segObjs = extractTopLevelObjects(segsBody)
            var total = 0.0
            for (seg in segObjs) {
                val rate = fieldNumberRegex("playbackRate").find(seg)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    ?.takeIf { it > 0.05 } ?: 1.0
                val segDuration = fieldNumberRegex("durationSec").find(seg)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (segDuration != null && segDuration > 0.0) {
                    total += segDuration / rate
                    continue
                }
                val start = fieldNumberRegex("startSec").find(seg)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                val end = fieldNumberRegex("endSec").find(seg)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                if (end > start) {
                    total += (end - start) / rate
                }
            }
            if (total > 0.0 || segObjs.isNotEmpty()) return total
        }
        return fieldNumberRegex("durationSec").find(clipBlock)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
    }

    private fun collectBeatTimestamps(clipBlock: String): List<Double> {
        val times = mutableListOf<Double>()
        val arrayFields = listOf(
            "videoEffects",
            "zoomEvents",
            "kineticTitles",
            "cutaways",
            "sfxEvents",
            "callouts",
            "beatEffects",
            "annotations",
            "stickers",
        )
        val fromRx = fieldNumberRegex("fromSec")
        val startRx = fieldNumberRegex("startSec")
        val timeRx = fieldNumberRegex("timeSec")
        val atRx = fieldNumberRegex("atSec")
        val frameRx = fieldNumberRegex("atFrame")
        for (field in arrayFields) {
            val body = extractArrayBody(clipBlock, field) ?: continue
            for (obj in extractTopLevelObjects(body)) {
                val t = fromRx.find(obj)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    ?: startRx.find(obj)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    ?: timeRx.find(obj)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    ?: atRx.find(obj)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    ?: frameRx.find(obj)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { it / 30.0 }
                if (t != null && t.isFinite() && t >= 0.0) {
                    times.add(t)
                }
            }
        }
        // Optional beatMarkersSec number array
        val markersBody = extractArrayBody(clipBlock, "beatMarkersSec")
        if (markersBody != null) {
            Regex("""\d+(?:\.\d+)?""").findAll(markersBody).forEach { m ->
                m.value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { times.add(it) }
            }
        }
        return times.sorted()
    }

    private fun computeMaxGapSec(durationSec: Double, sortedBeats: List<Double>): Double {
        if (sortedBeats.isEmpty()) return durationSec
        var maxGap = sortedBeats.first()
        for (i in 1 until sortedBeats.size) {
            val gap = sortedBeats[i] - sortedBeats[i - 1]
            if (gap > maxGap) maxGap = gap
        }
        val tail = max(0.0, durationSec - sortedBeats.last())
        if (tail > maxGap) maxGap = tail
        return maxGap
    }

    private fun findConsecutiveRun(items: List<String>, minCount: Int): Pair<String, Int>? {
        if (items.size < minCount) return null
        var cur = items[0]
        var count = 1
        for (i in 1 until items.size) {
            if (items[i] == cur) {
                count++
                if (count >= minCount) {
                    return cur to count
                }
            } else {
                cur = items[i]
                count = 1
            }
        }
        return null
    }

    private fun extractBalancedContent(
        src: String,
        openIdx: Int,
        openChar: Char,
        closeChar: Char,
    ): String? {
        if (openIdx < 0 || openIdx >= src.length || src[openIdx] != openChar) return null
        var depth = 0
        var i = openIdx
        var quote: Char? = null
        while (i < src.length) {
            val c = src[i]
            if (quote != null) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            if (c == '/' && i + 1 < src.length) {
                if (src[i + 1] == '/') {
                    val nl = src.indexOf('\n', i + 2)
                    i = if (nl < 0) src.length else nl + 1
                    continue
                }
                if (src[i + 1] == '*') {
                    val end = src.indexOf("*/", i + 2)
                    i = if (end < 0) src.length else end + 2
                    continue
                }
            }
            if (c == '"' || c == '\'' || c == '`') {
                quote = c
                i++
                continue
            }
            if (c == openChar) {
                depth++
            } else if (c == closeChar) {
                depth--
                if (depth == 0) {
                    return src.substring(openIdx + 1, i)
                }
            }
            i++
        }
        return null
    }

    private fun extractTopLevelObjects(arrayBody: String): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        var depth = 0
        var objStart = -1
        var quote: Char? = null
        while (i < arrayBody.length) {
            val c = arrayBody[i]
            if (quote != null) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            if (c == '/' && i + 1 < arrayBody.length) {
                if (arrayBody[i + 1] == '/') {
                    val nl = arrayBody.indexOf('\n', i + 2)
                    i = if (nl < 0) arrayBody.length else nl + 1
                    continue
                }
                if (arrayBody[i + 1] == '*') {
                    val end = arrayBody.indexOf("*/", i + 2)
                    i = if (end < 0) arrayBody.length else end + 2
                    continue
                }
            }
            if (c == '"' || c == '\'' || c == '`') {
                quote = c
                i++
                continue
            }
            if (c == '{') {
                if (depth == 0) objStart = i
                depth++
            } else if (c == '}') {
                depth--
                if (depth == 0 && objStart >= 0) {
                    result.add(arrayBody.substring(objStart, i + 1))
                    objStart = -1
                }
            }
            i++
        }
        return result
    }

    private val GRADIENT_START_RX = Regex("""(?:linear|radial)-gradient\(""", RegexOption.IGNORE_CASE)
    private val COLOR_STOP_RX = Regex(
        """#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})\b|rgba?\(\s*([0-9]{1,3})\s*,\s*([0-9]{1,3})\s*,\s*([0-9]{1,3})(?:\s*,\s*[0-9.]+)?\s*\)""",
        RegexOption.IGNORE_CASE,
    )

    private fun extractGradientBodies(source: String): List<String> {
        val bodies = mutableListOf<String>()
        for (match in GRADIENT_START_RX.findAll(source)) {
            val openEnd = match.range.last + 1
            var depth = 1
            var i = openEnd
            while (i < source.length && depth > 0) {
                when (source[i]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                i++
            }
            if (depth == 0) {
                bodies.add(source.substring(openEnd, i - 1))
            }
        }
        return bodies
    }

    private fun stopToNormalizedHex(match: MatchResult): String {
        val raw = match.value.lowercase(Locale.US)
        if (raw.startsWith("#")) return raw
        val r = match.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: 0
        val g = match.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: 0
        val b = match.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: 0
        return String.format(Locale.US, "#%02x%02x%02x", r, g, b)
    }

    internal fun auditGradientStrings(source: String): List<String> {
        val issues = mutableListOf<String>()
        for (body in extractGradientBodies(source)) {
            val stopMatches = COLOR_STOP_RX.findAll(body).toList()
            val stops = stopMatches.map(::stopToNormalizedHex)
            val labels = stopMatches.map { it.value.lowercase(Locale.US) }
            if (stops.size >= 3) {
                issues.add(
                    "Gradient memakai ${stops.size} stop warna (${labels.take(4).joinToString(" -> ")}). Patuhi batas maksimal 2 stop kontras tinggi (tanpa gradasi pelangi 3+ warna).",
                )
            } else if (stops.size == 2) {
                val l1 = hexRelativeLuminance(stops[0])
                val l2 = hexRelativeLuminance(stops[1])
                val contrast = (max(l1, l2) + 0.05) / (kotlin.math.min(l1, l2) + 0.05)
                val delta = kotlin.math.abs(l1 - l2)
                if (contrast < 3.0 && delta < 0.22) {
                    issues.add(
                        "Gradient '${labels[0]} -> ${labels[1]}' berkontras rendah (${String.format(Locale.US, "%.2f", contrast)}:1). Hindari gradasi gelap-ke-gelap/kusam; pakai warna solid atau 2 stop kontras tinggi.",
                    )
                }
            }
        }
        return issues
    }

    private fun hexRelativeLuminance(hex: String): Double {
        val clean = hex.removePrefix("#")
        val full = if (clean.length == 3) {
            "${clean[0]}${clean[0]}${clean[1]}${clean[1]}${clean[2]}${clean[2]}"
        } else {
            clean.padEnd(6, '0').take(6)
        }
        val r = full.substring(0, 2).toInt(16) / 255.0
        val g = full.substring(2, 4).toInt(16) / 255.0
        val b = full.substring(4, 6).toInt(16) / 255.0
        fun lin(c: Double): Double =
            if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }

    private fun formatSec(value: Double): String = String.format(Locale.US, "%.1f", value)
}
