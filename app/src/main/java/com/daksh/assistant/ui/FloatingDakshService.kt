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
import android.graphics.Outline
import android.graphics.PixelFormat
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
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.daksh.assistant.MainActivity
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.automation.DakshAccessibilityService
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
    private var orbContainerView: View? = null
    private var orbView: Daksh3DOrbView? = null
    private var edgeGlowView: EdgeGlowOverlayView? = null
    private var isEdgeGlowAttached = false
    private var isOrbExpanded = false
    @Volatile
    private var isFollowUpSessionActive = false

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

        activeInstance = this
        startForegroundSafely()
        createBubbleView()
        observeVisionResults()
        observeEdgeGlowSignals()
        _isRunning.value = true
    }

    private fun observeEdgeGlowSignals() {
        serviceScope.launch {
            voiceEngine.amplitude.collect { amp ->
                val mergedAmp = maxOf(amp, externalGlowAmplitude.value)
                if (isEdgeGlowAttached) {
                    edgeGlowView?.setAmplitude(mergedAmp)
                }
                if (isOrbExpanded) {
                    orbView?.setAmplitude(mergedAmp)
                }
            }
        }
        serviceScope.launch {
            externalGlowActive.collect { active ->
                if (active) {
                    showEdgeGlow()
                } else if (!isOrbExpanded && !isFollowUpSessionActive && !voiceEngine.isListening.value && !taskLoop.isRunning()) {
                    hideEdgeGlow()
                }
            }
        }
        serviceScope.launch {
            externalGlowAmplitude.collect { amp ->
                val mergedAmp = maxOf(amp, voiceEngine.amplitude.value)
                if (isEdgeGlowAttached) {
                    edgeGlowView?.setAmplitude(mergedAmp)
                }
                if (isOrbExpanded) {
                    orbView?.setAmplitude(mergedAmp)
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
                    voiceEngine.stopListening()
                    orbView?.setMode(OrbMode.IDLE)
                    if (!externalGlowActive.value && !taskLoop.isRunning()) {
                        collapseToBubble(keepGlow = false)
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
                intArrayOf(COLOR_EMERALD, COLOR_CYAN, COLOR_ELECTRIC_BLUE),
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), COLOR_CYAN)
            }
            elevation = dp(12).toFloat()
            contentDescription = "DAKSH"
        }

        val inner = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_VOID)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        val innerLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ).apply {
            val inset = dp(3)
            setMargins(inset, inset, inset, inset)
        }
        outer.addView(inner, innerLp)

        val emblemImage = ImageView(this).apply {
            setImageResource(R.drawable.daksh_neon_icon_1798295891592)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "DAKSH"
        }
        inner.addView(
            emblemImage,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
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
                        else -> toggleOrbOverlay()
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

    private fun toggleOrbOverlay() {
        if (isOrbExpanded || isFollowUpSessionActive || voiceEngine.isListening.value || taskLoop.isRunning()) {
            stopCurrentInteraction()
        } else {
            expandOrbOverlay()
            startOverlayVoiceTurn(isFollowUp = false)
        }
    }

    private fun expandOrbOverlay() {
        if (isOrbExpanded) return
        if (orbContainerView == null) {
            orbContainerView = buildOrbOverlayView()
        }
        val orbSizePx = dp(ORB_OVERLAY_SIZE_DP)
        val params = WindowManager.LayoutParams(
            orbSizePx,
            orbSizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            y = dp(104)
        }
        try {
            bubbleView?.visibility = View.GONE
            windowManager.addView(orbContainerView, params)
            isOrbExpanded = true
            orbView?.setMode(OrbMode.LISTENING)
            orbView?.setAmplitude(0.18f)
            orbContainerView?.apply {
                scaleX = 0.55f
                scaleY = 0.55f
                alpha = 0f
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            showEdgeGlow()
        } catch (_: Exception) {
            bubbleView?.visibility = View.VISIBLE
            isOrbExpanded = false
        }
    }

    private fun collapseToBubble(keepGlow: Boolean = false) {
        mainHandler.post {
            if (isOrbExpanded) {
                try {
                    orbContainerView?.animate()?.cancel()
                    orbContainerView?.let { if (it.parent != null) windowManager.removeView(it) }
                } catch (_: Exception) {
                    // Ignore detach error.
                }
                isOrbExpanded = false
            }
            orbView?.setMode(OrbMode.IDLE)
            orbView?.setAmplitude(0f)
            bubbleView?.visibility = View.VISIBLE
            if (!keepGlow && !isFollowUpSessionActive && !externalGlowActive.value && !taskLoop.isRunning()) {
                hideEdgeGlow()
            }
        }
    }

    private fun buildOrbOverlayView(): View {
        val container = FrameLayout(this).apply {
            contentDescription = "DAKSH active orb. Tap to stop."
            setOnClickListener { stopCurrentInteraction() }
            setOnLongClickListener {
                collapseToBubble(keepGlow = false)
                openMainActivity()
                true
            }
        }
        val orb = Daksh3DOrbView(this).apply {
            setMode(OrbMode.LISTENING)
            setAmplitude(0.15f)
            isClickable = false
            isFocusable = false
        }
        orbView = orb
        container.addView(
            orb,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        return container
    }

    private fun startOverlayVoiceTurn(isFollowUp: Boolean = false) {
        activeAskJob?.cancel()
        activeAskJob = null
        voiceEngine.stopAll()

        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            isFollowUpSessionActive = false
            orbView?.setMode(OrbMode.ERROR)
            voiceEngine.speakFinal(getString(R.string.mic_permission_denied)) {
                collapseToBubble(keepGlow = false)
            }
            return
        }

        mainHandler.post {
            if (!isFollowUp && isOrbExpanded) {
                orbView?.setMode(OrbMode.LISTENING)
                orbView?.setAmplitude(0.2f)
            }
        }
        showEdgeGlow()

        voiceEngine.startListening(
            onTranscript = { transcript ->
                voiceEngine.stopListening()
                if (transcript.isNotBlank()) {
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, transcript)
                }

                // 0-API FIRST: run local commands BEFORE checking Gemini API key
                val localCmd = LocalCommandParser.parse(transcript)
                if (localCmd != null) {
                    if (localCmd.action.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, localCmd.action.replyHi)
                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                        voiceEngine.speakFinal(localCmd.action.replyHi) {
                            collapseToBubble(keepGlow = false)
                        }
                        return@startListening
                    }

                    val keepFollowUp = IntentActionRouter.isFollowUpEligibleAction(localCmd.action.action)
                    if (keepFollowUp || localCmd.shouldMinimize) {
                        collapseToBubble(keepGlow = true)
                    } else {
                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                    }

                    val execResult = IntentActionRouter.executeWithCallback(
                        context = this@FloatingDakshService,
                        action = localCmd.action,
                        userPrompt = transcript,
                        onAsyncReply = { asyncReply ->
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                            finishOverlayActionSpeech(asyncReply, keepFollowUp)
                        },
                        onFallbackToTaskLoop = { fallbackGoal ->
                            launchTaskLoopFromOverlay(
                                goal = fallbackGoal,
                                initialTargetApp = "",
                            )
                        },
                    )
                    if (execResult.awaitingAsyncReply) {
                        collapseToBubble(keepGlow = true)
                        return@startListening
                    }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                    finishOverlayActionSpeech(execResult.reply, keepFollowUp)
                    return@startListening
                }

                mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.THINKING) }
                voiceEngine.startFillerTimer()

                val screenHint = captureExternalScreenHint()
                activeAskJob = serviceScope.launch {
                    brainClient.askDaksh(
                        userText = transcript,
                        screenContextHint = screenHint,
                        onStatus = { status ->
                            if (status == GeminiBrainClient.STATUS_RETRYING) {
                                mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.THINKING) }
                                voiceEngine.speakRetryFiller()
                            } else {
                                mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.THINKING) }
                            }
                        },
                        onResult = { action ->
                            if (action.action == GeminiBrainClient.ACTION_APP_TASK && !action.needsConfirm) {
                                val taskGoal = transcript.ifBlank { action.target }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, action.replyHi)
                                launchTaskLoopFromOverlay(
                                    goal = taskGoal,
                                    initialTargetApp = action.target,
                                )
                            } else {
                                val keepFollowUp = !action.needsConfirm &&
                                    IntentActionRouter.isFollowUpEligibleAction(action.action)
                                val launchesExternal = !action.needsConfirm &&
                                    IntentActionRouter.isExternalLaunchAction(action.action)
                                if (keepFollowUp || launchesExternal) {
                                    collapseToBubble(keepGlow = true)
                                } else {
                                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                                }

                                val finalReply = if (!action.needsConfirm) {
                                    IntentActionRouter.execute(
                                        context = this@FloatingDakshService,
                                        action = action,
                                        userPrompt = transcript,
                                    )
                                } else {
                                    action.replyHi
                                }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                                // CameraCaptureActivity manages its own voice response
                                if (action.action != GeminiBrainClient.ACTION_CAMERA_VISION) {
                                    finishOverlayActionSpeech(finalReply, keepFollowUp)
                                }
                            }
                        },
                    )
                }
            },
            onError = {
                isFollowUpSessionActive = false
                voiceEngine.stopListening()
                collapseToBubble(keepGlow = false)
            },
            onAmplitude = { amp ->
                if (isEdgeGlowAttached) {
                    edgeGlowView?.setAmplitude(amp)
                }
                if (isOrbExpanded) {
                    orbView?.setAmplitude(amp)
                }
            },
        )
    }

    private fun finishOverlayActionSpeech(reply: String, keepFollowUp: Boolean) {
        if (keepFollowUp) {
            isFollowUpSessionActive = true
            collapseToBubble(keepGlow = true)
            showEdgeGlow()
        } else {
            isFollowUpSessionActive = false
            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
        }
        voiceEngine.speakFinal(reply) {
            voiceEngine.stopListening()
            if (keepFollowUp && isFollowUpSessionActive) {
                mainHandler.postDelayed(
                    {
                        if (isFollowUpSessionActive) {
                            startOverlayVoiceTurn(isFollowUp = true)
                        }
                    },
                    FOLLOW_UP_LISTEN_DELAY_MS,
                )
            } else {
                isFollowUpSessionActive = false
                collapseToBubble(keepGlow = false)
            }
        }
    }

    private fun launchTaskLoopFromOverlay(goal: String, initialTargetApp: String) {
        isFollowUpSessionActive = true
        collapseToBubble(keepGlow = true)
        showEdgeGlow()
        taskLoop.start(
            goal = goal,
            initialTargetApp = initialTargetApp,
            onHudUpdate = { },
            onTaskFinished = { completedCleanly ->
                if (completedCleanly && isFollowUpSessionActive) {
                    mainHandler.postDelayed(
                        {
                            if (isFollowUpSessionActive) {
                                startOverlayVoiceTurn(isFollowUp = true)
                            }
                        },
                        FOLLOW_UP_LISTEN_DELAY_MS,
                    )
                } else {
                    isFollowUpSessionActive = false
                    voiceEngine.stopListening()
                    collapseToBubble(keepGlow = false)
                }
            },
        )
    }

    private fun captureExternalScreenHint(): String {
        val service = DakshAccessibilityService.instance ?: return ""
        val pkg = service.getForegroundPackage().lowercase()
        if (pkg.isBlank() ||
            pkg == packageName.lowercase() ||
            pkg.contains("daksh") ||
            pkg.contains("com.example")
        ) {
            return ""
        }
        return service.dumpScreenElements().take(900)
    }

    private fun stopCurrentInteraction() {
        isFollowUpSessionActive = false
        activeAskJob?.cancel()
        activeAskJob = null
        externalGlowActive.value = false
        externalGlowAmplitude.value = 0f
        if (::taskLoop.isInitialized) {
            taskLoop.stopTask()
        }
        voiceEngine.stopAll()
        collapseToBubble(keepGlow = false)
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(intent)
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
        if (activeInstance === this) {
            activeInstance = null
        }
        isFollowUpSessionActive = false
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
            orbContainerView?.animate()?.cancel()
            orbContainerView?.let { if (it.parent != null) windowManager.removeView(it) }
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
        isOrbExpanded = false
        edgeGlowView = null
        orbContainerView = null
        orbView = null
        bubbleView = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.daksh.assistant.action.STOP_OVERLAY"

        private const val CHANNEL_ID = "daksh_overlay_channel"
        private const val NOTIFICATION_ID = 1004
        private const val BUBBLE_SIZE_DP = 58
        private const val ORB_OVERLAY_SIZE_DP = 172
        private const val LONG_PRESS_DURATION_MS = 1500L
        private const val FOLLOW_UP_LISTEN_DELAY_MS = 260L

        private val COLOR_VOID = Color.parseColor("#040A0E")
        private val COLOR_EMERALD = Color.parseColor("#00E676")
        private val COLOR_CYAN = Color.parseColor("#00E5FF")
        private val COLOR_ELECTRIC_BLUE = Color.parseColor("#2979FF")

        @Volatile
        private var activeInstance: FloatingDakshService? = null

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val externalGlowActive = MutableStateFlow(false)
        private val externalGlowAmplitude = MutableStateFlow(0f)

        fun startFollowUpTurn() {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.isFollowUpSessionActive = true
                svc.collapseToBubble(keepGlow = true)
                svc.showEdgeGlow()
                svc.startOverlayVoiceTurn(isFollowUp = true)
            }
        }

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
