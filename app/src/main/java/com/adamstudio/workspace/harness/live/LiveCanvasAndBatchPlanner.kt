package com.adamstudio.workspace.harness.live

import android.graphics.Path
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure, non-hardcoded planner/parser/chunker for dynamic multi-action execution
 * (`execute_action_batch`) and freeform multi-point canvas drawing (`draw_strokes`).
 *
 * Zero app/game/package hardcoding: execution strategy hints derive strictly from live
 * screen structure (accessibility node density, web content, surface bounds).
 */
object LiveCanvasAndBatchPlanner {

    const val MAX_BATCH_ACTIONS = 80
    const val MAX_WAIT_PER_ACTION_MS = 3_000L
    const val DEFAULT_TAP_DURATION_MS = 65L
    const val MIN_GESTURE_DURATION_MS = 35L
    const val MAX_DRAG_DURATION_MS = 2_000L
    const val DEFAULT_DRAG_DURATION_MS = 280L
    const val DEFAULT_LONG_PRESS_DURATION_MS = 650L
    const val DEFAULT_BATCH_DELAY_MS = 90L
    const val MAX_BATCH_DELAY_MS = 2_000L

    const val MAX_STROKES_PER_CALL = 48
    const val MAX_POINTS_PER_STROKE = 256
    const val MIN_STROKE_DURATION_MS = 60L
    const val MAX_STROKE_DURATION_MS = 10_000L
    const val DEFAULT_STROKE_DURATION_MS = 450L
    const val DEFAULT_PAUSE_BETWEEN_STROKES_MS = 80L
    const val MAX_PAUSE_BETWEEN_STROKES_MS = 1_500L

    // Keeps each GestureDescription segment responsive to interrupts & well under OS limits.
    const val ANDROID_STROKE_CHUNK_MAX_MS = 1_200L
    const val ANDROID_STROKE_CHUNK_MAX_POINTS = 32
    private const val MIN_CHUNK_DURATION_MS = 40L
    private const val DOT_EPSILON_PX = 0.75f

    enum class BatchActionType(val wireName: String) {
        TAP("tap"),
        DOUBLE_TAP("double_tap"),
        LONG_PRESS("long_press"),
        DRAG("drag"),
        WAIT("wait");

        companion object {
            fun fromWire(raw: String): BatchActionType? = when (raw.trim().lowercase()) {
                "tap", "click" -> TAP
                "double_tap", "doubletap" -> DOUBLE_TAP
                "long_press", "longpress", "hold" -> LONG_PRESS
                "drag", "swipe" -> DRAG
                "wait", "sleep", "delay" -> WAIT
                else -> null
            }
        }
    }

    data class BatchActionSpec(
        val type: BatchActionType,
        val x: Double? = null,
        val y: Double? = null,
        val px: Double? = null,
        val py: Double? = null,
        val endX: Double? = null,
        val endY: Double? = null,
        val endPx: Double? = null,
        val endPy: Double? = null,
        val coordSpace: String? = null,
        val durationMs: Long? = null,
        val delayAfterMs: Long = DEFAULT_BATCH_DELAY_MS,
        val snapToNode: Boolean = false,
        val waitMs: Long = 0L,
    )

    sealed class BatchParseResult {
        data class Valid(val actions: List<BatchActionSpec>) : BatchParseResult()
        data class Invalid(val error: String) : BatchParseResult()
    }

    data class TargetRegion(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
        val coordSpace: String,
    )

    sealed class RegionParseResult {
        data object Absent : RegionParseResult()
        data class Valid(val region: TargetRegion) : RegionParseResult()
        data class Invalid(val error: String) : RegionParseResult()
    }

    data class ResolvedRegionPx(
        val leftPx: Float,
        val topPx: Float,
        val rightPx: Float,
        val bottomPx: Float,
    ) {
        val widthPx: Float get() = (rightPx - leftPx).coerceAtLeast(1f)
        val heightPx: Float get() = (bottomPx - topPx).coerceAtLeast(1f)
    }

    data class StrokePoint(val x: Double, val y: Double)

    data class StrokeSpec(
        val points: List<StrokePoint>,
        val durationMs: Long,
    )

    sealed class StrokeParseResult {
        data class Valid(val strokes: List<StrokeSpec>) : StrokeParseResult()
        data class Invalid(val error: String) : StrokeParseResult()
    }

    data class ResolvedStrokePoint(
        val ok: Boolean,
        val px: Float = 0f,
        val py: Float = 0f,
        val orientationMismatch: Boolean = false,
        val frameDimensionsMissing: Boolean = false,
        val error: String? = null,
    )

    data class StrokeChunk(
        val pointsPx: List<Pair<Float, Float>>,
        val durationMs: Long,
        val willContinue: Boolean,
        val strokeIndex: Int,
        val chunkIndex: Int,
    )

    enum class SurfaceKind(val wireName: String) {
        RICH_ACCESSIBILITY_TREE("RICH_ACCESSIBILITY_TREE"),
        WEB_CONTENT("WEB_CONTENT"),
        SPARSE_CUSTOM_SURFACE("SPARSE_CUSTOM_SURFACE"),
    }

    data class SurfaceObservationHint(
        val kind: SurfaceKind,
        val nodeCount: Int,
        val clickableCount: Int,
        val promptLine: String,
    )

    /**
     * Parses a JSON array (or JSON string) safely without throwing.
     */
    fun parseJsonArrayArg(rawArray: JSONArray?, rawString: String?): JSONArray? {
        if (rawArray != null) return rawArray
        val trimmed = rawString?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching { JSONArray(trimmed) }.getOrNull()
    }

    /**
     * Parses a JSON object (or JSON string) safely without throwing.
     */
    fun parseJsonObjectArg(rawObject: JSONObject?, rawString: String?): JSONObject? {
        if (rawObject != null) return rawObject
        val trimmed = rawString?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    private fun JSONObject.optFiniteDoubleOrNull(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val v = optDouble(key, Double.NaN)
        return if (v.isFinite()) v else null
    }

    fun parseBatchActions(
        actionsRaw: JSONArray?,
        defaultCoordSpace: String? = null,
        defaultDelayMs: Long = DEFAULT_BATCH_DELAY_MS,
        defaultSnapToNode: Boolean = false,
    ): BatchParseResult {
        if (actionsRaw == null || actionsRaw.length() == 0) {
            return BatchParseResult.Invalid("Parameter actions / actions_json wajib berupa array JSON yang tidak kosong.")
        }
        if (actionsRaw.length() > MAX_BATCH_ACTIONS) {
            return BatchParseResult.Invalid(
                "Jumlah aksi (${actionsRaw.length()}) melebihi batas aman per batch ($MAX_BATCH_ACTIONS). Pecah menjadi beberapa batch.",
            )
        }
        val cleanDefaultSpace = defaultCoordSpace?.trim()?.takeIf { it.isNotEmpty() }
        val boundedDefaultDelay = defaultDelayMs.coerceIn(0L, MAX_BATCH_DELAY_MS)
        val parsed = ArrayList<BatchActionSpec>(actionsRaw.length())

        for (i in 0 until actionsRaw.length()) {
            val obj = actionsRaw.optJSONObject(i)
                ?: return BatchParseResult.Invalid("Item batch indeks $i bukan objek JSON yang valid.")
            val typeRaw = obj.optString("type").ifBlank { obj.optString("action") }
            val type = BatchActionType.fromWire(typeRaw)
                ?: return BatchParseResult.Invalid(
                    "Tipe aksi '$typeRaw' pada indeks $i tidak didukung. Gunakan: tap, double_tap, long_press, drag, atau wait.",
                )
            val delayAfterMs = if (obj.has("delay_after_ms") && !obj.isNull("delay_after_ms")) {
                obj.optLong("delay_after_ms", boundedDefaultDelay).coerceIn(0L, MAX_BATCH_DELAY_MS)
            } else {
                boundedDefaultDelay
            }
            if (type == BatchActionType.WAIT) {
                val ms = obj.optLong("ms", obj.optLong("duration_ms", 200L)).coerceIn(0L, MAX_WAIT_PER_ACTION_MS)
                parsed.add(
                    BatchActionSpec(
                        type = type,
                        waitMs = ms,
                        delayAfterMs = 0L,
                    ),
                )
                continue
            }

            val itemSpace = obj.optString("coord_space").trim().takeIf { it.isNotEmpty() } ?: cleanDefaultSpace
            val snapToNode = if (obj.has("snap_to_node") && !obj.isNull("snap_to_node")) {
                obj.optBoolean("snap_to_node", defaultSnapToNode)
            } else {
                defaultSnapToNode
            }

            if (type == BatchActionType.DRAG) {
                val sx = obj.optFiniteDoubleOrNull("start_x") ?: obj.optFiniteDoubleOrNull("x")
                val sy = obj.optFiniteDoubleOrNull("start_y") ?: obj.optFiniteDoubleOrNull("y")
                val spx = obj.optFiniteDoubleOrNull("start_px") ?: obj.optFiniteDoubleOrNull("px")
                val spy = obj.optFiniteDoubleOrNull("start_py") ?: obj.optFiniteDoubleOrNull("py")
                val ex = obj.optFiniteDoubleOrNull("end_x")
                val ey = obj.optFiniteDoubleOrNull("end_y")
                val epx = obj.optFiniteDoubleOrNull("end_px")
                val epy = obj.optFiniteDoubleOrNull("end_py")
                val hasStart = (spx != null && spy != null) || (sx != null && sy != null)
                val hasEnd = (epx != null && epy != null) || (ex != null && ey != null)
                if (!hasStart || !hasEnd) {
                    return BatchParseResult.Invalid(
                        "Aksi drag pada indeks $i wajib memiliki koordinat awal dan akhir yang lengkap.",
                    )
                }
                val dur = if (obj.has("duration_ms") && !obj.isNull("duration_ms")) {
                    obj.optLong("duration_ms", DEFAULT_DRAG_DURATION_MS).coerceIn(MIN_GESTURE_DURATION_MS, MAX_DRAG_DURATION_MS)
                } else {
                    DEFAULT_DRAG_DURATION_MS
                }
                parsed.add(
                    BatchActionSpec(
                        type = type,
                        x = sx,
                        y = sy,
                        px = spx,
                        py = spy,
                        endX = ex,
                        endY = ey,
                        endPx = epx,
                        endPy = epy,
                        coordSpace = itemSpace,
                        durationMs = dur,
                        delayAfterMs = delayAfterMs,
                        snapToNode = false,
                    ),
                )
            } else {
                val x = obj.optFiniteDoubleOrNull("x")
                val y = obj.optFiniteDoubleOrNull("y")
                val px = obj.optFiniteDoubleOrNull("px")
                val py = obj.optFiniteDoubleOrNull("py")
                if ((px == null || py == null) && (x == null || y == null)) {
                    return BatchParseResult.Invalid(
                        "Aksi ${type.wireName} pada indeks $i wajib memiliki x/y atau px/py yang valid.",
                    )
                }
                val defaultDur = if (type == BatchActionType.LONG_PRESS) DEFAULT_LONG_PRESS_DURATION_MS else DEFAULT_TAP_DURATION_MS
                val dur = if (obj.has("duration_ms") && !obj.isNull("duration_ms")) {
                    val minDur = if (type == BatchActionType.LONG_PRESS) 450L else MIN_GESTURE_DURATION_MS
                    val maxDur = if (type == BatchActionType.LONG_PRESS) 2_500L else 500L
                    obj.optLong("duration_ms", defaultDur).coerceIn(minDur, maxDur)
                } else {
                    defaultDur
                }
                parsed.add(
                    BatchActionSpec(
                        type = type,
                        x = x,
                        y = y,
                        px = px,
                        py = py,
                        coordSpace = itemSpace,
                        durationMs = dur,
                        delayAfterMs = delayAfterMs,
                        snapToNode = snapToNode,
                    ),
                )
            }
        }
        return BatchParseResult.Valid(parsed)
    }

    fun parseTargetRegion(obj: JSONObject?): RegionParseResult {
        if (obj == null) return RegionParseResult.Absent
        val space = obj.optString("coord_space").trim().ifEmpty { LiveGeometryGuard.CoordSpace.NORMALIZED.wireName }
        val left = obj.optFiniteDoubleOrNull("left")
            ?: obj.optFiniteDoubleOrNull("x1")
            ?: obj.optFiniteDoubleOrNull("x")
        val top = obj.optFiniteDoubleOrNull("top")
            ?: obj.optFiniteDoubleOrNull("y1")
            ?: obj.optFiniteDoubleOrNull("y")
        val right = obj.optFiniteDoubleOrNull("right")
            ?: obj.optFiniteDoubleOrNull("x2")
            ?: run {
                val w = obj.optFiniteDoubleOrNull("width")
                if (left != null && w != null) left + w else null
            }
        val bottom = obj.optFiniteDoubleOrNull("bottom")
            ?: obj.optFiniteDoubleOrNull("y2")
            ?: run {
                val h = obj.optFiniteDoubleOrNull("height")
                if (top != null && h != null) top + h else null
            }
        if (left == null || top == null || right == null || bottom == null) {
            return RegionParseResult.Invalid(
                "target_region tidak lengkap. Gunakan {left, top, right, bottom} atau {x, y, width, height}.",
            )
        }
        if (right <= left || bottom <= top) {
            return RegionParseResult.Invalid(
                "target_region tidak valid: right harus > left dan bottom harus > top.",
            )
        }
        return RegionParseResult.Valid(
            TargetRegion(left = left, top = top, right = right, bottom = bottom, coordSpace = space),
        )
    }

    fun resolveTargetRegionToPx(
        region: TargetRegion,
        screenW: Int,
        screenH: Int,
        frameW: Int,
        frameH: Int,
    ): Pair<ResolvedRegionPx?, String?> {
        val parsedSpace = LiveGeometryGuard.parseCoordSpace(region.coordSpace)
            ?: LiveGeometryGuard.CoordSpace.NORMALIZED
        val topLeft = LiveGeometryGuard.resolvePointToPixel(
            x = if (parsedSpace == LiveGeometryGuard.CoordSpace.NORMALIZED) region.left else null,
            y = if (parsedSpace == LiveGeometryGuard.CoordSpace.NORMALIZED) region.top else null,
            px = if (parsedSpace != LiveGeometryGuard.CoordSpace.NORMALIZED) region.left else null,
            py = if (parsedSpace != LiveGeometryGuard.CoordSpace.NORMALIZED) region.top else null,
            coordSpaceRaw = parsedSpace.wireName,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        )
        val bottomRight = LiveGeometryGuard.resolvePointToPixel(
            x = if (parsedSpace == LiveGeometryGuard.CoordSpace.NORMALIZED) region.right else null,
            y = if (parsedSpace == LiveGeometryGuard.CoordSpace.NORMALIZED) region.bottom else null,
            px = if (parsedSpace != LiveGeometryGuard.CoordSpace.NORMALIZED) region.right else null,
            py = if (parsedSpace != LiveGeometryGuard.CoordSpace.NORMALIZED) region.bottom else null,
            coordSpaceRaw = parsedSpace.wireName,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        )
        if (topLeft == null || bottomRight == null) {
            return null to "target_region gagal dikonversi ke piksel layar."
        }
        if (topLeft.frameOrientationMismatch || bottomRight.frameOrientationMismatch) {
            return null to "Orientasi frame (${frameW}x$frameH) tidak cocok dengan orientasi layar aktif (${screenW}x$screenH)."
        }
        if (topLeft.frameDimensionsMissing || bottomRight.frameDimensionsMissing) {
            return null to "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'."
        }
        val minX = topLeft.px.toFloat().coerceIn(0f, (screenW - 1).coerceAtLeast(1).toFloat())
        val minY = topLeft.py.toFloat().coerceIn(0f, (screenH - 1).coerceAtLeast(1).toFloat())
        val maxX = bottomRight.px.toFloat().coerceIn(minX + 1f, screenW.toFloat())
        val maxY = bottomRight.py.toFloat().coerceIn(minY + 1f, screenH.toFloat())
        return ResolvedRegionPx(leftPx = minX, topPx = minY, rightPx = maxX, bottomPx = maxY) to null
    }

    fun parseStrokes(
        strokesRaw: JSONArray?,
        defaultDurationMs: Long = DEFAULT_STROKE_DURATION_MS,
    ): StrokeParseResult {
        if (strokesRaw == null || strokesRaw.length() == 0) {
            return StrokeParseResult.Invalid("Parameter strokes / strokes_json wajib berupa array JSON yang tidak kosong.")
        }
        if (strokesRaw.length() > MAX_STROKES_PER_CALL) {
            return StrokeParseResult.Invalid(
                "Jumlah stroke (${strokesRaw.length()}) melebihi batas aman ($MAX_STROKES_PER_CALL). Pecah menjadi beberapa panggilan draw_strokes.",
            )
        }
        val boundedDefaultDur = defaultDurationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS)
        val result = ArrayList<StrokeSpec>(strokesRaw.length())

        for (sIdx in 0 until strokesRaw.length()) {
            val rawEntry = strokesRaw.opt(sIdx)
            val pointsArray: JSONArray?
            val durationMs: Long
            when (rawEntry) {
                is JSONArray -> {
                    pointsArray = rawEntry
                    durationMs = boundedDefaultDur
                }
                is JSONObject -> {
                    pointsArray = rawEntry.optJSONArray("points")
                    durationMs = if (rawEntry.has("duration_ms") && !rawEntry.isNull("duration_ms")) {
                        rawEntry.optLong("duration_ms", boundedDefaultDur).coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS)
                    } else {
                        boundedDefaultDur
                    }
                }
                else -> {
                    return StrokeParseResult.Invalid("Stroke indeks $sIdx harus berupa array titik [[x,y],...] atau objek {points:[...],duration_ms?}.")
                }
            }
            if (pointsArray == null || pointsArray.length() == 0) {
                return StrokeParseResult.Invalid("Stroke indeks $sIdx tidak memiliki titik koordinat.")
            }
            if (pointsArray.length() > MAX_POINTS_PER_STROKE) {
                return StrokeParseResult.Invalid(
                    "Stroke indeks $sIdx memiliki ${pointsArray.length()} titik (batas $MAX_POINTS_PER_STROKE). Sederhanakan polyline.",
                )
            }
            val points = ArrayList<StrokePoint>(pointsArray.length())
            for (pIdx in 0 until pointsArray.length()) {
                val pt = pointsArray.opt(pIdx)
                val x: Double?
                val y: Double?
                when (pt) {
                    is JSONArray -> {
                        x = if (pt.length() >= 2) pt.optDouble(0, Double.NaN).takeIf { it.isFinite() } else null
                        y = if (pt.length() >= 2) pt.optDouble(1, Double.NaN).takeIf { it.isFinite() } else null
                    }
                    is JSONObject -> {
                        x = pt.optFiniteDoubleOrNull("x") ?: pt.optFiniteDoubleOrNull("px")
                        y = pt.optFiniteDoubleOrNull("y") ?: pt.optFiniteDoubleOrNull("py")
                    }
                    else -> {
                        x = null
                        y = null
                    }
                }
                if (x == null || y == null) {
                    return StrokeParseResult.Invalid("Titik ($pIdx) pada stroke indeks $sIdx tidak valid; gunakan [x, y] atau {x, y}.")
                }
                points.add(StrokePoint(x, y))
            }
            result.add(StrokeSpec(points = points, durationMs = durationMs))
        }
        return StrokeParseResult.Valid(result)
    }

    fun resolveStrokePointToPixel(
        point: StrokePoint,
        regionPx: ResolvedRegionPx?,
        coordSpaceRaw: String?,
        screenW: Int,
        screenH: Int,
        frameW: Int,
        frameH: Int,
    ): ResolvedStrokePoint {
        if (regionPx != null) {
            // Inside target_region, coordinates are normalized 0..1000 relative to the region box
            // and clamped strictly inside it so strokes never spill onto app toolbars.
            val u = (point.x / 1000.0).coerceIn(0.0, 1.0).toFloat()
            val v = (point.y / 1000.0).coerceIn(0.0, 1.0).toFloat()
            val px = (regionPx.leftPx + u * regionPx.widthPx).coerceIn(regionPx.leftPx, regionPx.rightPx)
            val py = (regionPx.topPx + v * regionPx.heightPx).coerceIn(regionPx.topPx, regionPx.bottomPx)
            return ResolvedStrokePoint(ok = true, px = px, py = py)
        }
        val parsedSpace = LiveGeometryGuard.parseCoordSpace(coordSpaceRaw)
            ?: LiveGeometryGuard.CoordSpace.NORMALIZED
        val resolved = LiveGeometryGuard.resolvePointToPixel(
            x = if (parsedSpace == LiveGeometryGuard.CoordSpace.NORMALIZED) point.x else null,
            y = if (parsedSpace == LiveGeometryGuard.CoordSpace.NORMALIZED) point.y else null,
            px = if (parsedSpace != LiveGeometryGuard.CoordSpace.NORMALIZED) point.x else null,
            py = if (parsedSpace != LiveGeometryGuard.CoordSpace.NORMALIZED) point.y else null,
            coordSpaceRaw = parsedSpace.wireName,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        ) ?: return ResolvedStrokePoint(ok = false, error = "Titik stroke gagal dikonversi ke koordinat layar.")

        if (resolved.frameOrientationMismatch) {
            return ResolvedStrokePoint(
                ok = false,
                orientationMismatch = true,
                error = "Orientasi frame (${frameW}x$frameH) tidak sesuai orientasi layar aktif (${screenW}x$screenH).",
            )
        }
        if (resolved.frameDimensionsMissing) {
            return ResolvedStrokePoint(
                ok = false,
                frameDimensionsMissing = true,
                error = "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'. Gunakan normalized 0..1000.",
            )
        }
        return ResolvedStrokePoint(ok = true, px = resolved.px.toFloat(), py = resolved.py.toFloat())
    }

    /**
     * Splits a polyline into continuous chunks bounded by point count & duration so each
     * `GestureDescription` stays responsive to cancellation/user interrupts and well under OS limits.
     * Consecutive chunks share their join vertex so `continueStroke` joins seamlessly.
     */
    fun chunkStrokePixels(
        pointsPx: List<Pair<Float, Float>>,
        totalDurationMs: Long,
        strokeIndex: Int,
        maxChunkPoints: Int = ANDROID_STROKE_CHUNK_MAX_POINTS,
        maxChunkDurationMs: Long = ANDROID_STROKE_CHUNK_MAX_MS,
    ): List<StrokeChunk> {
        if (pointsPx.isEmpty()) return emptyList()
        val safeTotalDur = totalDurationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS)
        if (pointsPx.size == 1) {
            val (x, y) = pointsPx[0]
            return listOf(
                StrokeChunk(
                    pointsPx = listOf(x to y, (x + DOT_EPSILON_PX) to (y + DOT_EPSILON_PX)),
                    durationMs = safeTotalDur.coerceAtMost(120L).coerceAtLeast(MIN_CHUNK_DURATION_MS),
                    willContinue = false,
                    strokeIndex = strokeIndex,
                    chunkIndex = 0,
                ),
            )
        }

        val safeMaxPts = maxChunkPoints.coerceAtLeast(2)
        val safeMaxDur = maxChunkDurationMs.coerceAtLeast(MIN_CHUNK_DURATION_MS)

        // First compute segment lengths & total polyline length.
        val segLengths = DoubleArray(pointsPx.size - 1)
        var totalLen = 0.0
        for (i in segLengths.indices) {
            val dx = (pointsPx[i + 1].first - pointsPx[i].first).toDouble()
            val dy = (pointsPx[i + 1].second - pointsPx[i].second).toDouble()
            val d = hypot(dx, dy)
            segLengths[i] = d
            totalLen += d
        }

        val chunks = ArrayList<StrokeChunk>()
        var startIdx = 0
        var chunkIdx = 0
        val totalSegments = segLengths.size

        while (startIdx < totalSegments) {
            var endIdx = startIdx
            var chunkLen = 0.0
            while (endIdx < totalSegments && (endIdx - startIdx + 2) <= safeMaxPts) {
                val nextSegLen = segLengths[endIdx]
                val nextChunkLen = chunkLen + nextSegLen
                val estimatedNextDur = if (totalLen > 1e-6) {
                    (safeTotalDur * (nextChunkLen / totalLen)).roundToLong()
                } else {
                    (safeTotalDur * ((endIdx - startIdx + 1).toDouble() / totalSegments.toDouble())).roundToLong()
                }
                // Always take at least 1 segment per chunk to guarantee forward progress.
                if (endIdx > startIdx && estimatedNextDur > safeMaxDur) {
                    break
                }
                chunkLen = nextChunkLen
                endIdx += 1
            }
            val subPoints = pointsPx.subList(startIdx, (endIdx + 1).coerceAtMost(pointsPx.size)).toList()
            val rawDur = if (totalLen > 1e-6) {
                (safeTotalDur * (chunkLen / totalLen)).roundToLong()
            } else {
                (safeTotalDur * ((endIdx - startIdx).toDouble() / totalSegments.toDouble())).roundToLong()
            }
            val chunkDur = rawDur.coerceIn(MIN_CHUNK_DURATION_MS, safeMaxDur)
            val willContinue = endIdx < totalSegments
            chunks.add(
                StrokeChunk(
                    pointsPx = subPoints,
                    durationMs = chunkDur,
                    willContinue = willContinue,
                    strokeIndex = strokeIndex,
                    chunkIndex = chunkIdx,
                ),
            )
            startIdx = endIdx
            chunkIdx += 1
        }
        return chunks
    }

    /**
     * Builds an Android [Path] from pixel points, using quadratic Bezier midpoint smoothing
     * when `smooth = true` and `pointsPx.size >= 3` for natural curved drawing.
     */
    fun buildGesturePath(
        pointsPx: List<Pair<Float, Float>>,
        smooth: Boolean = true,
    ): Path {
        val path = Path()
        if (pointsPx.isEmpty()) return path
        val first = pointsPx[0]
        path.moveTo(first.first, first.second)
        if (pointsPx.size == 1) {
            path.lineTo(first.first + DOT_EPSILON_PX, first.second + DOT_EPSILON_PX)
            return path
        }
        if (!smooth || pointsPx.size == 2) {
            for (i in 1 until pointsPx.size) {
                path.lineTo(pointsPx[i].first, pointsPx[i].second)
            }
            return path
        }
        for (i in 1 until pointsPx.size - 1) {
            val cur = pointsPx[i]
            val next = pointsPx[i + 1]
            val midX = (cur.first + next.first) * 0.5f
            val midY = (cur.second + next.second) * 0.5f
            path.quadTo(cur.first, cur.second, midX, midY)
        }
        val last = pointsPx.last()
        path.lineTo(last.first, last.second)
        return path
    }

    /**
     * Computes a neutral, package-agnostic structural hint from an accessibility snapshot
     * so the planner dynamically picks UI_NAVIGATE vs BATCH_SEQUENCE vs FREEFORM_CANVAS.
     */
    fun classifyDisplaySurfaceHint(screenDump: JSONObject): SurfaceObservationHint {
        val elements = screenDump.optJSONArray("elements")
        val nodeCount = elements?.length() ?: screenDump.optInt("elementCount", 0)
        var clickableCount = 0
        if (elements != null) {
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                if (el.optBoolean("clickable", false) || el.optBoolean("editable", false)) {
                    clickableCount += 1
                }
            }
        }
        val isBrowser = screenDump.optBoolean("isBrowser", false)
        val hasWebContent = screenDump.optBoolean("hasWebContent", false)
        val activeHost = screenDump.optString("activePageHost").trim()
        return when {
            isBrowser || hasWebContent || activeHost.isNotEmpty() -> SurfaceObservationHint(
                kind = SurfaceKind.WEB_CONTENT,
                nodeCount = nodeCount,
                clickableCount = clickableCount,
                promptLine = "SURFACE_HINT: WEB_CONTENT (nodes=$nodeCount, clickable=$clickableCount) — default scope='content' for web controls; use execute_action_batch/draw_strokes only if task targets a visual canvas or repeated coordinates.",
            )
            nodeCount <= 12 || clickableCount <= 6 -> SurfaceObservationHint(
                kind = SurfaceKind.SPARSE_CUSTOM_SURFACE,
                nodeCount = nodeCount,
                clickableCount = clickableCount,
                promptLine = "SURFACE_HINT: SPARSE_CUSTOM_SURFACE (nodes=$nodeCount, clickable=$clickableCount) — likely a custom rendered surface/canvas/game/board. Rely on the attached IMAGE: use draw_strokes(target_region=...) for drawing/writing, or execute_action_batch(snap_to_node=false) for multi-cell/repeated taps, or tap_screen(snap_to_node=false) for exact visual hits.",
            )
            else -> SurfaceObservationHint(
                kind = SurfaceKind.RICH_ACCESSIBILITY_TREE,
                nodeCount = nodeCount,
                clickableCount = clickableCount,
                promptLine = "SURFACE_HINT: RICH_ACCESSIBILITY_TREE (nodes=$nodeCount, clickable=$clickableCount) — prefer tap_node/tap_element for UI controls, or execute_action_batch for repetitive multi-step grid/input sequences.",
            )
        }
    }

    /**
     * Rounds a coordinate nicely for diagnostic JSON logging.
     */
    fun roundCoord(value: Float): Int = value.roundToInt()
}
