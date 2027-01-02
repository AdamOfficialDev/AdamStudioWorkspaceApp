package com.adamstudio.workspace.harness.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.adamstudio.workspace.service.IndexedScreenNode
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Universal, app-agnostic Set-of-Mark (SoM) visual grounding engine.
 *
 * Bridges the gap between raw screenshots and Accessibility trees across ALL Android apps
 * (WebViews, image grids, e-commerce catalogs, galleries, social feeds, maps, icon toolbars):
 * - Automatically detects visual ambiguity (duplicate generic labels, unlabeled clickable/image
 *   nodes, browser web content with visual/ordinal selection goals, or post-failure retries).
 * - Orders marks in deterministic human reading order (top-to-bottom rows, left-to-right columns)
 *   so ordinal requests ("gambar kedua", "kartu baris pertama kanan") map naturally to `[1]`, `[2]`, ...
 * - Draws crisp, high-contrast numbered bounding boxes directly onto the screenshot JPEG sent to
 *   the vision planner so the model picks an exact mark ID (`tap_mark(id=N)`) instead of guessing pixels.
 * - Resolves mark IDs back to exact Accessibility node indexes or canonical normalized `0..1000`
 *   coordinates deterministically in Kotlin.
 */
object LiveSetOfMarkAnnotator {

    const val DEFAULT_MAX_MARKS = 42
    const val DEFAULT_ANNOTATED_JPEG_QUALITY = 84
    private const val MIN_MARK_EDGE_PX = 28
    private const val ROW_BAND_FRACTION = 0.085f

    private val VISUAL_OR_ORDINAL_INTENT_TOKENS = setOf(
        "gambar", "foto", "image", "photo", "picture", "pic", "pin", "post", "video",
        "thumbnail", "cover", "kartu", "card", "item", "produk", "product", "stiker",
        "sticker", "ikon", "icon", "tombol", "button", "logo", "avatar", "banner",
        "chart", "grafik", "poster", "meme", "hasil", "result",
        "pertama", "kedua", "ketiga", "keempat", "kelima", "keenam", "terakhir",
        "first", "second", "third", "fourth", "fifth", "last",
        "kiri", "kanan", "atas", "bawah", "tengah", "pojok", "sebelah", "baris", "kolom",
        "left", "right", "top", "bottom", "center", "middle", "corner", "row", "column",
        "yang", "pegang", "pakai", "pake", "warna", "merah", "biru", "hijau", "hitam",
        "putih", "kuning", "ungu", "pink", "coklat", "abu", "orang", "cewek", "cowok",
        "wanita", "pria", "mobil", "motor", "kucing", "makanan", "holding", "wearing",
        "color", "red", "blue", "green", "black", "white", "yellow", "person", "woman", "man",
    )

    private val GENERIC_REPEATABLE_LABELS = setOf(
        "pin", "image", "img", "photo", "picture", "pic", "gambar", "foto", "video",
        "post", "item", "card", "kartu", "media", "thumbnail", "view", "button", "tombol",
        "icon", "ikon", "select", "pilih", "open", "buka", "more", "lainnya", "menu", "share",
        "like", "suka", "save", "simpan", "play", "putar", "product", "produk", "result",
    )

    private val MARK_COLORS = intArrayOf(
        Color.rgb(239, 68, 68),   // crisp red
        Color.rgb(14, 165, 233),  // sky blue
        Color.rgb(16, 185, 129),  // emerald
        Color.rgb(245, 158, 11),  // amber
        Color.rgb(168, 85, 247),  // purple
        Color.rgb(236, 72, 153),  // pink
    )

    data class SomMark(
        val markId: Int,
        val nodeIndex: Int,
        val label: String,
        val rect: Rect,
        val centerXNorm: Int,
        val centerYNorm: Int,
        val centerPx: Int,
        val centerPy: Int,
        val row: Int,
        val col: Int,
        val positionHint: String,
        val isDuplicateLabel: Boolean,
        val isUnlabeled: Boolean,
        val inWebView: Boolean,
        val zone: String,
        val isImageLike: Boolean,
    ) {
        fun toPromptLine(): String = buildString {
            append('[').append(markId).append("] ")
            if (nodeIndex >= 0) {
                append("idx=").append(nodeIndex).append(' ')
            }
            val safeLabel = label.replace('\n', ' ').trim().take(36)
            when {
                safeLabel.isNotEmpty() -> append('"').append(safeLabel).append('"')
                isImageLike -> append("<image>")
                else -> append("<unlabeled>")
            }
            if (isDuplicateLabel) append(" [DUP]")
            append(" | ").append(positionHint)
            append(" | norm=(").append(centerXNorm).append(',').append(centerYNorm).append(')')
        }
    }

    data class SomAnnotationPlan(
        val active: Boolean,
        val reason: String,
        val marks: List<SomMark>,
        val screenW: Int,
        val screenH: Int,
        val hasDuplicateLabels: Boolean,
        val unlabeledCount: Int,
        val needsDeepVisualReasoning: Boolean,
    ) {
        fun formatPromptBlock(): String {
            if (!active || marks.isEmpty()) return ""
            return buildString {
                appendLine(
                    "SOM_MARKS (reading order top->bottom, left->right; boxes [N] drawn directly on IMAGE; reason=$reason):",
                )
                marks.forEach { appendLine(it.toPromptLine()) }
                append(
                    "SOM RULE: Match what is VISUALLY inside box [N] in the attached IMAGE to the user's description " +
                        "(e.g. object held, color, person, chart, ordinal position). Return tool=\"tap_mark\" with {\"id\":N} " +
                        "(exact deterministic center in Kotlin — NEVER guess pixels!).",
                )
            }
        }

        fun resolveMark(markId: Int): SomMark? = marks.firstOrNull { it.markId == markId }

        companion object {
            val INACTIVE = SomAnnotationPlan(
                active = false,
                reason = "",
                marks = emptyList(),
                screenW = 0,
                screenH = 0,
                hasDuplicateLabels = false,
                unlabeledCount = 0,
                needsDeepVisualReasoning = false,
            )
        }
    }

    data class VisualAmbiguityAssessment(
        val hasDuplicateGenericLabels: Boolean,
        val duplicateLabels: Set<String>,
        val unlabeledInteractiveCount: Int,
        val hasVisualOrOrdinalIntent: Boolean,
        val reason: String,
    ) {
        val isAmbiguous: Boolean
            get() = hasDuplicateGenericLabels || (unlabeledInteractiveCount >= 2 && hasVisualOrOrdinalIntent)
    }

    /**
     * Pure universal ambiguity detector usable both inside `LiveSubAgentEngine` and inside
     * `LiveActionIntentGuard` (no app names, no hardcoded packages).
     */
    fun assessVisualAmbiguity(
        goalOrIntent: String,
        nodes: List<IndexedScreenNode>,
        screenW: Int,
        screenH: Int,
        isBrowserWithWebContent: Boolean = false,
    ): VisualAmbiguityAssessment {
        val effectiveW = screenW.coerceAtLeast(nodes.firstOrNull { it.observedScreenW > 0 }?.observedScreenW ?: 1080)
        val effectiveH = screenH.coerceAtLeast(nodes.firstOrNull { it.observedScreenH > 0 }?.observedScreenH ?: 2400)
        val hasVisualIntent = hasVisualOrOrdinalIntent(goalOrIntent)
        val eligible = nodes.filter { node ->
            isEligibleMarkNode(node, effectiveW, effectiveH)
        }
        val labelCounts = HashMap<String, MutableList<IndexedScreenNode>>()
        var unlabeledCount = 0
        for (node in eligible) {
            val normLabel = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
            if (normLabel.isEmpty()) {
                unlabeledCount += 1
                continue
            }
            val list = labelCounts.getOrPut(normLabel) { mutableListOf() }
            // Only count spatially distinct cards/controls (ignore nested duplicate wrapper nodes).
            if (list.none { rectsStronglyOverlap(it.rect, node.rect) }) {
                list.add(node)
            }
        }
        val dupLabels = labelCounts.entries
            .filter { (lbl, list) ->
                list.size >= 2 && (
                    lbl in GENERIC_REPEATABLE_LABELS ||
                        list.any { it.inWebView } ||
                        (lbl.length <= 24 && list.any { it.rect.height() >= (effectiveH * 0.08f).toInt() })
                    )
            }
            .map { it.key }
            .toSet()

        val hasDups = dupLabels.isNotEmpty()
        val reason = when {
            hasDups && hasVisualIntent -> "duplicate_labels_visual_goal"
            hasDups -> "duplicate_labels"
            isBrowserWithWebContent && hasVisualIntent -> "webview_visual_goal"
            unlabeledCount >= 2 && hasVisualIntent -> "unlabeled_controls_visual_goal"
            else -> ""
        }
        return VisualAmbiguityAssessment(
            hasDuplicateGenericLabels = hasDups,
            duplicateLabels = dupLabels,
            unlabeledInteractiveCount = unlabeledCount,
            hasVisualOrOrdinalIntent = hasVisualIntent,
            reason = reason,
        )
    }

    fun hasVisualOrOrdinalIntent(rawText: String): Boolean {
        val norm = LiveElementMatcher.normalizeDynamicText(rawText)
        if (norm.isEmpty()) return false
        val tokens = norm.split(' ').filter { it.isNotBlank() }
        if (tokens.any { it in VISUAL_OR_ORDINAL_INTENT_TOKENS }) return true
        if (Regex("""\bke[\s-]?\d+\b|\bnomor\s*\d+\b|\bno\.?\s*\d+\b|#\d+""").containsMatchIn(norm)) return true
        return false
    }

    fun isGenericRepeatableLabel(rawLabel: String): Boolean {
        val norm = LiveElementMatcher.normalizeDynamicText(rawLabel)
        return norm.isNotEmpty() && norm in GENERIC_REPEATABLE_LABELS
    }

    /**
     * Builds a deterministic, human-reading-order Set-of-Mark plan for the current screen.
     * Returns [SomAnnotationPlan.INACTIVE] when the screen is simple & unambiguous and does not
     * need visual mark overlays (keeping routine text/navigation steps fast).
     */
    fun buildPlan(
        goal: String,
        nodes: List<IndexedScreenNode>,
        screenW: Int,
        screenH: Int,
        isBrowserWithWebContent: Boolean = false,
        forceActive: Boolean = false,
        hasVisualImage: Boolean = true,
        maxMarks: Int = DEFAULT_MAX_MARKS,
    ): SomAnnotationPlan {
        if (!hasVisualImage || nodes.isEmpty()) return SomAnnotationPlan.INACTIVE
        val safeW = screenW.coerceAtLeast(nodes.firstOrNull { it.observedScreenW > 0 }?.observedScreenW ?: 1080)
        val safeH = screenH.coerceAtLeast(nodes.firstOrNull { it.observedScreenH > 0 }?.observedScreenH ?: 2400)

        val assessment = assessVisualAmbiguity(
            goalOrIntent = goal,
            nodes = nodes,
            screenW = safeW,
            screenH = safeH,
            isBrowserWithWebContent = isBrowserWithWebContent,
        )

        val shouldActivate = forceActive ||
            assessment.hasDuplicateGenericLabels ||
            (isBrowserWithWebContent && assessment.hasVisualOrOrdinalIntent) ||
            (assessment.unlabeledInteractiveCount >= 2 && assessment.hasVisualOrOrdinalIntent)

        if (!shouldActivate) return SomAnnotationPlan.INACTIVE

        val eligible = nodes.filter { isEligibleMarkNode(it, safeW, safeH) }
        if (eligible.isEmpty()) return SomAnnotationPlan.INACTIVE

        // Deduplicate strongly overlapping wrapper/child pairs, preferring the tighter, more informative clickable node.
        val deduped = deduplicateOverlappingNodes(eligible, assessment.duplicateLabels)

        // Prioritize content cards / duplicate generic labels / unlabeled icons inside the visible area
        // when capping at maxMarks so images and target cards are NEVER evicted by nav chrome.
        val capped = if (deduped.size > maxMarks) {
            deduped.sortedWith(
                compareByDescending<IndexedScreenNode> { node ->
                    val normLbl = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
                    when {
                        normLbl in assessment.duplicateLabels -> 4
                        node.inWebView && node.zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT -> 3
                        isImageLikeNode(node, safeW, safeH) -> 3
                        normLbl.isEmpty() -> 2
                        else -> 1
                    }
                }.thenByDescending { it.rect.width().toLong() * it.rect.height().toLong() },
            ).take(maxMarks)
        } else {
            deduped
        }

        // Sort strictly in HUMAN READING ORDER (top-to-bottom row bands, left-to-right within each band).
        val rowBandPx = (safeH * ROW_BAND_FRACTION).toInt().coerceAtLeast(60)
        val sortedByY = capped.sortedWith(compareBy<IndexedScreenNode> { it.rect.top }.thenBy { it.rect.left })
        val rows = mutableListOf<MutableList<IndexedScreenNode>>()
        for (node in sortedByY) {
            val cy = node.rect.centerY()
            val matchingRow = rows.firstOrNull { row ->
                val anchorCy = row.first().rect.centerY()
                abs(cy - anchorCy) <= rowBandPx
            }
            if (matchingRow != null) {
                matchingRow.add(node)
            } else {
                rows.add(mutableListOf(node))
            }
        }
        rows.forEach { row -> row.sortBy { it.rect.left } }

        val marks = mutableListOf<SomMark>()
        var nextId = 1
        rows.forEachIndexed { rowIdx, rowNodes ->
            rowNodes.forEachIndexed { colIdx, node ->
                val cxPx = node.rect.centerX().coerceIn(0, safeW - 1)
                val cyPx = node.rect.centerY().coerceIn(0, safeH - 1)
                val cxNorm = ((cxPx.toDouble() / safeW.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
                val cyNorm = ((cyPx.toDouble() / safeH.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
                val normLbl = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
                val isDup = normLbl.isNotEmpty() && normLbl in assessment.duplicateLabels
                val posHint = buildHumanPositionHint(
                    row = rowIdx + 1,
                    col = colIdx + 1,
                    cxNorm = cxNorm,
                    cyNorm = cyNorm,
                )
                marks.add(
                    SomMark(
                        markId = nextId++,
                        nodeIndex = node.index,
                        label = node.bestLabel.trim(),
                        rect = Rect(node.rect),
                        centerXNorm = cxNorm,
                        centerYNorm = cyNorm,
                        centerPx = cxPx,
                        centerPy = cyPx,
                        row = rowIdx + 1,
                        col = colIdx + 1,
                        positionHint = posHint,
                        isDuplicateLabel = isDup,
                        isUnlabeled = normLbl.isEmpty(),
                        inWebView = node.inWebView,
                        zone = node.zone,
                        isImageLike = isImageLikeNode(node, safeW, safeH),
                    ),
                )
            }
        }

        val effectiveReason = assessment.reason.ifBlank { if (forceActive) "visual_retry_or_forced" else "som_active" }
        val needsDeepReasoning = assessment.hasDuplicateGenericLabels ||
            assessment.hasVisualOrOrdinalIntent ||
            forceActive

        return SomAnnotationPlan(
            active = marks.isNotEmpty(),
            reason = effectiveReason,
            marks = marks,
            screenW = safeW,
            screenH = safeH,
            hasDuplicateLabels = assessment.hasDuplicateGenericLabels,
            unlabeledCount = assessment.unlabeledInteractiveCount,
            needsDeepVisualReasoning = needsDeepReasoning,
        )
    }

    /**
     * Draws high-contrast numbered bounding boxes directly onto [jpegBytes].
     * Scales boxes from `plan.(screenW, screenH)` to the decoded bitmap dimensions cleanly.
     * Safely returns the original [jpegBytes] on decode errors, inactive plans, or orientation mismatch.
     */
    fun annotateJpeg(
        jpegBytes: ByteArray?,
        plan: SomAnnotationPlan,
        jpegQuality: Int = DEFAULT_ANNOTATED_JPEG_QUALITY,
    ): ByteArray? {
        if (jpegBytes == null || jpegBytes.isEmpty()) return jpegBytes
        if (!plan.active || plan.marks.isEmpty() || plan.screenW <= 0 || plan.screenH <= 0) return jpegBytes

        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply { inMutable = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
        }.getOrNull() ?: return jpegBytes

        val bmp = if (decoded.isMutable) {
            decoded
        } else {
            runCatching { decoded.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull().also {
                if (it != decoded) runCatching { decoded.recycle() }
            } ?: return jpegBytes
        }

        return try {
            val bmpW = bmp.width
            val bmpH = bmp.height
            if (bmpW <= 0 || bmpH <= 0) return jpegBytes
            val planIsLandscape = plan.screenW > plan.screenH
            val bmpIsLandscape = bmpW > bmpH
            // Refuse to draw boxes across mismatched orientations (would misplace every badge).
            if (planIsLandscape != bmpIsLandscape) return jpegBytes

            val scaleX = bmpW.toFloat() / plan.screenW.toFloat()
            val scaleY = bmpH.toFloat() / plan.screenH.toFloat()
            val canvas = Canvas(bmp)
            val strokeW = (min(bmpW, bmpH) * 0.0042f).coerceIn(2f, 5f)
            val textSizePx = (min(bmpW, bmpH) * 0.032f).coerceIn(16f, 34f)
            val badgePadX = textSizePx * 0.34f
            val badgePadY = textSizePx * 0.16f

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokeW
            }
            val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
            val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (strokeW * 0.6f).coerceAtLeast(1.5f)
                color = Color.WHITE
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = textSizePx
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val fm = textPaint.fontMetrics
            val boxRect = RectF()
            val badgeRect = RectF()

            for (mark in plan.marks) {
                val color = MARK_COLORS[(mark.markId - 1) % MARK_COLORS.size]
                val left = (mark.rect.left * scaleX).coerceIn(0f, (bmpW - 2).toFloat())
                val top = (mark.rect.top * scaleY).coerceIn(0f, (bmpH - 2).toFloat())
                val right = (mark.rect.right * scaleX).coerceIn(left + 2f, bmpW.toFloat())
                val bottom = (mark.rect.bottom * scaleY).coerceIn(top + 2f, bmpH.toFloat())

                boxPaint.color = Color.argb(230, Color.red(color), Color.green(color), Color.blue(color))
                boxRect.set(left, top, right, bottom)
                canvas.drawRoundRect(boxRect, 6f, 6f, boxPaint)

                val idStr = mark.markId.toString()
                val textW = textPaint.measureText(idStr)
                val badgeW = max(textW + badgePadX * 2f, textSizePx + badgePadY * 2f)
                val badgeH = (fm.descent - fm.ascent) + badgePadY * 2f
                val badgeLeft = left.coerceIn(0f, (bmpW - badgeW).coerceAtLeast(0f))
                val badgeTop = top.coerceIn(0f, (bmpH - badgeH).coerceAtLeast(0f))
                badgeRect.set(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)

                badgeFillPaint.color = color
                canvas.drawRoundRect(badgeRect, badgeH * 0.28f, badgeH * 0.28f, badgeFillPaint)
                canvas.drawRoundRect(badgeRect, badgeH * 0.28f, badgeH * 0.28f, badgeBorderPaint)

                val textBaseline = badgeRect.centerY() - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(idStr, badgeRect.centerX(), textBaseline, textPaint)
            }

            val out = ByteArrayOutputStream(jpegBytes.size + 16_384)
            val ok = bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(60, 95), out)
            if (ok && out.size() > 0) out.toByteArray() else jpegBytes
        } catch (_: Throwable) {
            jpegBytes
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    private fun isEligibleMarkNode(
        node: IndexedScreenNode,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (!node.enabled) return false
        val w = node.rect.width()
        val h = node.rect.height()
        if (w < MIN_MARK_EDGE_PX || h < MIN_MARK_EDGE_PX) return false
        // Skip nodes mostly outside viewport.
        if (node.rect.right <= 4 || node.rect.bottom <= 4 || node.rect.left >= screenW - 4 || node.rect.top >= screenH - 4) {
            return false
        }
        if (LiveGeometryGuard.isFullScreenContainer(node.rect, screenW, screenH)) return false
        // Skip huge background containers (>80% width and >55% height).
        if (w >= (screenW * 0.85f).toInt() && h >= (screenH * 0.55f).toInt()) return false
        val interactive = node.clickable || node.checkable || node.editable
        val imageCard = isImageLikeNode(node, screenW, screenH)
        return interactive || imageCard
    }

    private fun isImageLikeNode(
        node: IndexedScreenNode,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val w = node.rect.width()
        val h = node.rect.height()
        val cls = node.className.lowercase()
        val id = node.viewId.lowercase()
        val looksImage = cls.contains("image") || cls.contains("media") || id.contains("image") ||
            id.contains("photo") || id.contains("thumb") || id.contains("pin") || id.contains("media")
        val cardSized = w >= (screenW * 0.22f).toInt() && h >= (screenH * 0.08f).toInt()
        return looksImage && cardSized && node.clickable
    }

    private fun deduplicateOverlappingNodes(
        nodes: List<IndexedScreenNode>,
        duplicateLabels: Set<String>,
    ): List<IndexedScreenNode> {
        val prioritized = nodes.sortedWith(
            compareByDescending<IndexedScreenNode> { it.clickable || it.checkable }
                .thenByDescending {
                    val norm = LiveElementMatcher.normalizeDynamicText(it.bestLabel)
                    if (norm in duplicateLabels) 2 else if (norm.isNotEmpty()) 1 else 0
                }
                .thenBy { it.rect.width().toLong() * it.rect.height().toLong() },
        )
        val kept = mutableListOf<IndexedScreenNode>()
        for (candidate in prioritized) {
            val overlapsExisting = kept.any { existing -> rectsStronglyOverlap(existing.rect, candidate.rect) }
            if (!overlapsExisting) kept.add(candidate)
        }
        return kept
    }

    private fun rectsStronglyOverlap(a: Rect, b: Rect): Boolean {
        val ix = max(0, min(a.right, b.right) - max(a.left, b.left))
        val iy = max(0, min(a.bottom, b.bottom) - max(a.top, b.top))
        val interArea = ix.toLong() * iy.toLong()
        if (interArea <= 0L) return false
        val areaA = a.width().toLong() * a.height().toLong()
        val areaB = b.width().toLong() * b.height().toLong()
        val minArea = min(areaA, areaB).coerceAtLeast(1L)
        return (interArea.toDouble() / minArea.toDouble()) >= 0.72
    }

    private fun buildHumanPositionHint(row: Int, col: Int, cxNorm: Int, cyNorm: Int): String {
        val horiz = when {
            cxNorm < 360 -> "kiri"
            cxNorm > 640 -> "kanan"
            else -> "tengah"
        }
        val vert = when {
            cyNorm < 320 -> "atas"
            cyNorm > 680 -> "bawah"
            else -> "tengah"
        }
        val region = if (horiz == "tengah" && vert == "tengah") "tengah" else "$horiz $vert"
        return "baris $row kol $col ($region)"
    }
}
