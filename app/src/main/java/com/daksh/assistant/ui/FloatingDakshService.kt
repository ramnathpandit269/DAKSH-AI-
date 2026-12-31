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
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.daksh.assistant.MainActivity
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.PendingTaskManager
import com.daksh.assistant.agent.ActiveSessionContext
import com.daksh.assistant.agent.CapabilityInventory
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.agent.ThinkingStatusStore
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.brain.NetworkUtils
import com.daksh.assistant.brain.SmartModelRouter
import com.daksh.assistant.data.ConnectionLogStore
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.ToolPreferences
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.data.db.ChatMessage
import com.daksh.assistant.data.db.ChatRepository
import com.daksh.assistant.data.db.DakshDatabase
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.media.ReferencePhotoManager
import com.daksh.assistant.memory.AutoMemoryManager
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.memory.WorkflowMemoryStore
import com.daksh.assistant.notifications.ActiveWhatsAppChatState
import com.daksh.assistant.notifications.NotificationRadarService
import com.daksh.assistant.notifications.NotificationRadarStore
import com.daksh.assistant.notifications.PersonalNotificationAnnouncer
import com.daksh.assistant.notifications.WhatsAppChatCoordinator
import com.daksh.assistant.scheduler.ScheduledActionManager
import com.daksh.assistant.skills.SkillRegistry
import com.daksh.assistant.system.KeepAwakeController
import com.daksh.assistant.vision.CameraVisionHelper
import com.daksh.assistant.voice.FillerVoiceEngine
import com.example.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private var bubbleCoreView: View? = null
    private var bubbleInnerContainer: FrameLayout? = null
    private var bubblePulseRingView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleEmblemImage: ImageView? = null
    private var bubbleMiniOrbView: Daksh3DOrbView? = null
    private var bubblePulseAnimator: ValueAnimator? = null
    private var isBubblePulsing = false
    private var orbContainerView: View? = null
    private var orbView: Daksh3DOrbView? = null
    private var edgeGlowView: EdgeGlowOverlayView? = null
    private var edgeGlowParams: WindowManager.LayoutParams? = null
    private var isEdgeGlowAttached = false
    private var isOrbExpanded = false
    private var isHiddenForSettings = false
    private var isTemporarilyHidden = false
    private var statusPillView: LinearLayout? = null
    private var statusPillDotView: View? = null
    private var statusPillLabelView: TextView? = null
    private var statusPillParams: WindowManager.LayoutParams? = null
    private var isStatusPillAttached = false
    private var waOverlayCardView: LinearLayout? = null
    private var isWaOverlayAttached = false
    private var lastPillBubbleX = Int.MIN_VALUE
    private var lastPillBubbleY = Int.MIN_VALUE
    @Volatile
    private var isFollowUpSessionActive = false
    @Volatile
    private var isInteractiveTaskMode = false
    @Volatile
    private var isAgentManagedTask = false

    private var snapAnimator: ValueAnimator? = null
    private var activeAskJob: Job? = null
    private var orbWakeBurstJob: Job? = null
    @Volatile
    private var chatRepositoryInstance: ChatRepository? = null
    private var notificationAnnouncer: PersonalNotificationAnnouncer? = null
    private val radarMessageListener = NotificationRadarService.PersonalMessageListener { record ->
        notificationAnnouncer?.onNewPersonalMessage(record)
    }
    @Volatile
    private var isHandlingGlobalKill = false
    private val globalKillListener: () -> Unit = {
        if (!isHandlingGlobalKill) {
            isHandlingGlobalKill = true
            try {
                orbWakeBurstJob?.cancel()
                orbWakeBurstJob = null
                notificationAnnouncer?.cancel()
                isFollowUpSessionActive = false
                isInteractiveTaskMode = false
                isAgentManagedTask = false
                _isTaskModeActive.value = false
                activeAskJob?.cancel()
                activeAskJob = null
                externalGlowActive.value = false
                externalGlowAmplitude.value = 0f
                externalSpeaking.value = false
                _statusPillText.value = null
                mainHandler.post {
                    mainHandler.removeCallbacks(autoHideStatusPillRunnable)
                    detachStatusPillOnMain()
                    stopBubbleSpeakingPulse()
                    collapseToBubble(keepGlow = false)
                }
                if (::voiceEngine.isInitialized) {
                    voiceEngine.stopAll()
                }
            } finally {
                isHandlingGlobalKill = false
            }
        }
    }
    private var longPressTriggered = false
    private var isDragging = false

    private val autoHideStatusPillRunnable = Runnable {
        _statusPillText.value = null
        detachStatusPillOnMain()
    }

    private val statusPillTrackRunnable = object : Runnable {
        override fun run() {
            if (!isStatusPillAttached || _statusPillText.value.isNullOrBlank()) return
            val bParams = bubbleParams
            if (bParams != null && (bParams.x != lastPillBubbleX || bParams.y != lastPillBubbleY)) {
                positionStatusPillBesideBubble()
            }
            mainHandler.postDelayed(this, 70L)
        }
    }

    private val restoreTempHideRunnable = Runnable {
        isTemporarilyHidden = false
        if (!isHiddenForSettings) {
            if (isOrbExpanded) {
                orbContainerView?.visibility = View.VISIBLE
            } else {
                bubbleView?.visibility = View.VISIBLE
            }
            syncStatusPillWithBubble()
        }
    }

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
        notificationAnnouncer = PersonalNotificationAnnouncer(
            context = this,
            scope = serviceScope,
            voiceEngine = voiceEngine,
            brainClient = brainClient,
            taskMemoryStore = taskMemoryStore,
            isHostBusy = {
                isOrbExpanded ||
                    isFollowUpSessionActive ||
                    isInteractiveTaskMode ||
                    taskLoop.isRunning() ||
                    activeAskJob?.isActive == true
            },
            onGlowChanged = { active, amp ->
                if (active) {
                    showEdgeGlow()
                    if (isEdgeGlowAttached) {
                        edgeGlowView?.setAmplitude(amp)
                    }
                } else if (!isOrbExpanded &&
                    !isFollowUpSessionActive &&
                    !externalGlowActive.value &&
                    !taskLoop.isRunning()
                ) {
                    hideEdgeGlow()
                }
            },
        )
        NotificationRadarService.addListener(radarMessageListener)
        DakshTaskLoop.registerKillListener(globalKillListener)

        PersonaRegistry.init(this)
        ToolPreferences.init(this)
        activeInstance = this
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                AutoMemoryManager.warmUpIo(this@FloatingDakshService)
                getChatRepositoryIo().ensureActiveSession()
            }
        }
        startForegroundSafely()
        createBubbleView()
        observeVisionResults()
        observeEdgeGlowSignals()
        observeStatusPillSignals()
        observeWhatsAppChatOverlay()
        observePersonaChanges()
        _isRunning.value = true
    }

    private fun getChatRepositoryIo(): ChatRepository {
        val existing = chatRepositoryInstance
        if (existing != null) return existing
        return synchronized(this) {
            chatRepositoryInstance ?: ChatRepository(
                DakshDatabase.getInstance(this).chatDao(),
            ).also { chatRepositoryInstance = it }
        }
    }

    private fun logOverlayChatBoth(role: String, content: String) {
        val cleaned = content.trim()
        if (cleaned.isEmpty()) return
        val legacyRole = if (role == ChatMessage.ROLE_USER) {
            TaskMemoryStore.ROLE_USER
        } else {
            TaskMemoryStore.ROLE_ASSISTANT
        }
        taskMemoryStore.logChat(legacyRole, cleaned)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                val session = repo.ensureActiveSession()
                val (_, isFirstUserMessage) = repo.insertMessage(session.chatId, role, cleaned)
                if (role == ChatMessage.ROLE_USER) {
                    AutoMemoryManager.extractAndSaveFromUserTextIo(this@FloatingDakshService, cleaned)
                }
                if (isFirstUserMessage) {
                    val fallbackTitle = cleaned.split(Regex("\\s+")).take(4).joinToString(" ").take(42)
                    if (fallbackTitle.isNotBlank()) {
                        repo.updateTitle(session.chatId, fallbackTitle)
                    }
                }
            }
        }
    }

    private suspend fun loadOverlayRoomHistoryIo(excludeLatestUserText: String): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                val session = repo.ensureActiveSession()
                val chrono = repo.getContextMessages(session.chatId, limit = ChatRepository.DEFAULT_CONTEXT_WINDOW)
                val cleanLatest = excludeLatestUserText.trim()
                val trimmed = if (cleanLatest.isNotEmpty() &&
                    chrono.isNotEmpty() &&
                    chrono.last().first.equals(ChatMessage.ROLE_USER, ignoreCase = true) &&
                    chrono.last().second.trim().equals(cleanLatest, ignoreCase = true)
                ) {
                    chrono.dropLast(1)
                } else {
                    chrono
                }
                if (trimmed.isNotEmpty()) {
                    trimmed.takeLast(ChatRepository.DEFAULT_CONTEXT_WINDOW)
                } else {
                    taskMemoryStore.getRecentChats(limit = 16)
                        .asReversed()
                        .map { it.role to it.text }
                        .let { list ->
                            if (cleanLatest.isNotEmpty() && list.isNotEmpty() &&
                                list.last().first.equals("user", ignoreCase = true) &&
                                list.last().second.trim().equals(cleanLatest, ignoreCase = true)
                            ) {
                                list.dropLast(1)
                            } else {
                                list
                            }
                        }
                        .takeLast(ChatRepository.DEFAULT_CONTEXT_WINDOW)
                }
            }.getOrDefault(emptyList())
        }

    private fun observePersonaChanges() {
        serviceScope.launch {
            PersonaRegistry.activePersonaFlow.collect { persona ->
                mainHandler.post {
                    updateBubbleAppearance(persona)
                    orbView?.setPersona(persona)
                    edgeGlowView?.setPersona(persona)
                    updateForegroundPersonaNotification(persona)
                }
            }
        }
        serviceScope.launch {
            PersonaRegistry.cinematicOrbDanceFlow.collect { enabled ->
                mainHandler.post {
                    orbView?.setCinematicDanceEnabled(enabled)
                    bubbleMiniOrbView?.setCinematicDanceEnabled(enabled)
                }
            }
        }
        serviceScope.launch {
            UserPrefs.livePersonaUiModeFlow.collect {
                mainHandler.post {
                    updateBubbleAppearance(PersonaRegistry.getActivePersona(this@FloatingDakshService))
                }
            }
        }
        serviceScope.launch {
            voiceEngine.isListening.collect { listening ->
                mainHandler.post {
                    val speakingNow = voiceEngine.isSpeaking.value || externalSpeaking.value
                    bubbleMiniOrbView?.setMode(
                        when {
                            speakingNow -> OrbMode.SPEAKING
                            listening -> OrbMode.LISTENING
                            else -> OrbMode.IDLE
                        },
                    )
                }
            }
        }
        serviceScope.launch {
            voiceEngine.isSpeaking.collect { speaking ->
                mainHandler.post {
                    updateSpeakingVisualState(speaking || externalSpeaking.value)
                }
            }
        }
        serviceScope.launch {
            externalSpeaking.collect { speaking ->
                mainHandler.post {
                    updateSpeakingVisualState(speaking || voiceEngine.isSpeaking.value)
                }
            }
        }
    }

    private fun updateSpeakingVisualState(isSpeakingNow: Boolean) {
        if (isSpeakingNow) {
            orbWakeBurstJob?.cancel()
            orbWakeBurstJob = null
            if (isOrbExpanded) {
                orbView?.setMode(OrbMode.SPEAKING)
            }
            startBubbleSpeakingPulse()
        } else {
            stopBubbleSpeakingPulse()
            if (isOrbExpanded &&
                !voiceEngine.isListening.value &&
                activeAskJob?.isActive != true &&
                !taskLoop.isRunning()
            ) {
                orbView?.setMode(OrbMode.IDLE)
            }
        }
    }

    private fun startBubbleSpeakingPulse() {
        if (isBubblePulsing) return
        val core = bubbleCoreView ?: return
        val ring = bubblePulseRingView ?: return
        isBubblePulsing = true
        bubbleMiniOrbView?.setMode(OrbMode.SPEAKING)
        bubblePulseAnimator?.cancel()
        bubblePulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 720L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                val coreScale = 1.0f + (0.10f * p)
                core.scaleX = coreScale
                core.scaleY = coreScale
                val ringScale = 0.96f + (0.34f * p)
                ring.scaleX = ringScale
                ring.scaleY = ringScale
                ring.alpha = 0.85f - (0.65f * p)
            }
            start()
        }
    }

    private fun stopBubbleSpeakingPulse() {
        isBubblePulsing = false
        bubblePulseAnimator?.cancel()
        bubblePulseAnimator = null
        bubbleCoreView?.let { core ->
            core.scaleX = 1f
            core.scaleY = 1f
        }
        bubblePulseRingView?.let { ring ->
            ring.scaleX = 1f
            ring.scaleY = 1f
            ring.alpha = 0f
        }
        bubbleMiniOrbView?.setMode(
            if (voiceEngine.isListening.value) OrbMode.LISTENING else OrbMode.IDLE,
        )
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
                bubbleMiniOrbView?.setAmplitude(mergedAmp)
            }
        }
        serviceScope.launch {
            externalGlowActive.collect { active ->
                if (active) {
                    showEdgeGlow()
                } else {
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
                bubbleMiniOrbView?.setAmplitude(mergedAmp)
            }
        }
        serviceScope.launch {
            KeepAwakeController.isScreenKeepOnFlow.collect { keepOn ->
                applyKeepScreenOnFlag(keepOn || keepScreenOnForTask.value)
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
            glow.setPersona(PersonaRegistry.getActivePersona(this))
            if (!isEdgeGlowAttached) {
                try {
                    val effectiveKeepOn = keepScreenOnForTask.value || KeepAwakeController.isScreenKeepOnFlow.value
                    val params = EdgeGlowOverlayView.createOverlayLayoutParams(overlayWindowType()).apply {
                        if (effectiveKeepOn) {
                            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        } else {
                            flags = flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                        }
                    }
                    edgeGlowParams = params
                    windowManager.addView(glow, params)
                    isEdgeGlowAttached = true
                } catch (_: Exception) {
                    edgeGlowParams = null
                    isEdgeGlowAttached = false
                    return@post
                }
            }
            applyKeepScreenOnFlag(keepScreenOnForTask.value || KeepAwakeController.isScreenKeepOnFlow.value)
            glow.setGlowVisible(true)
            glow.setAmplitude(maxOf(voiceEngine.amplitude.value, externalGlowAmplitude.value))
        }
    }

    private fun applyKeepScreenOnFlag(keepOn: Boolean) {
        mainHandler.post {
            bubbleView?.let { view ->
                val params = bubbleParams
                if (params != null && view.parent != null) {
                    val updatedFlags = if (keepOn) {
                        params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    } else {
                        params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                    }
                    if (updatedFlags != params.flags) {
                        params.flags = updatedFlags
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Exception) {
                            // Ignore transient detach race.
                        }
                    }
                }
            }
            edgeGlowView?.let { glow ->
                val params = edgeGlowParams
                if (isEdgeGlowAttached && params != null && glow.parent != null) {
                    val updatedFlags = if (keepOn) {
                        params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    } else {
                        params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                    }
                    if (updatedFlags != params.flags) {
                        params.flags = updatedFlags
                        try {
                            windowManager.updateViewLayout(glow, params)
                        } catch (_: Exception) {
                            // Ignore transient detach race.
                        }
                    }
                }
            }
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
                edgeGlowParams = null
                isEdgeGlowAttached = false
            }
        }
    }

    private fun observeStatusPillSignals() {
        serviceScope.launch {
            _statusPillText.collect {
                mainHandler.post {
                    syncStatusPillWithBubble()
                }
            }
        }
    }

    private fun observeWhatsAppChatOverlay() {
        serviceScope.launch {
            WhatsAppChatCoordinator.activeChat.collect { state ->
                mainHandler.post {
                    syncWhatsAppOverlayCard(state)
                }
            }
        }
    }

    private fun syncWhatsAppOverlayCard(state: ActiveWhatsAppChatState?) {
        if (state == null || isHiddenForSettings || isTemporarilyHidden || !canDrawOverlay(this)) {
            detachWhatsAppOverlayOnMain()
            return
        }
        detachWhatsAppOverlayOnMain()
        val card = buildWhatsAppOverlayCard(state)
        val params = WindowManager.LayoutParams(
            (getScreenWidthPx() * 0.92f).toInt().coerceAtMost(dp(360)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }
        try {
            windowManager.addView(card, params)
            waOverlayCardView = card
            isWaOverlayAttached = true
        } catch (_: Exception) {
            waOverlayCardView = null
            isWaOverlayAttached = false
        }
    }

    private fun detachWhatsAppOverlayOnMain() {
        if (!isWaOverlayAttached && waOverlayCardView?.parent == null) {
            waOverlayCardView = null
            isWaOverlayAttached = false
            return
        }
        try {
            waOverlayCardView?.let { if (it.parent != null) windowManager.removeView(it) }
        } catch (_: Exception) {
            // Ignore detach error.
        } finally {
            waOverlayCardView = null
            isWaOverlayAttached = false
        }
    }

    private fun buildWhatsAppOverlayCard(state: ActiveWhatsAppChatState): LinearLayout {
        val accent = COLOR_EMERALD
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#F2071422"))
                setStroke(dp(1), accent and 0x00FFFFFF or 0xAA000000.toInt())
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = if (state.packageName == com.daksh.assistant.notifications.NotificationRadarStore.PKG_GMAIL) {
                "Gmail • ${state.senderName}"
            } else {
                "WhatsApp • ${state.senderName}"
            }
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#9EB5C8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(40)
            setOnClickListener { WhatsAppChatCoordinator.dismiss() }
        }
        header.addView(title)
        header.addView(closeBtn)
        root.addView(header)

        if (state.lastIncomingText.isNotBlank()) {
            root.addView(
                TextView(this).apply {
                    text = state.lastIncomingText
                    setTextColor(Color.parseColor("#ECFAFF"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, dp(6))
                },
            )
        }

        if (state.draftReplyText.isNotBlank()) {
            root.addView(
                TextView(this).apply {
                    text = "AI ड्राफ्ट: ${state.draftReplyText}"
                    setTextColor(Color.parseColor("#C7FFEA"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, dp(6))
                },
            )
            val draftRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            draftRow.addView(
                makeOverlayActionPill("Cancel", Color.parseColor("#1B2838"), Color.parseColor("#D5E3EE")) {
                    WhatsAppChatCoordinator.clearDraft()
                },
                LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) },
            )
            draftRow.addView(
                makeOverlayActionPill("Send", accent, Color.parseColor("#04110D")) {
                    val result = WhatsAppChatCoordinator.sendReplyOrFallbackToWhatsApp(
                        this@FloatingDakshService,
                        state.draftReplyText,
                    )
                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, result)
                    voiceEngine.speakFinal(result) {
                        WhatsAppChatCoordinator.dismiss()
                    }
                },
                LinearLayout.LayoutParams(0, dp(42), 1f),
            )
            root.addView(draftRow)
        } else {
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            btnRow.addView(
                makeOverlayActionPill("पूछकर रिप्लाई करो", Color.parseColor("#13283A"), Color.parseColor("#ECFAFF")) {
                    listenForWhatsAppQuickReply(state.senderName)
                },
                LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) },
            )
            btnRow.addView(
                makeOverlayActionPill(
                    if (state.isDrafting) "बना रहा हूँ..." else "समझकर रिप्लाई (AI)",
                    Color.parseColor("#103B2E"),
                    Color.parseColor("#8CF7CC"),
                ) {
                    if (!state.isDrafting) {
                        serviceScope.launch {
                            val drafted = WhatsAppChatCoordinator.draftSmartAiReply(this@FloatingDakshService)
                            if (drafted != null && state.autoChatEnabled) {
                                val msg = WhatsAppChatCoordinator.sendReplyOrFallbackToWhatsApp(
                                    this@FloatingDakshService,
                                    drafted,
                                )
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, msg)
                            }
                        }
                    }
                },
                LinearLayout.LayoutParams(0, dp(42), 1f),
            )
            root.addView(btnRow)
        }
        return root
    }

    private fun makeOverlayActionPill(
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit,
    ): TextView = TextView(this).apply {
        text = label
        setTextColor(fgColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        gravity = Gravity.CENTER
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), dp(6), dp(8), dp(6))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(bgColor)
            setStroke(dp(1), fgColor and 0x00FFFFFF or 0x55000000.toInt())
        }
        setOnClickListener { onClick() }
    }

    private fun listenForWhatsAppQuickReply(senderName: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceEngine.speakFinal("माइक की अनुमति दें ताकि मैं $senderName को रिप्लाई सुन सकूँ।") {}
            return
        }
        voiceEngine.stopAll()
        showEdgeGlow()
        voiceEngine.speakFinal("$senderName को क्या भेजना है? बोलिए।") {
            voiceEngine.startListening(
                onTranscript = { reply ->
                    voiceEngine.stopListening()
                    val cleaned = reply.trim()
                    if (cleaned.isNotEmpty()) {
                        val msg = WhatsAppChatCoordinator.sendReplyOrFallbackToWhatsApp(
                            this@FloatingDakshService,
                            cleaned,
                        )
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, msg)
                        voiceEngine.speakFinal(msg) {
                            hideEdgeGlow()
                        }
                    } else {
                        hideEdgeGlow()
                    }
                },
                onError = {
                    voiceEngine.stopListening()
                    hideEdgeGlow()
                },
                onAmplitude = { amp ->
                    if (isEdgeGlowAttached) edgeGlowView?.setAmplitude(amp)
                },
            )
        }
    }

    private fun buildStatusPillView(): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(6))
            elevation = dp(8).toFloat()
            isClickable = false
            isFocusable = false
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_CYAN)
            }
        }
        statusPillDotView = dot
        container.addView(
            dot,
            LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                marginEnd = dp(7)
            },
        )
        val label = TextView(this).apply {
            setTextColor(Color.parseColor("#ECFAFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(188)
            letterSpacing = 0.01f
            includeFontPadding = false
        }
        statusPillLabelView = label
        container.addView(
            label,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return container
    }

    private fun styleStatusPillForText(pillText: String) {
        val pill = statusPillView ?: return
        val isDone = pillText.contains("✅") || pillText.contains("पूरा हो गया")
        val personaAccent = PersonaRegistry.getActivePersona(this).accentColorHex
        val strokeColor = if (isDone) COLOR_EMERALD else personaAccent
        val fillColor = if (isDone) Color.parseColor("#EB062018") else Color.parseColor("#EB061121")
        pill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor and 0x00FFFFFF or 0xCC000000.toInt())
        }
        statusPillDotView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (isDone) COLOR_EMERALD else COLOR_CYAN)
        }
    }

    private fun syncStatusPillWithBubble() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { syncStatusPillWithBubble() }
            return
        }
        val text = _statusPillText.value
        val canShow = !text.isNullOrBlank() &&
            !isOrbExpanded &&
            !isHiddenForSettings &&
            !isTemporarilyHidden &&
            bubbleView != null &&
            bubbleParams != null &&
            canDrawOverlay(this)

        if (!canShow) {
            detachStatusPillOnMain()
            return
        }

        val pill = statusPillView ?: buildStatusPillView().also { statusPillView = it }
        statusPillLabelView?.text = text
        styleStatusPillForText(text!!)
        positionStatusPillBesideBubble(pill)
    }

    private fun positionStatusPillBesideBubble(pill: LinearLayout? = statusPillView) {
        val bParams = bubbleParams ?: return
        val targetPill = pill ?: return
        if (!canDrawOverlay(this)) return

        val screenWidth = getScreenWidthPx()
        val screenHeight = getScreenHeightPx()
        targetPill.measure(
            View.MeasureSpec.makeMeasureSpec(screenWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenHeight, View.MeasureSpec.AT_MOST),
        )
        val pillW = targetPill.measuredWidth.coerceAtLeast(dp(84))
        val pillH = targetPill.measuredHeight.coerceAtLeast(dp(30))
        val bubbleW = if (bParams.width > 0) bParams.width else dp(BUBBLE_SIZE_DP + (BUBBLE_PULSE_PAD_DP * 2))
        val bubbleH = if (bParams.height > 0) bParams.height else bubbleW
        val bubbleCenterX = bParams.x + bubbleW / 2
        val gapPx = dp(4)
        val minMargin = dp(8)

        val targetX = if (bubbleCenterX >= screenWidth / 2) {
            (bParams.x - pillW - gapPx).coerceAtLeast(minMargin)
        } else {
            (bParams.x + bubbleW + gapPx).coerceAtMost((screenWidth - pillW - minMargin).coerceAtLeast(minMargin))
        }
        val targetY = (bParams.y + (bubbleH - pillH) / 2)
            .coerceIn(dp(24), (screenHeight - pillH - dp(24)).coerceAtLeast(dp(24)))

        lastPillBubbleX = bParams.x
        lastPillBubbleY = bParams.y

        if (!isStatusPillAttached || targetPill.parent == null || statusPillParams == null) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = targetX
                y = targetY
            }
            statusPillParams = params
            try {
                windowManager.addView(targetPill, params)
                isStatusPillAttached = true
                mainHandler.removeCallbacks(statusPillTrackRunnable)
                mainHandler.postDelayed(statusPillTrackRunnable, 70L)
            } catch (_: Exception) {
                statusPillParams = null
                isStatusPillAttached = false
            }
        } else {
            val params = statusPillParams ?: return
            if (params.x != targetX || params.y != targetY) {
                params.x = targetX
                params.y = targetY
                try {
                    windowManager.updateViewLayout(targetPill, params)
                } catch (_: Exception) {
                    // Ignore transient update error.
                }
            }
        }
    }

    private fun detachStatusPillOnMain() {
        mainHandler.removeCallbacks(statusPillTrackRunnable)
        lastPillBubbleX = Int.MIN_VALUE
        lastPillBubbleY = Int.MIN_VALUE
        if (!isStatusPillAttached && statusPillView?.parent == null) {
            statusPillParams = null
            isStatusPillAttached = false
            return
        }
        try {
            statusPillView?.let { if (it.parent != null) windowManager.removeView(it) }
        } catch (_: Exception) {
            // Ignore detach error.
        } finally {
            statusPillParams = null
            isStatusPillAttached = false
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
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_INTERACTIVE_TASK -> {
                mainHandler.post { enterInteractiveTaskMode() }
            }
            ACTION_START_AUTONOMOUS_TASK -> {
                val goal = intent.getStringExtra(EXTRA_TASK_GOAL).orEmpty()
                val app = intent.getStringExtra(EXTRA_TASK_APP).orEmpty()
                val say = intent.getStringExtra(EXTRA_TASK_SAY).orEmpty()
                val strictHighQuota = intent.getBooleanExtra(EXTRA_STRICT_HIGH_QUOTA, false)
                val startStep = intent.getIntExtra(EXTRA_START_STEP, 1)
                val lockedActionType = intent.getStringExtra(EXTRA_LOCKED_ACTION_TYPE)
                    ?: ActiveSessionContext.ACTION_LOCK_NONE
                val reasonOpened = intent.getStringExtra(EXTRA_REASON_OPENED).orEmpty()
                if (goal.isNotBlank()) {
                    mainHandler.post {
                        stopCurrentInteraction()
                        launchTaskLoopFromOverlay(
                            goal = goal,
                            initialTargetApp = app,
                            initialDynamicSay = say,
                            strictHighQuota = strictHighQuota,
                            fromAgentPage = true,
                            startTimelineAtStep = startStep,
                            lockedActionType = lockedActionType,
                            reasonOpened = reasonOpened,
                        )
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun enterInteractiveTaskMode() {
        if (::taskLoop.isInitialized && taskLoop.isRunning()) {
            if (taskLoop.isWaitingForUserInput()) {
                handleTaskLoopNeedUserInput("")
            } else {
                interruptTaskForManualSteer()
            }
            return
        }
        stopCurrentInteraction()
        isInteractiveTaskMode = true
        isFollowUpSessionActive = true
        _isTaskModeActive.value = true
        expandOrbOverlay()
        startOverlayVoiceTurn(isFollowUp = false)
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

    private fun updateForegroundPersonaNotification(persona: PersonaConfig) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, buildSilentNotification(persona))
        } catch (_: Exception) {
            // Ignore transient notification update errors when service is stopping.
        }
    }

    private fun buildSilentNotification(
        activePersona: PersonaConfig = PersonaRegistry.getActivePersona(this),
    ): Notification {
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

        val titleText = "DAKSH • ${activePersona.codeName} Listening"
        val bodyText = "Active: ${activePersona.hindiName} · Live voice & automation ready"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(titleText)
            .setContentText(bodyText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_stop_action), stopPending)
            .build()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleView() {
        val coreSizePx = dp(BUBBLE_SIZE_DP)
        val padPx = dp(BUBBLE_PULSE_PAD_DP)
        val windowSizePx = coreSizePx + (padPx * 2)
        val screenWidth = getScreenWidthPx()
        val screenHeight = getScreenHeightPx()
        val edgeMargin = dp(10)

        val activePersona = PersonaRegistry.getActivePersona(this)
        val rootContainer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = activePersona.codeName
        }

        val pulseRing = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activePersona.secondaryColorHex and 0x00FFFFFF or 0x33000000)
                setStroke(dp(3), activePersona.accentColorHex)
            }
            alpha = 0f
            isClickable = false
            isFocusable = false
        }
        bubblePulseRingView = pulseRing
        rootContainer.addView(
            pulseRing,
            FrameLayout.LayoutParams(
                coreSizePx,
                coreSizePx,
                Gravity.CENTER,
            ),
        )

        val outer = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    activePersona.primaryColorHex,
                    activePersona.secondaryColorHex,
                    activePersona.accentColorHex,
                ),
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), activePersona.secondaryColorHex)
            }
            elevation = dp(12).toFloat()
            contentDescription = activePersona.codeName
        }
        bubbleCoreView = outer
        rootContainer.addView(
            outer,
            FrameLayout.LayoutParams(
                coreSizePx,
                coreSizePx,
                Gravity.CENTER,
            ),
        )

        val useMiniOrb = activePersona.id != "daksh" || UserPrefs.isLivePersonaUiModeEnabled(this)
        val inner = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bubbleInnerBackdropColor(activePersona.id))
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        bubbleInnerContainer = inner
        val innerLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ).apply {
            val inset = dp(3)
            setMargins(inset, inset, inset, inset)
        }
        outer.addView(inner, innerLp)

        val miniOrb = Daksh3DOrbView(this).apply {
            setPersona(activePersona)
            setCinematicDanceEnabled(PersonaRegistry.isCinematicOrbDanceEnabled(this@FloatingDakshService))
            setLowBatteryMode(true)
            setMode(OrbMode.IDLE)
            setAmplitude(0f)
            isClickable = false
            isFocusable = false
            visibility = if (useMiniOrb) View.VISIBLE else View.GONE
        }
        bubbleMiniOrbView = miniOrb
        inner.addView(
            miniOrb,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val emblemImage = ImageView(this).apply {
            setImageResource(R.drawable.daksh_neon_icon_1798295891592)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = activePersona.codeName
            visibility = if (useMiniOrb) View.GONE else View.VISIBLE
        }
        bubbleEmblemImage = emblemImage
        inner.addView(
            emblemImage,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val params = WindowManager.LayoutParams(
            windowSizePx,
            windowSizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - windowSizePx - edgeMargin
            y = (screenHeight * 0.34f).toInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        rootContainer.setOnTouchListener { _, event ->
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
                        val maxX = (getScreenWidthPx() - windowSizePx).coerceAtLeast(0)
                        val maxY = (getScreenHeightPx() - windowSizePx - dp(24)).coerceAtLeast(dp(24))
                        params.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (initialY + dy.toInt()).coerceIn(dp(24), maxY)
                        try {
                            windowManager.updateViewLayout(rootContainer, params)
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
                        isDragging -> snapBubbleToEdge(rootContainer, params, windowSizePx, edgeMargin)
                        else -> toggleOrbOverlay()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        snapBubbleToEdge(rootContainer, params, windowSizePx, edgeMargin)
                    }
                    true
                }

                else -> false
            }
        }

        bubbleView = rootContainer
        bubbleParams = params
        rootContainer.visibility = if (isHiddenForSettings) View.GONE else View.VISIBLE
        try {
            windowManager.addView(rootContainer, params)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun updateBubbleAppearance(persona: PersonaConfig) {
        val core = bubbleCoreView ?: bubbleView ?: return
        bubblePulseRingView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(persona.secondaryColorHex and 0x00FFFFFF or 0x33000000)
            setStroke(dp(3), persona.accentColorHex)
        }
        core.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                persona.primaryColorHex,
                persona.secondaryColorHex,
                persona.accentColorHex,
            ),
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), persona.secondaryColorHex)
        }
        bubbleView?.contentDescription = persona.codeName
        core.contentDescription = persona.codeName
        val useMiniOrb = persona.id != "daksh" || UserPrefs.isLivePersonaUiModeEnabled(this)
        bubbleInnerContainer?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bubbleInnerBackdropColor(persona.id))
        }
        bubbleEmblemImage?.apply {
            contentDescription = persona.codeName
            visibility = if (useMiniOrb) View.GONE else View.VISIBLE
        }
        val currentMode = when {
            voiceEngine.isSpeaking.value || externalSpeaking.value -> OrbMode.SPEAKING
            voiceEngine.isListening.value -> OrbMode.LISTENING
            else -> OrbMode.IDLE
        }
        bubbleMiniOrbView?.apply {
            setPersona(persona)
            setMode(currentMode)
            setAmplitude(maxOf(voiceEngine.amplitude.value, externalGlowAmplitude.value))
            visibility = if (useMiniOrb) View.VISIBLE else View.GONE
        }
    }

    private fun bubbleInnerBackdropColor(personaId: String): Int = when (personaId) {
        "venom" -> Color.BLACK
        "ultron" -> Color.parseColor("#120204")
        "rudra" -> Color.parseColor("#160700")
        "maya" -> Color.parseColor("#0D0314")
        "friday" -> Color.parseColor("#020A14")
        "jarvis", "nova" -> Color.parseColor("#040914")
        else -> COLOR_VOID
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
        if (taskLoop.isRunning() && !isOrbExpanded) {
            if (taskLoop.isWaitingForUserInput()) {
                handleTaskLoopNeedUserInput("")
            } else {
                interruptTaskForManualSteer()
            }
        } else if (isOrbExpanded ||
            isFollowUpSessionActive ||
            voiceEngine.isListening.value ||
            voiceEngine.isSpeaking.value ||
            taskLoop.isRunning()
        ) {
            stopCurrentInteraction()
        } else {
            expandOrbOverlay()
            startOverlayVoiceTurn(isFollowUp = false)
        }
    }

    private fun expandOrbOverlay() {
        if (isOrbExpanded || isHiddenForSettings || isTemporarilyHidden) return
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
            detachStatusPillOnMain()
            orbContainerView?.visibility = View.VISIBLE
            windowManager.addView(orbContainerView, params)
            isOrbExpanded = true
            orbView?.setMode(OrbMode.LISTENING)
            orbView?.setAmplitude(0f)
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
            bubbleView?.visibility = if (isHiddenForSettings || isTemporarilyHidden) View.GONE else View.VISIBLE
            isOrbExpanded = false
            syncStatusPillWithBubble()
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
            bubbleView?.visibility = if (isHiddenForSettings || isTemporarilyHidden) View.GONE else View.VISIBLE
            syncStatusPillWithBubble()
            if (!keepGlow) {
                forceHideEdgeGlow()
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
        val activePersona = PersonaRegistry.getActivePersona(this)
        val orb = Daksh3DOrbView(this).apply {
            setPersona(activePersona)
            setCinematicDanceEnabled(PersonaRegistry.isCinematicOrbDanceEnabled(this@FloatingDakshService))
            setLowBatteryMode(true)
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
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startOverlayVoiceTurn(isFollowUp) }
            return
        }

        if (isFollowUp && activeAskJob?.isActive == true) {
            return
        }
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
            voiceEngine.speakFinal(getString(R.string.mic_permission_denied, UserPrefs.getUserTitle(this))) {
                collapseToBubble(keepGlow = false)
            }
            return
        }

        if (!isFollowUp && isOrbExpanded) {
            orbView?.setMode(OrbMode.LISTENING)
            orbView?.setAmplitude(0.2f)
        }
        showEdgeGlow()

        voiceEngine.startListening(
            onTranscript = { transcript ->
                voiceEngine.stopListening()
                if (transcript.isNotBlank()) {
                    logOverlayChatBoth(ChatMessage.ROLE_USER, transcript)
                }

                if (transcript.isNotBlank()) {
                    val switchPersona = PersonaRegistry.matchVoicePersonaSwitch(transcript)
                    if (switchPersona != null) {
                        if (taskLoop.isRunning()) taskLoop.stopTask()
                        PersonaRegistry.setActivePersona(this@FloatingDakshService, switchPersona.id)
                        TaskMemoryStore.activePersonaTag = switchPersona.codeName
                        val greeting = PersonaRegistry.liveGreetingFor(
                            switchPersona,
                            UserPrefs.getUserTitle(this@FloatingDakshService),
                        )
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, greeting)
                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                        voiceEngine.speakFinal(greeting) {
                            collapseToBubble(keepGlow = false)
                        }
                        return@startListening
                    }
                }

                if (transcript.isNotBlank() && GeminiBrainClient.isReferencePhotoPrompt(transcript)) {
                    handleOverlayReferencePhotoPrompt(transcript)
                    return@startListening
                }

                val waChatContact = if (transcript.isNotBlank()) {
                    WhatsAppChatCoordinator.parseWhatsAppChatModeContact(transcript)
                } else {
                    null
                }
                if (waChatContact != null) {
                    val statusMsg = WhatsAppChatCoordinator.startChatModeWithContact(
                        this@FloatingDakshService,
                        waChatContact,
                    )
                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, statusMsg)
                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                    voiceEngine.speakFinal(statusMsg) {
                        collapseToBubble(keepGlow = false)
                    }
                    return@startListening
                }

                val preferSemanticLlm = NetworkUtils.isOnline(this@FloatingDakshService) && brainClient.hasApiKey()
                // Single Modular First-Match-Wins SkillRegistry
                when (
                    val route = SkillRegistry.route(
                        context = this@FloatingDakshService,
                        rawInput = transcript,
                        isTaskRunning = taskLoop.isRunning(),
                        allowDirectAppActions = true,
                        preferSemanticLlm = preferSemanticLlm,
                    )
                ) {
                    is SkillRegistry.SkillDecision.DismissActiveTask -> {
                        isHandlingGlobalKill = true
                        try {
                            isFollowUpSessionActive = false
                            activeAskJob?.cancel()
                            activeAskJob = null
                            DakshTaskLoop.triggerGlobalKillSwitch(this@FloatingDakshService)
                        } finally {
                            isHandlingGlobalKill = false
                        }
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, route.command.action.replyHi)
                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                        voiceEngine.speakFinal(route.command.action.replyHi) {
                            collapseToBubble(keepGlow = false)
                        }
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.DismissFollowUp -> {
                        isHandlingGlobalKill = true
                        try {
                            ActiveSessionContext.clearFollowUp()
                            isFollowUpSessionActive = false
                            activeAskJob?.cancel()
                            activeAskJob = null
                            DakshTaskLoop.triggerGlobalKillSwitch(this@FloatingDakshService)
                        } finally {
                            isHandlingGlobalKill = false
                        }
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, route.command.action.replyHi)
                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                        voiceEngine.speakFinal(route.command.action.replyHi) {
                            collapseToBubble(keepGlow = false)
                        }
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.RelationConversationTrigger -> {
                        isFollowUpSessionActive = true
                        activeAskJob?.cancel()
                        activeAskJob = null
                        if (taskLoop.isRunning()) taskLoop.stopTask()
                        ActiveSessionContext.startAwaitingRelation()
                        val askPrompt = LocalCommandParser.RELATION_ASK_PROMPT_HI
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, askPrompt)
                        finishOverlayActionSpeech(askPrompt, keepFollowUp = true)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.RelationDetailsProvided -> {
                        isFollowUpSessionActive = true
                        activeAskJob?.cancel()
                        activeAskJob = null
                        ActiveSessionContext.activateRelation(
                            relationship = route.details.relationship,
                            personName = route.details.personName,
                            tone = route.details.tone,
                            rawNote = route.rawPrompt,
                        )
                        val title = UserPrefs.getUserTitle(this@FloatingDakshService)
                        val whoLabel = route.details.personName.ifBlank { route.details.relationship }
                        val reply = "ठीक है $title, समझ गया। अब मैं $whoLabel से ${route.details.tone} में बात करूँगा — बोलिए या उन्हें माइक के पास आने दीजिए।"
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, reply)
                        finishOverlayActionSpeech(reply, keepFollowUp = true)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.SameScreenFollowUp -> {
                        ActiveSessionContext.refreshFollowUpWindow()
                        val cmd = route.command
                        val keepFollowUp = IntentActionRouter.isFollowUpEligibleAction(cmd.action.action) &&
                            !isDeviceMediaPlaying()
                        collapseToBubble(keepGlow = keepFollowUp)
                        val execResult = IntentActionRouter.executeWithCallback(
                            context = this@FloatingDakshService,
                            action = cmd.action,
                            userPrompt = transcript,
                            onAsyncReply = { asyncReply ->
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, asyncReply)
                                finishOverlayActionSpeech(asyncReply, keepFollowUp = keepFollowUp)
                            },
                            onFallbackToTaskLoop = { fallbackGoal ->
                                launchTaskLoopFromOverlay(
                                    goal = fallbackGoal,
                                    initialTargetApp = "",
                                )
                            },
                        )
                        if (execResult.awaitingAsyncReply) {
                            if (execResult.reply.isNotBlank()) {
                                voiceEngine.speakNarration(execResult.reply)
                            }
                            return@startListening
                        }
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, execResult.reply)
                        finishOverlayActionSpeech(execResult.reply, keepFollowUp = keepFollowUp)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.SafetyRefusal -> {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        DakshAccessibilityService.instance?.cancelPendingActions()
                        voiceEngine.stopAndResetAudioBuffer()
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, route.replyHi)
                        finishOverlayActionSpeech(route.replyHi, keepFollowUp = false)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.DeviceStat -> {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        DakshAccessibilityService.instance?.cancelPendingActions()
                        voiceEngine.stopAndResetAudioBuffer()
                        val statReply = DeviceStatsReader.read(
                            context = this@FloatingDakshService,
                            type = route.statType,
                            userTitle = UserPrefs.getUserTitle(this@FloatingDakshService),
                            fromOverlay = true,
                        )
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, statReply.replyHi)
                        finishOverlayActionSpeech(statReply.replyHi, keepFollowUp = false)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.NotificationRadar -> {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        DakshAccessibilityService.instance?.cancelPendingActions()
                        voiceEngine.stopAndResetAudioBuffer()
                        serviceScope.launch {
                            val reply = withContext(Dispatchers.IO) {
                                NotificationRadarStore.queryAndFormatHindi(
                                    context = this@FloatingDakshService,
                                    query = route.query,
                                    userTitle = UserPrefs.getUserTitle(this@FloatingDakshService),
                                    fromOverlay = true,
                                )
                            }
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply.replyHi)
                            finishOverlayActionSpeech(reply.replyHi, keepFollowUp = false)
                        }
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.PendingFollowUp -> {
                        val pendingResult = IntentActionRouter.tryHandlePendingFollowUp(
                            context = this@FloatingDakshService,
                            rawTranscript = route.rawPrompt,
                            onAsyncReply = { asyncReply ->
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                finishOverlayActionSpeech(asyncReply, keepFollowUp = true)
                            },
                        )
                        if (pendingResult != null) {
                            if (pendingResult.awaitingAsyncReply) {
                                collapseToBubble(keepGlow = true)
                                if (pendingResult.reply.isNotBlank()) {
                                    voiceEngine.speakNarration(pendingResult.reply)
                                }
                            } else {
                                mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, pendingResult.reply)
                                finishOverlayActionSpeech(pendingResult.reply, keepFollowUp = true)
                            }
                            return@startListening
                        }
                    }

                    is SkillRegistry.SkillDecision.HardwareOrSystem -> {
                        val hwCmd = route.command
                        if (hwCmd.action.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                            isHandlingGlobalKill = true
                            try {
                                isFollowUpSessionActive = false
                                activeAskJob?.cancel()
                                activeAskJob = null
                                DakshTaskLoop.triggerGlobalKillSwitch(this@FloatingDakshService)
                            } finally {
                                isHandlingGlobalKill = false
                            }
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, hwCmd.action.replyHi)
                            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                            voiceEngine.speakFinal(hwCmd.action.replyHi) {
                                collapseToBubble(keepGlow = false)
                            }
                            return@startListening
                        }
                        if (hwCmd.action.action == LocalCommandParser.ACTION_TAKE_SELFIE ||
                            hwCmd.action.action == LocalCommandParser.ACTION_TAKE_PHOTO
                        ) {
                            val isSelfie = hwCmd.action.action == LocalCommandParser.ACTION_TAKE_SELFIE
                            collapseToBubble(keepGlow = false)
                            val camResult = IntentActionRouter.handleCameraCaptureAsync(
                                context = this@FloatingDakshService,
                                useFrontCamera = isSelfie,
                                onAsyncReply = { resultMsg ->
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, resultMsg)
                                    finishOverlayActionSpeech(resultMsg, keepFollowUp = false)
                                },
                            )
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, camResult.reply)
                            if (camResult.awaitingAsyncReply) {
                                voiceEngine.speakNarration(camResult.reply)
                            } else {
                                finishOverlayActionSpeech(camResult.reply, keepFollowUp = false)
                            }
                            return@startListening
                        }
                        val exec = IntentActionRouter.execute(this@FloatingDakshService, hwCmd.action, transcript)
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, exec)
                        finishOverlayActionSpeech(exec, keepFollowUp = hwCmd.shouldMinimize)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.ScheduleCancel -> {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        DakshAccessibilityService.instance?.cancelPendingActions()
                        voiceEngine.stopAndResetAudioBuffer()
                        serviceScope.launch {
                            val cancelResult = withContext(Dispatchers.IO) {
                                ScheduledActionManager.cancelMatching(
                                    context = this@FloatingDakshService,
                                    rawInput = route.rawPrompt,
                                    userTitle = UserPrefs.getUserTitle(this@FloatingDakshService),
                                )
                            }
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, cancelResult.replyHi)
                            finishOverlayActionSpeech(cancelResult.replyHi, keepFollowUp = false)
                        }
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.ScheduleCreate -> {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        DakshAccessibilityService.instance?.cancelPendingActions()
                        voiceEngine.stopAndResetAudioBuffer()
                        serviceScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                ScheduledActionManager.schedule(
                                    context = this@FloatingDakshService,
                                    parsed = route.parsed,
                                    userTitle = UserPrefs.getUserTitle(this@FloatingDakshService),
                                )
                            }
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, result.replyHi)
                            finishOverlayActionSpeech(result.replyHi, keepFollowUp = false)
                        }
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.PowerUserUtility -> {
                        isFollowUpSessionActive = false
                        activeAskJob?.cancel()
                        activeAskJob = null
                        taskLoop.stopTask()
                        DakshAccessibilityService.instance?.cancelPendingActions()
                        voiceEngine.stopAndResetAudioBuffer()
                        serviceScope.launch {
                            val reply = SkillRegistry.executePowerUserUtility(
                                context = this@FloatingDakshService,
                                action = route.action,
                                userTitle = UserPrefs.getUserTitle(this@FloatingDakshService),
                            )
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                            finishOverlayActionSpeech(reply, keepFollowUp = false)
                        }
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.CachedAppLaunch -> {
                        val launch = IntentActionRouter.launchCachedWorkflow(this@FloatingDakshService, route.workflow)
                        if (launch.openedInstalledApp || launch.blockedSensitive) {
                            collapseToBubble(keepGlow = launch.openedInstalledApp)
                            if (launch.blockedSensitive) {
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, launch.reply)
                                finishOverlayActionSpeech(launch.reply, keepFollowUp = false)
                                return@startListening
                            }
                            serviceScope.launch {
                                val verified = IntentActionRouter.verifyAppLaunchInForeground(
                                    context = this@FloatingDakshService,
                                    expectedPackage = launch.packageName,
                                    targetLabel = launch.targetName,
                                )
                                val finalMsg = verified.messageHi.ifBlank { launch.reply }
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, finalMsg)
                                finishOverlayActionSpeech(finalMsg, keepFollowUp = verified.verified)
                            }
                            return@startListening
                        }
                    }

                    is SkillRegistry.SkillDecision.DirectAppOrAction -> {
                        val cmd = route.command
                        if (cmd.action.action == GeminiBrainClient.ACTION_APP_TASK && !cmd.action.needsConfirm) {
                            logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, cmd.action.replyHi)
                            launchTaskLoopFromOverlay(
                                goal = transcript.ifBlank { cmd.action.target },
                                initialTargetApp = cmd.action.target,
                                initialDynamicSay = cmd.action.replyHi,
                            )
                            return@startListening
                        }
                        if (cmd.action.action == LocalCommandParser.ACTION_OPEN_APP) {
                            val launch = IntentActionRouter.launchAppOrPlayStore(this@FloatingDakshService, cmd.action.target)
                            collapseToBubble(keepGlow = launch.openedInstalledApp)
                            if (!launch.openedInstalledApp) {
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, launch.reply)
                                finishOverlayActionSpeech(launch.reply, keepFollowUp = false)
                                return@startListening
                            }
                            serviceScope.launch {
                                val verified = IntentActionRouter.verifyAppLaunchInForeground(
                                    context = this@FloatingDakshService,
                                    expectedPackage = launch.packageName,
                                    targetLabel = launch.targetName,
                                )
                                if (verified.verified) {
                                    IntentActionRouter.recordWorkflowAlias(this@FloatingDakshService, transcript, cmd.action.target)
                                }
                                val finalMsg = verified.messageHi.ifBlank { launch.reply }
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, finalMsg)
                                finishOverlayActionSpeech(finalMsg, keepFollowUp = verified.verified)
                            }
                            return@startListening
                        }
                        if (cmd.action.action == LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD) {
                            collapseToBubble(keepGlow = true)
                            showStatusPill("फ़ाइल तैयार कर रहा हूँ...")
                        }
                        val isYouTubeAutoPlayAction = cmd.action.action == LocalCommandParser.ACTION_YOUTUBE_SEARCH &&
                            !cmd.action.target.contains(LocalCommandParser.YOUTUBE_ASK_MARKER)
                        if (isYouTubeAutoPlayAction) {
                            isFollowUpSessionActive = false
                            voiceEngine.stopListening()
                        }
                        val keepFollowUp = !isYouTubeAutoPlayAction &&
                            IntentActionRouter.isFollowUpEligibleAction(cmd.action.action)
                        if (keepFollowUp || cmd.shouldMinimize) {
                            collapseToBubble(keepGlow = !isYouTubeAutoPlayAction)
                        } else {
                            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                        }
                        val execResult = IntentActionRouter.executeWithCallback(
                            context = this@FloatingDakshService,
                            action = cmd.action,
                            userPrompt = transcript,
                            onAsyncReply = { asyncReply ->
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                finishOverlayActionSpeech(asyncReply, keepFollowUp = keepFollowUp)
                            },
                            onFallbackToTaskLoop = { fallbackGoal ->
                                launchTaskLoopFromOverlay(
                                    goal = fallbackGoal,
                                    initialTargetApp = "",
                                )
                            },
                        )
                        if (execResult.awaitingAsyncReply) {
                            if (execResult.reply.isNotBlank()) {
                                voiceEngine.speakNarration(execResult.reply)
                            }
                            return@startListening
                        }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                        finishOverlayActionSpeech(execResult.reply, keepFollowUp = keepFollowUp)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.ToolDisabled -> {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, route.replyHi)
                        finishOverlayActionSpeech(route.replyHi, keepFollowUp = false)
                        return@startListening
                    }

                    is SkillRegistry.SkillDecision.OnlineChatOrLlm,
                    SkillRegistry.SkillDecision.Empty,
                    -> Unit
                }

                val isOnlineWithKey = NetworkUtils.isOnline(this@FloatingDakshService) &&
                    brainClient.hasApiKey()

                if (!isOnlineWithKey) {
                    handleOverlayOfflineCommand(transcript)
                    return@startListening
                }

                // WHEN ONLINE: AI-First routing via gemma-4-26b-a4b-it (thinkingLevel="minimal")
                orbWakeBurstJob?.cancel()
                val cinematicOn = PersonaRegistry.isCinematicOrbDanceEnabled(this)
                mainHandler.post {
                    if (isOrbExpanded) {
                        if (cinematicOn) {
                            orbView?.triggerWakeBurst()
                        } else {
                            orbView?.setMode(OrbMode.THINKING)
                        }
                    }
                }
                if (cinematicOn) {
                    orbWakeBurstJob = serviceScope.launch {
                        delay(1000L)
                        mainHandler.post {
                            if (isOrbExpanded &&
                                activeAskJob?.isActive == true &&
                                !voiceEngine.isSpeaking.value
                            ) {
                                orbView?.setMode(OrbMode.THINKING)
                            }
                        }
                    }
                }

                val screenHint = captureExternalScreenHint()
                voiceEngine.speakThinkingFillerNow()
                activeAskJob = serviceScope.launch {
                    KeepAwakeController.setActive(this@FloatingDakshService, TOKEN_OVERLAY_BRAIN, true)
                    try {
                        val recentHistory = loadOverlayRoomHistoryIo(transcript)
                        if (GeminiBrainClient.isLiveInfoQuery(transcript)) {
                            if (isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)) {
                                streamOverlayDetailedChat(
                                    transcript = transcript,
                                    screenHint = "",
                                    enableGoogleSearch = true,
                                    forceGoogleSearch = true,
                                    preloadedHistory = recentHistory,
                                )
                            } else {
                                replyToolDisabledOverlay(DakshTool.GOOGLE_LIVE_SEARCH)
                            }
                            return@launch
                        }
                        val pendingHint = PendingTaskManager.getActive()
                        ThinkingStatusStore.begin("समझ रहा हूँ...")
                        showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                        val liveInventoryJson = CapabilityInventory.collect(this@FloatingDakshService).compactSummaryForPrompt()
                        ThinkingStatusStore.pushStep("उपलब्ध टूल देख रहा हूँ...")
                        showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                        val decision = brainClient.classifyOnlineCommand(
                            userText = transcript,
                            pendingContext = pendingHint,
                            screenContextHint = screenHint,
                            conversationHistory = recentHistory,
                            capabilityInventoryJson = liveInventoryJson,
                        )
                        ThinkingStatusStore.finish()
                        if (decision == null) {
                            val localParsed = if (pendingHint == null) {
                                LocalCommandParser.parse(transcript)
                                    ?: LocalCommandParser.parseExplicitAppOrActionFallback(this@FloatingDakshService, transcript)
                            } else {
                                null
                            }
                            if (localParsed == null && pendingHint == null) {
                                val smartFallback = brainClient.fetchFallbackAnswer(transcript)
                                if (!smartFallback.isNullOrBlank()) {
                                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, smartFallback)
                                    finishOverlayActionSpeech(smartFallback, keepFollowUp = false)
                                    return@launch
                                }
                            }
                            handleOverlayOfflineCommand(
                                transcript = transcript,
                                apiErrorSummary = brainClient.lastErrorSummary,
                                apiErrorSpokenHi = brainClient.lastErrorSpokenHi,
                            )
                            return@launch
                        }

                        when (decision.intent) {
                            "whatsapp_send" -> {
                                if (LocalCommandParser.isStudyOrKnowledgeQuery(transcript) ||
                                    SmartModelRouter.isCasualGreeting(transcript)
                                ) {
                                    PendingTaskManager.clear()
                                    streamOverlayDetailedChat(
                                        transcript = transcript,
                                        screenHint = screenHint,
                                        preloadedHistory = recentHistory,
                                    )
                                    return@launch
                                }
                                val lowerT = transcript.lowercase()
                                val wantsInstagram = decision.app.contains("instagram", ignoreCase = true) ||
                                    ((lowerT.contains("instagram") || lowerT.contains("insta") || transcript.contains("इंस्टाग्राम") || transcript.contains("इंस्टा")) &&
                                        !lowerT.contains("whatsapp") && !transcript.contains("व्हाट्सएप"))
                                if (wantsInstagram) {
                                    val igSay = decision.say.ifBlank { "Instagram खोलकर मैसेज भेज रहा हूँ।" }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, igSay)
                                    launchTaskLoopFromOverlay(
                                        goal = transcript,
                                        initialTargetApp = "Instagram",
                                        initialDynamicSay = igSay,
                                        lockedActionType = ActiveSessionContext.ACTION_LOCK_SEND_MESSAGE,
                                        reasonOpened = "Exact app routing: Instagram DM",
                                    )
                                    return@launch
                                }
                                if (!isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                                    replyToolDisabledOverlay(DakshTool.WHATSAPP_TOOLS)
                                    return@launch
                                }
                                val execResult = IntentActionRouter.executeWhatsAppFromAi(
                                    context = this@FloatingDakshService,
                                    contact = decision.contact,
                                    phone = decision.phone,
                                    message = decision.message,
                                    dynamicSay = decision.say,
                                    onAsyncReply = { asyncReply ->
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                        finishOverlayActionSpeech(asyncReply, keepFollowUp = true)
                                    },
                                )
                                if (execResult.awaitingAsyncReply) {
                                    // Launch WhatsApp & auto-send IN PARALLEL with speaking AI's dynamic "say"
                                    collapseToBubble(keepGlow = true)
                                    if (execResult.reply.isNotBlank()) {
                                        voiceEngine.speakNarration(execResult.reply)
                                    }
                                    return@launch
                                }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                                finishOverlayActionSpeech(execResult.reply, keepFollowUp = true)
                            }

                            "provide_number" -> {
                                if (LocalCommandParser.isStudyOrKnowledgeQuery(transcript) ||
                                    SmartModelRouter.isCasualGreeting(transcript)
                                ) {
                                    PendingTaskManager.clear()
                                    streamOverlayDetailedChat(
                                        transcript = transcript,
                                        screenHint = screenHint,
                                        preloadedHistory = recentHistory,
                                    )
                                    return@launch
                                }
                                val pending = PendingTaskManager.getActive()
                                if (pending != null && !isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                                    replyToolDisabledOverlay(DakshTool.WHATSAPP_TOOLS)
                                    return@launch
                                }
                                if (pending == null && decision.phone.length >= 7 && !isToolEnabled(DakshTool.PHONE_CONTACTS_CALLING)) {
                                    replyToolDisabledOverlay(DakshTool.PHONE_CONTACTS_CALLING)
                                    return@launch
                                }
                                if (pending != null) {
                                    if (PendingTaskManager.looksLikeCancel(transcript)) {
                                        PendingTaskManager.clear()
                                        val cancelMsg = decision.say.ifBlank { "ठीक है ${UserPrefs.getUserTitle(this@FloatingDakshService)}, कैंसल कर दिया।" }
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, cancelMsg)
                                        finishOverlayActionSpeech(cancelMsg, keepFollowUp = true)
                                    } else {
                                        val execResult = IntentActionRouter.executeWhatsAppFromAi(
                                            context = this@FloatingDakshService,
                                            contact = decision.contact.ifBlank { pending.contactHint },
                                            phone = decision.phone.ifBlank {
                                                PendingTaskManager.extractPhoneDigits(transcript).orEmpty()
                                            },
                                            message = pending.messageText,
                                            dynamicSay = decision.say,
                                            onAsyncReply = { asyncReply ->
                                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                                finishOverlayActionSpeech(asyncReply, keepFollowUp = true)
                                            },
                                        )
                                        if (execResult.awaitingAsyncReply) {
                                            collapseToBubble(keepGlow = true)
                                            if (execResult.reply.isNotBlank()) {
                                                voiceEngine.speakNarration(execResult.reply)
                                            }
                                            return@launch
                                        }
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                                        finishOverlayActionSpeech(execResult.reply, keepFollowUp = true)
                                    }
                                } else if (decision.phone.length >= 7) {
                                    val reply = IntentActionRouter.executeCallFromAi(
                                        context = this@FloatingDakshService,
                                        target = decision.phone,
                                        dynamicSay = decision.say,
                                    )
                                    collapseToBubble(keepGlow = false)
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                                    finishOverlayActionSpeech(reply, keepFollowUp = false)
                                } else {
                                    val reply = decision.say.ifBlank { "जी ${UserPrefs.getUserTitle(this@FloatingDakshService)}, बताइए किस काम के लिए नंबर चाहिए?" }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                                    finishOverlayActionSpeech(reply, keepFollowUp = true)
                                }
                            }

                            "youtube_play", GeminiBrainClient.INTENT_YOUTUBE_PLAY -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.YOUTUBE_CONTROL)) {
                                    replyToolDisabledOverlay(DakshTool.YOUTUBE_CONTROL)
                                    return@launch
                                }
                                val parsedYt = com.daksh.assistant.actions.QueryCleaner.parseYouTubeCommand(transcript)
                                val askAfterSearch = parsedYt.askAfterSearch
                                if (!askAfterSearch) {
                                    // Immediately stop mic loop when YouTube / media starts playing
                                    isFollowUpSessionActive = false
                                    voiceEngine.stopListening()
                                }
                                val execResult = IntentActionRouter.executeYouTubeFromAi(
                                    context = this@FloatingDakshService,
                                    query = decision.query.ifBlank { transcript },
                                    autoplay = decision.autoplay && !askAfterSearch,
                                    dynamicSay = if (askAfterSearch) com.daksh.assistant.actions.QueryCleaner.SEARCH_FOLLOW_UP_HI else decision.say,
                                    userPrompt = transcript,
                                    onAsyncReply = { asyncReply ->
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                        finishOverlayActionSpeech(asyncReply, keepFollowUp = askAfterSearch)
                                    },
                                )
                                collapseToBubble(keepGlow = askAfterSearch)
                                if (execResult.awaitingAsyncReply) {
                                    if (execResult.reply.isNotBlank()) {
                                        voiceEngine.speakNarration(execResult.reply)
                                    }
                                    return@launch
                                }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                                finishOverlayActionSpeech(execResult.reply, keepFollowUp = askAfterSearch)
                            }

                            "open_app" -> {
                                PendingTaskManager.clear()
                                val hwCmd = LocalCommandParser.parseHardwareOrSystemOnly(transcript)
                                if (hwCmd != null && hwCmd.action.action == LocalCommandParser.ACTION_OPEN_SETTINGS) {
                                    val reply = IntentActionRouter.execute(this@FloatingDakshService, hwCmd.action, transcript)
                                    val spoken = decision.say.ifBlank { reply }
                                    collapseToBubble(keepGlow = true)
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, spoken)
                                    finishOverlayActionSpeech(spoken, keepFollowUp = true)
                                } else {
                                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                                        replyToolDisabledOverlay(DakshTool.UNIVERSAL_APPS_PLAY_STORE)
                                        return@launch
                                    }
                                    val targetApp = decision.app.ifBlank { decision.query.ifBlank { transcript } }
                                    val reply = IntentActionRouter.executeOpenAppFromAi(
                                        context = this@FloatingDakshService,
                                        appName = targetApp,
                                        dynamicSay = decision.say,
                                    )
                                    val launchedOk = !reply.contains("इंस्टॉल नहीं") && !reply.contains("खुल नहीं सका") && !reply.contains("साफ़ नहीं मिला")
                                    var finalOpenReply = reply
                                    if (launchedOk) {
                                        IntentActionRouter.recordWorkflowAlias(this@FloatingDakshService, transcript, targetApp)
                                        val verified = IntentActionRouter.verifyAppLaunchInForeground(
                                            context = this@FloatingDakshService,
                                            expectedPackage = "",
                                            targetLabel = targetApp,
                                        )
                                        finalOpenReply = verified.messageHi.ifBlank { reply }
                                    }
                                    collapseToBubble(keepGlow = true)
                                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, finalOpenReply)
                                    finishOverlayActionSpeech(finalOpenReply, keepFollowUp = launchedOk)
                                }
                            }

                            "video_call", GeminiBrainClient.INTENT_WHATSAPP_VIDEO_CALL -> {
                                PendingTaskManager.clear()
                                val targetApp = if (decision.intent == GeminiBrainClient.INTENT_WHATSAPP_VIDEO_CALL) {
                                    decision.app.ifBlank { "WhatsApp" }
                                } else {
                                    decision.app.ifBlank {
                                        IntentActionRouter.pickBestAppForAction(
                                            this@FloatingDakshService,
                                            ActiveSessionContext.ACTION_LOCK_VIDEO_CALL,
                                        )
                                    }
                                }
                                val reqCallTool = if (targetApp.contains("whatsapp", ignoreCase = true)) {
                                    DakshTool.WHATSAPP_TOOLS
                                } else {
                                    DakshTool.PHONE_CONTACTS_CALLING
                                }
                                if (!isToolEnabled(reqCallTool)) {
                                    replyToolDisabledOverlay(reqCallTool)
                                    return@launch
                                }
                                val contactHint = decision.contact.ifBlank { decision.phone }.trim()
                                if (targetApp.contains("whatsapp", ignoreCase = true) && contactHint.isNotBlank()) {
                                    val waCallRes = IntentActionRouter.executeWhatsAppVideoCallDirect(
                                        context = this@FloatingDakshService,
                                        contact = decision.contact,
                                        phone = decision.phone,
                                        dynamicSay = decision.say,
                                        onAsyncReply = { followUp ->
                                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, followUp)
                                            finishOverlayActionSpeech(followUp, keepFollowUp = false)
                                        },
                                    )
                                    collapseToBubble(keepGlow = false)
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, waCallRes.reply)
                                    finishOverlayActionSpeech(waCallRes.reply, keepFollowUp = false)
                                } else if (targetApp.isBlank() && contactHint.isNotBlank()) {
                                    val dialReply = IntentActionRouter.executeVideoOrAudioDialerFallback(
                                        context = this@FloatingDakshService,
                                        target = contactHint,
                                        preferVideo = true,
                                        dynamicSay = decision.say,
                                    )
                                    collapseToBubble(keepGlow = false)
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, dialReply)
                                    finishOverlayActionSpeech(dialReply, keepFollowUp = false)
                                } else {
                                    val sayHi = decision.say.ifBlank {
                                        "${UserPrefs.getUserTitle(this@FloatingDakshService)}, $targetApp पर वीडियो कॉल लगा रहा हूँ!"
                                    }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                                    launchTaskLoopFromOverlay(
                                        goal = transcript,
                                        initialTargetApp = targetApp,
                                        initialDynamicSay = sayHi,
                                        lockedActionType = ActiveSessionContext.ACTION_LOCK_VIDEO_CALL,
                                        reasonOpened = "User requested VIDEO_CALL${if (contactHint.isNotBlank()) " to $contactHint" else ""}",
                                    )
                                }
                            }

                            "voice_call" -> {
                                PendingTaskManager.clear()
                                val explicitApp = decision.app.trim()
                                val reqCallTool = if (explicitApp.contains("whatsapp", ignoreCase = true)) {
                                    DakshTool.WHATSAPP_TOOLS
                                } else {
                                    DakshTool.PHONE_CONTACTS_CALLING
                                }
                                if (!isToolEnabled(reqCallTool)) {
                                    replyToolDisabledOverlay(reqCallTool)
                                    return@launch
                                }
                                if (explicitApp.isNotBlank() &&
                                    !explicitApp.equals("phone", ignoreCase = true) &&
                                    !explicitApp.equals("dialer", ignoreCase = true)
                                ) {
                                    val contactHint = decision.contact.ifBlank { decision.phone }.trim()
                                    val sayHi = decision.say.ifBlank {
                                        "${UserPrefs.getUserTitle(this@FloatingDakshService)}, $explicitApp पर वॉइस कॉल लगा रहा हूँ!"
                                    }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                                    launchTaskLoopFromOverlay(
                                        goal = transcript,
                                        initialTargetApp = explicitApp,
                                        initialDynamicSay = sayHi,
                                        lockedActionType = ActiveSessionContext.ACTION_LOCK_VOICE_CALL,
                                        reasonOpened = "User requested VOICE_CALL${if (contactHint.isNotBlank()) " to $contactHint" else ""}",
                                    )
                                } else {
                                    val reply = IntentActionRouter.executeCallFromAi(
                                        context = this@FloatingDakshService,
                                        target = decision.phone.ifBlank { decision.contact },
                                        dynamicSay = decision.say,
                                    )
                                    collapseToBubble(keepGlow = false)
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                                    finishOverlayActionSpeech(reply, keepFollowUp = false)
                                }
                            }

                            "read_message" -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                                    replyToolDisabledOverlay(DakshTool.WHATSAPP_TOOLS)
                                    return@launch
                                }
                                val targetApp = decision.app.ifBlank {
                                    IntentActionRouter.pickBestAppForAction(
                                        this@FloatingDakshService,
                                        ActiveSessionContext.ACTION_LOCK_READ_MESSAGE,
                                    )
                                }
                                val sayHi = decision.say.ifBlank {
                                    "${UserPrefs.getUserTitle(this@FloatingDakshService)}, $targetApp खोलकर ताज़ा मैसेज पढ़कर सुना रहा हूँ!"
                                }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                                launchTaskLoopFromOverlay(
                                    goal = transcript,
                                    initialTargetApp = targetApp,
                                    initialDynamicSay = sayHi,
                                    lockedActionType = ActiveSessionContext.ACTION_LOCK_READ_MESSAGE,
                                    reasonOpened = "User requested READ_MESSAGE (read aloud only, never type or reply)",
                                )
                            }

                            "take_selfie", "take_photo" -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.CAMERA_SELFIE)) {
                                    replyToolDisabledOverlay(DakshTool.CAMERA_SELFIE)
                                    return@launch
                                }
                                val isSelfie = decision.intent == "take_selfie"
                                collapseToBubble(keepGlow = false)
                                val camResult = IntentActionRouter.handleCameraCaptureAsync(
                                    context = this@FloatingDakshService,
                                    useFrontCamera = isSelfie,
                                    onAsyncReply = { resultMsg ->
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, resultMsg)
                                        finishOverlayActionSpeech(resultMsg, keepFollowUp = false)
                                    },
                                )
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, camResult.reply)
                                if (camResult.awaitingAsyncReply) {
                                    voiceEngine.speakNarration(camResult.reply)
                                } else {
                                    finishOverlayActionSpeech(camResult.reply, keepFollowUp = false)
                                }
                            }

                            "goal_tool" -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                                    replyToolDisabledOverlay(DakshTool.UNIVERSAL_APPS_PLAY_STORE)
                                    return@launch
                                }
                                val installedApps = IntentActionRouter.listInstalledAppNames(this@FloatingDakshService)
                                val plan = brainClient.planBestToolForGoal(transcript, installedApps)
                                if (plan != null) {
                                    val isWeb = plan.toolType != "installed_app"
                                    val launchApp = if (isWeb) "chrome" else plan.targetAppOrSite
                                    val goalWithPlan = buildString {
                                        append(transcript)
                                        append(" | Chosen tool: ${plan.targetAppOrSite} (${plan.searchOrUrl})")
                                        if (plan.firstStepHint.isNotBlank()) {
                                            append(" | First step: ${plan.firstStepHint}")
                                        }
                                    }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, plan.reasonHi)
                                    launchTaskLoopFromOverlay(
                                        goal = goalWithPlan,
                                        initialTargetApp = launchApp,
                                        initialDynamicSay = plan.reasonHi,
                                        lockedActionType = ActiveSessionContext.ACTION_LOCK_GOAL_TOOL,
                                        reasonOpened = "Autonomous planner chose ${plan.targetAppOrSite} for goal: ${transcript.take(60)}",
                                    )
                                } else {
                                    val fallbackSay = decision.say.ifBlank {
                                        "${UserPrefs.getUserTitle(this@FloatingDakshService)}, इसके लिए बढ़िया फ़्री टूल Chrome पर खोज रहा हूँ!"
                                    }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, fallbackSay)
                                    launchTaskLoopFromOverlay(
                                        goal = transcript,
                                        initialTargetApp = "chrome",
                                        initialDynamicSay = fallbackSay,
                                        lockedActionType = ActiveSessionContext.ACTION_LOCK_GOAL_TOOL,
                                        reasonOpened = "Fallback web search for goal: ${transcript.take(60)}",
                                    )
                                }
                            }

                            "call", GeminiBrainClient.INTENT_PHONE_CALL -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.PHONE_CONTACTS_CALLING)) {
                                    replyToolDisabledOverlay(DakshTool.PHONE_CONTACTS_CALLING)
                                    return@launch
                                }
                                val reply = IntentActionRouter.executeCallFromAi(
                                    context = this@FloatingDakshService,
                                    target = decision.phone.ifBlank { decision.contact },
                                    dynamicSay = decision.say,
                                )
                                collapseToBubble(keepGlow = false)
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                                finishOverlayActionSpeech(reply, keepFollowUp = false)
                            }

                            GeminiBrainClient.INTENT_SHOPPING -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                                    replyToolDisabledOverlay(DakshTool.UNIVERSAL_APPS_PLAY_STORE)
                                    return@launch
                                }
                                val targetApp = decision.app.ifBlank { "Meesho" }
                                val cleanQuery = decision.query.trim()
                                val shopGoal = if (cleanQuery.isNotBlank() && !transcript.contains("SEARCH_QUERY:")) {
                                    "$transcript | SEARCH_QUERY:$cleanQuery"
                                } else {
                                    transcript
                                }
                                val sayHi = decision.say.ifBlank {
                                    "${UserPrefs.getUserTitle(this@FloatingDakshService)}, $targetApp खोलकर ${cleanQuery.ifBlank { "सामान" }} देख रहा हूँ!"
                                }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                                launchTaskLoopFromOverlay(
                                    goal = shopGoal,
                                    initialTargetApp = targetApp,
                                    initialDynamicSay = sayHi,
                                    lockedActionType = ActiveSessionContext.ACTION_LOCK_SHOPPING,
                                    reasonOpened = "Autonomous shopping in $targetApp${if (cleanQuery.isNotBlank()) " for $cleanQuery" else ""}",
                                )
                            }

                            GeminiBrainClient.INTENT_WEB_SEARCH -> {
                                PendingTaskManager.clear()
                                if (isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)) {
                                    streamOverlayDetailedChat(
                                        transcript = transcript,
                                        screenHint = "",
                                        enableGoogleSearch = true,
                                        forceGoogleSearch = true,
                                        preloadedHistory = recentHistory,
                                    )
                                } else {
                                    replyToolDisabledOverlay(DakshTool.GOOGLE_LIVE_SEARCH)
                                }
                            }

                            GeminiBrainClient.INTENT_MAPS -> {
                                PendingTaskManager.clear()
                                val dest = decision.query.trim()
                                val mapReply = IntentActionRouter.executeWithCallback(
                                    context = this@FloatingDakshService,
                                    action = DakshAction(decision.say, GeminiBrainClient.ACTION_MAPS, dest, false),
                                    userPrompt = transcript,
                                ).reply
                                collapseToBubble(keepGlow = false)
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, mapReply)
                                finishOverlayActionSpeech(mapReply, keepFollowUp = false)
                            }

                            GeminiBrainClient.INTENT_GMAIL -> {
                                PendingTaskManager.clear()
                                val mailReply = IntentActionRouter.handleGmail(this@FloatingDakshService, decision.query, decision.say)
                                collapseToBubble(keepGlow = false)
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, mailReply)
                                finishOverlayActionSpeech(mailReply, keepFollowUp = false)
                            }

                            "chrome_search" -> {
                                PendingTaskManager.clear()
                                if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                                    replyToolDisabledOverlay(DakshTool.UNIVERSAL_APPS_PLAY_STORE)
                                    return@launch
                                }
                                val chromeQuery = decision.query.ifBlank { decision.app.ifBlank { transcript } }
                                val knownSiteUrl = IntentActionRouter.resolveKnownWebsiteUrl(chromeQuery)
                                    ?: IntentActionRouter.resolveKnownWebsiteUrl(transcript)
                                if (knownSiteUrl != null && IntentActionRouter.isOpenSiteOnlyIntent(transcript)) {
                                    val directReply = IntentActionRouter.executeWithCallback(
                                        context = this@FloatingDakshService,
                                        action = DakshAction(decision.say, GeminiBrainClient.ACTION_CHROME, knownSiteUrl, false),
                                        userPrompt = transcript,
                                    ).reply
                                    collapseToBubble(keepGlow = false)
                                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, directReply)
                                    finishOverlayActionSpeech(directReply, keepFollowUp = false)
                                } else {
                                    launchTaskLoopFromOverlay(
                                        goal = transcript,
                                        initialTargetApp = "chrome",
                                        initialDynamicSay = decision.say,
                                    )
                                }
                            }

                            "task" -> {
                                PendingTaskManager.clear()
                                val hwCmd = LocalCommandParser.parseHardwareOrSystemOnly(transcript)
                                if (hwCmd != null) {
                                    if (hwCmd.action.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                                        isHandlingGlobalKill = true
                                        try {
                                            isFollowUpSessionActive = false
                                            DakshTaskLoop.triggerGlobalKillSwitch(this@FloatingDakshService)
                                        } finally {
                                            isHandlingGlobalKill = false
                                        }
                                        val bye = decision.say.ifBlank { hwCmd.action.replyHi }
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, bye)
                                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                                        voiceEngine.speakFinal(bye) { collapseToBubble(keepGlow = false) }
                                    } else {
                                        val reqTool = toolForLocalAction(hwCmd.action.action)
                                        if (reqTool != null && !isToolEnabled(reqTool)) {
                                            replyToolDisabledOverlay(reqTool)
                                            return@launch
                                        }
                                        val exec = IntentActionRouter.execute(this@FloatingDakshService, hwCmd.action, transcript)
                                        val finalReply = if (hwCmd.action.action == LocalCommandParser.ACTION_READ_NOTIFICATIONS) {
                                            exec
                                        } else {
                                            decision.say.ifBlank { exec }
                                        }
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                                        finishOverlayActionSpeech(finalReply, keepFollowUp = hwCmd.shouldMinimize)
                                    }
                                    return@launch
                                }
                                if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                                    replyToolDisabledOverlay(DakshTool.UNIVERSAL_APPS_PLAY_STORE)
                                    return@launch
                                }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, decision.say.ifBlank { transcript })
                                launchTaskLoopFromOverlay(
                                    goal = transcript,
                                    initialTargetApp = decision.app,
                                    initialDynamicSay = decision.say,
                                )
                            }

                            GeminiBrainClient.INTENT_RELATION_CHAT -> {
                                PendingTaskManager.clear()
                                ActiveSessionContext.startAwaitingRelation()
                                val askPrompt = decision.say.ifBlank { LocalCommandParser.RELATION_ASK_PROMPT_HI }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, askPrompt)
                                finishOverlayActionSpeech(askPrompt, keepFollowUp = true)
                            }

                            else -> {
                                // "chat": clear any stale pending contact state so greetings/Q&A never get trapped
                                PendingTaskManager.clear()
                                val hwCmd = LocalCommandParser.parseHardwareOrSystemOnly(transcript)
                                if (hwCmd != null) {
                                    val reqTool = toolForLocalAction(hwCmd.action.action)
                                    if (reqTool != null && !isToolEnabled(reqTool)) {
                                        replyToolDisabledOverlay(reqTool)
                                        return@launch
                                    }
                                    if (hwCmd.action.action == LocalCommandParser.ACTION_TAKE_SELFIE ||
                                        hwCmd.action.action == LocalCommandParser.ACTION_TAKE_PHOTO
                                    ) {
                                        val isSelfie = hwCmd.action.action == LocalCommandParser.ACTION_TAKE_SELFIE
                                        collapseToBubble(keepGlow = false)
                                        val camResult = IntentActionRouter.handleCameraCaptureAsync(
                                            context = this@FloatingDakshService,
                                            useFrontCamera = isSelfie,
                                            onAsyncReply = { resultMsg ->
                                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, resultMsg)
                                                finishOverlayActionSpeech(resultMsg, keepFollowUp = false)
                                            },
                                        )
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, camResult.reply)
                                        if (camResult.awaitingAsyncReply) {
                                            voiceEngine.speakNarration(camResult.reply)
                                        } else {
                                            finishOverlayActionSpeech(camResult.reply, keepFollowUp = false)
                                        }
                                        return@launch
                                    }
                                    val exec = IntentActionRouter.execute(this@FloatingDakshService, hwCmd.action, transcript)
                                    val spoken = if (hwCmd.action.action == LocalCommandParser.ACTION_READ_NOTIFICATIONS) {
                                        exec
                                    } else {
                                        decision.say.ifBlank { exec }
                                    }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, spoken)
                                    finishOverlayActionSpeech(spoken, keepFollowUp = false)
                                    return@launch
                                }

                                val explicitCmd = LocalCommandParser.parseExplicitAppOrActionFallback(this@FloatingDakshService, transcript)
                                if (explicitCmd != null) {
                                    val reqTool = toolForLocalAction(explicitCmd.action.action)
                                    if (reqTool != null && !isToolEnabled(reqTool)) {
                                        replyToolDisabledOverlay(reqTool)
                                        return@launch
                                    }
                                    if (explicitCmd.action.action == GeminiBrainClient.ACTION_APP_TASK && !explicitCmd.action.needsConfirm) {
                                        if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                                            replyToolDisabledOverlay(DakshTool.UNIVERSAL_APPS_PLAY_STORE)
                                            return@launch
                                        }
                                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, explicitCmd.action.replyHi)
                                        launchTaskLoopFromOverlay(
                                            goal = transcript,
                                            initialTargetApp = explicitCmd.action.target,
                                            initialDynamicSay = explicitCmd.action.replyHi,
                                        )
                                        return@launch
                                    }
                                    val isYouTubeAutoPlayAction = explicitCmd.action.action == LocalCommandParser.ACTION_YOUTUBE_SEARCH &&
                                        !explicitCmd.action.target.contains(LocalCommandParser.YOUTUBE_ASK_MARKER)
                                    val keepFollowUp = !isYouTubeAutoPlayAction && IntentActionRouter.isFollowUpEligibleAction(explicitCmd.action.action)
                                    if (keepFollowUp || explicitCmd.shouldMinimize) {
                                        collapseToBubble(keepGlow = !isYouTubeAutoPlayAction)
                                    } else {
                                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                                    }
                                    val execResult = IntentActionRouter.executeWithCallback(
                                        context = this@FloatingDakshService,
                                        action = explicitCmd.action,
                                        userPrompt = transcript,
                                        onAsyncReply = { asyncReply ->
                                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                            finishOverlayActionSpeech(asyncReply, keepFollowUp)
                                        },
                                        onFallbackToTaskLoop = { fallbackGoal ->
                                            launchTaskLoopFromOverlay(
                                                goal = fallbackGoal,
                                                initialTargetApp = explicitCmd.action.target,
                                            )
                                        },
                                    )
                                    if (execResult.awaitingAsyncReply) {
                                        collapseToBubble(keepGlow = true)
                                        if (execResult.reply.isNotBlank()) {
                                            voiceEngine.speakNarration(execResult.reply)
                                        }
                                        return@launch
                                    }
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                                    finishOverlayActionSpeech(execResult.reply, keepFollowUp)
                                    return@launch
                                }

                                if (SmartModelRouter.isCasualGreeting(transcript) && decision.say.isNotBlank()) {
                                    orbWakeBurstJob?.cancel()
                                    orbWakeBurstJob = null
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, decision.say)
                                    finishOverlayActionSpeech(decision.say, keepFollowUp = false)
                                    return@launch
                                }

                                // Single-call RPM-saving fast path ONLY when fullReply is genuinely complete (not a 1-line intro ending with ':')
                                if (GeminiBrainClient.looksCompleteDetailedReply(decision.fullReply, transcript)) {
                                    orbWakeBurstJob?.cancel()
                                    orbWakeBurstJob = null
                                    val cleanFull = GeminiBrainClient.cleanLatexToUnicode(decision.fullReply)
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, cleanFull)
                                    finishOverlayActionSpeech(cleanFull, keepFollowUp = false)
                                    return@launch
                                }

                                // Fallback: stream detailed Hindi Q&A via gemini-3.5-flash-lite SSE
                                streamOverlayDetailedChat(
                                    transcript = transcript,
                                    screenHint = screenHint,
                                    preloadedHistory = recentHistory,
                                )
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        val errDetail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Unexpected error"}"
                        val spoken = "सर्वर या ऐप एरर आया है, चैट पेज में देखिए।"
                        val fullMsg = "$spoken\n[$errDetail]"
                        logOverlayApiError("Overlay Runtime Error", fullMsg, spoken, keepFollowUp = false)
                    } finally {
                        KeepAwakeController.setActive(this@FloatingDakshService, TOKEN_OVERLAY_BRAIN, false)
                        if (!taskLoop.isRunning() &&
                            !isFollowUpSessionActive &&
                            !voiceEngine.isSpeaking.value &&
                            !voiceEngine.isListening.value
                        ) {
                            forceHideEdgeGlow()
                        }
                    }
                }
            },
            onError = {
                mainHandler.post {
                    isFollowUpSessionActive = false
                    voiceEngine.stopListening()
                    collapseToBubble(keepGlow = false)
                }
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

    private fun handleOverlayReferencePhotoPrompt(transcript: String) {
        val isOnlineWithKey = NetworkUtils.isOnline(this) && brainClient.hasApiKey()
        if (!isOnlineWithKey) {
            val offlineMsg = "Internet or Gemini API key is required to analyze your saved reference photo."
            logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, offlineMsg)
            finishOverlayActionSpeech(offlineMsg, keepFollowUp = false)
            return
        }
        voiceEngine.speakThinkingFillerNow()
        activeAskJob = serviceScope.launch {
            try {
                val photoBytes = withContext(Dispatchers.IO) {
                    ReferencePhotoManager.getSavedPhotos(this@FloatingDakshService)
                        .take(2)
                        .mapNotNull { file ->
                            runCatching { file.takeIf { it.exists() }?.readBytes() }.getOrNull()
                        }
                }
                if (photoBytes.isEmpty()) {
                    val userTitle = UserPrefs.getUserTitle(this@FloatingDakshService)
                    val msg = "No saved reference photo was found on your device, $userTitle. Please add one in Settings → Reference Photo first."
                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, msg)
                    finishOverlayActionSpeech(msg, keepFollowUp = false)
                    return@launch
                }
                val recentHistory = loadOverlayRoomHistoryIo(transcript)
                var hasCodeBlock = false
                var latestCleanPartial = ""
                var streamedSentenceCount = 0
                voiceEngine.beginStreamingSpeech()
                brainClient.askDakshWithReferencePhoto(
                    userText = transcript,
                    jpegBytesList = photoBytes,
                    conversationHistory = recentHistory,
                    onStatus = {
                        mainHandler.post {
                            if (isOrbExpanded && !voiceEngine.isSpeaking.value) {
                                orbView?.setMode(OrbMode.THINKING)
                            }
                        }
                    },
                    onStreamReply = { partial ->
                        val cleanPartial = GeminiBrainClient.cleanLatexToUnicode(partial)
                        latestCleanPartial = cleanPartial
                        if (cleanPartial.contains("```")) {
                            hasCodeBlock = true
                        }
                    },
                    onSentenceChunk = { sentence, _ ->
                        if (!hasCodeBlock && !latestCleanPartial.contains("```")) {
                            streamedSentenceCount += 1
                            orbWakeBurstJob?.cancel()
                            orbWakeBurstJob = null
                            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                            voiceEngine.speakStreamSentence(GeminiBrainClient.cleanLatexToUnicode(sentence))
                        } else if (latestCleanPartial.contains("```")) {
                            hasCodeBlock = true
                        }
                    },
                    onErrorNotice = { spokenHi, logDetail ->
                        ConnectionLogStore.append("OVERLAY REF PHOTO notice: $logDetail")
                        voiceEngine.speakNarration(spokenHi)
                    },
                    onResult = { action ->
                        val finalReply = GeminiBrainClient.cleanLatexToUnicode(action.replyHi)
                        val containsCodeFence = hasCodeBlock || finalReply.contains("```")
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, finalReply)
                        if (!containsCodeFence && streamedSentenceCount > 0) {
                            finishOverlayStreamedSpeech(keepFollowUp = false)
                        } else {
                            finishOverlayActionSpeech(finalReply, keepFollowUp = false)
                        }
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val errDetail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Unexpected error"}"
                val spoken = "सर्वर या ऐप एरर आया है, चैट पेज में देखिए।"
                logOverlayApiError("Overlay Reference Photo Error", "$spoken\n[$errDetail]", spoken, keepFollowUp = false)
            }
        }
    }

    private fun logOverlayApiError(
        label: String,
        detail: String,
        spokenHi: String,
        keepFollowUp: Boolean,
    ) {
        ConnectionLogStore.append("$label: $detail")
        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, detail)
        val id = taskMemoryStore.startTask(label)
        if (id > 0L) {
            taskMemoryStore.updateStep(
                id = id,
                step = 1,
                lastAction = detail.replace(Regex("\\s+"), " ").take(240),
                status = TaskMemoryStore.STATUS_STOPPED,
            )
        }
        mainHandler.post {
            if (isOrbExpanded) orbView?.setMode(OrbMode.ERROR)
        }
        finishOverlayActionSpeech(spokenHi, keepFollowUp = keepFollowUp)
    }

    private fun handleOverlayOfflineCommand(
        transcript: String,
        apiErrorSummary: String? = null,
        apiErrorSpokenHi: String? = null,
    ) {
        val pendingResult = IntentActionRouter.tryHandlePendingFollowUp(
            context = this@FloatingDakshService,
            rawTranscript = transcript,
            onAsyncReply = { asyncReply ->
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                finishOverlayActionSpeech(asyncReply, keepFollowUp = true)
            },
        )
        if (pendingResult != null) {
            if (pendingResult.awaitingAsyncReply) {
                collapseToBubble(keepGlow = true)
                if (pendingResult.reply.isNotBlank()) {
                    voiceEngine.speakNarration(pendingResult.reply)
                }
                return
            }
            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, pendingResult.reply)
            finishOverlayActionSpeech(pendingResult.reply, keepFollowUp = true)
            return
        }

        val localCmd = LocalCommandParser.parse(transcript)
            ?: LocalCommandParser.parseExplicitAppOrActionFallback(this@FloatingDakshService, transcript)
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
                return
            }

            val reqTool = toolForLocalAction(localCmd.action.action)
            if (reqTool != null && !isToolEnabled(reqTool)) {
                replyToolDisabledOverlay(reqTool)
                return
            }

            if (localCmd.action.action == GeminiBrainClient.ACTION_APP_TASK &&
                !localCmd.action.needsConfirm
            ) {
                val taskGoal = transcript.ifBlank { localCmd.action.target }
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, localCmd.action.replyHi)
                launchTaskLoopFromOverlay(
                    goal = taskGoal,
                    initialTargetApp = localCmd.action.target,
                    initialDynamicSay = localCmd.action.replyHi,
                )
                return
            }

            val isYouTubeAutoPlayAction = localCmd.action.action == LocalCommandParser.ACTION_YOUTUBE_SEARCH &&
                !localCmd.action.target.contains(LocalCommandParser.YOUTUBE_ASK_MARKER)
            val keepFollowUp = !isYouTubeAutoPlayAction && IntentActionRouter.isFollowUpEligibleAction(localCmd.action.action)
            if (keepFollowUp || localCmd.shouldMinimize) {
                collapseToBubble(keepGlow = !isYouTubeAutoPlayAction)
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
                if (execResult.reply.isNotBlank()) {
                    voiceEngine.speakNarration(execResult.reply)
                }
                return
            }
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
            finishOverlayActionSpeech(execResult.reply, keepFollowUp)
            return
        }

        if (!apiErrorSummary.isNullOrBlank()) {
            val spoken = apiErrorSpokenHi ?: "सर्वर एरर आया है, चैट पेज में देखिए।"
            val fullMsg = "$spoken\n[$apiErrorSummary]"
            logOverlayApiError("Overlay API Error", fullMsg, spoken, keepFollowUp = false)
            return
        }

        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, GeminiBrainClient.OFFLINE_FRIENDLY_REPLY_HI)
        finishOverlayActionSpeech(GeminiBrainClient.OFFLINE_FRIENDLY_REPLY_HI, keepFollowUp = false)
    }

    private suspend fun streamOverlayDetailedChat(
        transcript: String,
        screenHint: String,
        enableGoogleSearch: Boolean = false,
        forceGoogleSearch: Boolean = false,
        preloadedHistory: List<Pair<String, String>>? = null,
    ) {
        var hasCodeBlock = false
        var latestCleanPartial = ""
        voiceEngine.beginStreamingSpeech()
        var streamedSentenceCount = 0
        val recentHistory = preloadedHistory ?: loadOverlayRoomHistoryIo(transcript)
        brainClient.askDaksh(
            userText = transcript,
            screenContextHint = screenHint,
            forceDetailedChat = true,
            enableGoogleSearch = enableGoogleSearch,
            forceGoogleSearch = forceGoogleSearch,
            conversationHistory = recentHistory,
            onStatus = {
                mainHandler.post {
                    if (isOrbExpanded &&
                        orbWakeBurstJob?.isActive != true &&
                        !voiceEngine.isSpeaking.value
                    ) {
                        orbView?.setMode(OrbMode.THINKING)
                    }
                }
            },
            onStreamReply = { partial ->
                val cleanPartial = GeminiBrainClient.cleanLatexToUnicode(partial)
                latestCleanPartial = cleanPartial
                if (cleanPartial.contains("```")) {
                    hasCodeBlock = true
                }
            },
            onSentenceChunk = { sentence, _ ->
                if (!hasCodeBlock && !latestCleanPartial.contains("```")) {
                    streamedSentenceCount += 1
                    orbWakeBurstJob?.cancel()
                    orbWakeBurstJob = null
                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                    voiceEngine.speakStreamSentence(GeminiBrainClient.cleanLatexToUnicode(sentence))
                } else if (latestCleanPartial.contains("```")) {
                    hasCodeBlock = true
                }
            },
            onErrorNotice = { spokenHi, logDetail ->
                ConnectionLogStore.append("OVERLAY CHAT notice: $logDetail")
                voiceEngine.speakNarration(spokenHi)
            },
            onResult = { action ->
                val finalErr = brainClient.lastErrorSummary
                if (!finalErr.isNullOrBlank()) {
                    val id = taskMemoryStore.startTask("Overlay Chat API Error")
                    if (id > 0L) {
                        taskMemoryStore.updateStep(id, 1, finalErr.take(240), TaskMemoryStore.STATUS_STOPPED)
                    }
                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.ERROR) }
                }
                val cleanAction = action.copy(replyHi = GeminiBrainClient.cleanLatexToUnicode(action.replyHi))
                if (cleanAction.action == GeminiBrainClient.ACTION_APP_TASK && !cleanAction.needsConfirm) {
                    val taskGoal = transcript.ifBlank { cleanAction.target }
                    logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, cleanAction.replyHi)
                    launchTaskLoopFromOverlay(
                        goal = taskGoal,
                        initialTargetApp = cleanAction.target,
                        initialDynamicSay = cleanAction.replyHi,
                    )
                } else {
                    val keepFollowUp = !cleanAction.needsConfirm &&
                        IntentActionRouter.isFollowUpEligibleAction(cleanAction.action)
                    val launchesExternal = !cleanAction.needsConfirm &&
                        IntentActionRouter.isExternalLaunchAction(cleanAction.action)
                    if (keepFollowUp || launchesExternal) {
                        collapseToBubble(keepGlow = true)
                    } else {
                        mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                    }

                    if (!cleanAction.needsConfirm) {
                        val execResult = IntentActionRouter.executeWithCallback(
                            context = this@FloatingDakshService,
                            action = cleanAction,
                            userPrompt = transcript,
                            onAsyncReply = { asyncReply ->
                                val cleanAsync = GeminiBrainClient.cleanLatexToUnicode(asyncReply)
                                logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, cleanAsync)
                                finishOverlayActionSpeech(cleanAsync, keepFollowUp)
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
                            if (execResult.reply.isNotBlank()) {
                                voiceEngine.speakNarration(execResult.reply)
                            }
                            return@askDaksh
                        }
                        val finalReply = GeminiBrainClient.cleanLatexToUnicode(execResult.reply)
                        val containsCodeFence = hasCodeBlock || finalReply.contains("```")
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, finalReply)
                        if (cleanAction.action != GeminiBrainClient.ACTION_CAMERA_VISION) {
                            if (!containsCodeFence && streamedSentenceCount > 0 && finalReply == cleanAction.replyHi) {
                                finishOverlayStreamedSpeech(keepFollowUp)
                            } else {
                                finishOverlayActionSpeech(finalReply, keepFollowUp)
                            }
                        }
                    } else {
                        val containsCodeFence = hasCodeBlock || cleanAction.replyHi.contains("```")
                        logOverlayChatBoth(ChatMessage.ROLE_ASSISTANT, cleanAction.replyHi)
                        if (!containsCodeFence && streamedSentenceCount > 0) {
                            finishOverlayStreamedSpeech(keepFollowUp)
                        } else {
                            finishOverlayActionSpeech(cleanAction.replyHi, keepFollowUp)
                        }
                    }
                }
            },
        )
    }

    private fun isToolEnabled(tool: DakshTool): Boolean =
        ToolPreferences.isEnabled(tool, this)

    private fun isDeviceMediaPlaying(): Boolean {
        return runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isMusicActive == true
        }.getOrDefault(false)
    }

    private fun toolForLocalAction(action: String): DakshTool? =
        SkillRegistry.toolForLocalAction(action)

    private fun replyToolDisabledOverlay(tool: DakshTool) {
        val msg = ToolPreferences.disabledMessageHi(tool, UserPrefs.getUserTitle(this))
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
        finishOverlayActionSpeech(msg, keepFollowUp = false)
    }

    private fun finishOverlayStreamedSpeech(keepFollowUp: Boolean) {
        val allowFollowUp = keepFollowUp && !isDeviceMediaPlaying()
        if (allowFollowUp) {
            isFollowUpSessionActive = true
            collapseToBubble(keepGlow = true)
            showEdgeGlow()
        } else {
            isFollowUpSessionActive = false
            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
        }
        voiceEngine.finishStreamingSpeech {
            voiceEngine.stopListening()
            if (allowFollowUp && isFollowUpSessionActive && !isDeviceMediaPlaying()) {
                mainHandler.postDelayed(
                    {
                        if (isFollowUpSessionActive && !isDeviceMediaPlaying()) {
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

    private fun finishOverlayActionSpeech(reply: String, keepFollowUp: Boolean) {
        val allowFollowUp = keepFollowUp && !isDeviceMediaPlaying()
        if (allowFollowUp) {
            isFollowUpSessionActive = true
            collapseToBubble(keepGlow = true)
            showEdgeGlow()
        } else {
            isFollowUpSessionActive = false
            mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
        }
        voiceEngine.speakFinal(reply) {
            voiceEngine.stopListening()
            if (allowFollowUp && isFollowUpSessionActive && !isDeviceMediaPlaying()) {
                mainHandler.postDelayed(
                    {
                        if (isFollowUpSessionActive && !isDeviceMediaPlaying()) {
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

    private fun launchTaskLoopFromOverlay(
        goal: String,
        initialTargetApp: String,
        initialDynamicSay: String = "",
        strictHighQuota: Boolean = false,
        fromAgentPage: Boolean = false,
        startTimelineAtStep: Int = 1,
        lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
        reasonOpened: String = "",
    ) {
        voiceEngine.stopListening()
        isAgentManagedTask = fromAgentPage
        isFollowUpSessionActive = false
        isInteractiveTaskMode = true
        _isTaskModeActive.value = true
        collapseToBubble(keepGlow = true)
        showEdgeGlow()
        taskLoop.start(
            goal = goal,
            initialTargetApp = initialTargetApp,
            initialDynamicSay = initialDynamicSay,
            strictHighQuota = strictHighQuota,
            reportToAgentTimeline = true,
            startTimelineAtStep = startTimelineAtStep,
            lockedActionType = lockedActionType,
            reasonOpened = reasonOpened,
            onHudUpdate = { },
            onNeedUserInput = { question ->
                handleTaskLoopNeedUserInput(question)
            },
            onTaskFinished = { completedCleanly ->
                isAgentManagedTask = false
                isInteractiveTaskMode = false
                _isTaskModeActive.value = false
                val allowFollowUp = completedCleanly &&
                    ActiveSessionContext.isFollowUpWindowActive() &&
                    !isDeviceMediaPlaying()
                if (allowFollowUp) {
                    isFollowUpSessionActive = true
                    collapseToBubble(keepGlow = true)
                    showEdgeGlow()
                    mainHandler.postDelayed(
                        {
                            if (isFollowUpSessionActive && !isDeviceMediaPlaying() && !taskLoop.isRunning()) {
                                startOverlayVoiceTurn(isFollowUp = true)
                            }
                        },
                        FOLLOW_UP_LISTEN_DELAY_MS,
                    )
                } else {
                    isFollowUpSessionActive = false
                    voiceEngine.stopListening()
                    forceHideEdgeGlow()
                    collapseToBubble(keepGlow = false)
                }
            },
        )
    }

    private fun handleTaskLoopNeedUserInput(question: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { handleTaskLoopNeedUserInput(question) }
            return
        }
        if (!taskLoop.isRunning()) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            isFollowUpSessionActive = false
            isInteractiveTaskMode = false
            _isTaskModeActive.value = false
            collapseToBubble(keepGlow = false)
            taskLoop.cancelUserInput()
            return
        }

        voiceEngine.stopListening()
        expandOrbOverlay()
        orbView?.setMode(OrbMode.LISTENING)
        orbView?.setAmplitude(0.2f)
        showEdgeGlow()

        voiceEngine.startListening(
            onTranscript = { transcript ->
                voiceEngine.stopListening()
                if (transcript.isNotBlank()) {
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, transcript)
                }

                val localCmd = LocalCommandParser.parse(transcript)
                if (localCmd?.action?.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                    isFollowUpSessionActive = false
                    isInteractiveTaskMode = false
                    _isTaskModeActive.value = false
                    taskLoop.stopTask()
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, localCmd.action.replyHi)
                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                    voiceEngine.speakFinal(localCmd.action.replyHi) {
                        collapseToBubble(keepGlow = false)
                    }
                    return@startListening
                }

                collapseToBubble(keepGlow = true)
                if (transcript.isNotBlank()) {
                    taskLoop.submitUserInput(transcript)
                } else {
                    taskLoop.cancelUserInput()
                }
            },
            onError = {
                mainHandler.post {
                    voiceEngine.stopListening()
                    forceHideEdgeGlow()
                    collapseToBubble(keepGlow = false)
                    if (!isAgentManagedTask &&
                        taskLoop.taskStatus.value != DakshTaskLoop.TaskStatus.BLOCKED_SENSITIVE
                    ) {
                        isFollowUpSessionActive = false
                        isInteractiveTaskMode = false
                        _isTaskModeActive.value = false
                        taskLoop.cancelUserInput()
                    }
                }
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

    private fun interruptTaskForManualSteer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { interruptTaskForManualSteer() }
            return
        }
        if (!taskLoop.isRunning()) return
        taskLoop.setPausedForSteer(true)
        voiceEngine.stopAll()
        expandOrbOverlay()
        startManualSteerVoiceTurn()
    }

    private fun startManualSteerVoiceTurn() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startManualSteerVoiceTurn() }
            return
        }
        if (!taskLoop.isRunning()) {
            collapseToBubble(keepGlow = false)
            return
        }
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            taskLoop.setPausedForSteer(false)
            collapseToBubble(keepGlow = true)
            return
        }

        orbView?.setMode(OrbMode.LISTENING)
        orbView?.setAmplitude(0.2f)
        showEdgeGlow()
        voiceEngine.startListening(
            onTranscript = { transcript ->
                voiceEngine.stopListening()
                if (!taskLoop.isRunning()) {
                    collapseToBubble(keepGlow = false)
                    return@startListening
                }
                if (transcript.isNotBlank()) {
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, transcript)
                }

                val localCmd = LocalCommandParser.parse(transcript)
                if (localCmd?.action?.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                    isFollowUpSessionActive = false
                    isInteractiveTaskMode = false
                    _isTaskModeActive.value = false
                    taskLoop.stopTask()
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, localCmd.action.replyHi)
                    mainHandler.post { if (isOrbExpanded) orbView?.setMode(OrbMode.SPEAKING) }
                    voiceEngine.speakFinal(localCmd.action.replyHi) {
                        collapseToBubble(keepGlow = false)
                    }
                    return@startListening
                }

                if (localCmd != null && isDirectMidTaskAction(localCmd.action.action)) {
                    IntentActionRouter.executeWithCallback(
                        context = this@FloatingDakshService,
                        action = localCmd.action,
                        userPrompt = transcript,
                        onAsyncReply = null,
                        onFallbackToTaskLoop = { fallback ->
                            taskLoop.steerGoal(fallback)
                        },
                    )
                }
                if (transcript.isNotBlank()) {
                    taskLoop.steerGoal(transcript)
                }
                taskLoop.setPausedForSteer(false)
                collapseToBubble(keepGlow = true)
            },
            onError = {
                mainHandler.post {
                    voiceEngine.stopListening()
                    if (taskLoop.isRunning()) {
                        taskLoop.setPausedForSteer(false)
                        collapseToBubble(keepGlow = true)
                    } else {
                        collapseToBubble(keepGlow = false)
                    }
                }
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

    private fun isDirectMidTaskAction(actionName: String): Boolean =
        when (actionName.trim().uppercase()) {
            LocalCommandParser.ACTION_IN_APP_SCROLL,
            LocalCommandParser.ACTION_IN_APP_CLICK_FIRST,
            LocalCommandParser.ACTION_GLOBAL_ACTION,
            LocalCommandParser.ACTION_VOLUME_UP,
            LocalCommandParser.ACTION_VOLUME_DOWN,
            LocalCommandParser.ACTION_VOLUME_MAX,
            LocalCommandParser.ACTION_VOLUME_MUTE,
            LocalCommandParser.ACTION_TORCH_ON,
            LocalCommandParser.ACTION_TORCH_OFF,
            -> true
            else -> false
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
        isHandlingGlobalKill = true
        try {
            orbWakeBurstJob?.cancel()
            orbWakeBurstJob = null
            notificationAnnouncer?.cancel()
            isFollowUpSessionActive = false
            isInteractiveTaskMode = false
            isAgentManagedTask = false
            _isTaskModeActive.value = false
            activeAskJob?.cancel()
            activeAskJob = null
            externalGlowActive.value = false
            externalGlowAmplitude.value = 0f
            externalSpeaking.value = false
            _statusPillText.value = null
            mainHandler.removeCallbacks(autoHideStatusPillRunnable)
            detachStatusPillOnMain()
            stopBubbleSpeakingPulse()
            DakshTaskLoop.triggerGlobalKillSwitch(this)
            if (::taskLoop.isInitialized) {
                taskLoop.stopTask()
            }
            voiceEngine.stopAll()
            forceHideEdgeGlow()
            collapseToBubble(keepGlow = false)
        } finally {
            isHandlingGlobalKill = false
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
        NotificationRadarService.removeListener(radarMessageListener)
        DakshTaskLoop.unregisterKillListener(globalKillListener)
        notificationAnnouncer?.cancel()
        notificationAnnouncer = null
        isFollowUpSessionActive = false
        isInteractiveTaskMode = false
        _isTaskModeActive.value = false
        _isRunning.value = false
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(restoreTempHideRunnable)
        mainHandler.removeCallbacks(autoHideStatusPillRunnable)
        mainHandler.removeCallbacks(statusPillTrackRunnable)
        _statusPillText.value = null
        snapAnimator?.cancel()
        orbWakeBurstJob?.cancel()
        orbWakeBurstJob = null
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
        detachStatusPillOnMain()
        detachWhatsAppOverlayOnMain()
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
        keepScreenOnForTask.value = false
        KeepAwakeController.setActive(this, KeepAwakeController.TOKEN_TASK, false)
        applyKeepScreenOnFlag(false)
        stopBubbleSpeakingPulse()
        isEdgeGlowAttached = false
        isOrbExpanded = false
        edgeGlowParams = null
        edgeGlowView = null
        orbContainerView = null
        orbView = null
        statusPillView = null
        statusPillDotView = null
        statusPillLabelView = null
        statusPillParams = null
        isStatusPillAttached = false
        bubbleEmblemImage = null
        bubbleMiniOrbView = null
        bubbleInnerContainer = null
        bubblePulseRingView = null
        bubbleCoreView = null
        bubbleView = null
        super.onDestroy()
    }

    companion object {
        private const val BUBBLE_PULSE_PAD_DP = 10
        const val ACTION_STOP = "com.daksh.assistant.action.STOP_OVERLAY"
        const val ACTION_START_INTERACTIVE_TASK = "com.daksh.assistant.action.START_INTERACTIVE_TASK"
        const val ACTION_START_AUTONOMOUS_TASK = "com.daksh.assistant.action.START_AUTONOMOUS_TASK"
        const val EXTRA_TASK_GOAL = "extra_task_goal"
        const val EXTRA_TASK_APP = "extra_task_app"
        const val EXTRA_TASK_SAY = "extra_task_say"
        const val EXTRA_STRICT_HIGH_QUOTA = "extra_strict_high_quota"
        const val EXTRA_START_STEP = "extra_start_step"
        const val EXTRA_LOCKED_ACTION_TYPE = "extra_locked_action_type"
        const val EXTRA_REASON_OPENED = "extra_reason_opened"
        private const val TOKEN_OVERLAY_BRAIN = "overlay:brain"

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

        private val _isTaskModeActive = MutableStateFlow(false)
        val isTaskModeActive: StateFlow<Boolean> = _isTaskModeActive.asStateFlow()

        private val externalGlowActive = MutableStateFlow(false)
        private val externalGlowAmplitude = MutableStateFlow(0f)
        private val externalSpeaking = MutableStateFlow(false)
        private val keepScreenOnForTask = MutableStateFlow(false)
        private val _statusPillText = MutableStateFlow<String?>(null)
        private const val STATUS_PILL_DONE_AUTO_HIDE_MS = 2_400L
        private const val STATUS_PILL_DONE_TEXT = "पूरा हो गया ✅"

        fun showStatusPill(text: String?, autoClearMs: Long = 0L) {
            val cleaned = text?.trim()?.takeIf { it.isNotEmpty() }
            _statusPillText.value = cleaned
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.mainHandler.removeCallbacks(svc.autoHideStatusPillRunnable)
                if (cleaned != null && autoClearMs > 0L) {
                    svc.mainHandler.postDelayed(svc.autoHideStatusPillRunnable, autoClearMs)
                }
                svc.syncStatusPillWithBubble()
            }
        }

        fun showTaskCompletedPill() {
            showStatusPill(STATUS_PILL_DONE_TEXT, autoClearMs = STATUS_PILL_DONE_AUTO_HIDE_MS)
        }

        fun hideStatusPill() {
            _statusPillText.value = null
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.mainHandler.removeCallbacks(svc.autoHideStatusPillRunnable)
                svc.detachStatusPillOnMain()
            }
        }

        fun hideExpandedOrbForSettings() {
            setBubbleHiddenForSettings(true)
        }

        fun temporarilyHideOverlay(durationMs: Long = 2000L) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.mainHandler.removeCallbacks(svc.restoreTempHideRunnable)
                svc.isTemporarilyHidden = true
                svc.bubbleView?.visibility = View.GONE
                svc.detachStatusPillOnMain()
                if (svc.isOrbExpanded) {
                    svc.orbContainerView?.visibility = View.GONE
                }
                svc.mainHandler.postDelayed(
                    svc.restoreTempHideRunnable,
                    durationMs.coerceIn(500L, 5000L),
                )
            }
        }

        fun setBubbleHiddenForSettings(hidden: Boolean) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.isHiddenForSettings = hidden
                if (hidden) {
                    if (svc.isOrbExpanded) {
                        svc.isFollowUpSessionActive = false
                        svc.isInteractiveTaskMode = false
                        _isTaskModeActive.value = false
                        svc.activeAskJob?.cancel()
                        svc.activeAskJob = null
                        svc.voiceEngine.stopAll()
                        svc.collapseToBubble(keepGlow = false)
                    } else {
                        svc.hideEdgeGlow()
                    }
                    svc.bubbleView?.visibility = View.GONE
                    svc.detachStatusPillOnMain()
                } else {
                    if (!svc.isOrbExpanded && !svc.isTemporarilyHidden) {
                        svc.bubbleView?.visibility = View.VISIBLE
                        svc.syncStatusPillWithBubble()
                    }
                }
            }
        }

        fun startFollowUpTurn() {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.isFollowUpSessionActive = true
                svc.collapseToBubble(keepGlow = true)
                svc.showEdgeGlow()
                svc.startOverlayVoiceTurn(isFollowUp = true)
            }
        }

        fun startTaskLoop(
            goal: String,
            initialTargetApp: String,
            initialDynamicSay: String = "",
            strictHighQuota: Boolean = false,
            fromAgentPage: Boolean = false,
            startTimelineAtStep: Int = 1,
            lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
            reasonOpened: String = "",
        ) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.stopCurrentInteraction()
                svc.launchTaskLoopFromOverlay(
                    goal = goal,
                    initialTargetApp = initialTargetApp,
                    initialDynamicSay = initialDynamicSay,
                    strictHighQuota = strictHighQuota,
                    fromAgentPage = fromAgentPage,
                    startTimelineAtStep = startTimelineAtStep,
                    lockedActionType = lockedActionType,
                    reasonOpened = reasonOpened,
                )
            }
        }

        fun startAutonomousTask(
            context: Context,
            goal: String,
            initialTargetApp: String,
            initialDynamicSay: String = "",
            strictHighQuota: Boolean = false,
            startTimelineAtStep: Int = 1,
            lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
            reasonOpened: String = "",
        ) {
            val svc = activeInstance
            if (svc != null) {
                startTaskLoop(
                    goal = goal,
                    initialTargetApp = initialTargetApp,
                    initialDynamicSay = initialDynamicSay,
                    strictHighQuota = strictHighQuota,
                    fromAgentPage = true,
                    startTimelineAtStep = startTimelineAtStep,
                    lockedActionType = lockedActionType,
                    reasonOpened = reasonOpened,
                )
                return
            }
            val intent = Intent(context, FloatingDakshService::class.java).apply {
                action = ACTION_START_AUTONOMOUS_TASK
                putExtra(EXTRA_TASK_GOAL, goal)
                putExtra(EXTRA_TASK_APP, initialTargetApp)
                putExtra(EXTRA_TASK_SAY, initialDynamicSay)
                putExtra(EXTRA_STRICT_HIGH_QUOTA, strictHighQuota)
                putExtra(EXTRA_START_STEP, startTimelineAtStep)
                putExtra(EXTRA_LOCKED_ACTION_TYPE, lockedActionType)
                putExtra(EXTRA_REASON_OPENED, reasonOpened)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startInteractiveTaskMode(context: Context) {
            val intent = Intent(context, FloatingDakshService::class.java).apply {
                action = ACTION_START_INTERACTIVE_TASK
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun setExternalEdgeGlow(active: Boolean, amplitude: Float = 0f) {
            externalGlowActive.value = active
            externalGlowAmplitude.value = amplitude.coerceIn(0f, 1f)
            if (!active) {
                activeInstance?.hideEdgeGlow()
            }
        }

        fun forceHideEdgeGlow() {
            externalGlowActive.value = false
            externalGlowAmplitude.value = 0f
            activeInstance?.hideEdgeGlow()
        }

        fun updateExternalGlowAmplitude(amplitude: Float) {
            externalGlowAmplitude.value = amplitude.coerceIn(0f, 1f)
        }

        fun setExternalSpeaking(speaking: Boolean) {
            externalSpeaking.value = speaking
        }

        fun setKeepScreenOn(keepOn: Boolean) {
            keepScreenOnForTask.value = keepOn
            activeInstance?.let { svc ->
                svc.applyKeepScreenOnFlag(keepOn || KeepAwakeController.isScreenKeepOnFlow.value)
            }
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
            externalSpeaking.value = false
            keepScreenOnForTask.value = false
            _statusPillText.value = null
            _isTaskModeActive.value = false
            context.stopService(Intent(context, FloatingDakshService::class.java))
        }
    }
}
