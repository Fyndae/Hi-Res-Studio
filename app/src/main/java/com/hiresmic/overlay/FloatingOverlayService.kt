package com.hiresmic.overlay

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.hiresmic.HiResMicApp
import com.hiresmic.audio.AudioEngineService
import com.hiresmic.audio.AudioEngineState
import com.hiresmic.audio.MusicStreamState
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.CaptureOperationMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/**
 * Refined, draggable studio floating control pill with screen-bounds clamping,
 * live opacity & compact mode, input gain slider, quick routing/monitor toggles,
 * and an integrated mini music deck for controlling tracks over games or chat apps.
 */
class FloatingOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var layoutParams: WindowManager.LayoutParams

    private val app: HiResMicApp get() = application as HiResMicApp

    private var rootView: LinearLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var statusDot: View? = null
    private var statusLabel: TextView? = null
    private var muteChip: TextView? = null
    private var routeChip: TextView? = null
    private var routeSpacer: View? = null
    private var expandChip: TextView? = null
    private var gainValueLabel: TextView? = null
    private var gainSeekBar: SeekBar? = null
    private var monitorToggleBtn: TextView? = null
    private var engineToggleBtn: TextView? = null
    private var musicDeckSection: LinearLayout? = null
    private var musicTitleLabel: TextView? = null
    private var musicPlayPauseChip: TextView? = null

    private var isExpanded = false
    private var updatingSeekBarFromState = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                removeOverlay()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESET_POS -> {
                resetPosition()
                return START_STICKY
            }
            else -> {
                if (!Settings.canDrawOverlays(this)) {
                    app.settingsRepository.update { it.copy(floatingPillEnabled = false) }
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (rootView == null) {
                    attachOverlay()
                    observeLiveState()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun clampX(x: Int): Int {
        val dm = resources.displayMetrics
        val maxW = (dm.widthPixels - dp(88)).coerceAtLeast(dp(16))
        return x.coerceIn(dp(6), maxW)
    }

    private fun clampY(y: Int): Int {
        val dm = resources.displayMetrics
        val maxH = (dm.heightPixels - dp(96)).coerceAtLeast(dp(48))
        return y.coerceIn(dp(36), maxH)
    }

    private fun resetPosition() {
        val defX = dp(16)
        val defY = dp(140)
        getSharedPreferences(PREFS_OVERLAY, Context.MODE_PRIVATE).edit()
            .putInt(KEY_POS_X, defX)
            .putInt(KEY_POS_Y, defY)
            .apply()
        rootView?.let { v ->
            layoutParams.x = defX
            layoutParams.y = defY
            runCatching { windowManager.updateViewLayout(v, layoutParams) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOverlay() {
        val prefs = getSharedPreferences(PREFS_OVERLAY, Context.MODE_PRIVATE)
        val savedX = clampX(prefs.getInt(KEY_POS_X, dp(16)))
        val savedY = clampY(prefs.getInt(KEY_POS_Y, dp(140)))

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(COLOR_BG, dp(24).toFloat(), COLOR_BORDER)
            setPadding(dp(11), dp(8), dp(11), dp(8))
            elevation = dp(10).toFloat()
        }

        // ---- Collapsed Control Pill (Drag Handle) ----
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(7)
            }
            background = roundedBg(COLOR_GRAY, dp(5).toFloat())
        }
        statusDot = dot

        val statusTxt = TextView(this).apply {
            text = "Idle"
            setTextColor(COLOR_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, dp(8), 0)
        }
        statusLabel = statusTxt

        val muteBtn = makeChip("Mic").apply {
            setOnClickListener {
                val next = app.settingsRepository.update { it.copy(muted = !it.muted) }
                app.audioEngine.setMuted(next.muted)
                app.virtualMicServer.setMuted(next.muted)
            }
        }
        muteChip = muteBtn

        val rSpacer = spacer(dp(6))
        routeSpacer = rSpacer

        val routeBtn = makeChip("Stream").apply {
            setOnClickListener {
                val next = app.settingsRepository.update {
                    it.copy(virtualMicPassthroughEnabled = !it.virtualMicPassthroughEnabled)
                }
                app.virtualMicServer.setPassthroughEnabled(next.virtualMicPassthroughEnabled)
            }
        }
        routeChip = routeBtn

        val expandBtn = makeChip("▾").apply {
            setOnClickListener { toggleExpanded() }
        }
        expandChip = expandBtn

        pillRow.addView(dot)
        pillRow.addView(statusTxt)
        pillRow.addView(muteBtn)
        pillRow.addView(rSpacer)
        pillRow.addView(routeBtn)
        pillRow.addView(spacer(dp(6)))
        pillRow.addView(expandBtn)

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var dragging = false

        pillRow.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        layoutParams.x = clampX(startX + dx)
                        layoutParams.y = clampY(startY + dy)
                        runCatching { windowManager.updateViewLayout(container, layoutParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        prefs.edit()
                            .putInt(KEY_POS_X, layoutParams.x)
                            .putInt(KEY_POS_Y, layoutParams.y)
                            .apply()
                    } else {
                        toggleExpanded()
                    }
                    true
                }
                else -> false
            }
        }

        container.addView(pillRow)

        // ---- Expanded Studio Drawer ----
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(2), dp(10), dp(2), dp(2))
        }
        expandedPanel = panel

        val gainHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val gainTitle = TextView(this).apply {
            text = "Input Gain"
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val gainVal = TextView(this).apply {
            text = "+0.0 dB"
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setOnClickListener {
                app.settingsRepository.update { it.copy(preGainDb = 0f) }
                app.audioEngine.setPreGainDb(0f)
            }
        }
        gainValueLabel = gainVal
        gainHeader.addView(gainTitle)
        gainHeader.addView(gainVal)
        panel.addView(gainHeader)

        val seekBar = SeekBar(this).apply {
            max = GAIN_STEPS
            layoutParams = LinearLayout.LayoutParams(dp(224), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingSeekBarFromState) return
                    val db = AudioCaptureConfig.MIN_GAIN_DB + (progress * 0.5f)
                    app.settingsRepository.update { it.copy(preGainDb = db) }
                    app.audioEngine.setPreGainDb(db)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        gainSeekBar = seekBar
        panel.addView(seekBar)

        // Integrated Mini Music Deck (shown automatically when tracks exist)
        val musicSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(COLOR_SUBCARD, dp(14).toFloat(), COLOR_BORDER)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }
        val trackTitle = TextView(this).apply {
            text = "Music"
            setTextColor(COLOR_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        musicTitleLabel = trackTitle

        val musicBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val prevBtn = makeChip("⏮").apply {
            setOnClickListener { app.audioEngine.musicMixer.prevTrack() }
        }
        val playBtn = makeChip("▶ Play").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.CENTER
            setOnClickListener {
                val mixer = app.audioEngine.musicMixer
                val wasPlaying = mixer.state.value.isPlaying
                mixer.togglePlayPause()
                if (!wasPlaying && mixer.state.value.isPlaying && !app.audioEngine.state.value.isRunning) {
                    app.settingsRepository.update { it.copy(operationMode = CaptureOperationMode.PASSTHROUGH_ONLY) }
                    AudioEngineService.start(this@FloatingOverlayService)
                }
            }
        }
        musicPlayPauseChip = playBtn
        val nextBtn = makeChip("⏭").apply {
            setOnClickListener { app.audioEngine.musicMixer.nextTrack() }
        }
        musicBtns.addView(prevBtn)
        musicBtns.addView(spacer(dp(6)))
        musicBtns.addView(playBtn)
        musicBtns.addView(spacer(dp(6)))
        musicBtns.addView(nextBtn)

        musicSection.addView(trackTitle)
        musicSection.addView(musicBtns)
        musicDeckSection = musicSection
        panel.addView(musicSection)

        // Bottom actions row: Monitor / Start-Stop / Close
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val monBtn = makeChip("Monitor").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.CENTER
            setOnClickListener {
                val next = app.settingsRepository.update { it.copy(monitorEnabled = !it.monitorEnabled) }
                app.audioEngine.setMonitorEnabled(next.monitorEnabled)
            }
        }
        monitorToggleBtn = monBtn

        val engBtn = makeChip("Start").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.CENTER
            setOnClickListener {
                if (app.audioEngine.state.value.isRunning) {
                    AudioEngineService.stop(this@FloatingOverlayService)
                } else {
                    val started = AudioEngineService.start(this@FloatingOverlayService)
                    if (!started) {
                        val openIntent = Intent(this@FloatingOverlayService, com.hiresmic.MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        runCatching { startActivity(openIntent) }
                    }
                }
            }
        }
        engineToggleBtn = engBtn

        val closeBtn = makeChip("✕").apply {
            setTextColor(COLOR_SUBTEXT)
            setOnClickListener {
                app.settingsRepository.update { it.copy(floatingPillEnabled = false) }
                removeOverlay()
                stopSelf()
            }
        }

        actionsRow.addView(monBtn)
        actionsRow.addView(spacer(dp(6)))
        actionsRow.addView(engBtn)
        actionsRow.addView(spacer(dp(6)))
        actionsRow.addView(closeBtn)
        panel.addView(actionsRow)

        container.addView(panel)

        try {
            windowManager.addView(container, layoutParams)
            rootView = container
        } catch (_: WindowManager.BadTokenException) {
            handleOverlayPermissionRevoked()
        } catch (_: SecurityException) {
            handleOverlayPermissionRevoked()
        }
    }

    private fun handleOverlayPermissionRevoked() {
        removeOverlay()
        app.settingsRepository.update { it.copy(floatingPillEnabled = false) }
        stopSelf()
    }

    private data class OverlaySnapshot(
        val config: AudioCaptureConfig,
        val engineState: AudioEngineState,
        val connectedClients: Int,
        val musicState: MusicStreamState
    )

    private fun observeLiveState() {
        scope.launch {
            combine(
                app.settingsRepository.config,
                app.audioEngine.state,
                app.virtualMicServer.state,
                app.audioEngine.musicMixer.state
            ) { cfg, engineState, vmicState, musicState ->
                OverlaySnapshot(cfg, engineState, vmicState.connectedClients, musicState)
            }.collectLatest { snap ->
                if (!Settings.canDrawOverlays(this@FloatingOverlayService)) {
                    handleOverlayPermissionRevoked()
                    return@collectLatest
                }
                updateUi(snap)
            }
        }
    }

    private fun updateUi(snap: OverlaySnapshot) {
        val config = snap.config
        val engineState = snap.engineState
        val connectedClients = snap.connectedClients
        val music = snap.musicState

        rootView?.alpha = config.overlayOpacity.coerceIn(0.45f, 1.0f)

        val compact = config.overlayCompactMode
        routeChip?.visibility = if (compact) View.GONE else View.VISIBLE
        routeSpacer?.visibility = if (compact) View.GONE else View.VISIBLE

        val dotColor = when {
            !engineState.isRunning -> COLOR_GRAY
            config.muted -> COLOR_AMBER
            engineState.isRecording -> COLOR_RED
            else -> COLOR_GREEN
        }
        statusDot?.background = roundedBg(dotColor, dp(5).toFloat())

        statusLabel?.text = when {
            !engineState.isRunning -> "Idle"
            config.muted -> "Muted"
            engineState.isRecording -> "Rec"
            connectedClients > 0 -> "Live · $connectedClients"
            else -> "Live"
        }

        muteChip?.apply {
            text = if (config.muted) "Muted" else "Mic"
            background = roundedBg(if (config.muted) COLOR_RED else COLOR_CHIP_BG, dp(12).toFloat())
            setTextColor(if (config.muted) Color.WHITE else COLOR_TEXT)
        }

        routeChip?.apply {
            text = if (config.virtualMicPassthroughEnabled) "Stream" else "Paused"
            background = roundedBg(
                if (config.virtualMicPassthroughEnabled) COLOR_ACCENT_DARK else COLOR_CHIP_BG,
                dp(12).toFloat()
            )
            setTextColor(if (config.virtualMicPassthroughEnabled) Color.WHITE else COLOR_SUBTEXT)
        }

        monitorToggleBtn?.apply {
            text = if (config.monitorEnabled) "Monitor On" else "Monitor"
            background = roundedBg(
                if (config.monitorEnabled) COLOR_GREEN_DARK else COLOR_CHIP_BG,
                dp(12).toFloat()
            )
            setTextColor(if (config.monitorEnabled) Color.WHITE else COLOR_SUBTEXT)
        }

        engineToggleBtn?.apply {
            text = if (engineState.isRunning) "Stop" else "Start"
            background = roundedBg(
                if (engineState.isRunning) COLOR_RED else COLOR_ACCENT_DARK,
                dp(12).toFloat()
            )
            setTextColor(Color.WHITE)
        }

        val hasMusic = music.tracks.isNotEmpty()
        musicDeckSection?.visibility = if (hasMusic) View.VISIBLE else View.GONE
        if (hasMusic) {
            musicTitleLabel?.text = music.currentTrack?.title ?: "Music Library"
            musicPlayPauseChip?.apply {
                text = if (music.isPlaying) "⏸ Pause" else "▶ Play"
                background = roundedBg(
                    if (music.isPlaying) COLOR_ACCENT_DARK else COLOR_CHIP_BG,
                    dp(10).toFloat()
                )
                setTextColor(if (music.isPlaying) Color.WHITE else COLOR_TEXT)
            }
        }

        gainValueLabel?.text = String.format(Locale.US, "%+.1f dB", config.preGainDb)
        gainSeekBar?.let { sb ->
            val targetProgress = ((config.preGainDb - AudioCaptureConfig.MIN_GAIN_DB) * 2f)
                .toInt()
                .coerceIn(0, GAIN_STEPS)
            if (sb.progress != targetProgress) {
                updatingSeekBarFromState = true
                sb.progress = targetProgress
                updatingSeekBarFromState = false
            }
        }
    }

    private fun toggleExpanded() {
        if (!Settings.canDrawOverlays(this)) {
            handleOverlayPermissionRevoked()
            return
        }
        isExpanded = !isExpanded
        expandedPanel?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        expandChip?.text = if (isExpanded) "▴" else "▾"
        rootView?.let { v ->
            try {
                windowManager.updateViewLayout(v, layoutParams)
            } catch (_: WindowManager.BadTokenException) {
                handleOverlayPermissionRevoked()
            } catch (_: SecurityException) {
                handleOverlayPermissionRevoked()
            } catch (_: IllegalArgumentException) {
                handleOverlayPermissionRevoked()
            }
        }
    }

    private fun removeOverlay() {
        rootView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        rootView = null
        expandedPanel = null
    }

    private fun makeChip(label: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(COLOR_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedBg(COLOR_CHIP_BG, dp(12).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
    }

    private fun spacer(widthPx: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, 1)
        }
    }

    private fun roundedBg(fillColor: Int, radiusPx: Float, strokeColor: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(dp(1), strokeColor)
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val ACTION_SHOW = "com.hiresmic.overlay.SHOW"
        private const val ACTION_HIDE = "com.hiresmic.overlay.HIDE"
        private const val ACTION_RESET_POS = "com.hiresmic.overlay.RESET_POS"
        private const val PREFS_OVERLAY = "hires_mic_overlay_pos"
        private const val KEY_POS_X = "pos_x"
        private const val KEY_POS_Y = "pos_y"
        private const val GAIN_STEPS = 84 // -12.0..+30.0 dB in 0.5 dB steps

        private val COLOR_BG = Color.argb(236, 16, 18, 24)
        private val COLOR_SUBCARD = Color.argb(180, 26, 29, 38)
        private val COLOR_BORDER = Color.argb(60, 255, 255, 255)
        private val COLOR_CHIP_BG = Color.argb(220, 36, 40, 52)
        private val COLOR_TEXT = Color.rgb(245, 247, 252)
        private val COLOR_SUBTEXT = Color.rgb(154, 164, 184)
        private val COLOR_ACCENT = Color.rgb(75, 139, 255)
        private val COLOR_ACCENT_DARK = Color.rgb(37, 99, 235)
        private val COLOR_GREEN = Color.rgb(48, 209, 88)
        private val COLOR_GREEN_DARK = Color.rgb(22, 138, 68)
        private val COLOR_RED = Color.rgb(255, 69, 58)
        private val COLOR_AMBER = Color.rgb(255, 159, 10)
        private val COLOR_GRAY = Color.rgb(120, 128, 145)

        fun show(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).setAction(ACTION_SHOW)
            context.startService(intent)
        }

        fun hide(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).setAction(ACTION_HIDE)
            context.startService(intent)
        }

        fun resetPosition(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).setAction(ACTION_RESET_POS)
            context.startService(intent)
        }
    }
}
