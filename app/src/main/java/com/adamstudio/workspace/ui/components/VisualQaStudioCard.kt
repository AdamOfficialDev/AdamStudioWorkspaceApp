package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.GalleryImageItem
import java.util.Locale

internal data class VisualQaViewportSlot(
    val viewportKey: String,
    val viewportTitle: String,
    val resolutionLabel: String?,
    val before: Attachment?,
    val after: Attachment?,
    val singles: List<Attachment>,
) {
    val hasPair: Boolean
        get() = before != null && after != null

    val primaryAttachment: Attachment
        get() = after ?: singles.lastOrNull() ?: before!!

    val allAttachments: List<Attachment>
        get() = buildList {
            before?.let { add(it) }
            after?.let { add(it) }
            addAll(singles)
        }
}

internal data class VisualQaRound(
    val roundKey: String,
    val title: String,
    val subtitle: String?,
    val routeLabel: String?,
    val targetLabel: String?,
    val viewportOrder: List<String>,
    val slotsByViewport: Map<String, VisualQaViewportSlot>,
    val totalCount: Int,
) {
    val hasAnyPair: Boolean
        get() = slotsByViewport.values.any { it.hasPair }
}

internal data class VisualQaOrganizedState(
    val rounds: List<VisualQaRound>,
    val orderedGallery: List<Attachment>,
    val availableViewports: List<String>,
    val totalCaptures: Int,
    val allWebp: Boolean,
)

private enum class QaCompareMode(val label: String) {
    SIDE_BY_SIDE("Bandingkan"),
    SLIDER("Geser"),
    BEFORE("Before"),
    AFTER("After"),
}

internal object VisualQaOrganizer {
    private val viewportPriority = mapOf(
        "desktop" to 0,
        "tablet" to 1,
        "mobile" to 2,
        "other" to 3,
    )

    private val resolutionRegex = Regex("""(\d{3,4})\s*[x×]\s*(\d{3,4})""", RegexOption.IGNORE_CASE)

    fun isVisualQaScreenshot(att: Attachment): Boolean {
        val hasPayload = !att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank()
        if (att.kind != "image" || !hasPayload) return false
        return !att.badgeLabel.isNullOrBlank() ||
            !att.viewport.isNullOrBlank() ||
            !att.comparisonGroup.isNullOrBlank() ||
            !att.qaRoute.isNullOrBlank() ||
            !att.qaTarget.isNullOrBlank() ||
            !att.qaRoundLabel.isNullOrBlank() ||
            att.name.startsWith("vm_", ignoreCase = true) ||
            att.name.startsWith("visual_qa", ignoreCase = true) ||
            att.name.startsWith("vs_", ignoreCase = true)
    }

    fun normalizeViewportKey(viewport: String?, name: String): String {
        val combined = "${viewport.orEmpty()} $name".lowercase(Locale.US)
        return when {
            combined.contains("desktop") -> "desktop"
            combined.contains("tablet") -> "tablet"
            combined.contains("mobile") -> "mobile"
            else -> "other"
        }
    }

    fun viewportDisplayTitle(viewportKey: String, rawViewport: String? = null): String = when (viewportKey) {
        "desktop" -> "Desktop"
        "tablet" -> "Tablet"
        "mobile" -> "Mobile"
        else -> rawViewport?.takeIf { it.isNotBlank() } ?: "Layar"
    }

    fun viewportShortBadge(viewportKey: String): String = when (viewportKey) {
        "desktop" -> "D"
        "tablet" -> "T"
        "mobile" -> "M"
        else -> "L"
    }

    fun extractResolution(viewport: String?, name: String): String? {
        val match = resolutionRegex.find(viewport.orEmpty()) ?: resolutionRegex.find(name) ?: return null
        return "${match.groupValues[1]}×${match.groupValues[2]}"
    }

    fun normalizeRoundBaseKey(comparisonGroup: String?): String? {
        val raw = comparisonGroup?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val idx = raw.lastIndexOf(':')
        if (idx > 0) {
            val suffix = raw.substring(idx + 1).lowercase(Locale.US)
            if (suffix in setOf("desktop", "tablet", "mobile", "other")) {
                return raw.substring(0, idx)
            }
        }
        return raw
    }

    fun cleanTargetText(rawTarget: String?): String? {
        val trimmed = rawTarget?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val quoted = Regex(""""([^"]{2,42})"""").find(trimmed)?.groupValues?.getOrNull(1)
        if (!quoted.isNullOrBlank()) return quoted.trim()
        return trimmed
            .removePrefix("#")
            .removePrefix(".")
            .replace(Regex("""\s+"""), " ")
            .take(36)
    }

    fun cleanPhaseLabel(badgeLabel: String?): String = when {
        badgeLabel.equals("Before", ignoreCase = true) -> "Before"
        badgeLabel.equals("After", ignoreCase = true) -> "After"
        badgeLabel.equals("Preview", ignoreCase = true) -> "Audit"
        !badgeLabel.isNullOrBlank() -> badgeLabel.trim()
        else -> "Audit"
    }

    fun buildCleanCaptureTitle(att: Attachment): String {
        val vpKey = normalizeViewportKey(att.viewport, att.name)
        val vpTitle = viewportDisplayTitle(vpKey, att.viewport)
        val res = extractResolution(att.viewport, att.name)
        val phase = cleanPhaseLabel(att.badgeLabel)
        val target = cleanTargetText(att.qaTarget)
        val route = att.qaRoute?.takeIf { it.isNotBlank() && it != "/" }
        return buildString {
            append(phase)
            append(" • ")
            append(vpTitle)
            if (res != null) append(" ($res)")
            if (target != null) {
                append(" • ")
                append(target)
            } else if (route != null) {
                append(" • ")
                append(route)
            }
        }
    }

    fun organize(attachments: List<Attachment>): VisualQaOrganizedState {
        if (attachments.isEmpty()) {
            return VisualQaOrganizedState(
                rounds = emptyList(),
                orderedGallery = emptyList(),
                availableViewports = emptyList(),
                totalCaptures = 0,
                allWebp = false,
            )
        }

        val orderedRounds = linkedMapOf<String, MutableList<Attachment>>()
        var ungroupedCounter = 0

        for (att in attachments) {
            val explicitRound = normalizeRoundBaseKey(att.comparisonGroup)
            val key = if (explicitRound != null) {
                explicitRound
            } else {
                val vpKey = normalizeViewportKey(att.viewport, att.name)
                val phaseKey = cleanPhaseLabel(att.badgeLabel).lowercase(Locale.US)
                val existingBucket = orderedRounds.entries.lastOrNull { (k, list) ->
                    k.startsWith("auto:") && list.none { prev ->
                        normalizeViewportKey(prev.viewport, prev.name) == vpKey &&
                            cleanPhaseLabel(prev.badgeLabel).lowercase(Locale.US) == phaseKey
                    }
                }?.key
                existingBucket ?: "auto:${++ungroupedCounter}"
            }
            orderedRounds.getOrPut(key) { mutableListOf() }.add(att)
        }

        val builtRounds = mutableListOf<VisualQaRound>()
        var pairSeq = 0
        var auditSeq = 0

        for ((roundKey, items) in orderedRounds) {
            val byViewport = linkedMapOf<String, MutableList<Attachment>>()
            for (item in items) {
                val vpKey = normalizeViewportKey(item.viewport, item.name)
                byViewport.getOrPut(vpKey) { mutableListOf() }.add(item)
            }

            val viewportOrder = byViewport.keys.sortedBy { viewportPriority[it] ?: 99 }
            val slots = linkedMapOf<String, VisualQaViewportSlot>()

            for (vpKey in viewportOrder) {
                val vpItems = byViewport[vpKey].orEmpty()
                var beforeAtt: Attachment? = null
                var afterAtt: Attachment? = null
                val singles = mutableListOf<Attachment>()

                for (item in vpItems) {
                    when {
                        item.badgeLabel.equals("Before", ignoreCase = true) -> {
                            if (beforeAtt == null) beforeAtt = item else singles.add(beforeAtt).also { beforeAtt = item }
                        }
                        item.badgeLabel.equals("After", ignoreCase = true) -> {
                            if (afterAtt == null) afterAtt = item else singles.add(afterAtt).also { afterAtt = item }
                        }
                        else -> singles.add(item)
                    }
                }
                val primaryMeta = afterAtt ?: singles.lastOrNull() ?: beforeAtt ?: vpItems.first()
                slots[vpKey] = VisualQaViewportSlot(
                    viewportKey = vpKey,
                    viewportTitle = viewportDisplayTitle(vpKey, primaryMeta.viewport),
                    resolutionLabel = extractResolution(primaryMeta.viewport, primaryMeta.name),
                    before = beforeAtt,
                    after = afterAtt,
                    singles = singles,
                )
            }

            val hasPair = slots.values.any { it.hasPair }
            val routeLabel = items.firstNotNullOfOrNull { it.qaRoute?.takeIf { r -> r.isNotBlank() } }
            val targetLabel = items.firstNotNullOfOrNull { cleanTargetText(it.qaTarget) }
            val customRound = items.firstNotNullOfOrNull { it.qaRoundLabel?.takeIf { l -> l.isNotBlank() } }

            val roundTitle = when {
                targetLabel != null && hasPair -> "Before–After • $targetLabel"
                targetLabel != null -> targetLabel
                hasPair -> {
                    pairSeq += 1
                    if (orderedRounds.size <= 1 || pairSeq == 1 && orderedRounds.count { entry ->
                            entry.value.any { it.badgeLabel.equals("Before", true) } &&
                                entry.value.any { it.badgeLabel.equals("After", true) }
                        } <= 1
                    ) {
                        "Before–After"
                    } else {
                        "Before–After #$pairSeq"
                    }
                }
                else -> {
                    auditSeq += 1
                    val phaseHint = when {
                        items.all { it.badgeLabel.equals("Before", ignoreCase = true) } -> "Before Edit"
                        items.all { it.badgeLabel.equals("After", ignoreCase = true) } -> "After Fix"
                        customRound != null -> customRound
                        else -> "Cek UI"
                    }
                    if (orderedRounds.size <= 1) phaseHint else "$phaseHint #$auditSeq"
                }
            }

            val subtitle = when {
                routeLabel != null && routeLabel != "/" -> "Rute $routeLabel"
                targetLabel != null && !roundTitle.contains(targetLabel) -> targetLabel
                else -> "${slots.size} viewport"
            }

            builtRounds.add(
                VisualQaRound(
                    roundKey = roundKey,
                    title = roundTitle,
                    subtitle = subtitle,
                    routeLabel = routeLabel,
                    targetLabel = targetLabel,
                    viewportOrder = viewportOrder,
                    slotsByViewport = slots,
                    totalCount = items.size,
                ),
            )
        }

        val gallery = builtRounds.flatMap { round ->
            round.viewportOrder.flatMap { vp -> round.slotsByViewport[vp]?.allAttachments.orEmpty() }
        }
        val allViewports = builtRounds
            .flatMap { it.viewportOrder }
            .distinct()
            .sortedBy { viewportPriority[it] ?: 99 }

        return VisualQaOrganizedState(
            rounds = builtRounds,
            orderedGallery = gallery,
            availableViewports = allViewports,
            totalCaptures = attachments.size,
            allWebp = attachments.all { it.mimeType.equals("image/webp", ignoreCase = true) },
        )
    }

    fun toGalleryItems(attachments: List<Attachment>, includeSaveAttachment: Boolean): List<GalleryImageItem> =
        attachments.map { att ->
            val vpKey = normalizeViewportKey(att.viewport, att.name)
            val vpTitle = viewportDisplayTitle(vpKey, att.viewport)
            val res = extractResolution(att.viewport, att.name)
            val subtitleParts = listOfNotNull(
                att.qaRoute?.takeIf { it.isNotBlank() }?.let { "Rute $it" },
                cleanTargetText(att.qaTarget),
                StudioFormatUtils.formatBytes(att.size),
            )
            GalleryImageItem(
                id = att.id,
                dataBase64 = att.data.orEmpty(),
                mimeType = att.mimeType,
                title = if (isVisualQaScreenshot(att)) buildCleanCaptureTitle(att) else att.name,
                subtitle = subtitleParts.joinToString(" • ").ifBlank { null },
                badgeLabel = if (isVisualQaScreenshot(att)) cleanPhaseLabel(att.badgeLabel) else null,
                viewportLabel = if (res != null) "$vpTitle $res" else att.viewport,
                filePath = att.previewUri,
                sizeBytes = att.size,
                attachment = if (includeSaveAttachment) att else null,
            )
        }
}

@Composable
internal fun VisualQaStudioCard(
    attachments: List<Attachment>,
    onOpenGallery: (gallery: List<GalleryImageItem>, initialIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val organized = remember(attachments) { VisualQaOrganizer.organize(attachments) }
    if (organized.rounds.isEmpty()) return

    val galleryItems = remember(organized.orderedGallery) {
        VisualQaOrganizer.toGalleryItems(organized.orderedGallery, includeSaveAttachment = true)
    }
    val galleryIndexById = remember(organized.orderedGallery) {
        organized.orderedGallery.mapIndexed { index, attachment -> attachment.id to index }.toMap()
    }

    val defaultRoundIdx = remember(organized.rounds) {
        organized.rounds.indexOfLast { it.hasAnyPair }.takeIf { it >= 0 } ?: organized.rounds.lastIndex
    }
    var selectedRoundIdx by remember(organized.rounds.size) {
        mutableStateOf(defaultRoundIdx.coerceIn(0, organized.rounds.lastIndex))
    }
    val safeRoundIdx = selectedRoundIdx.coerceIn(0, organized.rounds.lastIndex)
    val activeRound = organized.rounds[safeRoundIdx]

    var selectedViewportKey by remember(organized.availableViewports) {
        mutableStateOf(activeRound.viewportOrder.firstOrNull() ?: "desktop")
    }
    LaunchedEffect(activeRound.roundKey) {
        if (selectedViewportKey !in activeRound.viewportOrder) {
            selectedViewportKey = activeRound.viewportOrder.firstOrNull() ?: "desktop"
        }
    }
    val activeViewportKey = if (selectedViewportKey in activeRound.viewportOrder) {
        selectedViewportKey
    } else {
        activeRound.viewportOrder.first()
    }
    val activeSlot = activeRound.slotsByViewport[activeViewportKey] ?: return

    var compareMode by remember(activeRound.roundKey, activeViewportKey, activeSlot.hasPair) {
        mutableStateOf(if (activeSlot.hasPair) QaCompareMode.SIDE_BY_SIDE else QaCompareMode.AFTER)
    }

    fun openAttachmentAt(target: Attachment) {
        val idx = galleryIndexById[target.id] ?: 0
        onOpenGallery(galleryItems, idx)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.secondary.copy(alpha = 0.52f),
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier
            .fillMaxWidth()
            .testTag("visual_qa_studio_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. Clean Studio Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = colors.violet.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.35f)),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                            contentDescription = null,
                            tint = colors.violet,
                            modifier = Modifier
                                .padding(6.dp)
                                .size(15.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Visual QA Studio",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                append("${organized.totalCaptures} tangkapan")
                                if (organized.rounds.size > 1) append(" • ${organized.rounds.size} sesi")
                                if (organized.allWebp) append(" • WebP")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = { openAttachmentAt(activeSlot.primaryAttachment) },
                    shape = RoundedCornerShape(10.dp),
                    color = colors.primary.copy(alpha = 0.12f),
                    borderColor = colors.primary.copy(alpha = 0.34f),
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("visual_qa_open_gallery"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Collections,
                            contentDescription = "Buka galeri Visual QA",
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Galeri (${organized.totalCaptures})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
            }

            // 2. Round Selector Strip (only when multiple rounds exist)
            if (organized.rounds.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    organized.rounds.forEachIndexed { idx, round ->
                        val isSelected = idx == safeRoundIdx
                        val chipBg by animateColorAsState(
                            targetValue = if (isSelected) colors.violet.copy(alpha = 0.18f) else colors.card,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "roundChipBg",
                        )
                        val chipBorder = if (isSelected) colors.violet.copy(alpha = 0.55f) else colors.border
                        StudioInteractiveSurface(
                            onClick = { selectedRoundIdx = idx },
                            shape = RoundedCornerShape(10.dp),
                            color = chipBg,
                            borderColor = chipBorder,
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .testTag("visual_qa_round_${idx}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (round.hasAnyPair) colors.emerald else colors.violet),
                                )
                                Text(
                                    text = round.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) colors.foreground else colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Viewport Segmented Tabs + Pair Mode Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    activeRound.viewportOrder.forEach { vpKey ->
                        val slot = activeRound.slotsByViewport[vpKey] ?: return@forEach
                        val isSelected = vpKey == activeViewportKey
                        val tabBg by animateColorAsState(
                            targetValue = if (isSelected) colors.primary.copy(alpha = 0.16f) else colors.card,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "vpTabBg",
                        )
                        val tabBorder = if (isSelected) colors.primary.copy(alpha = 0.52f) else colors.border
                        StudioInteractiveSurface(
                            onClick = { selectedViewportKey = vpKey },
                            shape = RoundedCornerShape(10.dp),
                            color = tabBg,
                            borderColor = tabBorder,
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .testTag("visual_qa_viewport_$vpKey"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = viewportIcon(vpKey),
                                    contentDescription = slot.viewportTitle,
                                    tint = if (isSelected) colors.primary else colors.mutedForeground,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = slot.viewportTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) colors.foreground else colors.mutedForeground,
                                )
                            }
                        }
                    }
                }

                activeSlot.resolutionLabel?.let { res ->
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = res,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            if (activeSlot.hasPair) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QaCompareMode.entries.forEach { mode ->
                        val active = compareMode == mode
                        StudioInteractiveSurface(
                            onClick = { compareMode = mode },
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) colors.emerald.copy(alpha = 0.16f) else colors.card,
                            borderColor = if (active) colors.emerald.copy(alpha = 0.45f) else colors.border,
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .testTag("visual_qa_mode_${mode.name.lowercase(Locale.US)}"),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) colors.emerald else colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // 4. Unified Interactive Stage
            when {
                activeSlot.hasPair && compareMode == QaCompareMode.SIDE_BY_SIDE -> {
                    val beforeAtt = activeSlot.before!!
                    val afterAtt = activeSlot.after!!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QaStageThumbnailTile(
                            attachment = beforeAtt,
                            badgeText = "BEFORE",
                            badgeColor = colors.amber,
                            contentDescription = "Before ${activeSlot.viewportTitle}",
                            onClick = { openAttachmentAt(beforeAtt) },
                            modifier = Modifier.weight(1f),
                        )
                        QaStageThumbnailTile(
                            attachment = afterAtt,
                            badgeText = "AFTER",
                            badgeColor = colors.emerald,
                            contentDescription = "After ${activeSlot.viewportTitle}",
                            onClick = { openAttachmentAt(afterAtt) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                activeSlot.hasPair && compareMode == QaCompareMode.SLIDER -> {
                    BeforeAfterSplitStage(
                        beforeAtt = activeSlot.before!!,
                        afterAtt = activeSlot.after!!,
                        viewportTitle = activeSlot.viewportTitle,
                        onOpenFullscreen = { openAttachmentAt(activeSlot.after) },
                    )
                }

                activeSlot.hasPair && compareMode == QaCompareMode.BEFORE -> {
                    QaSingleStage(
                        attachment = activeSlot.before!!,
                        badgeText = "BEFORE",
                        badgeColor = colors.amber,
                        viewportTitle = activeSlot.viewportTitle,
                        onClick = { openAttachmentAt(activeSlot.before) },
                    )
                }

                else -> {
                    val target = activeSlot.primaryAttachment
                    val badge = VisualQaOrganizer.cleanPhaseLabel(target.badgeLabel)
                    val badgeColor = when {
                        badge.equals("Before", ignoreCase = true) -> colors.amber
                        badge.equals("After", ignoreCase = true) -> colors.emerald
                        else -> colors.violet
                    }
                    QaSingleStage(
                        attachment = target,
                        badgeText = badge.uppercase(Locale.US),
                        badgeColor = badgeColor,
                        viewportTitle = activeSlot.viewportTitle,
                        onClick = { openAttachmentAt(target) },
                    )
                }
            }

            // 5. Compact Filmstrip Switcher for Multi-Capture Sessions
            if (organized.totalCaptures > 2) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(
                        items = organized.orderedGallery,
                        key = { "qa_thumb_${it.id}" },
                    ) { item ->
                        val itemVpKey = VisualQaOrganizer.normalizeViewportKey(item.viewport, item.name)
                        val itemRoundIdx = organized.rounds.indexOfFirst { r ->
                            r.slotsByViewport[itemVpKey]?.allAttachments?.any { it.id == item.id } == true
                        }
                        val isCurrent = itemRoundIdx == safeRoundIdx &&
                            itemVpKey == activeViewportKey &&
                            (item.id == activeSlot.primaryAttachment.id ||
                                item.id == activeSlot.before?.id ||
                                item.id == activeSlot.after?.id)
                        val phase = VisualQaOrganizer.cleanPhaseLabel(item.badgeLabel)
                        val phaseColor = when {
                            phase.equals("Before", ignoreCase = true) -> colors.amber
                            phase.equals("After", ignoreCase = true) -> colors.emerald
                            else -> colors.violet
                        }

                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.card)
                                .border(
                                    width = if (isCurrent) 2.dp else 1.dp,
                                    color = if (isCurrent) colors.primary else colors.border,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable {
                                    if (itemRoundIdx >= 0) {
                                        selectedRoundIdx = itemRoundIdx
                                        selectedViewportKey = itemVpKey
                                        val nextSlot = organized.rounds[itemRoundIdx].slotsByViewport[itemVpKey]
                                        if (nextSlot?.hasPair == true) {
                                            compareMode = when {
                                                item.id == nextSlot.before?.id -> QaCompareMode.BEFORE
                                                item.id == nextSlot.after?.id -> QaCompareMode.AFTER
                                                else -> QaCompareMode.SIDE_BY_SIDE
                                            }
                                        }
                                    }
                                }
                                .testTag("visual_qa_thumb_${item.id}"),
                        ) {
                            StudioCoilAttachmentImage(
                                attachment = item,
                                contentDescription = VisualQaOrganizer.buildCleanCaptureTitle(item),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color.Black.copy(alpha = 0.72f),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(3.dp),
                            ) {
                                Text(
                                    text = VisualQaOrganizer.viewportShortBadge(itemVpKey),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .background(phaseColor),
                            )
                        }
                    }
                }
            }

            // 5.5 Compact Visual & Performance QA Telemetry Badge
            activeSlot.primaryAttachment.qaMetricsSummary?.takeIf { it.isNotBlank() }?.let { qaMetrics ->
                val isClean = qaMetrics.startsWith("Overflow 0px • Img OK • Clip 0")
                val badgeAccent = if (isClean) colors.emerald else colors.amber
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = badgeAccent.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, badgeAccent.copy(alpha = 0.32f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("visual_qa_metrics_badge"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(badgeAccent),
                        )
                        Text(
                            text = qaMetrics,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = badgeAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 6. Clean Human-Readable Metadata Footer (no raw filename or asset-save clutter)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Visibility,
                        contentDescription = null,
                        tint = colors.mutedForeground,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = buildString {
                            append(activeRound.title)
                            activeRound.routeLabel?.takeIf { it.isNotBlank() && it != "/" }?.let {
                                append(" • ")
                                append(it)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = StudioFormatUtils.formatBytes(activeSlot.primaryAttachment.size),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.mutedForeground,
                )
            }
        }
    }
}

@Composable
private fun QaStageThumbnailTile(
    attachment: Attachment,
    badgeText: String,
    badgeColor: Color,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.card,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
        modifier = modifier
            .height(176.dp)
            .clickable(onClick = onClick)
            .testTag("visual_qa_preview_${attachment.id}"),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            StudioCoilAttachmentImage(
                attachment = attachment,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = badgeColor.copy(alpha = 0.92f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.62f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ZoomIn,
                    contentDescription = "Perbesar $badgeText",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(4.dp)
                        .size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun QaSingleStage(
    attachment: Attachment,
    badgeText: String,
    badgeColor: Color,
    viewportTitle: String,
    onClick: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 164.dp, max = 236.dp)
            .clickable(onClick = onClick)
            .testTag("visual_qa_single_${attachment.id}"),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            StudioCoilAttachmentImage(
                attachment = attachment,
                contentDescription = "$badgeText $viewportTitle",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 164.dp, max = 236.dp),
            )
            Surface(
                shape = RoundedCornerShape(7.dp),
                color = badgeColor.copy(alpha = 0.92f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(7.dp),
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ZoomIn,
                        contentDescription = "Perbesar tangkapan layar",
                        tint = Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "Zoom",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun BeforeAfterSplitStage(
    beforeAtt: Attachment,
    afterAtt: Attachment,
    viewportTitle: String,
    onOpenFullscreen: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var splitFraction by remember(beforeAtt.id, afterAtt.id) { mutableFloatStateOf(0.5f) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.background)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
            .pointerInput(beforeAtt.id, afterAtt.id) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    val widthPx = size.width.coerceAtLeast(1).toFloat()
                    splitFraction = (splitFraction + dragAmount / widthPx).coerceIn(0.06f, 0.94f)
                }
            }
            .testTag("visual_qa_split_slider"),
    ) {
        val handleOffsetX = (maxWidth * splitFraction) - 14.dp

        StudioCoilAttachmentImage(
            attachment = afterAtt,
            contentDescription = "After $viewportTitle",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val splitPx = size.width * splitFraction
                    clipRect(left = 0f, top = 0f, right = splitPx, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            StudioCoilAttachmentImage(
                attachment = beforeAtt,
                contentDescription = "Before $viewportTitle",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Divider line & centered drag pill
        Box(
            modifier = Modifier
                .offset(x = maxWidth * splitFraction - 1.dp)
                .fillMaxHeight()
                .width(2.dp)
                .background(Color.White.copy(alpha = 0.92f)),
        )
        Surface(
            shape = CircleShape,
            color = colors.cardElevated,
            border = BorderStroke(1.5.dp, Color.White),
            modifier = Modifier
                .offset(x = handleOffsetX)
                .align(Alignment.CenterStart)
                .size(28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                    contentDescription = "Geser perbandingan Before dan After",
                    tint = colors.foreground,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(6.dp),
            color = colors.amber.copy(alpha = 0.92f),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp),
        ) {
            Text(
                text = "BEFORE",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.emerald.copy(alpha = 0.92f),
            ) {
                Text(
                    text = "AFTER",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier.clickable(onClick = onOpenFullscreen),
            ) {
                Icon(
                    imageVector = Icons.Filled.ZoomIn,
                    contentDescription = "Buka galeri fullscreen",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(5.dp)
                        .size(13.dp),
                )
            }
        }
    }
}

private fun viewportIcon(viewportKey: String): ImageVector = when (viewportKey) {
    "desktop" -> Icons.Filled.DesktopWindows
    "tablet" -> Icons.Filled.TabletAndroid
    "mobile" -> Icons.Filled.Smartphone
    else -> Icons.Filled.Visibility
}
