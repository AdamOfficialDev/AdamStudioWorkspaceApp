package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity

@Composable
fun EmergentClarificationCard(
    clarification: EmergentClarification,
    onSubmit: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val haptic = LocalHapticFeedback.current
    val accent = colors.emerald

    val selectedOptions = remember(clarification.id) { mutableStateMapOf<String, Set<String>>() }
    val customInputs = remember(clarification.id) { mutableStateMapOf<String, String>() }
    var localSubmitted by remember(clarification.id) { mutableStateOf(clarification.submitted) }
    var localSubmittedSummary by remember(clarification.id) { mutableStateOf(clarification.submittedSummary) }
    var submittedExpanded by remember(clarification.id) { mutableStateOf(false) }
    val isSubmitted = clarification.submitted || localSubmitted
    val effectiveSummary = clarification.submittedSummary?.takeIf { it.isNotBlank() } ?: localSubmittedSummary
    LaunchedEffect(clarification.submitted, clarification.submittedSummary) {
        if (clarification.submitted) {
            localSubmitted = true
            submittedExpanded = false
        }
        if (!clarification.submittedSummary.isNullOrBlank()) {
            localSubmittedSummary = clarification.submittedSummary
        }
    }

    val totalQuestions = clarification.questions.size
    val answeredCount = clarification.questions.count { q ->
        !selectedOptions[q.id].isNullOrEmpty() || !customInputs[q.id]?.trim().isNullOrEmpty()
    }
    val hasAnyRecommended = remember(clarification.questions) {
        clarification.questions.any { q -> q.options.any { it.recommended } }
    }
    val progressRatio by animateFloatAsState(
        targetValue = when {
            isSubmitted -> 1f
            totalQuestions > 0 -> (answeredCount.toFloat() / totalQuestions.toFloat()).coerceIn(0.04f, 1f)
            else -> 1f
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "clarification_progress",
    )

    val questionsScrollState = rememberScrollState()

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    accent.copy(alpha = 0.56f),
                    colors.border,
                    colors.border.copy(alpha = 0.78f),
                ),
            ),
        ),
        shadowElevation = if (colors.isDark) 8.dp else 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.13f),
                                accent.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.22f, 0f),
                            radius = size.width * 0.72f,
                        ),
                        radius = size.width * 0.72f,
                        center = Offset(size.width * 0.22f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = accent, alpha = 0.9f, height = 1.5.dp)

                // 1. Editorial Hero Header
                Column(
                    modifier = Modifier.padding(horizontal = density.bubblePaddingH, vertical = density.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(density.compactPadding),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        Box(modifier = Modifier.size(40.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                accent.copy(alpha = 0.24f),
                                                accent.copy(alpha = 0.08f),
                                            ),
                                        ),
                                        RoundedCornerShape(13.dp),
                                    )
                                    .border(1.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isSubmitted) Icons.Filled.CheckCircle else Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            if (!isSubmitted) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp),
                                ) {
                                    PulsingStatusDot(color = accent, active = true, size = 7.dp)
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "EMERGENT BRIEF",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    letterSpacing = 0.8.sp,
                                    color = accent,
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = accent.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.36f)),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (!isSubmitted) {
                                            PulsingStatusDot(color = accent, active = true, size = 5.dp)
                                        }
                                        Text(
                                            text = when {
                                                isSubmitted -> "CONFIRMED"
                                                totalQuestions > 0 -> "$answeredCount/$totalQuestions TERJAWAB"
                                                else -> "SIAP"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                        )
                                    }
                                }
                            }

                            Text(
                                text = clarification.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.foreground,
                                maxLines = if (isSubmitted && !submittedExpanded) 1 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                            )

                            if (!isSubmitted || submittedExpanded) {
                                clarification.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                                    MarkdownInlineText(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                                        color = colors.mutedForeground,
                                    )
                                }
                            }
                        }
                    }

                    // 2. AI Architecture Recommendation Banner (when provided)
                    if (!isSubmitted && !clarification.recommendation.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = colors.background.copy(alpha = 0.62f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.34f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.AutoFixHigh,
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "REKOMENDASI ARSITEKTUR AI",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                        )
                                    }
                                    if (hasAnyRecommended) {
                                        StudioInteractiveSurface(
                                            onClick = {
                                                clarification.questions.forEach { q ->
                                                    val recIds = q.options.filter { it.recommended }.map { it.id }
                                                    val picks = when {
                                                        q.type == "multiple" && recIds.isNotEmpty() -> recIds.toSet()
                                                        recIds.isNotEmpty() -> setOf(recIds.first())
                                                        q.options.isNotEmpty() -> setOf(q.options.first().id)
                                                        else -> emptySet()
                                                    }
                                                    if (picks.isNotEmpty()) {
                                                        selectedOptions[q.id] = picks
                                                    }
                                                }
                                            },
                                            shape = RoundedCornerShape(50),
                                            color = accent.copy(alpha = 0.14f),
                                            borderColor = accent.copy(alpha = 0.4f),
                                            pressedScale = 0.94f,
                                        ) {
                                            Text(
                                                text = "Auto-isi Rekomendasi",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accent,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                                MarkdownInlineText(
                                    text = clarification.recommendation,
                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.5.sp),
                                    color = colors.foreground.copy(alpha = 0.9f),
                                )
                            }
                        }
                    }

                    // 3. Completion Progress Bar (for multi-question specs)
                    if (!isSubmitted && totalQuestions > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(colors.background.copy(alpha = 0.9f))
                                    .border(0.5.dp, colors.border, CircleShape),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progressRatio)
                                        .height(5.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(accent.copy(alpha = 0.72f), accent),
                                            ),
                                        ),
                                )
                            }
                            Text(
                                text = if (answeredCount == totalQuestions) {
                                    "Semua pertanyaan telah diisi. Siap bangun aplikasi."
                                } else {
                                    "Opsional: bagian yang belum dipilih otomatis memakai rekomendasi AI."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = if (answeredCount == totalQuestions) accent else colors.mutedForeground,
                            )
                        }
                    }
                }

                if (isSubmitted) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f))
                    val rawSummary = effectiveSummary.orEmpty().ifBlank { "Jawaban klarifikasi dikirim." }
                    val parsedBullets = remember(rawSummary) {
                        rawSummary.lineSequence()
                            .map { it.trim() }
                            .filter { it.startsWith("- ") }
                            .map { line ->
                                val body = line.removePrefix("- ").trim()
                                val colon = body.indexOf(':')
                                if (colon > 0) {
                                    body.substring(0, colon).trim() to body.substring(colon + 1).trim()
                                } else {
                                    "" to body
                                }
                            }
                            .toList()
                    }

                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { submittedExpanded = !submittedExpanded }
                                .testTag("clarification_submitted_toggle")
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Icon(Icons.Filled.CheckCircle, null, tint = accent, modifier = Modifier.size(16.dp))
                                Text(
                                    text = if (parsedBullets.isNotEmpty()) {
                                        "Spesifikasi Terpilih (${parsedBullets.size})"
                                    } else {
                                        "Instruksi Terkonfirmasi"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                            }
                            Icon(
                                imageVector = if (submittedExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        AnimatedVisibility(visible = submittedExpanded) {
                            Surface(
                                shape = RoundedCornerShape(13.dp),
                                color = colors.background.copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.3f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (parsedBullets.isNotEmpty()) {
                                    val sumScroll = rememberScrollState()
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 220.dp)
                                            .verticalScroll(sumScroll)
                                            .studioVerticalScrollbar(
                                                scrollState = sumScroll,
                                                thumbColor = accent,
                                                trackColor = colors.border.copy(alpha = 0.25f),
                                            )
                                            .padding(11.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        parsedBullets.forEach { (qLabel, aLabel) ->
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                if (qLabel.isNotBlank()) {
                                                    Text(
                                                        text = qLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontSize = 10.5.sp,
                                                        color = colors.mutedForeground,
                                                    )
                                                }
                                                Text(
                                                    text = aLabel,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = accent,
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    MarkdownInlineText(
                                        text = rawSummary,
                                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                        color = colors.foreground,
                                        modifier = Modifier.padding(11.dp),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                    // 4. Scrollable Questions Viewport with Visible Scrollbar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 430.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(questionsScrollState)
                                .studioVerticalScrollbar(
                                    scrollState = questionsScrollState,
                                    thumbColor = accent,
                                    trackColor = colors.border.copy(alpha = 0.28f),
                                )
                                .padding(horizontal = density.cardPadding, vertical = density.itemSpacing),
                            verticalArrangement = Arrangement.spacedBy(density.itemSpacing),
                        ) {
                            clarification.questions.forEachIndexed { qIdx, q ->
                                val isMultiple = q.type == "multiple"
                                val curSet = selectedOptions[q.id].orEmpty()
                                val customVal = customInputs[q.id].orEmpty()
                                val isAnswered = curSet.isNotEmpty() || customVal.isNotBlank()

                                Surface(
                                    shape = RoundedCornerShape(15.dp),
                                    color = colors.background.copy(alpha = 0.56f),
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (isAnswered) accent.copy(alpha = 0.4f) else colors.border,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        // Question Header with Step Badge + Type Tag
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (isAnswered) accent.copy(alpha = 0.18f) else colors.secondary,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (isAnswered) accent.copy(alpha = 0.45f) else colors.border,
                                                ),
                                            ) {
                                                Text(
                                                    text = "%02d".format(qIdx + 1),
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isAnswered) accent else colors.mutedForeground,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                                )
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                MarkdownInlineText(
                                                    text = q.question,
                                                    style = MaterialTheme.typography.labelLarge.copy(lineHeight = 18.sp),
                                                    color = colors.foreground,
                                                )
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = colors.secondary,
                                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                                            ) {
                                                Text(
                                                    text = when (q.type) {
                                                        "multiple" -> "MULTI"
                                                        "input" -> "INPUT"
                                                        else -> "PILIH 1"
                                                    },
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 8.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.mutedForeground,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }

                                        // Options List with Radio / Checkbox Indicators
                                        q.options.forEach { opt ->
                                            val isChosen = curSet.contains(opt.id)
                                            val optBg by animateColorAsState(
                                                targetValue = when {
                                                    isChosen -> accent.copy(alpha = 0.14f)
                                                    opt.recommended -> colors.card.copy(alpha = 0.92f)
                                                    else -> colors.card.copy(alpha = 0.65f)
                                                },
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                label = "clar_opt_bg",
                                            )
                                            val optBorder by animateColorAsState(
                                                targetValue = when {
                                                    isChosen -> accent
                                                    opt.recommended -> accent.copy(alpha = 0.34f)
                                                    else -> colors.border.copy(alpha = 0.85f)
                                                },
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                label = "clar_opt_border",
                                            )

                                            StudioInteractiveSurface(
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    selectedOptions[q.id] = if (isMultiple) {
                                                        if (isChosen) curSet - opt.id else curSet + opt.id
                                                    } else {
                                                        setOf(opt.id)
                                                    }
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                color = optBg,
                                                borderColor = optBorder,
                                                borderWidth = if (isChosen) 1.4.dp else 1.dp,
                                                pressedScale = 0.98f,
                                                hapticEnabled = false,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 11.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.Top,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    // Animated Radio / Checkbox Control
                                                    Box(
                                                        modifier = Modifier
                                                            .padding(top = 1.dp)
                                                            .size(19.dp)
                                                            .clip(if (isMultiple) RoundedCornerShape(6.dp) else CircleShape)
                                                            .background(
                                                                if (isChosen) accent else colors.background.copy(alpha = 0.8f),
                                                            )
                                                            .border(
                                                                width = 1.4.dp,
                                                                color = if (isChosen) accent else colors.mutedForeground.copy(alpha = 0.55f),
                                                                shape = if (isMultiple) RoundedCornerShape(6.dp) else CircleShape,
                                                            ),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        if (isChosen) {
                                                            if (isMultiple) {
                                                                Icon(
                                                                    imageVector = Icons.Filled.Check,
                                                                    contentDescription = null,
                                                                    tint = colors.primaryForeground,
                                                                    modifier = Modifier.size(13.dp),
                                                                )
                                                            } else {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(7.dp)
                                                                        .background(colors.primaryForeground, CircleShape),
                                                                )
                                                            }
                                                        }
                                                    }

                                                    Column(
                                                        modifier = Modifier.weight(1f),
                                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            Text(
                                                                text = opt.label,
                                                                style = MaterialTheme.typography.labelMedium,
                                                                fontWeight = if (isChosen) FontWeight.Bold else FontWeight.SemiBold,
                                                                color = if (isChosen) colors.foreground else colors.foreground.copy(alpha = 0.92f),
                                                                modifier = Modifier.weight(1f, fill = false),
                                                            )
                                                            if (opt.recommended) {
                                                                Surface(
                                                                    shape = RoundedCornerShape(50),
                                                                    color = accent.copy(alpha = 0.14f),
                                                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                                                                ) {
                                                                    Row(
                                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                                                        verticalAlignment = Alignment.CenterVertically,
                                                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                                    ) {
                                                                        Box(
                                                                            modifier = Modifier
                                                                                .size(4.5.dp)
                                                                                .background(accent, CircleShape),
                                                                        )
                                                                        Text(
                                                                            text = "Rekomendasi",
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            fontSize = 9.5.sp,
                                                                            fontWeight = FontWeight.SemiBold,
                                                                            color = accent,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        opt.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                                            MarkdownInlineText(
                                                                text = desc,
                                                                style = MaterialTheme.typography.bodySmall.copy(
                                                                    fontSize = 11.5.sp,
                                                                    lineHeight = 16.sp,
                                                                ),
                                                                color = colors.mutedForeground,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        if (q.allowCustomInput || q.type == "input") {
                                            StudioInputField(
                                                value = customVal,
                                                onValueChange = { customInputs[q.id] = it },
                                                placeholder = q.placeholder ?: "Tambahkan detail / preferensi kustom…",
                                                leadingIcon = Icons.Filled.Edit,
                                                singleLine = false,
                                                minLines = 1,
                                                maxLines = 3,
                                                accent = accent,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                    // 5. Sticky Bottom Action Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        StudioSecondaryButton(
                            text = "Pakai AI",
                            icon = Icons.Filled.AutoAwesome,
                            onClick = {
                                val summaryText = "Langsung bangun aplikasi dengan semua rekomendasi arsitektur AI terbaikmu."
                                localSubmitted = true
                                localSubmittedSummary = summaryText
                                submittedExpanded = false
                                onSubmit(summaryText)
                            },
                            tint = colors.foreground,
                            borderColor = colors.border,
                            modifier = Modifier
                                .weight(0.88f)
                                .testTag("submit_clarification_ai_button"),
                        )
                        StudioPrimaryButton(
                            text = "Bangun Sekarang",
                            icon = Icons.Filled.RocketLaunch,
                            accent = colors.emerald,
                            onClick = {
                                val summary = clarification.questions.joinToString("\n") { q ->
                                    val picked = selectedOptions[q.id].orEmpty().mapNotNull { id ->
                                        q.options.find { it.id == id }?.label
                                    }
                                    val custom = customInputs[q.id]?.trim().orEmpty()
                                    val combined = (picked + listOfNotNull(custom.ifBlank { null })).ifEmpty {
                                        listOf(
                                            q.options.firstOrNull { it.recommended }?.label
                                                ?: q.options.firstOrNull()?.label
                                                ?: "Rekomendasi default AI",
                                        )
                                    }
                                    "- ${q.question}: ${combined.joinToString(", ")}"
                                }
                                val summaryText = "Berikut spesifikasi yang saya pilih:\n$summary\n\nSilakan bangun aplikasinya sekarang."
                                localSubmitted = true
                                localSubmittedSummary = summaryText
                                submittedExpanded = false
                                onSubmit(summaryText)
                            },
                            modifier = Modifier
                                .weight(1.32f)
                                .testTag("submit_clarification_button"),
                        )
                    }
                }
            }
        }
    }
}
