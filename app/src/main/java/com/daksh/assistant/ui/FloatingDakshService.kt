package com.daksh.assistant.ui

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.daksh.assistant.MainActivity
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.vision.CameraVisionHelper
import com.daksh.assistant.voice.FillerVoiceEngine
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingDakshService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefsManager: SecurePrefsManager
    private lateinit var brainClient: GeminiBrainClient
    private lateinit var voiceEngine: FillerVoiceEngine
    private lateinit var taskMemoryStore: TaskMemoryStore
    private lateinit var taskLoop: DakshTaskLoop

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var hudView: View? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var edgeGlowView: EdgeGlowOverlayView? = null
    private var isEdgeGlowAttached = false
    private var isHudExpanded = false

    private var statusDotView: View? = null
    private var statusTextView: TextView? = null
    private var transcriptTextView: TextView? = null
    private var replyTextView: TextView? = null
    private var micButtonView: TextView? = null

    private var snapAnimator: ValueAnimator? = null
    private var activeAskJob: Job? = null
    private var longPressTriggered = false
    private var isDragging = false

    private val longPressRunnable = Runnable {
        if (!isDragging) {
            longPressTriggered = true
            bubbleView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            openMainActivity()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!canDrawOverlay(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefsManager = SecurePrefsManager(this)
        brainClient = GeminiBrainClient(prefsManager)
        voiceEngine = FillerVoiceEngine(this)
        taskMemoryStore = TaskMemoryStore(this)
        taskLoop = DakshTaskLoop(this, brainClient, voiceEngine, taskMemoryStore)

        startForegroundSafely()
        createBubbleView()
        observeVisionResults()
        observeEdgeGlowSignals()
        _isRunning.value = true
    }

    private fun observeEdgeGlowSignals() {
        serviceScope.launch {
            voiceEngine.amplitude.collect { amp ->
                if (isEdgeGlowAttached) {
                    edgeGlowView?.setAmplitude(maxOf(amp, externalGlowAmplitude.value))
                }
            }
        }
        serviceScope.launch {
            externalGlowActive.collect { active ->
                if (active) {
                    showEdgeGlow()
                } else if (!isHudExpanded && !voiceEngine.isListening.value && !taskLoop.isRunning()) {
                    hideEdgeGlow()
                }
            }
        }
        serviceScope.launch {
            externalGlowAmplitude.collect { amp ->
                if (isEdgeGlowAttached) {
                    edgeGlowView?.setAmplitude(maxOf(amp, voiceEngine.amplitude.value))
                }
            }
        }
    }

    private fun showEdgeGlow() {
        mainHandler.post {
            if (!canDrawOverlay(this)) return@post
            val glow = edgeGlowView ?: EdgeGlowOverlayView(this).also { view ->
                view.onFadeOutComplete = {
                    detachEdgeGlowIfIdle()
                }
                edgeGlowView = view
            }
            if (!isEdgeGlowAttached) {
                try {
                    windowManager.addView(
                        glow,
                        EdgeGlowOverlayView.createOverlayLayoutParams(overlayWindowType()),
                    )
                    isEdgeGlowAttached = true
                } catch (_: Exception) {
                    isEdgeGlowAttached = false
                    return@post
                }
            }
            glow.setGlowVisible(true)
            glow.setAmplitude(maxOf(voiceEngine.amplitude.value, externalGlowAmplitude.value))
        }
    }

    private fun hideEdgeGlow() {
        mainHandler.post {
            edgeGlowView?.setGlowVisible(false)
        }
    }

    private fun detachEdgeGlowIfIdle() {
        mainHandler.post {
            if (!isEdgeGlowAttached) return@post
            try {
                edgeGlowView?.let { if (it.parent != null) windowManager.removeView(it) }
            } catch (_: Exception) {
                // Ignore detach error.
            } finally {
                isEdgeGlowAttached = false
            }
        }
    }

    private fun observeVisionResults() {
        serviceScope.launch {
            var skippedInitial = false
            CameraVisionHelper.latestResult.collect { result ->
                if (!skippedInitial) {
                    skippedInitial = true
                    return@collect
                }
                if (result != null) {
                    replyTextView?.text = result.replyHi
                    updateHudStatus(STATUS_READY_HI, COLOR_CYAN)
                    voiceEngine.stopListening()
                    if (!externalGlowActive.value && !taskLoop.isRunning() && !isHudExpanded) {
                        hideEdgeGlow()
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startForegroundSafely() {
        createNotificationChannel()
        val notification = buildSilentNotification()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMic) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                    )
                } else {
                    stopSelf()
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: SecurityException) {
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildSilentNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, FloatingDakshService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openPending)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_stop_action), stopPending)
            .build()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleView() {
        val sizePx = dp(BUBBLE_SIZE_DP)
        val screenWidth = getScreenWidthPx()
        val screenHeight = getScreenHeightPx()
        val edgeMargin = dp(10)

        val outer = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(COLOR_CYAN_GLOW, COLOR_BLUE_GLOW),
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), COLOR_CYAN)
            }
            elevation = dp(10).toFloat()
            contentDescription = getString(R.string.notification_title)
        }

        val inner = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_PANEL_SOLID)
            }
        }
        val innerLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ).apply {
            val inset = dp(3)
            setMargins(inset, inset, inset, inset)
        }
        outer.addView(inner, innerLp)

        val label = TextView(this).apply {
            text = "द"
            setTextColor(COLOR_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        inner.addView(
            label,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val layoutType = overlayWindowType()
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - sizePx - edgeMargin
            y = (screenHeight * 0.34f).toInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        outer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    longPressTriggered = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_DURATION_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val maxX = (getScreenWidthPx() - sizePx).coerceAtLeast(0)
                        val maxY = (getScreenHeightPx() - sizePx - dp(32)).coerceAtLeast(dp(32))
                        params.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (initialY + dy.toInt()).coerceIn(dp(32), maxY)
                        try {
                            windowManager.updateViewLayout(outer, params)
                        } catch (_: Exception) {
                            // Ignore if view was detached during stop.
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    when {
                        longPressTriggered -> Unit
                        isDragging -> snapBubbleToEdge(outer, params, sizePx, edgeMargin)
                        else -> toggleHudOverlay()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        snapBubbleToEdge(outer, params, sizePx, edgeMargin)
                    }
                    true
                }

                else -> false
            }
        }

        bubbleView = outer
        bubbleParams = params
        try {
            windowManager.addView(outer, params)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun snapBubbleToEdge(
        view: View,
        params: WindowManager.LayoutParams,
        sizePx: Int,
        edgeMargin: Int,
    ) {
        val screenWidth = getScreenWidthPx()
        val centerX = params.x + sizePx / 2
        val targetX = if (centerX < screenWidth / 2) {
            edgeMargin
        } else {
            (screenWidth - sizePx - edgeMargin).coerceAtLeast(edgeMargin)
        }
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                try {
                    if (view.parent != null) {
                        windowManager.updateViewLayout(view, params)
                    }
                } catch (_: Exception) {
                    cancel()
                }
            }
            start()
        }
    }

    private fun toggleHudOverlay() {
        if (isHudExpanded) {
            collapseHud()
        } else {
            expandHud()
        }
    }

    private fun expandHud() {
        if (isHudExpanded) return
        if (hudView == null) {
            hudView = buildHudCardView()
        }
        val cardWidth = (getScreenWidthPx() - dp(32)).coerceAtMost(dp(380))
        val params = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            y = dp(96)
        }
        hudParams = params
        try {
            bubbleView?.visibility = View.GONE
            windowManager.addView(hudView, params)
            isHudExpanded = true
            showEdgeGlow()
        } catch (_: Exception) {
            bubbleView?.visibility = View.VISIBLE
            isHudExpanded = false
        }
    }

    private fun collapseHud(keepGlow: Boolean = false) {
        if (!isHudExpanded) return
        try {
            hudView?.let { if (it.parent != null) windowManager.removeView(it) }
        } catch (_: Exception) {
            // Ignore detach error.
        }
        bubbleView?.visibility = View.VISIBLE
        isHudExpanded = false
        if (!keepGlow && !externalGlowActive.value && !taskLoop.isRunning()) {
            hideEdgeGlow()
        }
    }

    private fun buildHudCardView(): View {
        // Outer glow border wrapper (cyan -> electric blue)
        val glowWrapper = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(COLOR_CYAN, COLOR_BLUE),
            ).apply {
                cornerRadius = dp(18).toFloat()
            }
            val borderPad = dp(2)
            setPadding(borderPad, borderPad, borderPad, borderPad)
            elevation = dp(14).toFloat()
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(COLOR_HUD_BG)
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        glowWrapper.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Header Row: Brand + Collapse (✕)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleText = TextView(this).apply {
            text = "दक्ष (DAKSH)"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_CYAN)
            }
        }
        statusDotView = dot
        statusRow.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)))

        val statusTv = TextView(this).apply {
            text = STATUS_READY_HI
            setTextColor(COLOR_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(7), 0, 0, 0)
        }
        statusTextView = statusTv
        statusRow.addView(statusTv)

        titleCol.addView(titleText)
        titleCol.addView(statusRow)
        headerRow.addView(
            titleCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        val collapseBtn = TextView(this).apply {
            text = "✕"
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            contentDescription = "Collapse to bubble"
            background = makeHudButtonBg(COLOR_INPUT_BG, COLOR_BORDER_SUBTLE, radiusDp = 10)
            setOnClickListener { collapseHud() }
        }
        headerRow.addView(collapseBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        card.addView(
            headerRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Divider
        card.addView(
            View(this).apply { setBackgroundColor(COLOR_BORDER_SUBTLE) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                setMargins(0, dp(10), 0, dp(10))
            },
        )

        // Transcript box
        val transcriptLabel = TextView(this).apply {
            text = "आपने कहा"
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
        }
        card.addView(transcriptLabel)

        val transcriptTv = TextView(this).apply {
            text = "🎤 माइक दबाएँ और बोलें…"
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = makeHudButtonBg(COLOR_INPUT_BG, COLOR_BORDER_SUBTLE, radiusDp = 10)
        }
        transcriptTextView = transcriptTv
        card.addView(
            transcriptTv,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(0, dp(4), 0, dp(10))
            },
        )

        // Reply box (scrollable if reply grows)
        val replyLabel = TextView(this).apply {
            text = "DAKSH"
            setTextColor(COLOR_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
        }
        card.addView(replyLabel)

        val replyScroll = ScrollView(this).apply {
            background = makeHudButtonBg(COLOR_REPLY_BG, COLOR_CYAN_DIM, radiusDp = 10)
        }
        val replyTv = TextView(this).apply {
            text = "जी बॉस, आज्ञा दीजिए।"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        replyTextView = replyTv
        replyScroll.addView(replyTv)
        card.addView(
            replyScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(0, dp(4), 0, dp(12))
                height = dp(86)
            },
        )

        // Controls row: Mic, Stop, Settings
        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val micBtn = TextView(this).apply {
            text = "🎤 Mic"
            setTextColor(COLOR_VOID)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = "Start voice input"
            background = makeHudButtonBg(COLOR_CYAN, COLOR_CYAN, radiusDp = 12)
            setOnClickListener { startOverlayVoiceTurn() }
        }
        micButtonView = micBtn
        controlsRow.addView(
            micBtn,
            LinearLayout.LayoutParams(0, dp(48), 1.25f).apply {
                marginEnd = dp(8)
            },
        )

        val stopBtn = TextView(this).apply {
            text = "⏹ Stop"
            setTextColor(COLOR_DANGER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = "Stop voice and speech"
            background = makeHudButtonBg(COLOR_DANGER_WASH, COLOR_DANGER, radiusDp = 12)
            setOnClickListener { stopCurrentInteraction() }
        }
        controlsRow.addView(
            stopBtn,
            LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginEnd = dp(8)
            },
        )

        val settingsBtn = TextView(this).apply {
            text = "⚙ Settings"
            setTextColor(COLOR_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = "Open settings"
            background = makeHudButtonBg(COLOR_INPUT_BG, COLOR_CYAN_DIM, radiusDp = 12)
            setOnClickListener {
                collapseHud()
                openMainActivity()
            }
        }
        controlsRow.addView(
            settingsBtn,
            LinearLayout.LayoutParams(0, dp(48), 1.1f),
        )

        card.addView(
            controlsRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        return glowWrapper
    }

    private fun startOverlayVoiceTurn() {
        activeAskJob?.cancel()
        activeAskJob = null
        voiceEngine.stopAll()

        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            updateHudStatus("अनुमति आवश्यक", COLOR_DANGER)
            replyTextView?.text = getString(R.string.mic_permission_denied)
            return
        }

        updateHudStatus(STATUS_LISTENING_HI, COLOR_AMBER)
        transcriptTextView?.text = STATUS_LISTENING_HI
        setMicButtonActive(true)
        showEdgeGlow()

        voiceEngine.startListening(
            onTranscript = { transcript ->
                // Immediately turn off mic and collapse HUD back to circular bubble
                // while keeping edge glow + voice updates running in the background.
                voiceEngine.stopListening()
                setMicButtonActive(false)
                transcriptTextView?.text = transcript
                collapseHud(keepGlow = true)

                // 0-API FIRST: run local commands BEFORE checking Gemini API key
                val localCmd = LocalCommandParser.parse(transcript)
                if (localCmd != null) {
                    val replyText = IntentActionRouter.execute(
                        context = this@FloatingDakshService,
                        action = localCmd.action,
                        userPrompt = transcript,
                    )
                    updateHudStatus(STATUS_SPEAKING_HI, COLOR_EMERALD)
                    replyTextView?.text = replyText
                    voiceEngine.speakFinal(replyText) {
                        voiceEngine.stopListening()
                        updateHudStatus(STATUS_READY_HI, COLOR_CYAN)
                        if (!externalGlowActive.value && !taskLoop.isRunning()) {
                            hideEdgeGlow()
                        }
                    }
                    return@startListening
                }

                updateHudStatus(STATUS_THINKING_HI, COLOR_CYAN)
                voiceEngine.startFillerTimer()

                activeAskJob = serviceScope.launch {
                    brainClient.askDaksh(
                        userText = transcript,
                        onStatus = { status ->
                            if (status == GeminiBrainClient.STATUS_RETRYING) {
                                updateHudStatus(STATUS_RETRYING_HI, COLOR_AMBER)
                                voiceEngine.speakRetryFiller()
                            } else {
                                updateHudStatus(STATUS_THINKING_HI, COLOR_CYAN)
                            }
                        },
                        onResult = { action ->
                            if (action.action == GeminiBrainClient.ACTION_APP_TASK && !action.needsConfirm) {
                                val taskGoal = transcript.ifBlank { action.target }
                                updateHudStatus(STATUS_THINKING_HI, COLOR_CYAN)
                                replyTextView?.text = action.replyHi
                                showEdgeGlow()
                                taskLoop.start(
                                    goal = taskGoal,
                                    initialTargetApp = action.target,
                                    onHudUpdate = { hudMsg ->
                                        replyTextView?.text = hudMsg
                                        val stillRunning = taskLoop.isRunning()
                                        updateHudStatus(
                                            if (stillRunning) STATUS_THINKING_HI else STATUS_READY_HI,
                                            if (stillRunning) COLOR_CYAN else COLOR_EMERALD,
                                        )
                                        if (!stillRunning) {
                                            voiceEngine.stopListening()
                                            if (!externalGlowActive.value) {
                                                hideEdgeGlow()
                                            }
                                        }
                                    },
                                )
                            } else {
                                val finalReply = if (!action.needsConfirm) {
                                    IntentActionRouter.execute(
                                        context = this@FloatingDakshService,
                                        action = action,
                                        userPrompt = transcript,
                                    )
                                } else {
                                    action.replyHi
                                }
                                updateHudStatus(STATUS_SPEAKING_HI, COLOR_EMERALD)
                                replyTextView?.text = finalReply
                                // CameraCaptureActivity manages its own voice response
                                if (action.action != GeminiBrainClient.ACTION_CAMERA_VISION) {
                                    voiceEngine.speakFinal(finalReply) {
                                        voiceEngine.stopListening()
                                        updateHudStatus(STATUS_READY_HI, COLOR_CYAN)
                                        if (!externalGlowActive.value && !taskLoop.isRunning()) {
                                            hideEdgeGlow()
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
            },
            onError = { errorMsg ->
                voiceEngine.stopListening()
                setMicButtonActive(false)
                updateHudStatus(STATUS_READY_HI, COLOR_CYAN)
                replyTextView?.text = errorMsg
                collapseHud(keepGlow = false)
                if (!externalGlowActive.value && !taskLoop.isRunning()) {
                    hideEdgeGlow()
                }
            },
            onPartialResult = { partial ->
                transcriptTextView?.text = partial
            },
        )
    }

    private fun stopCurrentInteraction() {
        activeAskJob?.cancel()
        activeAskJob = null
        externalGlowActive.value = false
        externalGlowAmplitude.value = 0f
        if (::taskLoop.isInitialized) {
            taskLoop.stopTask()
        }
        voiceEngine.stopAll()
        setMicButtonActive(false)
        updateHudStatus(STATUS_READY_HI, COLOR_CYAN)
        if (!isHudExpanded) {
            hideEdgeGlow()
        }
    }

    private fun updateHudStatus(text: String, color: Int) {
        statusTextView?.text = text
        statusTextView?.setTextColor(color)
        (statusDotView?.background as? GradientDrawable)?.setColor(color)
    }

    private fun setMicButtonActive(active: Boolean) {
        val btn = micButtonView ?: return
        if (active) {
            btn.setTextColor(COLOR_VOID)
            btn.background = makeHudButtonBg(COLOR_AMBER, COLOR_AMBER, radiusDp = 12)
        } else {
            btn.setTextColor(COLOR_VOID)
            btn.background = makeHudButtonBg(COLOR_CYAN, COLOR_CYAN, radiusDp = 12)
        }
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(intent)
    }

    private fun makeHudButtonBg(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun getScreenWidthPx(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.width()
        } else {
            resources.displayMetrics.widthPixels
        }

    private fun getScreenHeightPx(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.height()
        } else {
            resources.displayMetrics.heightPixels
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    override fun onDestroy() {
        _isRunning.value = false
        mainHandler.removeCallbacks(longPressRunnable)
        snapAnimator?.cancel()
        activeAskJob?.cancel()
        serviceScope.cancel()
        if (::taskLoop.isInitialized) {
            taskLoop.stopTask()
        }
        if (::voiceEngine.isInitialized) {
            voiceEngine.release()
        }
        if (::taskMemoryStore.isInitialized) {
            taskMemoryStore.close()
        }
        try {
            hudView?.let { if (it.parent != null) windowManager.removeView(it) }
        } catch (_: Exception) {
            // Ignore cleanup failure.
        }
        try {
            bubbleView?.let { if (it.parent != null) windowManager.removeView(it) }
        } catch (_: Exception) {
            // Ignore cleanup failure.
        }
        try {
            edgeGlowView?.let {
                it.setGlowVisible(false)
                if (it.parent != null) windowManager.removeView(it)
            }
        } catch (_: Exception) {
            // Ignore cleanup failure.
        }
        isEdgeGlowAttached = false
        edgeGlowView = null
        hudView = null
        bubbleView = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.daksh.assistant.action.STOP_OVERLAY"

        private const val CHANNEL_ID = "daksh_overlay_channel"
        private const val NOTIFICATION_ID = 1004
        private const val BUBBLE_SIZE_DP = 58
        private const val LONG_PRESS_DURATION_MS = 1500L

        private const val STATUS_READY_HI = "दक्ष तैयार है"
        private const val STATUS_LISTENING_HI = "सुन रहा हूँ..."
        private const val STATUS_THINKING_HI = "सोच रहा हूँ..."
        private const val STATUS_RETRYING_HI = "फिर से प्रयास..."
        private const val STATUS_SPEAKING_HI = "बोल रहा हूँ..."

        private val COLOR_VOID = Color.parseColor("#050811")
        private val COLOR_PANEL_SOLID = Color.parseColor("#0A1122")
        private val COLOR_HUD_BG = Color.parseColor("#F00A1122")
        private val COLOR_INPUT_BG = Color.parseColor("#060B16")
        private val COLOR_REPLY_BG = Color.parseColor("#1800F3FF")
        private val COLOR_CYAN = Color.parseColor("#00F3FF")
        private val COLOR_CYAN_DIM = Color.parseColor("#6600F3FF")
        private val COLOR_CYAN_GLOW = Color.parseColor("#3300F3FF")
        private val COLOR_BLUE = Color.parseColor("#2563EB")
        private val COLOR_BLUE_GLOW = Color.parseColor("#552563EB")
        private val COLOR_EMERALD = Color.parseColor("#10B981")
        private val COLOR_AMBER = Color.parseColor("#F59E0B")
        private val COLOR_DANGER = Color.parseColor("#EF4444")
        private val COLOR_DANGER_WASH = Color.parseColor("#28EF4444")
        private val COLOR_BORDER_SUBTLE = Color.parseColor("#3300F3FF")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#E6F4FF")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#8BA3C7")
        private val COLOR_TEXT_MUTED = Color.parseColor("#587094")

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val externalGlowActive = MutableStateFlow(false)
        private val externalGlowAmplitude = MutableStateFlow(0f)

        fun setExternalEdgeGlow(active: Boolean, amplitude: Float = 0f) {
            externalGlowActive.value = active
            externalGlowAmplitude.value = amplitude.coerceIn(0f, 1f)
        }

        fun updateExternalGlowAmplitude(amplitude: Float) {
            externalGlowAmplitude.value = amplitude.coerceIn(0f, 1f)
        }

        fun canDrawOverlay(context: Context): Boolean =
            Settings.canDrawOverlays(context)

        fun start(context: Context) {
            val intent = Intent(context, FloatingDakshService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            externalGlowActive.value = false
            externalGlowAmplitude.value = 0f
            context.stopService(Intent(context, FloatingDakshService::class.java))
        }
    }
}
