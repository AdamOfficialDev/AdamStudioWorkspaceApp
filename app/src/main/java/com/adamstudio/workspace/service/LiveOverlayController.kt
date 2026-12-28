package com.adamstudio.workspace.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.adamstudio.workspace.MainActivity
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlin.math.abs

/**
 * Renders a compact, draggable floating Gemini Live overlay (`TYPE_APPLICATION_OVERLAY`)
 * so users can navigate to the home screen and other apps while seeing live status
 * and controlling mute / reopen / stop in real time.
 *
 * Uses standard Android Views on the main thread with zero deceptive system-UI mimicry.
 */
open class LiveOverlayController(
    private val context: Context,
) {
    private val appContext = context.applicationContext
    private val windowManager: WindowManager? = appContext.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootContainer: LinearLayout? = null
    private var collapsedPill: LinearLayout? = null
    private var expandedCard: LinearLayout? = null
    private var statusDot: View? = null
    private var pillLabel: TextView? = null
    private var expandedTitle: TextView? = null
    private var expandedMeta: TextView? = null
    private var muteButton: TextView? = null
    private var pulseAnimator: ObjectAnimator? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isExpanded = false
    private var isShowing = false
    private var currentState: LiveSessionUiState = LiveSessionUiState()

    var onToggleMute: (() -> Unit)? = null
    var onOpenApp: (() -> Unit)? = null
    var onStopSession: (() -> Unit)? = null

    open fun canDrawOverlays(): Boolean = runCatching {
        Settings.canDrawOverlays(appContext)
    }.getOrDefault(false)

    open fun isVisible(): Boolean = isShowing

    open fun showOrUpdate(state: LiveSessionUiState) {
        currentState = state
        mainHandler.post {
            if (!canDrawOverlays()) {
                removeOverlayInternal()
                return@post
            }
            if (!isShowing) {
                attachOverlayInternal()
            }
            bindStateInternal(state)
        }
    }

    open fun hide() {
        mainHandler.post {
            removeOverlayInternal()
        }
    }

    private fun attachOverlayInternal() {
        val wm = windowManager ?: return
        removeOverlayInternal()

        val density = appContext.resources.displayMetrics.density
        val screenWidth = appContext.resources.displayMetrics.widthPixels

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - (140 * density).toInt()).coerceAtLeast(16)
            y = (160 * density).toInt()
        }
        layoutParams = params

        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // 1. Collapsed floating pill (draggable, snaps to nearest horizontal edge)
        val dot = View(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_EMERALD)
            }
        }
        statusDot = dot

        val label = TextView(appContext).apply {
            text = "LIVE"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
        }
        pillLabel = label

        val pill = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(14), dp(10), dp(16), dp(10))
            elevation = dp(10).toFloat()
            background = buildRoundedBg(COLOR_SURFACE_DARK, COLOR_EMERALD, dp(24).toFloat(), dp(1.5f))
            contentDescription = "Overlay Gemini Live — ketuk untuk kontrol atau geser posisi"
            addView(dot)
            addView(label)
        }
        collapsedPill = pill
        attachDragAndTapListener(pill)

        // 2. Expanded floating control card
        val headerRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val titleCol = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleView = TextView(appContext).apply {
            text = "Gemini Live"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
        }
        expandedTitle = titleView

        val metaView = TextView(appContext).apply {
            text = "Layar aktif"
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
        }
        expandedMeta = metaView
        titleCol.addView(titleView)
        titleCol.addView(metaView)

        val collapseBtn = ImageButton(appContext).apply {
            setImageResource(android.R.drawable.arrow_down_float)
            setColorFilter(COLOR_TEXT_MUTED)
            background = null
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = "Perkecil overlay Live"
            setOnClickListener {
                isExpanded = false
                updateVisibilityMode()
            }
        }
        headerRow.addView(titleCol)
        headerRow.addView(collapseBtn)

        val actionsRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
        }

        val muteBtn = buildActionPill(
            text = "Bisukan",
            bgColor = COLOR_SECONDARY,
            textColor = COLOR_TEXT_PRIMARY,
            onClick = { onToggleMute?.invoke() },
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) }
        }
        muteButton = muteBtn

        val openBtn = buildActionPill(
            text = "Buka",
            bgColor = COLOR_PRIMARY_SOFT,
            textColor = COLOR_PRIMARY,
            onClick = {
                isExpanded = false
                updateVisibilityMode()
                onOpenApp?.invoke()
                openMainApp(appContext)
            },
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) }
        }

        val stopBtn = buildActionPill(
            text = "Akhiri",
            bgColor = COLOR_DESTRUCTIVE_SOFT,
            textColor = COLOR_DESTRUCTIVE,
            onClick = {
                onStopSession?.invoke()
                removeOverlayInternal()
            },
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }

        actionsRow.addView(muteBtn)
        actionsRow.addView(openBtn)
        actionsRow.addView(stopBtn)

        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(248)
            setPadding(dp(14), dp(8), dp(10), dp(12))
            elevation = dp(12).toFloat()
            background = buildRoundedBg(COLOR_SURFACE_DARK, COLOR_EMERALD, dp(18).toFloat(), dp(1.5f))
            visibility = View.GONE
            addView(headerRow)
            addView(actionsRow)
        }
        expandedCard = card
        attachDragAndTapListener(headerRow, toggleExpandOnTap = false)

        container.addView(pill)
        container.addView(card)

        val added = runCatching {
            wm.addView(container, params)
            true
        }.getOrDefault(false)

        if (added) {
            rootContainer = container
            isShowing = true
            isExpanded = false
            startPulseAnimation(dot)
        }
    }

    private fun bindStateInternal(state: LiveSessionUiState) {
        val accent = when {
            state.connectionState == LiveConnectionState.ERROR -> COLOR_DESTRUCTIVE
            state.pendingActionApproval != null -> COLOR_AMBER
            state.isPrivacyPaused -> COLOR_AMBER
            state.isExecutingAction -> COLOR_ACTION_VIOLET
            state.connectionState == LiveConnectionState.CONNECTING ||
                state.connectionState == LiveConnectionState.RECONNECTING -> COLOR_AMBER
            state.isMicMuted -> COLOR_DESTRUCTIVE
            state.isModelSpeaking -> COLOR_SPEAKING
            else -> COLOR_EMERALD
        }

        val shortText = when {
            state.connectionState == LiveConnectionState.CONNECTING -> "Hubung…"
            state.connectionState == LiveConnectionState.RECONNECTING -> "Coba ulang"
            state.connectionState == LiveConnectionState.ERROR -> "Error"
            state.pendingActionApproval != null -> "Konfirmasi"
            state.isPrivacyPaused -> "Privasi"
            state.isExecutingAction -> state.lastDeviceAction.ifBlank { "Aksi…" }.take(18)
            state.isModelSpeaking -> "Bicara…"
            state.isMicMuted -> "Bisukan"
            state.lastDeviceAction.isNotBlank() && state.deviceActionsExecuted > 0 -> state.lastDeviceAction.take(18)
            state.isScreenSharing -> "LIVE · Layar"
            else -> "LIVE"
        }

        (statusDot?.background as? GradientDrawable)?.setColor(accent)
        collapsedPill?.background = buildRoundedBg(COLOR_SURFACE_DARK, accent, dp(24).toFloat(), dp(1.5f))
        expandedCard?.background = buildRoundedBg(COLOR_SURFACE_DARK, accent, dp(18).toFloat(), dp(1.5f))
        pillLabel?.text = shortText
        expandedTitle?.text = when {
            state.pendingActionApproval != null -> "Menunggu konfirmasi pengguna"
            state.isPrivacyPaused -> "Privasi · Layar dijeda"
            state.isExecutingAction -> state.lastDeviceAction.ifBlank { "Menjalankan aksi…" }.take(28)
            state.lastDeviceAction.isNotBlank() -> state.lastDeviceAction.take(28)
            state.isModelSpeaking -> "Gemini Live · Bicara"
            state.isScreenSharing -> "Gemini Live · Layar Aktif"
            state.connectionState == LiveConnectionState.LIVE -> "Gemini Live · Suara"
            else -> "Gemini Live"
        }
        val duration = StudioFormatUtils.formatDuration(state.elapsedSeconds).ifBlank { "0:00" }
        val shortApp = state.foregroundPackage
            .substringAfterLast('.')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        val metaParts = buildList {
            add(duration)
            if (shortApp.isNotBlank()) add(shortApp)
            if (state.framesSent > 0) add("${state.framesSent} fr")
            if (state.deviceActionsExecuted > 0) add("aksi ${state.deviceActionsExecuted}")
            if (state.audioOutputLabel.isNotBlank()) add(state.audioOutputLabel)
        }
        expandedMeta?.text = metaParts.joinToString(" · ")

        muteButton?.text = if (state.isMicMuted) "Nyalakan" else "Bisukan"
        muteButton?.setTextColor(if (state.isMicMuted) COLOR_DESTRUCTIVE else COLOR_TEXT_PRIMARY)
        muteButton?.background = buildRoundedBg(
            if (state.isMicMuted) COLOR_DESTRUCTIVE_SOFT else COLOR_SECONDARY,
            if (state.isMicMuted) COLOR_DESTRUCTIVE else COLOR_BORDER,
            dp(12).toFloat(),
            dp(1f),
        )

        updateVisibilityMode()
    }

    private fun updateVisibilityMode() {
        collapsedPill?.visibility = if (isExpanded) View.GONE else View.VISIBLE
        expandedCard?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        val container = rootContainer ?: return
        val params = layoutParams ?: return
        runCatching {
            val screenWidth = appContext.resources.displayMetrics.widthPixels
            if (isExpanded) {
                val estWidth = dp(264)
                if (params.x + estWidth > screenWidth - dp(12)) {
                    params.x = (screenWidth - estWidth - dp(12)).coerceAtLeast(dp(12))
                }
            }
            windowManager?.updateViewLayout(container, params)
        }
    }

    private fun attachDragAndTapListener(view: View, toggleExpandOnTap: Boolean = true) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        view.setOnTouchListener { v, event ->
            val params = layoutParams ?: return@setOnTouchListener false
            val container = rootContainer ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                    }
                    params.x = initialX + dx
                    params.y = (initialY + dy).coerceAtLeast(dp(24))
                    runCatching { windowManager?.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && toggleExpandOnTap) {
                        v.performClick()
                        isExpanded = !isExpanded
                        updateVisibilityMode()
                    } else if (moved) {
                        snapToNearestHorizontalEdge(container, params)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapToNearestHorizontalEdge(container: View, params: WindowManager.LayoutParams) {
        val metrics = appContext.resources.displayMetrics
        val margin = dp(12)
        val width = container.width.takeIf { it > 0 } ?: dp(120)
        val centerX = params.x + width / 2
        val targetX = if (centerX < metrics.widthPixels / 2) {
            margin
        } else {
            (metrics.widthPixels - width - margin).coerceAtLeast(margin)
        }
        val maxY = (metrics.heightPixels - dp(120)).coerceAtLeast(dp(48))
        params.x = targetX
        params.y = params.y.coerceIn(dp(36), maxY)
        runCatching { windowManager?.updateViewLayout(container, params) }
    }

    private fun startPulseAnimation(dot: View) {
        pulseAnimator?.cancel()
        pulseAnimator = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.35f).apply {
            duration = 900L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun removeOverlayInternal() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        val view = rootContainer
        rootContainer = null
        collapsedPill = null
        expandedCard = null
        statusDot = null
        pillLabel = null
        expandedTitle = null
        expandedMeta = null
        muteButton = null
        layoutParams = null
        isShowing = false
        isExpanded = false
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    private fun buildActionPill(
        text: String,
        bgColor: Int,
        textColor: Int,
        onClick: () -> Unit,
    ): TextView = TextView(appContext).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = buildRoundedBg(bgColor, COLOR_BORDER, dp(12).toFloat(), dp(1f))
        setPadding(dp(8), dp(8), dp(8), dp(8))
        minimumHeight = dp(48)
        setOnClickListener { onClick() }
    }

    private fun buildRoundedBg(fill: Int, stroke: Int, radiusPx: Float, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            setStroke(strokePx, stroke)
        }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).toInt()
    private fun dp(value: Float): Int = (value * appContext.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    companion object {
        private val COLOR_SURFACE_DARK = Color.parseColor("#EE11151D")
        private val COLOR_SECONDARY = Color.parseColor("#FF1F2735")
        private val COLOR_BORDER = Color.parseColor("#553A465C")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#FFF4F7FB")
        private val COLOR_TEXT_MUTED = Color.parseColor("#FFA6B3C8")
        private val COLOR_EMERALD = Color.parseColor("#FF10B981")
        private val COLOR_SPEAKING = Color.parseColor("#FF22D3EE")
        private val COLOR_ACTION_VIOLET = Color.parseColor("#FFA78BFA")
        private val COLOR_AMBER = Color.parseColor("#FFF59E0B")
        private val COLOR_PRIMARY = Color.parseColor("#FF8AB4F8")
        private val COLOR_PRIMARY_SOFT = Color.parseColor("#2A4E8CFF")
        private val COLOR_DESTRUCTIVE = Color.parseColor("#FFEF4444")
        private val COLOR_DESTRUCTIVE_SOFT = Color.parseColor("#2EEF4444")

        fun buildOverlayPermissionIntent(context: Context): Intent {
            return Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun navigateToHome(context: Context) {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            runCatching { context.startActivity(homeIntent) }
        }

        fun openMainApp(context: Context) {
            val openIntent = Intent(context.applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            runCatching { context.startActivity(openIntent) }
        }
    }
}
