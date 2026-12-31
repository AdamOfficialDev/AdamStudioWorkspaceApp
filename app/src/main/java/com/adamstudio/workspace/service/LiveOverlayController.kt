package com.adamstudio.workspace.service

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.MainActivity
import com.adamstudio.workspace.R
import com.adamstudio.workspace.audio.LiveAudioSource
import com.adamstudio.workspace.audio.LiveAudioTelemetry
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveNetworkBadgeTier
import com.adamstudio.workspace.data.model.LiveSessionUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Overhauled floating Gemini Live HUD overlay (`TYPE_APPLICATION_OVERLAY`):
 * - Obsidian glass collapsed pill with animated 4-bar equalizer, word-boundary-safe labels,
 *   magnetic edge-snapping, drag tactile feedback, and gentle idle auto-dim.
 * - Expanded HUD card with custom vector-style icons, WebRTC/WS & signal badges, live 2-line
 *   caption strip, inline `Tolak` / `Izinkan` confirmation bar (auto-expands on sensitive
 *   actions), and 4-action icon dock (`Bisukan`, `Jeda Layar`, `Buka`, `Akhiri`).
 * - Snapshot diffing prevents redundant View mutations and WindowManager.updateViewLayout IPC.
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
    private val overlayDisplayManager: DisplayManager? = appContext.getSystemService(DisplayManager::class.java)
    private var displayListenerRegistered = false

    private val overlayDisplayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY || displayId == Display.INVALID_DISPLAY) {
                mainHandler.post { relayoutForCurrentBounds() }
            }
        }
    }

    private var pillIcon: OverlayIconView? = null
    private var pillArcCore: JarvisArcCoreView? = null
    private var pillEqualizer: OverlayEqualizerView? = null
    private var pillLabel: TextView? = null
    private var pillMicDot: View? = null
    private var pillCancelButton: LinearLayout? = null

    private var expandedDot: View? = null
    private var expandedTitle: TextView? = null
    private var expandedTransportBadge: TextView? = null
    private var expandedQualityBadge: TextView? = null
    private var expandedMeta: TextView? = null
    private var expandedSpectrum: OverlayEqualizerView? = null
    private var captionBox: LinearLayout? = null
    private var captionRoleLabel: TextView? = null
    private var captionText: TextView? = null
    private var approvalContainer: LinearLayout? = null
    private var approvalReasonText: TextView? = null
    private var cancelActionContainer: LinearLayout? = null

    private var muteButton: LinearLayout? = null
    private var muteIcon: OverlayIconView? = null
    private var muteLabel: TextView? = null
    private var screenButton: LinearLayout? = null
    private var screenIcon: OverlayIconView? = null
    private var screenLabel: TextView? = null

    private var pulseAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastAppliedExpanded: Boolean = false
    private var lastAppliedX: Int = 0
    private var lastAppliedY: Int = 0
    private var lastSnapshot: LiveOverlaySnapshot? = null
    private var autoExpandedForApprovalKey: String? = null
    private var isExpanded = false
    private var isShowing = false
    private var isDimmed = false
    @Volatile
    private var lastAttachError: String? = null

    private val idleDimRunnable = Runnable {
        val snap = lastSnapshot ?: return@Runnable
        if (!isShowing || !LiveOverlayFormatter.shouldAutoDim(snap, isExpanded)) return@Runnable
        isDimmed = true
        rootContainer?.animate()?.alpha(IDLE_DIM_ALPHA)?.setDuration(260L)?.start()
    }

    var onToggleMute: (() -> Unit)? = null
    var onStopScreenShare: (() -> Unit)? = null
    var onOpenApp: (() -> Unit)? = null
    var onStopSession: (() -> Unit)? = null
    var onApproveAction: (() -> Unit)? = null
    var onDenyAction: (() -> Unit)? = null
    var onCancelAction: (() -> Unit)? = null
    var onOverlayStatusChanged: ((visible: Boolean, error: String?) -> Unit)? = null

    open fun canDrawOverlays(): Boolean = runCatching {
        Settings.canDrawOverlays(appContext)
    }.getOrDefault(false)

    open fun isVisible(): Boolean = isShowing

    fun lastAttachError(): String? = lastAttachError

    open fun showOrUpdate(state: LiveSessionUiState) {
        val snapshot = LiveOverlayFormatter.buildSnapshot(state)
        mainHandler.post {
            if (!canDrawOverlays()) {
                removeOverlayInternal()
                return@post
            }
            if (!isShowing) {
                attachOverlayInternal()
            }
            bindSnapshotInternal(snapshot)
        }
    }

    open fun hide() {
        mainHandler.post {
            removeOverlayInternal()
        }
    }

    internal fun activeSnapshotForTest(): LiveOverlaySnapshot? = lastSnapshot
    internal fun isExpandedForTest(): Boolean = isExpanded
    internal fun expandedCardWidthForTest(): Int = expandedCard?.layoutParams?.width ?: 0
    internal fun cancelActionContainerForTest(): View? = cancelActionContainer
    internal fun pillCancelButtonForTest(): View? = pillCancelButton
    internal fun attachOverlayForTest() = attachOverlayInternal()
    internal fun removeOverlayForTest() = removeOverlayInternal()
    internal fun bindSnapshotForTest(snapshot: LiveOverlaySnapshot) = bindSnapshotInternal(snapshot)

    private fun attachOverlayInternal() {
        val wm = windowManager ?: return
        removeOverlayInternal()

        val (screenW, screenH, topInset, _) = resolveWindowMetrics()
        val initialX = (screenW - dp(156) - dp(12)).coerceAtLeast(dp(12))
        val initialY = (topInset + dp(88)).coerceAtLeast(dp(64))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }
        layoutParams = params
        lastAppliedX = initialX
        lastAppliedY = initialY
        lastAppliedExpanded = false

        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // 1. Collapsed J.A.R.V.I.S. Mini Core pill with spinning Arc Reactor ring + real 6-bar spectrum
        val pArc = JarvisArcCoreView(appContext, COLOR_JARVIS_CYAN).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) }
        }
        pillArcCore = pArc

        val pIcon = OverlayIconView(appContext, OverlayIconKind.WAVE, COLOR_JARVIS_CYAN).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(7) }
            visibility = View.GONE
        }
        pillIcon = pIcon

        val pEq = OverlayEqualizerView(appContext, COLOR_JARVIS_CYAN, barCount = 6).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(18)).apply { marginEnd = dp(7) }
            visibility = View.GONE
        }
        pillEqualizer = pEq

        val pLabel = TextView(appContext).apply {
            text = LiveConfigRegistry.assistantName
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.04f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        pillLabel = pLabel

        val pMicDot = View(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginStart = dp(7) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_DESTRUCTIVE)
            }
            visibility = View.GONE
        }
        pillMicDot = pMicDot

        val pStopBtn = LinearLayout(appContext).apply {
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginStart = dp(2)
                marginEnd = -dp(11)
            }
            contentDescription = "Hentikan aksi AI sekarang"
            visibility = View.GONE
            addView(LinearLayout(appContext).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(COLOR_DESTRUCTIVE_SOFT)
                    setStroke(dp(1), COLOR_DESTRUCTIVE)
                }
                addView(OverlayIconView(appContext, OverlayIconKind.CLOSE, COLOR_DESTRUCTIVE).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
                })
            })
            setOnClickListener {
                resetIdleDimTimer()
                onCancelAction?.invoke()
            }
        }
        pillCancelButton = pStopBtn

        val pill = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(11), dp(8), dp(14), dp(8))
            elevation = dp(14).toFloat()
            background = buildJarvisHudBg(COLOR_SURFACE_DARK, COLOR_JARVIS_CYAN, dp(22).toFloat(), bracketLenPx = dp(8).toFloat())
            contentDescription = "Overlay Gemini Live ${LiveConfigRegistry.assistantName} — ketuk untuk membuka kontrol atau geser posisi"
            addView(pArc)
            addView(pIcon)
            addView(pEq)
            addView(pLabel)
            addView(pMicDot)
            addView(pStopBtn)
        }
        collapsedPill = pill
        attachDragAndTapListener(pill, toggleExpandOnTap = true)

        // 2. Expanded HUD card
        val headerRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val dot = View(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_EMERALD)
            }
        }
        expandedDot = dot

        val titleCol = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleLine = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(appContext).apply {
            text = "Gemini Live"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        expandedTitle = titleView

        val tBadge = buildMiniBadge("WebRTC", COLOR_PRIMARY_SOFT, COLOR_PRIMARY).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) }
        }
        expandedTransportBadge = tBadge

        val qBadge = buildMiniBadge("", COLOR_AMBER_SOFT, COLOR_AMBER).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(4) }
            visibility = View.GONE
        }
        expandedQualityBadge = qBadge

        titleLine.addView(titleView)
        titleLine.addView(tBadge)
        titleLine.addView(qBadge)

        val metaView = TextView(appContext).apply {
            text = "0:00"
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        expandedMeta = metaView

        titleCol.addView(titleLine)
        titleCol.addView(metaView)

        val collapseBtn = LinearLayout(appContext).apply {
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            contentDescription = "Perkecil overlay Gemini Live"
            addView(OverlayIconView(appContext, OverlayIconKind.CHEVRON_DOWN, COLOR_TEXT_MUTED).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            })
            setOnClickListener {
                autoExpandedForApprovalKey = null
                setExpanded(false)
            }
        }
        headerRow.addView(dot)
        headerRow.addView(titleCol)
        headerRow.addView(collapseBtn)
        attachDragAndTapListener(headerRow, toggleExpandOnTap = false)

        // Real-time J.A.R.V.I.S. 18-bar spectrum analyzer ribbon inside expanded HUD card
        val expSpectrum = OverlayEqualizerView(appContext, COLOR_JARVIS_CYAN, barCount = 18).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(26),
            ).apply {
                topMargin = dp(6)
            }
            contentDescription = "Spektrum suara ${LiveConfigRegistry.assistantName} real-time"
        }
        expandedSpectrum = expSpectrum

        // Live 2-line caption strip
        val capRole = TextView(appContext).apply {
            text = appContext.getString(R.string.live_role_assistant)
            setTextColor(COLOR_EMERALD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        captionRoleLabel = capRole

        val capText = TextView(appContext).apply {
            text = appContext.getString(R.string.live_overlay_listening_voice)
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(2), 0, 0)
        }
        captionText = capText

        val capBox = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = buildGlassBg(COLOR_SURFACE_ELEVATED, COLOR_BORDER_SOFT, dp(12).toFloat(), dp(1f))
            addView(capRole)
            addView(capText)
        }
        captionBox = capBox

        // Inline approval bar (auto-shown when sensitive device action waits confirmation)
        val appReason = TextView(appContext).apply {
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(6))
        }
        approvalReasonText = appReason

        val approveRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val denyBtn = buildSolidButton(
                text = "Tolak",
                bgColor = COLOR_SECONDARY,
                borderColor = COLOR_BORDER,
                textColor = COLOR_TEXT_PRIMARY,
            ) {
                onDenyAction?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) }
            }
            val allowBtn = buildSolidButton(
                text = "Izinkan",
                bgColor = COLOR_EMERALD_SOFT,
                borderColor = COLOR_EMERALD,
                textColor = COLOR_EMERALD,
            ) {
                onApproveAction?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            }
            addView(denyBtn)
            addView(allowBtn)
        }

        val appContainer = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = buildGlassBg(COLOR_AMBER_SOFT, COLOR_AMBER, dp(12).toFloat(), dp(1f))
            addView(appReason)
            addView(approveRow)
        }
        approvalContainer = appContainer

        // 4-action icon dock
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

        val (muteBtn, mIcon, mLbl) = buildDockButton(
            kind = OverlayIconKind.MIC,
            label = "Bisukan",
            bgColor = COLOR_SECONDARY,
            borderColor = COLOR_BORDER,
            tintColor = COLOR_TEXT_PRIMARY,
            contentDesc = "Bisukan atau nyalakan mikrofon",
        ) {
            resetIdleDimTimer()
            onToggleMute?.invoke()
        }
        muteButton = muteBtn
        muteIcon = mIcon
        muteLabel = mLbl

        val (scrBtn, sIcon, sLbl) = buildDockButton(
            kind = OverlayIconKind.SCREEN_SHARE,
            label = "Layar",
            bgColor = COLOR_SECONDARY,
            borderColor = COLOR_BORDER,
            tintColor = COLOR_EMERALD,
            contentDesc = "Jeda atau info berbagi layar",
        ) {
            resetIdleDimTimer()
            if (lastSnapshot?.isScreenSharing == true) {
                onStopScreenShare?.invoke()
            } else {
                setExpanded(false)
                onOpenApp?.invoke()
                openMainApp(appContext)
            }
        }
        screenButton = scrBtn
        screenIcon = sIcon
        screenLabel = sLbl

        val (openBtn, _, _) = buildDockButton(
            kind = OverlayIconKind.OPEN_APP,
            label = "Buka",
            bgColor = COLOR_PRIMARY_SOFT,
            borderColor = COLOR_PRIMARY_BORDER,
            tintColor = COLOR_PRIMARY,
            contentDesc = appContext.getString(R.string.live_overlay_open_app, LiveConfigRegistry.appName),
        ) {
            autoExpandedForApprovalKey = null
            setExpanded(false)
            onOpenApp?.invoke()
            openMainApp(appContext)
        }

        val (stopBtn, _, _) = buildDockButton(
            kind = OverlayIconKind.END_CALL,
            label = "Akhiri",
            bgColor = COLOR_DESTRUCTIVE_SOFT,
            borderColor = COLOR_DESTRUCTIVE,
            tintColor = COLOR_DESTRUCTIVE,
            contentDesc = "Akhiri sesi Gemini Live",
        ) {
            onStopSession?.invoke()
            removeOverlayInternal()
        }

        actionsRow.addView(muteBtn, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(5) })
        actionsRow.addView(scrBtn, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(5) })
        actionsRow.addView(openBtn, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(5) })
        actionsRow.addView(stopBtn, LinearLayout.LayoutParams(0, dp(52), 1f))

        val cardWidthPx = LiveOverlayFormatter.computeResponsiveExpandedWidthPx(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = appContext.resources.displayMetrics.density,
            marginPx = dp(12),
        )
        val cancelBtn = buildSolidButton(
            text = "Batal Aksi",
            bgColor = COLOR_DESTRUCTIVE_SOFT,
            borderColor = COLOR_DESTRUCTIVE,
            textColor = COLOR_DESTRUCTIVE,
        ) {
            resetIdleDimTimer()
            onCancelAction?.invoke()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            )
            contentDescription = "Batalkan aksi sub-agen yang sedang berjalan"
        }
        val cancelBox = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
            addView(cancelBtn)
        }
        cancelActionContainer = cancelBox

        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                cardWidthPx,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dp(14), dp(10), dp(14), dp(12))
            elevation = dp(18).toFloat()
            background = buildJarvisHudBg(COLOR_SURFACE_DARK, COLOR_JARVIS_CYAN, dp(18).toFloat(), bracketLenPx = dp(12).toFloat())
            visibility = View.GONE
            addView(headerRow)
            addView(expSpectrum)
            addView(capBox)
            addView(appContainer)
            addView(cancelBox)
            addView(actionsRow)
        }
        expandedCard = card
        attachDragAndTapListener(card, toggleExpandOnTap = false)

        container.addView(pill)
        container.addView(card)

        val added = try {
            wm.addView(container, params)
            true
        } catch (err: Throwable) {
            val detail = "${err.javaClass.simpleName}: ${err.message ?: "gagal menampilkan overlay Live"}"
            android.util.Log.e("LiveOverlayController", "Failed to attach Live overlay: $detail", err)
            lastAttachError = detail
            isShowing = false
            onOverlayStatusChanged?.invoke(false, detail)
            false
        }

        if (added) {
            lastAttachError = null
            rootContainer = container
            isShowing = true
            isExpanded = false
            isDimmed = false
            if (!displayListenerRegistered) {
                displayListenerRegistered = runCatching {
                    overlayDisplayManager?.registerDisplayListener(overlayDisplayListener, mainHandler)
                    true
                }.getOrDefault(false)
            }
            startPulseAnimation(dot)
            resetIdleDimTimer()
            onOverlayStatusChanged?.invoke(true, null)
        }
    }

    private fun bindSnapshotInternal(snapshot: LiveOverlaySnapshot) {
        val prev = lastSnapshot
        if (prev == snapshot) return
        lastSnapshot = snapshot

        val accent = accentColorForKey(snapshot.accentKey)

        // Update accent borders, Arc Core & status dot only if accent changed
        if (prev?.accentKey != snapshot.accentKey) {
            (expandedDot?.background as? GradientDrawable)?.setColor(accent)
            pillArcCore?.setCoreAccent(accent)
            expandedSpectrum?.setBarColor(accent)
            collapsedPill?.background = buildJarvisHudBg(COLOR_SURFACE_DARK, accent, dp(22).toFloat(), bracketLenPx = dp(8).toFloat())
            expandedCard?.background = buildJarvisHudBg(COLOR_SURFACE_DARK, accent, dp(18).toFloat(), bracketLenPx = dp(12).toFloat())
        }

        // Update collapsed pill icon vs Arc Reactor core vs real-spectrum equalizer
        if (prev?.isSpeaking != snapshot.isSpeaking ||
            prev?.isExecutingAction != snapshot.isExecutingAction ||
            prev?.isPrivacyPaused != snapshot.isPrivacyPaused ||
            prev?.isMuted != snapshot.isMuted ||
            prev?.accentKey != snapshot.accentKey
        ) {
            pillArcCore?.setActiveSpeed(
                when {
                    snapshot.isExecutingAction -> 1400L
                    snapshot.isSpeaking -> 1700L
                    else -> 3600L
                },
            )
            if (snapshot.isSpeaking && !snapshot.isExecutingAction && !snapshot.isPrivacyPaused) {
                pillArcCore?.visibility = View.VISIBLE
                pillIcon?.visibility = View.GONE
                pillEqualizer?.visibility = View.VISIBLE
                pillEqualizer?.setBarColor(COLOR_JARVIS_CYAN)
                pillEqualizer?.startAnimating()
            } else {
                pillEqualizer?.stopAnimating()
                pillEqualizer?.visibility = View.GONE
                val showAlertIcon = snapshot.hasPendingApproval ||
                    snapshot.isPrivacyPaused ||
                    snapshot.accentKey == "error" ||
                    snapshot.isExecutingAction ||
                    snapshot.isMuted
                pillArcCore?.visibility = if (showAlertIcon) View.GONE else View.VISIBLE
                pillIcon?.visibility = if (showAlertIcon) View.VISIBLE else View.GONE
                val iconKind = when {
                    snapshot.hasPendingApproval || snapshot.isPrivacyPaused -> OverlayIconKind.SHIELD
                    snapshot.accentKey == "error" -> OverlayIconKind.WARNING
                    snapshot.isExecutingAction -> OverlayIconKind.BOLT
                    snapshot.isMuted -> OverlayIconKind.MIC_OFF
                    else -> OverlayIconKind.WAVE
                }
                pillIcon?.setIcon(iconKind, accent)
            }
            pillMicDot?.visibility = if (snapshot.isMuted && snapshot.accentKey != "muted") View.VISIBLE else View.GONE
        }

        if (prev?.pillText != snapshot.pillText) {
            pillLabel?.text = snapshot.pillText
        }
        if (prev?.expandedTitle != snapshot.expandedTitle) {
            expandedTitle?.text = snapshot.expandedTitle
        }
        if (prev?.transportBadge != snapshot.transportBadge) {
            expandedTransportBadge?.text = snapshot.transportBadge
            val isRtc = snapshot.transportBadge == "WebRTC"
            expandedTransportBadge?.setTextColor(if (isRtc) COLOR_PRIMARY else COLOR_EMERALD)
            expandedTransportBadge?.background = buildMiniBadgeBg(if (isRtc) COLOR_PRIMARY_SOFT else COLOR_EMERALD_SOFT)
        }
        if (prev?.qualityBadge != snapshot.qualityBadge || prev?.qualityTier != snapshot.qualityTier) {
            expandedQualityBadge?.text = snapshot.qualityBadge
            expandedQualityBadge?.visibility = if (snapshot.qualityBadge.isNotEmpty()) View.VISIBLE else View.GONE
            val isPoor = snapshot.qualityTier == LiveNetworkBadgeTier.POOR
            expandedQualityBadge?.setTextColor(if (isPoor) COLOR_DESTRUCTIVE else COLOR_AMBER)
            expandedQualityBadge?.background = buildMiniBadgeBg(if (isPoor) COLOR_DESTRUCTIVE_SOFT else COLOR_AMBER_SOFT)
        }
        if (prev?.metaLine != snapshot.metaLine) {
            expandedMeta?.text = snapshot.metaLine
        }
        if (prev?.captionText != snapshot.captionText || prev?.captionRole != snapshot.captionRole) {
            val (roleText, roleColor) = when (snapshot.captionRole) {
                "assistant" -> appContext.getString(R.string.live_role_assistant) to COLOR_EMERALD
                "user" -> appContext.getString(R.string.live_role_user) to COLOR_PRIMARY
                "action" -> appContext.getString(R.string.live_role_action) to COLOR_ACTION_VIOLET
                "approval" -> appContext.getString(R.string.live_role_approval) to COLOR_AMBER
                else -> appContext.getString(R.string.live_role_status) to COLOR_TEXT_MUTED
            }
            captionRoleLabel?.text = roleText
            captionRoleLabel?.setTextColor(roleColor)
            captionText?.text = snapshot.captionText
            captionBox?.visibility = if (snapshot.captionText.isNotBlank()) View.VISIBLE else View.GONE
        }

        if (prev?.isMuted != snapshot.isMuted) {
            val tint = if (snapshot.isMuted) COLOR_DESTRUCTIVE else COLOR_TEXT_PRIMARY
            muteIcon?.setIcon(if (snapshot.isMuted) OverlayIconKind.MIC_OFF else OverlayIconKind.MIC, tint)
            muteLabel?.text = if (snapshot.isMuted) "Nyalakan" else "Bisukan"
            muteLabel?.setTextColor(tint)
            muteButton?.background = buildGlassBg(
                if (snapshot.isMuted) COLOR_DESTRUCTIVE_SOFT else COLOR_SECONDARY,
                if (snapshot.isMuted) COLOR_DESTRUCTIVE else COLOR_BORDER,
                dp(12).toFloat(),
                dp(1f),
            )
        }

        if (prev?.isScreenSharing != snapshot.isScreenSharing) {
            val sharing = snapshot.isScreenSharing
            val tint = if (sharing) COLOR_EMERALD else COLOR_TEXT_MUTED
            screenIcon?.setIcon(if (sharing) OverlayIconKind.SCREEN_STOP else OverlayIconKind.SCREEN_SHARE, tint)
            screenLabel?.text = if (sharing) "Jeda" else "Layar"
            screenLabel?.setTextColor(tint)
            screenButton?.background = buildGlassBg(
                if (sharing) COLOR_EMERALD_SOFT else COLOR_SECONDARY,
                if (sharing) COLOR_EMERALD else COLOR_BORDER,
                dp(12).toFloat(),
                dp(1f),
            )
        }

        // Inline sensitive action confirmation bar + auto-expand/collapse lifecycle
        if (prev?.hasPendingApproval != snapshot.hasPendingApproval ||
            prev?.approvalKey != snapshot.approvalKey ||
            prev?.approvalReason != snapshot.approvalReason
        ) {
            if (snapshot.hasPendingApproval) {
                approvalReasonText?.text = listOf(snapshot.approvalSummary, snapshot.approvalReason)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(": ")
                approvalContainer?.visibility = View.VISIBLE
                if (!isExpanded) {
                    autoExpandedForApprovalKey = snapshot.approvalKey
                    setExpanded(true)
                }
            } else {
                approvalContainer?.visibility = View.GONE
                if (autoExpandedForApprovalKey != null) {
                    autoExpandedForApprovalKey = null
                    setExpanded(false)
                }
            }
        }

        if (prev?.isExecutingAction != snapshot.isExecutingAction ||
            prev?.hasPendingApproval != snapshot.hasPendingApproval
        ) {
            val showCancel = snapshot.isExecutingAction && !snapshot.hasPendingApproval
            cancelActionContainer?.visibility = if (showCancel) View.VISIBLE else View.GONE
            pillCancelButton?.visibility = if (showCancel) View.VISIBLE else View.GONE
        }

        // Wake up brightness on speech, action, or approval; otherwise schedule gentle dim
        if (!LiveOverlayFormatter.shouldAutoDim(snapshot, isExpanded)) {
            wakeFromIdleDim()
        } else {
            resetIdleDimTimer()
        }
    }

    private fun setExpanded(expand: Boolean) {
        if (isExpanded == expand) return
        isExpanded = expand
        collapsedPill?.visibility = if (expand) View.GONE else View.VISIBLE
        expandedCard?.visibility = if (expand) View.VISIBLE else View.GONE

        if (expand) {
            wakeFromIdleDim()
            pillEqualizer?.stopAnimating()
            expandedSpectrum?.startAnimating()
            expandedCard?.alpha = 0f
            expandedCard?.scaleX = 0.94f
            expandedCard?.scaleY = 0.94f
            expandedCard?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)?.setDuration(170L)?.start()
        } else {
            expandedSpectrum?.stopAnimating()
            val snap = lastSnapshot
            if (snap != null && snap.isSpeaking && !snap.isExecutingAction && !snap.isPrivacyPaused) {
                pillEqualizer?.startAnimating()
            }
            resetIdleDimTimer()
        }

        relayoutForCurrentBounds(forceCenterWhenExpanded = expand)
    }

    private fun relayoutForCurrentBounds(forceCenterWhenExpanded: Boolean = false) {
        val container = rootContainer ?: return
        val params = layoutParams ?: return
        if (!isShowing) return
        val (screenW, screenH, topInset, bottomInset) = resolveWindowMetrics()
        val margin = dp(12)
        val targetCardWidth = LiveOverlayFormatter.computeResponsiveExpandedWidthPx(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = appContext.resources.displayMetrics.density,
            marginPx = margin,
        )
        expandedCard?.let { card ->
            val lp = card.layoutParams
            if (lp != null && lp.width != targetCardWidth) {
                lp.width = targetCardWidth
                card.layoutParams = lp
            }
        }

        val wSpec = View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST)
        val hSpec = View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST)
        runCatching { container.measure(wSpec, hSpec) }

        val estWidth = if (isExpanded) {
            container.measuredWidth.takeIf { it > 0 } ?: targetCardWidth
        } else {
            container.measuredWidth.takeIf { it > 0 } ?: dp(156)
        }
        val estHeight = if (isExpanded) {
            container.measuredHeight.takeIf { it > 0 } ?: dp(216)
        } else {
            container.measuredHeight.takeIf { it > 0 } ?: dp(50)
        }

        val (targetX, targetY) = if (isExpanded) {
            if (forceCenterWhenExpanded) {
                LiveOverlayFormatter.computeCenteredExpandedPosition(
                    screenWidthPx = screenW,
                    screenHeightPx = screenH,
                    viewWidthPx = estWidth,
                    viewHeightPx = estHeight,
                    currentY = params.y,
                    marginPx = margin,
                    topInsetPx = topInset,
                    bottomInsetPx = bottomInset,
                )
            } else {
                val maxX = (screenW - estWidth - margin).coerceAtLeast(margin)
                val minY = (topInset + margin).coerceAtLeast(margin)
                val maxY = (screenH - estHeight - bottomInset - margin).coerceAtLeast(minY)
                params.x.coerceIn(margin.coerceAtMost(maxX), maxX) to params.y.coerceIn(minY, maxY)
            }
        } else {
            LiveOverlayFormatter.computeSafeSnapPosition(
                screenWidthPx = screenW,
                screenHeightPx = screenH,
                viewWidthPx = estWidth,
                viewHeightPx = estHeight,
                currentX = params.x,
                currentY = params.y,
                marginPx = margin,
                topInsetPx = topInset,
                bottomInsetPx = bottomInset,
            )
        }

        if (LiveOverlayFormatter.shouldUpdateWindowLayout(lastAppliedExpanded, isExpanded, lastAppliedX, targetX, lastAppliedY, targetY) ||
            forceCenterWhenExpanded
        ) {
            params.x = targetX
            params.y = targetY
            lastAppliedExpanded = isExpanded
            lastAppliedX = targetX
            lastAppliedY = targetY
            runCatching { windowManager?.updateViewLayout(container, params) }
        }
    }

    private fun wakeFromIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        if (isDimmed) {
            isDimmed = false
            rootContainer?.animate()?.alpha(1f)?.setDuration(140L)?.start()
        }
    }

    private fun resetIdleDimTimer() {
        mainHandler.removeCallbacks(idleDimRunnable)
        if (isDimmed) {
            isDimmed = false
            rootContainer?.animate()?.alpha(1f)?.setDuration(140L)?.start()
        }
        val snap = lastSnapshot ?: return
        if (LiveOverlayFormatter.shouldAutoDim(snap, isExpanded)) {
            mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS)
        }
    }

    private fun attachDragAndTapListener(view: View, toggleExpandOnTap: Boolean) {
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
                    snapAnimator?.cancel()
                    wakeFromIdleDim()
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    container.animate().scaleX(1.04f).scaleY(1.04f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                    }
                    val (screenW, screenH, topInset, bottomInset) = resolveWindowMetrics()
                    val viewW = container.width.takeIf { it > 0 } ?: dp(140)
                    val viewH = container.height.takeIf { it > 0 } ?: dp(48)
                    val nextX = (initialX + dx).coerceIn(0, (screenW - viewW).coerceAtLeast(0))
                    val nextY = (initialY + dy).coerceIn(
                        (topInset + dp(4)).coerceAtLeast(dp(4)),
                        (screenH - viewH - bottomInset).coerceAtLeast(dp(48)),
                    )
                    if (nextX != params.x || nextY != params.y) {
                        params.x = nextX
                        params.y = nextY
                        lastAppliedX = nextX
                        lastAppliedY = nextY
                        runCatching { windowManager?.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    container.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    if (event.actionMasked == MotionEvent.ACTION_UP && !moved && toggleExpandOnTap) {
                        v.performClick()
                        setExpanded(!isExpanded)
                    } else if (moved) {
                        animateSnapToEdge(container, params)
                    }
                    resetIdleDimTimer()
                    true
                }
                else -> false
            }
        }
    }

    private fun animateSnapToEdge(container: View, params: WindowManager.LayoutParams) {
        val (screenW, screenH, topInset, bottomInset) = resolveWindowMetrics()
        val viewW = container.width.takeIf { it > 0 } ?: dp(140)
        val viewH = container.height.takeIf { it > 0 } ?: dp(48)
        val margin = dp(12)
        val (targetX, targetY) = if (isExpanded) {
            val maxX = (screenW - viewW - margin).coerceAtLeast(margin)
            val minY = (topInset + margin).coerceAtLeast(margin)
            val maxY = (screenH - viewH - bottomInset - margin).coerceAtLeast(minY)
            params.x.coerceIn(margin.coerceAtMost(maxX), maxX) to params.y.coerceIn(minY, maxY)
        } else {
            LiveOverlayFormatter.computeSafeSnapPosition(
                screenWidthPx = screenW,
                screenHeightPx = screenH,
                viewWidthPx = viewW,
                viewHeightPx = viewH,
                currentX = params.x,
                currentY = params.y,
                marginPx = margin,
                topInsetPx = topInset,
                bottomInsetPx = bottomInset,
            )
        }
        val startX = params.x
        val startY = params.y
        if (startX == targetX && startY == targetY) return
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val curContainer = rootContainer ?: return@addUpdateListener
                val curParams = layoutParams ?: return@addUpdateListener
                curParams.x = (startX + (targetX - startX) * f).toInt()
                curParams.y = (startY + (targetY - startY) * f).toInt()
                lastAppliedX = curParams.x
                lastAppliedY = curParams.y
                runCatching { windowManager?.updateViewLayout(curContainer, curParams) }
            }
            start()
        }
    }

    private fun resolveWindowMetrics(): WindowMetricsInfo {
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val metrics = runCatching { wm.currentWindowMetrics }.getOrNull()
            if (metrics != null) {
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                )
                return WindowMetricsInfo(
                    widthPx = metrics.bounds.width(),
                    heightPx = metrics.bounds.height(),
                    topInsetPx = insets.top,
                    bottomInsetPx = insets.bottom,
                )
            }
        }
        val dm = appContext.resources.displayMetrics
        return WindowMetricsInfo(
            widthPx = dm.widthPixels,
            heightPx = dm.heightPixels,
            topInsetPx = dp(28),
            bottomInsetPx = dp(24),
        )
    }

    private data class WindowMetricsInfo(
        val widthPx: Int,
        val heightPx: Int,
        val topInsetPx: Int,
        val bottomInsetPx: Int,
    )

    private fun startPulseAnimation(dot: View) {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(1f, 0.35f).apply {
            duration = 900L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                dot.alpha = anim.animatedValue as Float
            }
            start()
        }
    }

    private fun removeOverlayInternal() {
        mainHandler.removeCallbacks(idleDimRunnable)
        if (displayListenerRegistered) {
            runCatching { overlayDisplayManager?.unregisterDisplayListener(overlayDisplayListener) }
            displayListenerRegistered = false
        }
        snapAnimator?.cancel()
        snapAnimator = null
        pulseAnimator?.cancel()
        pulseAnimator = null
        pillEqualizer?.stopAnimating()
        expandedSpectrum?.stopAnimating()
        pillArcCore?.stopSpinning()
        val view = rootContainer
        view?.animate()?.cancel()
        rootContainer = null
        collapsedPill = null
        expandedCard = null
        pillArcCore = null
        pillIcon = null
        pillEqualizer = null
        pillLabel = null
        pillMicDot = null
        pillCancelButton = null
        expandedDot = null
        expandedTitle = null
        expandedTransportBadge = null
        expandedQualityBadge = null
        expandedMeta = null
        expandedSpectrum = null
        captionBox = null
        captionRoleLabel = null
        captionText = null
        approvalContainer = null
        approvalReasonText = null
        cancelActionContainer = null
        muteButton = null
        muteIcon = null
        muteLabel = null
        screenButton = null
        screenIcon = null
        screenLabel = null
        layoutParams = null
        lastSnapshot = null
        autoExpandedForApprovalKey = null
        val wasShowing = isShowing
        isShowing = false
        isExpanded = false
        isDimmed = false
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }.onFailure { err ->
                android.util.Log.w("LiveOverlayController", "removeViewImmediate failed: ${err.message}")
            }
        }
        if (wasShowing) {
            onOverlayStatusChanged?.invoke(false, null)
        }
    }

    private fun buildMiniBadge(text: String, bgColor: Int, textColor: Int): TextView = TextView(appContext).apply {
        this.text = text
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setPadding(dp(6), dp(2), dp(6), dp(2))
        background = buildMiniBadgeBg(bgColor)
    }

    private fun buildMiniBadgeBg(bgColor: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6).toFloat()
        setColor(bgColor)
    }

    private fun buildSolidButton(
        text: String,
        bgColor: Int,
        borderColor: Int,
        textColor: Int,
        onClick: () -> Unit,
    ): TextView = TextView(appContext).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = buildGlassBg(bgColor, borderColor, dp(12).toFloat(), dp(1f))
        minimumHeight = dp(48)
        setOnClickListener { onClick() }
    }

    private fun buildDockButton(
        kind: OverlayIconKind,
        label: String,
        bgColor: Int,
        borderColor: Int,
        tintColor: Int,
        contentDesc: String,
        onClick: () -> Unit,
    ): Triple<LinearLayout, OverlayIconView, TextView> {
        val icon = OverlayIconView(appContext, kind, tintColor).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        val text = TextView(appContext).apply {
            this.text = label
            setTextColor(tintColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        }
        val box = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = buildGlassBg(bgColor, borderColor, dp(12).toFloat(), dp(1f))
            contentDescription = contentDesc
            addView(icon)
            addView(text)
            setOnClickListener { onClick() }
        }
        return Triple(box, icon, text)
    }

    private fun accentColorForKey(key: String): Int = when (key) {
        "error", "muted" -> COLOR_DESTRUCTIVE
        "amber" -> COLOR_AMBER
        "violet" -> COLOR_ACTION_VIOLET
        "speaking" -> COLOR_JARVIS_CYAN
        else -> COLOR_EMERALD
    }

    private fun buildJarvisHudBg(
        fill: Int,
        accent: Int,
        radiusPx: Float,
        bracketLenPx: Float,
    ): JarvisHudFrameDrawable = JarvisHudFrameDrawable(
        fillColor = fill,
        accentColor = accent,
        cornerRadiusPx = radiusPx,
        borderWidthPx = dp(1.1f).toFloat(),
        bracketLenPx = bracketLenPx,
        bracketWidthPx = dp(1.9f).toFloat(),
    )

    private fun buildGlassBg(fill: Int, stroke: Int, radiusPx: Float, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            setStroke(strokePx, stroke)
        }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).toInt()
    private fun dp(value: Float): Int = (value * appContext.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private val COLOR_SURFACE_DARK: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_surface_dark)
    private val COLOR_SURFACE_ELEVATED: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_surface_elevated)
    private val COLOR_SECONDARY: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_secondary)
    private val COLOR_BORDER: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_border)
    private val COLOR_BORDER_SOFT: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_border_soft)
    private val COLOR_TEXT_PRIMARY: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_text_primary)
    private val COLOR_TEXT_MUTED: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_text_muted)
    private val COLOR_EMERALD: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_emerald)
    private val COLOR_EMERALD_SOFT: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_emerald_soft)
    private val COLOR_JARVIS_CYAN: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_jarvis_cyan)
    private val COLOR_SPEAKING: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_speaking)
    private val COLOR_ACTION_VIOLET: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_action_violet)
    private val COLOR_AMBER: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_amber)
    private val COLOR_AMBER_SOFT: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_amber_soft)
    private val COLOR_PRIMARY: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_primary)
    private val COLOR_PRIMARY_SOFT: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_primary_soft)
    private val COLOR_PRIMARY_BORDER: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_primary_border)
    private val COLOR_DESTRUCTIVE: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_destructive)
    private val COLOR_DESTRUCTIVE_SOFT: Int get() = ContextCompat.getColor(appContext, R.color.live_overlay_destructive_soft)

    companion object {
        private val IDLE_DIM_DELAY_MS: Long
            get() = LiveConfigRegistry.tuning.overlayIdleDimDelayMs
        private val IDLE_DIM_ALPHA: Float
            get() = LiveConfigRegistry.tuning.overlayIdleDimAlpha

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

private enum class OverlayIconKind {
    WAVE,
    MIC,
    MIC_OFF,
    SCREEN_SHARE,
    SCREEN_STOP,
    OPEN_APP,
    END_CALL,
    CHEVRON_DOWN,
    BOLT,
    SHIELD,
    WARNING,
    CLOSE,
}

/**
 * Lightweight Canvas-drawn geometric icons matching Material style inside the floating HUD
 * without extra XML vector resources or Compose runtime overhead.
 */
private class OverlayIconView(
    context: Context,
    private var kind: OverlayIconKind,
    color: Int,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val path = Path()
    private val rect = RectF()

    fun setIcon(newKind: OverlayIconKind, newColor: Int) {
        if (kind == newKind && paint.color == newColor) return
        kind = newKind
        paint.color = newColor
        fillPaint.color = newColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val sw = (minOf(w, h) * 0.11f).coerceAtLeast(2f)
        paint.strokeWidth = sw
        path.reset()

        when (kind) {
            OverlayIconKind.WAVE -> {
                val xs = floatArrayOf(0.18f, 0.39f, 0.61f, 0.82f)
                val hs = floatArrayOf(0.26f, 0.68f, 0.50f, 0.34f)
                for (i in xs.indices) {
                    val x = w * xs[i]
                    val half = h * hs[i] * 0.5f
                    canvas.drawLine(x, h * 0.5f - half, x, h * 0.5f + half, paint)
                }
            }
            OverlayIconKind.MIC, OverlayIconKind.MIC_OFF -> {
                rect.set(w * 0.34f, h * 0.12f, w * 0.66f, h * 0.58f)
                canvas.drawRoundRect(rect, w * 0.16f, w * 0.16f, paint)
                rect.set(w * 0.22f, h * 0.32f, w * 0.78f, h * 0.72f)
                canvas.drawArc(rect, 0f, 180f, false, paint)
                canvas.drawLine(w * 0.5f, h * 0.72f, w * 0.5f, h * 0.88f, paint)
                canvas.drawLine(w * 0.32f, h * 0.88f, w * 0.68f, h * 0.88f, paint)
                if (kind == OverlayIconKind.MIC_OFF) {
                    canvas.drawLine(w * 0.18f, h * 0.18f, w * 0.82f, h * 0.82f, paint)
                }
            }
            OverlayIconKind.SCREEN_SHARE, OverlayIconKind.SCREEN_STOP -> {
                rect.set(w * 0.12f, h * 0.18f, w * 0.88f, h * 0.72f)
                canvas.drawRoundRect(rect, w * 0.10f, w * 0.10f, paint)
                canvas.drawLine(w * 0.32f, h * 0.85f, w * 0.68f, h * 0.85f, paint)
                if (kind == OverlayIconKind.SCREEN_STOP) {
                    canvas.drawLine(w * 0.38f, h * 0.35f, w * 0.62f, h * 0.55f, paint)
                    canvas.drawLine(w * 0.62f, h * 0.35f, w * 0.38f, h * 0.55f, paint)
                } else {
                    canvas.drawLine(w * 0.5f, h * 0.58f, w * 0.5f, h * 0.34f, paint)
                    path.moveTo(w * 0.38f, h * 0.45f)
                    path.lineTo(w * 0.5f, h * 0.32f)
                    path.lineTo(w * 0.62f, h * 0.45f)
                    canvas.drawPath(path, paint)
                }
            }
            OverlayIconKind.OPEN_APP -> {
                path.moveTo(w * 0.55f, h * 0.18f)
                path.lineTo(w * 0.82f, h * 0.18f)
                path.lineTo(w * 0.82f, h * 0.45f)
                canvas.drawPath(path, paint)
                canvas.drawLine(w * 0.80f, h * 0.20f, w * 0.42f, h * 0.58f, paint)
                path.reset()
                path.moveTo(w * 0.42f, h * 0.24f)
                path.lineTo(w * 0.22f, h * 0.24f)
                path.lineTo(w * 0.22f, h * 0.78f)
                path.lineTo(w * 0.76f, h * 0.78f)
                path.lineTo(w * 0.76f, h * 0.58f)
                canvas.drawPath(path, paint)
            }
            OverlayIconKind.END_CALL -> {
                rect.set(w * 0.12f, h * 0.36f, w * 0.88f, h * 0.92f)
                canvas.drawArc(rect, 200f, 140f, false, paint)
                canvas.drawCircle(w * 0.20f, h * 0.56f, sw * 0.72f, fillPaint)
                canvas.drawCircle(w * 0.80f, h * 0.56f, sw * 0.72f, fillPaint)
            }
            OverlayIconKind.CHEVRON_DOWN -> {
                path.moveTo(w * 0.22f, h * 0.36f)
                path.lineTo(w * 0.50f, h * 0.66f)
                path.lineTo(w * 0.78f, h * 0.36f)
                canvas.drawPath(path, paint)
            }
            OverlayIconKind.BOLT -> {
                path.moveTo(w * 0.56f, h * 0.12f)
                path.lineTo(w * 0.24f, h * 0.54f)
                path.lineTo(w * 0.50f, h * 0.54f)
                path.lineTo(w * 0.44f, h * 0.88f)
                path.lineTo(w * 0.76f, h * 0.46f)
                path.lineTo(w * 0.50f, h * 0.46f)
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            OverlayIconKind.SHIELD -> {
                path.moveTo(w * 0.50f, h * 0.12f)
                path.lineTo(w * 0.82f, h * 0.24f)
                path.lineTo(w * 0.78f, h * 0.58f)
                path.lineTo(w * 0.50f, h * 0.88f)
                path.lineTo(w * 0.22f, h * 0.58f)
                path.lineTo(w * 0.18f, h * 0.24f)
                path.close()
                canvas.drawPath(path, paint)
            }
            OverlayIconKind.WARNING -> {
                path.moveTo(w * 0.50f, h * 0.14f)
                path.lineTo(w * 0.86f, h * 0.82f)
                path.lineTo(w * 0.14f, h * 0.82f)
                path.close()
                canvas.drawPath(path, paint)
                canvas.drawLine(w * 0.50f, h * 0.38f, w * 0.50f, h * 0.60f, paint)
                canvas.drawCircle(w * 0.50f, h * 0.72f, sw * 0.55f, fillPaint)
            }
            OverlayIconKind.CLOSE -> {
                canvas.drawLine(w * 0.22f, h * 0.22f, w * 0.78f, h * 0.78f, paint)
                canvas.drawLine(w * 0.78f, h * 0.22f, w * 0.22f, h * 0.78f, paint)
            }
        }
    }
}

/**
 * Holographic J.A.R.V.I.S. frame drawable with translucent obsidian glass fill,
 * subtle glowing rim border, and razor-sharp L-shaped corner reticle brackets.
 */
private class JarvisHudFrameDrawable(
    private val fillColor: Int,
    private val accentColor: Int,
    private val cornerRadiusPx: Float,
    private val borderWidthPx: Float,
    private val bracketLenPx: Float,
    private val bracketWidthPx: Float,
) : android.graphics.drawable.Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx
        color = Color.argb(95, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = bracketWidthPx
        strokeCap = Paint.Cap.SQUARE
        color = Color.argb(235, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
    }
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val inset = borderWidthPx * 0.5f + 1f
        rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        val safeR = cornerRadiusPx.coerceAtMost(minOf(rect.width(), rect.height()) * 0.48f)
        canvas.drawRoundRect(rect, safeR, safeR, fillPaint)
        canvas.drawRoundRect(rect, safeR, safeR, borderPaint)

        val l = rect.left
        val t = rect.top
        val r = rect.right
        val bt = rect.bottom
        val len = bracketLenPx.coerceAtMost(minOf(rect.width(), rect.height()) * 0.34f)
        // Top-left
        canvas.drawLine(l, t + len, l, t + safeR * 0.35f, bracketPaint)
        canvas.drawLine(l + safeR * 0.35f, t, l + len, t, bracketPaint)
        // Top-right
        canvas.drawLine(r - len, t, r - safeR * 0.35f, t, bracketPaint)
        canvas.drawLine(r, t + safeR * 0.35f, r, t + len, bracketPaint)
        // Bottom-left
        canvas.drawLine(l, bt - len, l, bt - safeR * 0.35f, bracketPaint)
        canvas.drawLine(l + safeR * 0.35f, bt, l + len, bt, bracketPaint)
        // Bottom-right
        canvas.drawLine(r - len, bt, r - safeR * 0.35f, bt, bracketPaint)
        canvas.drawLine(r, bt - len, r, bt - safeR * 0.35f, bracketPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        borderPaint.alpha = alpha
        bracketPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        bracketPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Compact spinning Mark VII Arc Reactor ring inside the collapsed J.A.R.V.I.S. Mini Core overlay.
 */
private class JarvisArcCoreView(
    context: Context,
    accent: Int,
) : View(context) {
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        color = accent
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(65, Color.red(accent), Color.green(accent), Color.blue(accent))
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accent
    }
    private val rect = RectF()
    private var spinDeg: Float = 0f
    private var spinAnimator: ValueAnimator? = null
    private var activeDurationMs: Long = 3600L

    fun setCoreAccent(newColor: Int) {
        ringPaint.color = newColor
        corePaint.color = newColor
        glowPaint.color = Color.argb(65, Color.red(newColor), Color.green(newColor), Color.blue(newColor))
        invalidate()
    }

    fun setActiveSpeed(durationMs: Long) {
        if (activeDurationMs == durationMs) return
        activeDurationMs = durationMs
        spinAnimator?.duration = durationMs
    }

    fun stopSpinning() {
        spinAnimator?.cancel()
        spinAnimator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (spinAnimator?.isRunning == true) return
        spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = activeDurationMs
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                spinDeg = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        stopSpinning()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = minOf(w, h) * 0.42f

        canvas.drawCircle(cx, cy, r * 0.92f, glowPaint)
        ringPaint.strokeWidth = (minOf(w, h) * 0.11f).coerceAtLeast(2f)
        rect.set(cx - r, cy - r, cx + r, cy + r)
        for (i in 0 until 3) {
            canvas.drawArc(rect, spinDeg + i * 120f, 76f, false, ringPaint)
        }
        canvas.drawCircle(cx, cy, r * 0.34f, corePaint)
    }
}

/**
 * Real-time audio-reactive spectrum visualizer for both the collapsed Mini Core (6 bars)
 * and the expanded J.A.R.V.I.S. Tactical HUD card (18 bars).
 * Driven directly by `LiveAudioTelemetry.spectrumBands` — zero fake sine waves!
 */
private class OverlayEqualizerView(
    context: Context,
    color: Int,
    private val barCount: Int = 6,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.5f
        this.color = Color.argb(65, Color.red(color), Color.green(color), Color.blue(color))
    }
    private val barRect = RectF()
    private var bands: FloatArray = FloatArray(LiveAudioTelemetry.BAND_COUNT)
    private var source: LiveAudioSource = LiveAudioSource.IDLE
    private var scope: CoroutineScope? = null
    private var collectJob: Job? = null
    private var isListening = false

    fun setBarColor(newColor: Int) {
        if (paint.color == newColor) return
        paint.color = newColor
        railPaint.color = Color.argb(65, Color.red(newColor), Color.green(newColor), Color.blue(newColor))
        invalidate()
    }

    fun startAnimating() {
        isListening = true
        ensureCollector()
    }

    fun stopAnimating() {
        isListening = false
        collectJob?.cancel()
        collectJob = null
        scope?.cancel()
        scope = null
        bands.fill(0f)
        source = LiveAudioSource.IDLE
        invalidate()
    }

    private fun ensureCollector() {
        if (collectJob?.isActive == true || !isAttachedToWindow) return
        val localScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = localScope
        collectJob = localScope.launch {
            combine(LiveAudioTelemetry.spectrumBands, LiveAudioTelemetry.source) { b, s -> b to s }
                .collect { (nextBands, nextSource) ->
                    bands = nextBands
                    source = nextSource
                    invalidate()
                }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isListening) ensureCollector()
    }

    override fun onDetachedFromWindow() {
        collectJob?.cancel()
        collectJob = null
        scope?.cancel()
        scope = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || barCount <= 0) return

        val centerY = h * 0.5f
        val gap = (w / barCount) * 0.30f
        val barW = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
        val radius = barW * 0.5f
        val half = barCount / 2
        val energized = source != LiveAudioSource.IDLE

        if (barCount >= 10) {
            canvas.drawLine(0f, centerY, w, centerY, railPaint)
        }

        val baseColor = paint.color
        val r = Color.red(baseColor)
        val g = Color.green(baseColor)
        val b = Color.blue(baseColor)

        for (i in 0 until barCount) {
            val dist = if (half > 0) abs((i + 0.5f) - half) / half else 0f
            val raw = if (bands.isNotEmpty()) {
                val pos = (dist * (bands.size - 1)).coerceIn(0f, (bands.size - 1).toFloat())
                val lo = pos.toInt()
                val hi = (lo + 1).coerceAtMost(bands.lastIndex)
                bands[lo] + (bands[hi] - bands[lo]) * (pos - lo)
            } else {
                0f
            }
            val taper = (1f - dist * 0.32f).coerceIn(0.42f, 1f)
            val energy = (raw.coerceIn(0f, 1f) * taper).coerceIn(0f, 1f)
            val minH = barW.coerceAtMost(h * 0.24f)
            val barH = if (energized) {
                (minH + (h * 0.90f - minH) * energy).coerceIn(minH, h * 0.95f)
            } else {
                minH * (0.72f + 0.28f * taper)
            }
            paint.color = Color.argb(
                if (energized) ((110 + 145 * energy).toInt()).coerceIn(110, 255) else 85,
                r,
                g,
                b,
            )
            val left = i * (barW + gap)
            val top = centerY - barH * 0.5f
            barRect.set(left, top, left + barW, top + barH)
            canvas.drawRoundRect(barRect, radius, radius, paint)
        }
        paint.color = baseColor
    }
}

