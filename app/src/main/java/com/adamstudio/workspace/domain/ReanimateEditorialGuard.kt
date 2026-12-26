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
    private const val LOW_VARIATION_MIN_DURATION_SEC = 20.0
    private const val REPEAT_RUN_THRESHOLD = 3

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
        )
        val advisories = mutableListOf<String>()
        var deductions = 0

        val clipBlocks = extractClipBlocks(edlContent)

        if (clipBlocks.isEmpty()) {
            // Legacy/minimal EDL without clips array: still run mask check safely
            if (hasUnsyncedGridMask(edlContent, clipCompositorContent)) {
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

        val hasDocSurfaceTheme = fieldStringRegex("surfaceTheme").containsMatchIn(edlContent)

        clipBlocks.forEachIndexed { idx, block ->
            val clipId = fieldStringRegex("id").find(block)?.groupValues?.getOrNull(1)
                ?.takeIf { it.isNotBlank() } ?: "clip_${idx + 1}"
            val durationSec = estimateClipDurationSec(block)
            val beatTimes = collectBeatTimestamps(block)

            // 1. Long flat span check (skip intentional short clips < 12s)
            if (durationSec >= FLAT_SPAN_THRESHOLD_SEC) {
                val maxGap = computeMaxGapSec(durationSec, beatTimes)
                if (maxGap >= FLAT_SPAN_THRESHOLD_SEC) {
                    advisories.add(
                        "Klip '$clipId' memiliki rentang datar ${formatSec(maxGap)} detik tanpa beat visual/kamera/audio (ambang ${FLAT_SPAN_THRESHOLD_SEC.toInt()}s). Pertimbangkan menambah cutaway (steps/stat/compare/quote/bar-chart/visual-metaphor/ui-mockup), kinetic title, zoomEvent, videoEffect, atau SFX.",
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

            // 6. Low variation on long clip (no surfaceTheme, no look/colorGrade, zero beats)
            if (durationSec >= LOW_VARIATION_MIN_DURATION_SEC) {
                val hasLookOrGrade = fieldStringRegex("lookPreset").containsMatchIn(block) ||
                    block.contains("colorGrade") ||
                    fieldStringRegex("surfaceTheme").containsMatchIn(block) ||
                    hasDocSurfaceTheme
                if (!hasLookOrGrade && beatTimes.isEmpty()) {
                    advisories.add(
                        "Klip '$clipId' berdurasi ${formatSec(durationSec)} detik tanpa surfaceTheme, lookPreset/colorGrade, maupun beat editorial. Tambahkan polish visual agar tidak terasa mentah.",
                    )
                    deductions += 15
                }
            }
        }

        // 5. Unsynced multi-speaker foreground mask check
        if (hasUnsyncedGridMask(edlContent, clipCompositorContent)) {
            advisories.add(
                "EDL memakai foregroundMaskPath bersama layout grid-2/grid-3, tetapi ClipCompositor.tsx belum menyinkronkan mask dengan renderMaskTile.",
            )
            deductions += 20
        }

        // Guard against noisy false positives on a single very short clip with no grid issue
        val maxDur = clipBlocks.maxOfOrNull { estimateClipDurationSec(it) } ?: 0.0
        if (clipBlocks.size == 1 && maxDur > 0.0 && maxDur < MIN_CLIP_DURATION_FOR_PACING_SEC &&
            !hasUnsyncedGridMask(edlContent, clipCompositorContent)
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
        val defaultIdx = src.indexOf("DEFAULT_EDL")
        val searchFrom = if (defaultIdx >= 0) defaultIdx else 0
        val match = CLIPS_PROP_RX.find(src, searchFrom) ?: CLIPS_PROP_RX.find(src) ?: return null
        val bracketIdx = src.indexOf('[', match.range.first)
        return if (bracketIdx >= 0) bracketIdx else null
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

    private fun formatSec(value: Double): String = String.format(Locale.US, "%.1f", value)
}
