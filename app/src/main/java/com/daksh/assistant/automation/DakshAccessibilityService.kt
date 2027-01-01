package com.daksh.assistant.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.daksh.assistant.actions.QueryCleaner
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.notifications.NotificationRadarStore
import com.daksh.assistant.notifications.NotificationReplyHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class DakshAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val indexedNodes = mutableMapOf<Int, AccessibilityNodeInfo>()

    @Volatile
    var lastClickStatus: String = ""
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        UserPrefs.init(this)
        instance = this
        _isConnectedFlow.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Safely re-assert live binding without heavy work.
        if (instance == null) {
            instance = this
            _isConnectedFlow.value = true
        }
    }

    override fun onInterrupt() {
        clearIndexedNodes()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearIndexedNodes()
        if (instance === this) {
            instance = null
            _isConnectedFlow.value = false
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearIndexedNodes()
        if (instance === this) {
            instance = null
            _isConnectedFlow.value = false
        }
        super.onDestroy()
    }

    fun cancelPendingActions() {
        runCatching {
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    fun getNodeLabelAt(index: Int): String {
        val node = indexedNodes[index] ?: return ""
        return buildString {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) append(t)
            if (d.isNotEmpty() && !d.equals(t, ignoreCase = true)) {
                if (isNotEmpty()) append(" ")
                append(d)
            }
        }
    }

    /**
     * Scans ALL visible Accessibility nodes (text + contentDescription) for an EXACT match
     * to the requested shopping size token. Returns Pair(nodeIndex, isOutOfStock) or null.
     */
    fun findExactSizeNodeIndex(requestedSize: String): Pair<Int, Boolean>? {
        for ((idx, node) in indexedNodes) {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val combined = listOf(text, desc).filter { it.isNotEmpty() }.joinToString(" ")
            val matchedText = when {
                text.isNotEmpty() && VariantMatcher.isExactSizeTokenMatch(text, requestedSize) -> true
                desc.isNotEmpty() && VariantMatcher.isExactSizeTokenMatch(desc, requestedSize) -> true
                else -> false
            }
            if (matchedText) {
                val outOfStock = !node.isEnabled || VariantMatcher.isOutOfStockLabel(combined)
                return idx to outOfStock
            }
        }
        return null
    }

    /**
     * Extracts product title and price shown on the current shopping screen for pre-checkout confirmation.
     */
    fun extractProductSummaryForConfirm(): Pair<String, String> {
        val priceRegex = Regex("(₹\\s*[\\d,]+(?:\\.\\d{1,2})?|Rs\\.?\\s*[\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
        var foundPrice = ""
        var foundTitle = ""
        for ((_, node) in indexedNodes) {
            val label = node.text?.toString()?.trim().orEmpty()
                .ifBlank { node.contentDescription?.toString()?.trim().orEmpty() }
            if (label.isEmpty()) continue
            if (foundPrice.isEmpty()) {
                priceRegex.find(label)?.let { foundPrice = it.value.trim() }
            }
            if (foundTitle.isEmpty() && label.length in 14..90 && !priceRegex.containsMatchIn(label)) {
                val lower = label.lowercase()
                if (!lower.contains("buy now") && !lower.contains("add to cart") && !lower.contains("deliver to")) {
                    foundTitle = label
                }
            }
            if (foundPrice.isNotEmpty() && foundTitle.isNotEmpty()) break
        }
        return (foundTitle.ifBlank { "चयनित प्रोडक्ट" }) to (foundPrice.ifBlank { "स्क्रीन पर दिख रहा मूल्य" })
    }

    fun dumpScreenElements(): String {
        val root = rootInActiveWindow ?: return "[0] pkg=unknown (no active window)"
        clearIndexedNodes()

        val pkg = root.packageName?.toString().orEmpty().ifBlank { "unknown" }
        val lines = mutableListOf<String>()
        val infoSnippets = LinkedHashSet<String>()
        val seenKeys = HashSet<String>()
        lines.add("[0] pkg=$pkg")

        val rootRect = Rect()
        try {
            root.getBoundsInScreen(rootRect)
        } catch (_: Exception) {
            rootRect.setEmpty()
        }
        var nextIndex = 1
        traverseForDump(root, lines, infoSnippets, seenKeys) { node ->
            if (nextIndex > MAX_DUMP_NODES) {
                false
            } else {
                val index = nextIndex
                indexedNodes[index] = node
                lines.add(formatNodeLine(index, node, rootRect))
                nextIndex += 1
                true
            }
        }

        if (infoSnippets.isNotEmpty()) {
            val compactInfo = infoSnippets.joinToString(" | ").take(240)
            lines.add("INFO: $compactInfo")
        }

        return lines.joinToString(separator = "\n")
    }

    fun extractStructuredSnapshot(): ScreenHelper.ScreenSnapshot =
        ScreenHelper.extractScreenSnapshot(rootInActiveWindow)

    fun findIndexedNodeByTarget(target: String): Int? {
        val trimmed = target.trim().removePrefix("[").removeSuffix("]").trim()
        if (trimmed.isEmpty()) return null
        trimmed.toIntOrNull()?.let { numericIdx ->
            if (indexedNodes.containsKey(numericIdx)) return numericIdx
        }
        val query = trimmed.lowercase()
        var containsMatch: Int? = null
        for ((index, node) in indexedNodes) {
            val label = extractLabel(node).lowercase()
            val shortId = extractShortId(node).lowercase()
            if (label == query || shortId == query) {
                return index
            }
            if (containsMatch == null && query.length >= 2 &&
                (label.contains(query) || shortId.contains(query))
            ) {
                containsMatch = index
            }
        }
        return containsMatch
    }

    fun isSearchField(index: Int): Boolean {
        val node = indexedNodes[index] ?: return false
        val label = extractLabel(node).lowercase()
        val id = extractShortId(node).lowercase()
        return label.contains("search") || label.contains("खोज") || label.contains("सर्च") ||
            label.contains("url") || label.contains("web address") ||
            id.contains("search") || id.contains("query") || id.contains("url_bar")
    }

    fun isSensitiveNodeAt(index: Int): Boolean {
        val node = indexedNodes[index] ?: return false
        return isSensitiveNode(node)
    }

    fun tryClickSubmitSearchOnScreen(): Boolean {
        val root = rootInActiveWindow ?: return false
        val submitNode = findEnabledSubmitOrSendNode(root) ?: findSearchSubmitNode(root) ?: return false
        return clickNodeHierarchy(submitNode) == RESULT_CLICKED
    }

    fun tryClickEnabledSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val sendNode = findEnabledSubmitOrSendNode(root)
            ?: findEditableInputNode(root)?.let { findIconOnlySendButtonRightOf(it) }
            ?: return false
        return clickNodeHierarchy(sendNode) == RESULT_CLICKED
    }

    /**
     * Exact call-button lock helper: locates ONLY the Video Call or Voice Call icon/button
     * on the visible screen and NEVER matches message/input boxes.
     */
    fun findActionCallButton(isVideo: Boolean): Int? {
        if (isCurrentScreenSensitive()) return null
        var bestIdx: Int? = null
        for ((idx, node) in indexedNodes) {
            val match = try {
                if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) false
                else if (node.isEditable || isEditTextClass(node)) false
                else {
                    val label = extractLabel(node).lowercase()
                    val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                    val id = extractShortId(node).lowercase()
                    val combined = "$label $desc $id"
                    if (isVideo) {
                        val hasVideo = combined.contains("video call") ||
                            combined.contains("वीडियो कॉल") ||
                            combined.contains("videocall") ||
                            id.contains("video_call") ||
                            id.contains("menu_video") ||
                            (combined.contains("video") && combined.contains("call"))
                        hasVideo
                    } else {
                        val isVideoWord = combined.contains("video") || combined.contains("वीडियो")
                        val hasVoice = !isVideoWord && (
                            combined.contains("voice call") ||
                                combined.contains("audio call") ||
                                combined.contains("वॉइस कॉल") ||
                                combined.contains("ऑडियो कॉल") ||
                                id.contains("voice_call") ||
                                id.contains("audio_call") ||
                                id.contains("menu_call") ||
                                label == "call" ||
                                label == "कॉल" ||
                                desc == "call" ||
                                desc == "voice call"
                            )
                        hasVoice
                    }
                }
            } catch (_: Exception) {
                false
            }
            if (match) {
                bestIdx = idx
                break
            }
        }
        return bestIdx
    }

    /**
     * Checks whether the current foreground window looks like an active phone/VoIP calling screen.
     */
    fun isInActiveCallScreen(): Boolean {
        val pkg = getForegroundPackage().lowercase()
        if (pkg.contains("incallui") || pkg.contains("telecom") || pkg.contains("server.telecom")) {
            return true
        }
        val root = rootInActiveWindow ?: return false
        var inspected = 0
        var hasCallIndicator = false
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || hasCallIndicator || inspected >= 90) return
            inspected += 1
            val desc = try { node.contentDescription?.toString()?.lowercase().orEmpty() } catch (_: Exception) { "" }
            val text = try { node.text?.toString()?.lowercase().orEmpty() } catch (_: Exception) { "" }
            val combined = "$text $desc"
            if (combined.contains("end call") ||
                combined.contains("hang up") ||
                combined.contains("calling") ||
                combined.contains("ringing") ||
                combined.contains("कॉल काटें") ||
                combined.contains("कॉल बंद") ||
                combined.contains("रिंगिंग") ||
                combined.contains("end_call")
            ) {
                hasCallIndicator = true
                return
            }
            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                walk(child)
            }
        }
        walk(root)
        return hasCallIndicator
    }

    /**
     * Locates the camera shutter/capture button on the active camera app screen and clicks it.
     */
    fun tryClickCameraShutterButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        var inspected = 0

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || inspected >= 200) return
            inspected += 1
            val visible = try { node.isVisibleToUser && node.isEnabled } catch (_: Exception) { false }
            if (visible && !node.isEditable && !isEditTextClass(node)) {
                val desc = try { node.contentDescription?.toString()?.trim()?.lowercase().orEmpty() } catch (_: Exception) { "" }
                val text = try { node.text?.toString()?.trim()?.lowercase().orEmpty() } catch (_: Exception) { "" }
                val id = try { extractShortId(node).lowercase() } catch (_: Exception) { "" }
                val combined = "$text $desc $id"
                val isVideoRecord = combined.contains("video") && !combined.contains("photo")
                if (!isVideoRecord) {
                    var score = 0
                    when {
                        id.contains("shutter_button") || id.contains("camera_shutter") || id == "shutter" -> score = 100
                        desc == "shutter" || desc == "take photo" || desc == "capture" || desc == "take picture" -> score = 95
                        desc.contains("shutter") || desc.contains("take photo") || desc.contains("capture photo") ||
                            desc.contains("फ़ोटो खींच") || desc.contains("फोटो खींच") || desc.contains("फोटो लें") ||
                            desc.contains("फ़ोटो लें") || desc.contains("take picture") -> score = 88
                        id.contains("shutter") || id.contains("capture_btn") || id.contains("photo_btn") -> score = 82
                        text == "capture" || text == "shutter" || text == "take photo" -> score = 75
                    }
                    if (score > 0 && node.isClickable) score += 10
                    if (score > bestScore) {
                        bestScore = score
                        bestNode = node
                    }
                }
            }
            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                walk(child)
            }
        }
        walk(root)
        val target = bestNode ?: return false
        return clickNodeHierarchy(target) == RESULT_CLICKED
    }

    /**
     * Safely reads the latest visible non-editable text messages from the foreground screen.
     * Never types, replies, or reads OTP/password/financial screens.
     */
    fun readLatestVisibleMessages(maxLines: Int = 8): String {
        if (isCurrentScreenSensitive()) return ""
        val root = rootInActiveWindow ?: return ""
        val collected = mutableListOf<Pair<Int, String>>()
        val seen = HashSet<String>()
        var inspected = 0

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || inspected >= 180) return
            inspected += 1
            val visible = try {
                node.isVisibleToUser
            } catch (_: Exception) {
                false
            }
            if (visible && !node.isPassword && !(node.isEditable || isEditTextClass(node)) && !isSensitiveNode(node)) {
                val cls = node.className?.toString().orEmpty()
                val rawText = node.text?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
                if (cls.contains("TextView", ignoreCase = true) && rawText.length in 2..220) {
                    val lower = rawText.lowercase()
                    val isChromeNoise = lower == "type a message" || lower == "message" ||
                        lower == "search" || lower == "online" || lower == "typing..." ||
                        lower == "last seen" || lower == "today" || lower == "yesterday" ||
                        Regex("^\\d{1,2}:\\d{2}\\s*(am|pm)?$", RegexOption.IGNORE_CASE).matches(rawText)
                    if (!isChromeNoise && seen.add(rawText)) {
                        val rect = Rect()
                        node.getBoundsInScreen(rect)
                        collected.add(rect.bottom to rawText)
                    }
                }
            }
            val count = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (i in 0 until count) {
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                }
                walk(child)
            }
        }

        walk(root)
        return collected
            .sortedBy { it.first }
            .takeLast(maxLines.coerceIn(1, 12))
            .joinToString("\n") { it.second }
    }

    fun countClickableIndexedNodes(): Int {
        var count = 0
        for (node in indexedNodes.values) {
            val clickable = try {
                node.isClickable || node.isEditable || isEditTextClass(node)
            } catch (_: Exception) {
                false
            }
            if (clickable) count += 1
        }
        return count
    }

    suspend fun captureScreenJpegFallback(maxWidthPx: Int = 720, quality: Int = 60): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (isCurrentScreenSensitive()) return null
        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            var rawBitmap: Bitmap? = null
                            var scaledBitmap: Bitmap? = null
                            val bytes = try {
                                val buffer = screenshot.hardwareBuffer
                                try {
                                    val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                    if (hw != null) {
                                        rawBitmap = hw.copy(Bitmap.Config.ARGB_8888, false)
                                        hw.recycle()
                                    }
                                } finally {
                                    buffer.close()
                                }
                                val src = rawBitmap ?: return@onSuccess run {
                                    if (cont.isActive) cont.resume(null)
                                }
                                val targetBmp = if (src.width > maxWidthPx && maxWidthPx > 0) {
                                    val ratio = maxWidthPx.toFloat() / src.width.toFloat()
                                    val h = (src.height * ratio).toInt().coerceAtLeast(1)
                                    Bitmap.createScaledBitmap(src, maxWidthPx, h, true).also {
                                        scaledBitmap = it
                                    }
                                } else {
                                    src
                                }
                                ByteArrayOutputStream().use { out ->
                                    targetBmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 85), out)
                                    out.toByteArray()
                                }
                            } catch (_: Throwable) {
                                null
                            } finally {
                                try {
                                    scaledBitmap?.let { if (it !== rawBitmap && !it.isRecycled) it.recycle() }
                                    rawBitmap?.let { if (!it.isRecycled) it.recycle() }
                                } catch (_: Throwable) {
                                    // Ignore bitmap recycle failure.
                                }
                            }
                            if (cont.isActive) cont.resume(bytes)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    fun clickNode(index: Int): Boolean {
        val result = clickNodeSafe(index)
        lastClickStatus = result
        return result == RESULT_CLICKED
    }

    @Volatile
    private var lastClickedNodeBounds: Rect? = null

    fun tapLastClickedNodeBoundsCenter(): Boolean {
        val rect = lastClickedNodeBounds ?: return false
        if (rect.isEmpty || rect.width() < 8 || rect.height() < 8) return false
        return try {
            if (isCurrentScreenSensitive()) return false
            dispatchTapGesture(rect.exactCenterX(), rect.exactCenterY(), durationMs = 60L)
        } catch (_: Exception) {
            false
        }
    }

    fun clickNodeSafe(index: Int): String {
        val node = indexedNodes[index] ?: return RESULT_NOT_FOUND
        return try {
            if (isCurrentScreenSensitive()) {
                lastClickStatus = RESULT_BLOCKED_SENSITIVE
                return RESULT_BLOCKED_SENSITIVE
            }
            if (!node.refresh()) {
                return RESULT_NOT_FOUND
            }
            if (isSensitiveNode(node)) {
                lastClickStatus = RESULT_BLOCKED_SENSITIVE
                return RESULT_BLOCKED_SENSITIVE
            }

            // Record bounds center for post-action 700ms dispatchGesture fallback
            val nodeRect = Rect()
            node.getBoundsInScreen(nodeRect)
            if (!nodeRect.isEmpty && nodeRect.width() >= 8 && nodeRect.height() >= 8) {
                lastClickedNodeBounds = Rect(nodeRect)
            }

            // Walk up parent hierarchy to find the nearest isClickable == true container
            var candidate: AccessibilityNodeInfo? = node
            var nearestClickable: AccessibilityNodeInfo? = null
            var depth = 0
            while (candidate != null && depth <= 6) {
                if (isSensitiveNode(candidate)) {
                    lastClickStatus = RESULT_BLOCKED_SENSITIVE
                    return RESULT_BLOCKED_SENSITIVE
                }
                if (candidate.isClickable) {
                    if (nearestClickable == null) {
                        nearestClickable = candidate
                        val cRect = Rect()
                        candidate.getBoundsInScreen(cRect)
                        if (!cRect.isEmpty && cRect.width() >= 8 && cRect.height() >= 8) {
                            lastClickedNodeBounds = Rect(cRect)
                        }
                    }
                    val ok = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (ok) {
                        lastClickStatus = RESULT_CLICKED
                        return RESULT_CLICKED
                    }
                }
                candidate = candidate.parent
                depth += 1
            }

            val fallbackOk = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (fallbackOk) {
                lastClickStatus = RESULT_CLICKED
                return RESULT_CLICKED
            }
            // Real touch gesture tap fallback at center (x, y) bounds for custom/WebView/Meesho/WhatsApp cards
            val gestureOk = tapNodeBoundsCenter(nearestClickable ?: node)
            val status = if (gestureOk) RESULT_CLICKED else RESULT_FAILED
            lastClickStatus = status
            status
        } catch (_: Exception) {
            lastClickStatus = RESULT_FAILED
            RESULT_FAILED
        }
    }

    fun typeText(index: Int, text: String, submit: Boolean = false): Boolean {
        if (isCurrentScreenSensitive()) return false
        val node = indexedNodes[index] ?: return false
        if (isSensitiveNode(node)) return false
        return setTextOnNode(node, text, submit)
    }

    /**
     * Universal input commit flow for modern web apps & native apps:
     * 1) Focus node (ACTION_CLICK + ACTION_FOCUS)
     * 2) Set text via ACTION_SET_TEXT
     * 3) Wait 150ms, then append a trailing space via second ACTION_SET_TEXT (or clipboard paste fallback)
     *    so React/Angular/web editors trigger input events and enable their submit/Send button.
     * 4) Optionally click an enabled submit/Send button, falling back to ACTION_IME_ENTER (API 30+).
     */
    suspend fun typeTextUniversal(index: Int, text: String, submit: Boolean = false): Boolean {
        if (isCurrentScreenSensitive()) return false
        val node = indexedNodes[index] ?: return false
        if (isSensitiveNode(node)) return false
        val sanitizedText = sanitizeOutgoingTextForCurrentApp(text)
        val typed = try {
            if (!node.refresh()) return false
            if (node.isPassword || isSensitiveNode(node)) return false
            if (!node.isEditable && !isEditTextClass(node)) return false

            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

            val initialArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, sanitizedText)
            }
            val firstOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, initialArgs)
            if (!firstOk) {
                copyToClipboard(sanitizedText, "DAKSH_INPUT")
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } else {
                delay(WEB_INPUT_SETTLE_MS)
                if (node.refresh() && !isCurrentScreenSensitive()) {
                    val withSpace = if (sanitizedText.endsWith(" ")) sanitizedText else "$sanitizedText "
                    val spaceArgs = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, withSpace)
                    }
                    val secondOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, spaceArgs)
                    if (!secondOk) {
                        copyToClipboard(" ", "DAKSH_SPACE")
                        node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }
                }
                true
            }
        } catch (_: Exception) {
            false
        }

        if (typed && submit) {
            delay(SUBMIT_ENABLE_WAIT_MS)
            val clickedSend = tryClickEnabledSendButton()
            if (!clickedSend && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    if (node.refresh()) {
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                } catch (_: Exception) {
                    // Ignore IME enter failure.
                }
            }
        }
        return typed
    }

    private fun setTextOnNode(node: AccessibilityNodeInfo, text: String, submit: Boolean): Boolean {
        return try {
            if (isCurrentScreenSensitive()) return false
            if (!node.refresh()) return false
            if (node.isPassword || isSensitiveNode(node)) return false
            if (!node.isEditable && !isEditTextClass(node)) return false

            val sanitizedText = sanitizeOutgoingTextForCurrentApp(text)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, sanitizedText)
            }
            val typed = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (typed) {
                mainHandler.postDelayed(
                    {
                        try {
                            if (node.refresh() && !isCurrentScreenSensitive()) {
                                val withSpace = if (sanitizedText.endsWith(" ")) sanitizedText else "$sanitizedText "
                                val spaceArgs = Bundle().apply {
                                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, withSpace)
                                }
                                val spaceOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, spaceArgs)
                                if (!spaceOk) {
                                    copyToClipboard(" ", "DAKSH_SPACE")
                                    node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                                }
                                if (submit) {
                                    mainHandler.postDelayed(
                                        {
                                            val clicked = tryClickEnabledSendButton()
                                            if (!clicked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                                try {
                                                    if (node.refresh()) {
                                                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                                                    }
                                                } catch (_: Exception) {
                                                    // Ignore IME enter failure.
                                                }
                                            }
                                        },
                                        SUBMIT_ENABLE_WAIT_MS,
                                    )
                                }
                            }
                        } catch (_: Exception) {
                            // Ignore trailing space / submit error.
                        }
                    },
                    WEB_INPUT_SETTLE_MS,
                )
            }
            typed
        } catch (_: Exception) {
            false
        }
    }

    fun getForegroundPackage(): String =
        rootInActiveWindow?.packageName?.toString()?.trim().orEmpty()

    fun copyToClipboard(text: String, label: String = "DAKSH"): Boolean {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return false
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            val clip = ClipData.newPlainText(label, cleaned)
            cm.setPrimaryClip(clip)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun readFromClipboard(): String? {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun getNodeTextAt(index: Int): String? {
        val node = indexedNodes[index] ?: return null
        return try {
            if (!node.refresh()) return null
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun findBestEditableNodeIndex(): Int? {
        indexedNodes.entries.firstOrNull { (_, node) ->
            try {
                node.refresh() && node.isVisibleToUser && (node.isEditable || isEditTextClass(node))
            } catch (_: Exception) {
                false
            }
        }?.let { return it.key }
        return null
    }

    fun pasteClipboardIntoNode(index: Int, fallbackText: String = ""): Boolean {
        val node = indexedNodes[index] ?: return false
        return try {
            if (!node.refresh()) return false
            if (!node.isEditable && !isEditTextClass(node)) return false
            if (node.isPassword) return false

            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (pasted) return true

            val textToSet = readFromClipboard()?.takeIf { it.isNotBlank() } ?: fallbackText.trim()
            if (textToSet.isEmpty()) return false
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToSet)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) {
            false
        }
    }

    fun getLatestAssistantTextOnScreen(): String? {
        val root = rootInActiveWindow ?: return null
        var bestText = ""
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val visible = try {
                node.isVisibleToUser
            } catch (_: Exception) {
                false
            }
            if (visible && !node.isEditable && !isEditTextClass(node)) {
                val txt = node.text?.toString()?.trim().orEmpty()
                if (txt.length > bestText.length && txt.length >= 20) {
                    bestText = txt
                }
            }
            val count = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (i in 0 until count) {
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                }
                walk(child)
            }
        }
        walk(root)
        return bestText.takeIf { it.isNotBlank() }
    }

    fun isWhatsAppOpen(): Boolean =
        getForegroundPackage().lowercase().contains("whatsapp")

    fun typeInWhatsAppChatBox(message: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (!isWhatsAppOpen()) return false
        val editNodes = collectVisibleEditableNodes(root)
        if (editNodes.isEmpty()) return false

        // Prefer WhatsApp chat message entry box over search box
        val preferred = editNodes.firstOrNull { node ->
            val id = extractShortId(node).lowercase()
            val label = extractLabel(node).lowercase()
            id.contains("entry") || label.contains("message") || label.contains("मैसेज")
        } ?: editNodes.last()

        return setTextOnNode(preferred, message, submit = false)
    }

    fun searchInCurrentApp(query: String, onComplete: (Boolean) -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            onComplete(false)
            return
        }
        val fgPkg = root.packageName?.toString()?.lowercase().orEmpty()
        val safeQuery = if (fgPkg.contains("youtube")) {
            QueryCleaner.cleanYouTubeQuery(query).ifBlank { QueryCleaner.clean(query) }
        } else {
            QueryCleaner.clean(query)
        }.trim()
        if (safeQuery.isBlank()) {
            onComplete(false)
            return
        }
        val existingEdit = findBestSearchEditNode(root)
        if (existingEdit != null) {
            performSearchSetTextAndSubmit(existingEdit, safeQuery, onComplete)
            return
        }

        val searchTrigger = findSearchTriggerNode(root)
        if (searchTrigger == null) {
            onComplete(false)
            return
        }
        val clicked = clickNodeHierarchy(searchTrigger) == RESULT_CLICKED
        if (!clicked) {
            onComplete(false)
            return
        }

        pollForSearchEditAndSubmit(
            safeQuery = safeQuery,
            attempt = 0,
            maxAttempts = 5,
            onComplete = onComplete,
        )
    }

    private fun pollForSearchEditAndSubmit(
        safeQuery: String,
        attempt: Int,
        maxAttempts: Int,
        onComplete: (Boolean) -> Unit,
    ) {
        val delayMs = if (attempt == 0) 550L else 420L
        mainHandler.postDelayed(
            {
                val updatedRoot = rootInActiveWindow
                val openedEdit = if (updatedRoot != null) findBestSearchEditNode(updatedRoot) else null
                if (openedEdit != null) {
                    performSearchSetTextAndSubmit(openedEdit, safeQuery, onComplete)
                } else if (attempt + 1 < maxAttempts) {
                    pollForSearchEditAndSubmit(safeQuery, attempt + 1, maxAttempts, onComplete)
                } else {
                    onComplete(false)
                }
            },
            delayMs,
        )
    }

    private fun performSearchSetTextAndSubmit(
        editNode: AccessibilityNodeInfo,
        safeQuery: String,
        onComplete: (Boolean) -> Unit,
    ) {
        val ok = try {
            if (isCurrentScreenSensitive()) {
                false
            } else if (!editNode.refresh() || editNode.isPassword || isSensitiveNode(editNode)) {
                false
            } else {
                editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, safeQuery)
                }
                editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            onComplete(false)
            return
        }

        mainHandler.postDelayed(
            {
                val liveRoot = rootInActiveWindow
                val liveEdit = if (liveRoot != null) findBestSearchEditNode(liveRoot) else null
                var submitted = tryClickSubmitSearchOnScreen()
                if (!submitted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        val targetEdit = liveEdit ?: editNode
                        if (targetEdit.refresh()) {
                            targetEdit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                            submitted = targetEdit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        }
                    } catch (_: Exception) {
                        // Ignore IME enter failure.
                    }
                }
                mainHandler.postDelayed(
                    {
                        tryClickTopSearchSuggestionIfStillSearching(safeQuery)
                    },
                    620L,
                )
            },
            260L,
        )
        onComplete(true)
    }

    private fun tryClickTopSearchSuggestionIfStillSearching(query: String) {
        val root = rootInActiveWindow ?: return
        if (isCurrentScreenSensitive()) return
        val activeEdit = findBestSearchEditNode(root) ?: return
        val editText = extractEditableText(activeEdit).trim()
        if (!editText.equals(query, ignoreCase = true) && !editText.contains(query, ignoreCase = true)) {
            return
        }
        val editRect = Rect()
        try {
            activeEdit.getBoundsInScreen(editRect)
        } catch (_: Exception) {
            return
        }
        // Only tap autocomplete suggestion if results/prices aren't loaded yet
        val hasPriceCards = findNodeByPredicate(root) { node ->
            val t = node.text?.toString().orEmpty()
            t.contains("₹") || t.contains("views", ignoreCase = true)
        } != null
        if (hasPriceCards) return

        val queryTokens = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        if (queryTokens.isEmpty()) return
        val firstToken = queryTokens.first()
        val clickable = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleClickableNodes(root, clickable)
        val suggestion = clickable.firstOrNull { node ->
            if (isSensitiveNode(node)) return@firstOrNull false
            val rect = Rect()
            val gotBounds = try { node.getBoundsInScreen(rect); true } catch (_: Exception) { false }
            if (!gotBounds || rect.top <= editRect.bottom) return@firstOrNull false
            val label = extractLabel(node).lowercase()
            if (label.length < 2 || label.length > 70) return@firstOrNull false
            val isControl = label.contains("clear") || label.contains("voice") || label.contains("camera") ||
                label.contains("scan") || label.contains("back") || label.contains("trending") ||
                label.contains("popular")
            !isControl && (label.contains(query.lowercase()) || label.contains(firstToken))
        } ?: return
        clickNodeHierarchy(suggestion)
    }

    fun clickFirstContentItem(): String = clickContentItemAtIndex(ordinal = 1)

    fun clickContentItemAtIndex(ordinal: Int = 1): String {
        val targetOrdinal = ordinal.coerceAtLeast(1)
        val pkg = getForegroundPackage().lowercase()
        if (pkg.contains("youtube")) {
            return clickYouTubeVideoResultAtIndex(videoQuery = "", ordinal = targetOrdinal)
        }
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        val boundsOut = Rect()
        val displayHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val topChromeCutoff = (displayHeight * 0.19f).toInt()

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleClickableNodes(root, candidates)

        val validCards = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        for (node in candidates) {
            if (isSensitiveNode(node)) continue
            val label = extractLabel(node).lowercase()
            val shortId = extractShortId(node).lowercase()
            if (CHROME_SKIP_TOKENS.any { label.contains(it) || shortId.contains(it) }) {
                continue
            }
            val rect = try {
                node.getBoundsInScreen(boundsOut)
                Rect(boundsOut)
            } catch (_: Exception) {
                continue
            }
            // Skip tiny utility icons or top toolbar buttons
            if (rect.top < topChromeCutoff && rect.height() < (displayHeight * 0.12f)) {
                continue
            }
            if (rect.width() < 120 || rect.height() < 60) {
                continue
            }
            if (validCards.none { isSameVisualRow(it.second, rect, displayHeight) }) {
                validCards.add(node to rect)
            }
        }
        val sorted = validCards.sortedBy { it.second.top }
        val startIdx = targetOrdinal - 1
        if (startIdx !in sorted.indices) return RESULT_NOT_FOUND
        for (i in startIdx until sorted.size) {
            val res = clickNodeHierarchy(sorted[i].first)
            if (res == RESULT_CLICKED || res == RESULT_BLOCKED_SENSITIVE) {
                return res
            }
        }
        return RESULT_NOT_FOUND
    }

    fun clickYouTubeChannelOrFirstVideo(
        channelQuery: String,
        preferChannelLatest: Boolean,
        resultOrdinal: Int = 1,
    ): String {
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("youtube")) {
            return RESULT_NOT_FOUND
        }

        val displayHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        if (preferChannelLatest) {
            // If we are inside a channel page, switch to the "Videos" tab first if it isn't selected
            val videosTabRes = clickYouTubeVideosTabIfPresent(root, displayHeight)
            if (videosTabRes == RESULT_TAB_CLICKED) {
                return RESULT_TAB_CLICKED
            }

            // If we are on search results, try clicking the matching Channel row first
            val cleanTokens = channelQuery.lowercase()
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
            if (cleanTokens.isNotEmpty()) {
                val allClickable = mutableListOf<AccessibilityNodeInfo>()
                collectVisibleClickableNodes(root, allClickable)
                val boundsOut = Rect()
                val topCutoff = (displayHeight * 0.14f).toInt()
                val bottomCutoff = (displayHeight * 0.85f).toInt()
                for (node in allClickable) {
                    if (isSensitiveNode(node)) continue
                    val label = buildNodeCombinedText(node).lowercase()
                    if (label.isBlank()) continue
                    if (CHROME_SKIP_TOKENS.any { label.startsWith(it) }) continue
                    val rect = try {
                        node.getBoundsInScreen(boundsOut)
                        Rect(boundsOut)
                    } catch (_: Exception) {
                        continue
                    }
                    if (rect.top < topCutoff || rect.bottom > bottomCutoff) continue
                    if (rect.height() < (displayHeight * 0.06f)) continue

                    val isChannelRow = label.contains("@") ||
                        label.contains("subscribers") ||
                        label.contains("सब्सक्राइबर") ||
                        label.contains("channel")
                    val matchesName = cleanTokens.any { token -> label.contains(token) }
                    if (isChannelRow && matchesName && !label.contains("subscribed") && label != "subscribe") {
                        val res = clickNodeHierarchy(node)
                        if (res == RESULT_CLICKED) {
                            return RESULT_CHANNEL_OPENED
                        }
                    }
                }
            }
        }

        return clickYouTubeVideoResultAtIndex(videoQuery = channelQuery, ordinal = resultOrdinal)
    }

    private fun clickYouTubeVideosTabIfPresent(
        root: AccessibilityNodeInfo,
        displayHeight: Int,
    ): String {
        val allClickable = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleClickableNodes(root, allClickable)
        val boundsOut = Rect()
        val minTop = (displayHeight * 0.12f).toInt()
        val maxBottom = (displayHeight * 0.55f).toInt()
        for (node in allClickable) {
            val label = extractLabel(node).trim().lowercase()
            if (label == "videos" || label == "वीडियो") {
                val rect = try {
                    node.getBoundsInScreen(boundsOut)
                    Rect(boundsOut)
                } catch (_: Exception) {
                    continue
                }
                if (rect.top in minTop..maxBottom) {
                    if (node.isSelected) {
                        return RESULT_NOT_FOUND
                    }
                    if (clickNodeHierarchy(node) == RESULT_CLICKED) {
                        return RESULT_TAB_CLICKED
                    }
                }
            }
        }
        return RESULT_NOT_FOUND
    }

    private fun buildNodeCombinedText(node: AccessibilityNodeInfo): String {
        val fragments = LinkedHashSet<String>()
        collectSubtreeLabels(node, depth = 0, maxDepth = 4, out = fragments)
        return fragments.joinToString(" ")
    }

    private fun collectSubtreeLabels(
        node: AccessibilityNodeInfo?,
        depth: Int,
        maxDepth: Int,
        out: MutableSet<String>,
    ) {
        if (node == null || depth > maxDepth || out.size >= 24) return
        val t = extractLabel(node).trim()
        if (t.isNotBlank()) out.add(t)
        val count = try {
            node.childCount.coerceAtMost(10)
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            if (out.size >= 24) return
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            collectSubtreeLabels(child, depth + 1, maxDepth, out)
        }
    }

    private fun isInsideYouTubeShortsOrAdContainer(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth <= 4) {
            val id = extractShortId(cur).lowercase()
            val lbl = extractLabel(cur).lowercase()
            if (YOUTUBE_SHORTS_ID_TOKENS.any { id.contains(it) || lbl.contains(it) } ||
                id.contains("ad_badge") ||
                id.contains("promoted") ||
                id.contains("sponsored") ||
                YOUTUBE_SHORTS_TEXT_REGEX.containsMatchIn(lbl)
            ) {
                return true
            }
            cur = try {
                cur.parent
            } catch (_: Exception) {
                null
            }
            depth += 1
        }
        return false
    }

    private fun isSameVisualRow(a: Rect, b: Rect, displayHeight: Int): Boolean {
        val centerDiff = kotlin.math.abs(a.centerY() - b.centerY())
        if (centerDiff <= (displayHeight * 0.08f).toInt()) return true
        val intersectTop = maxOf(a.top, b.top)
        val intersectBottom = minOf(a.bottom, b.bottom)
        val overlapH = (intersectBottom - intersectTop).coerceAtLeast(0)
        val minH = minOf(a.height(), b.height()).coerceAtLeast(1)
        return overlapH.toFloat() / minH.toFloat() >= 0.55f
    }

    fun clickFirstYouTubeVideoResult(videoQuery: String = ""): String =
        clickYouTubeVideoResultAtIndex(videoQuery = videoQuery, ordinal = 1)

    fun clickYouTubeVideoResultAtIndex(videoQuery: String = "", ordinal: Int = 1): String {
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("youtube")) {
            return RESULT_NOT_FOUND
        }

        val targetOrdinal = ordinal.coerceAtLeast(1)
        val displayWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val displayHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        // Skip top search bar + filter chip strip ("All / Shorts / Videos / Unwatched")
        val topCutoff = (displayHeight * 0.16f).toInt()
        val bottomCutoff = (displayHeight * 0.90f).toInt()
        val minCardWidth = (displayWidth * 0.40f).toInt()
        val minCardHeight = (displayHeight * 0.07f).toInt()
        val boundsOut = Rect()

        val queryTokens = videoQuery.lowercase()
            .split(Regex("[\\s,._-]+"))
            .filter { it.length >= 3 }

        val allClickable = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleClickableNodes(root, allClickable)

        val candidates = allClickable.mapNotNull { node ->
            if (isSensitiveNode(node)) return@mapNotNull null
            val rawLabel = buildNodeCombinedText(node).ifBlank { extractLabel(node) }
            val label = rawLabel.trim().lowercase()
            val shortId = extractShortId(node).lowercase()
            if (label in YOUTUBE_SKIP_EXACT || shortId in YOUTUBE_SKIP_EXACT) {
                return@mapNotNull null
            }
            if (YOUTUBE_SKIP_SUBSTRINGS.any { token -> label.contains(token) || shortId.contains(token) }) {
                return@mapNotNull null
            }
            if (YOUTUBE_SHORTS_ID_TOKENS.any { token -> shortId.contains(token) } ||
                YOUTUBE_SHORTS_TEXT_REGEX.containsMatchIn(label) ||
                isInsideYouTubeShortsOrAdContainer(node)
            ) {
                return@mapNotNull null
            }
            if (YOUTUBE_AD_REGEX.containsMatchIn(label)) {
                return@mapNotNull null
            }
            val rect = try {
                node.getBoundsInScreen(boundsOut)
                Rect(boundsOut)
            } catch (_: Exception) {
                return@mapNotNull null
            }
            if (rect.top < topCutoff || rect.bottom > bottomCutoff) return@mapNotNull null
            if (rect.width() < minCardWidth || rect.height() < minCardHeight) return@mapNotNull null
            // Skip vertical portrait Shorts tiles inside carousels
            if (rect.width() < (displayWidth * 0.48f).toInt() && rect.height() > (rect.width() * 1.15f).toInt()) {
                return@mapNotNull null
            }
            // Skip standalone channel rows unless no video metadata exists and it's large
            val looksLikeChannelOnly = (label.contains("subscribers") || label.contains("सब्सक्राइबर")) &&
                !YOUTUBE_VIDEO_DURATION_REGEX.containsMatchIn(label) &&
                !label.contains("views") && !label.contains("बार देखा गया")
            if (looksLikeChannelOnly) {
                return@mapNotNull null
            }

            val tokenHits = queryTokens.count { label.contains(it) }
            val looksLikeVideo = YOUTUBE_VIDEO_HINT_TOKENS.any { label.contains(it) } ||
                YOUTUBE_VIDEO_DURATION_REGEX.containsMatchIn(label) ||
                shortId.contains("video") ||
                shortId.contains("thumbnail") ||
                shortId.contains("title")
            if (!looksLikeVideo && label.isBlank()) {
                return@mapNotNull null
            }
            val score = (tokenHits * 25) +
                (if (looksLikeVideo) 45 else 0) +
                (if (rect.width() >= (displayWidth * 0.65f).toInt()) 20 else 0) +
                (if (label.length >= 16) 10 else 0)
            Triple(node, rect, score)
        }

        // Deduplicate multiple clickable sub-nodes inside the SAME video card (thumbnail + outer row)
        val dedupedCards = mutableListOf<Triple<AccessibilityNodeInfo, Rect, Int>>()
        for (candidate in candidates.sortedByDescending { it.third }) {
            val dupIdx = dedupedCards.indexOfFirst { existing ->
                isSameVisualRow(existing.second, candidate.second, displayHeight)
            }
            if (dupIdx < 0) {
                dedupedCards.add(candidate)
            } else {
                val existing = dedupedCards[dupIdx]
                val candArea = candidate.second.width().toLong() * candidate.second.height().toLong()
                val existArea = existing.second.width().toLong() * existing.second.height().toLong()
                if (candidate.third > existing.third ||
                    (candidate.third == existing.third && candArea > existArea)
                ) {
                    dedupedCards[dupIdx] = candidate
                }
            }
        }

        // Sort distinct regular video cards strictly top-to-bottom so 1st, 2nd, 3rd match visual order
        val orderedCards = dedupedCards
            .filter { it.third > 0 }
            .ifEmpty { dedupedCards }
            .sortedBy { it.second.top }

        if (orderedCards.size < targetOrdinal) {
            return RESULT_NOT_FOUND
        }

        val targetCard = orderedCards[targetOrdinal - 1]
        val res = clickNodeHierarchy(targetCard.first)
        if (res == RESULT_CLICKED || res == RESULT_BLOCKED_SENSITIVE) {
            return res
        }
        return RESULT_NOT_FOUND
    }

    fun isYouTubePlayerOpen(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (!pkg.contains("youtube")) return false
        val displayHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        return hasYouTubePlayerNode(root, depth = 0, displayHeight = displayHeight)
    }

    private fun hasYouTubePlayerNode(
        node: AccessibilityNodeInfo?,
        depth: Int,
        displayHeight: Int,
    ): Boolean {
        if (node == null || depth > 14) return false
        val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
        if (visible) {
            val id = extractShortId(node).lowercase()
            val label = extractLabel(node).lowercase()
            val rect = Rect()
            val hasBounds = try {
                node.getBoundsInScreen(rect)
                !rect.isEmpty
            } catch (_: Exception) {
                false
            }
            val isUpperWatchSlot = hasBounds &&
                rect.top < (displayHeight * 0.28f).toInt() &&
                rect.height() >= (displayHeight * 0.16f).toInt()
            val isExplicitWatchPlayer = (id.contains("watch_player") || id.contains("player_fragment")) && isUpperWatchSlot
            val isPlayerControl = label.contains("pause video") ||
                label.contains("play video") ||
                label.contains("enter fullscreen") ||
                label.contains("exit fullscreen") ||
                label.contains("वीडियो रोकें") ||
                label.contains("वीडियो चलाएं") ||
                label.contains("फ़ुलस्क्रीन") ||
                id.contains("time_bar")
            if (isExplicitWatchPlayer || (isPlayerControl && hasBounds && rect.top < (displayHeight * 0.45f).toInt())) {
                return true
            }
            val matchesWeakMarker = id.contains("player_view") ||
                id.contains("player_control") ||
                id.contains("player_overlays")
            if (matchesWeakMarker && isUpperWatchSlot && !hasScrollableFeedAncestor(node)) {
                return true
            }
        }
        val count = try { node.childCount } catch (_: Exception) { 0 }
        for (i in 0 until count) {
            val child = try { node.getChild(i) } catch (_: Exception) { null }
            if (hasYouTubePlayerNode(child, depth + 1, displayHeight)) return true
        }
        return false
    }

    private fun hasScrollableFeedAncestor(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = try { node.parent } catch (_: Exception) { null }
        var steps = 0
        while (cur != null && steps < 6) {
            val cls = cur.className?.toString().orEmpty()
            if (cls.contains("RecyclerView", ignoreCase = true) || cls.contains("ListView", ignoreCase = true)) {
                return true
            }
            cur = try { cur.parent } catch (_: Exception) { null }
            steps += 1
        }
        return false
    }

    fun clickTargetByTextOrDescription(rawTarget: String): String {
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        if (isCurrentScreenSensitive()) return RESULT_BLOCKED_SENSITIVE
        val needle = rawTarget.trim().lowercase()
        if (needle.isEmpty()) return RESULT_NOT_FOUND
        val needleTokens = needle.split(Regex("\\s+")).filter { it.length >= 2 }

        var exactMatch: AccessibilityNodeInfo? = null
        var partialMatch: AccessibilityNodeInfo? = null
        var inspected = 0

        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || exactMatch != null || inspected >= 240) return
            inspected += 1
            val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
            if (visible && !isSensitiveNode(node)) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                if (text == needle || desc == needle) {
                    exactMatch = node
                    return
                }
                if (partialMatch == null) {
                    val combined = "$text $desc".trim()
                    if (combined.isNotEmpty() && (
                        combined.contains(needle) ||
                            (needleTokens.isNotEmpty() && needleTokens.all { combined.contains(it) })
                        )
                    ) {
                        partialMatch = node
                    }
                }
            }
            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                visit(child)
                if (exactMatch != null) return
            }
        }
        visit(root)
        val chosen = exactMatch ?: partialMatch ?: return RESULT_NOT_FOUND
        val status = clickNodeHierarchy(chosen)
        lastClickStatus = status
        return status
    }

    fun hasExactVisibleLabel(vararg exactLabels: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targets = exactLabels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (targets.isEmpty()) return false
        var found = false
        var inspected = 0
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || found || inspected >= 240) return
            inspected += 1
            val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
            if (visible && !isSensitiveNode(node) && !node.isEditable && !isEditTextClass(node)) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                if (text in targets || desc in targets) {
                    found = true
                    return
                }
            }
            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                visit(child)
                if (found) return
            }
        }
        visit(root)
        return found
    }

    fun clickExactButtonLabel(vararg exactLabels: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (isCurrentScreenSensitive()) return false
        val targets = exactLabels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (targets.isEmpty()) return false
        var matched: AccessibilityNodeInfo? = null
        var inspected = 0
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || matched != null || inspected >= 240) return
            inspected += 1
            val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
            if (visible && !isSensitiveNode(node) && !node.isEditable && !isEditTextClass(node)) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                if ((text in targets || desc in targets) && hasClickableAncestor(node)) {
                    matched = node
                    return
                }
            }
            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                visit(child)
                if (matched != null) return
            }
        }
        visit(root)
        val node = matched ?: return false
        val status = clickNodeHierarchy(node)
        lastClickStatus = status
        return status == RESULT_CLICKED
    }

    fun hasNonEmptyEditableInput(): Boolean {
        val root = rootInActiveWindow ?: return false
        val input = findEditableInputNode(root) ?: return false
        val current = extractEditableText(input).trim()
        if (current.isEmpty()) return false
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            input.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        if (hint.isNotEmpty() && current.equals(hint, ignoreCase = true)) return false
        val lower = current.lowercase()
        val placeholders = setOf(
            "message", "message...", "type a message", "write a message",
            "send a message", "add a comment...", "add a comment", "search",
            "मैसेज", "कमेंट जोड़ें", "कमेंट लिखें", "सर्च",
        )
        return lower !in placeholders
    }

    private fun sanitizeOutgoingTextForCurrentApp(raw: String): String {
        val trimmed = raw.trim()
        val pkg = getForegroundPackage().lowercase()
        val isSocialApp = pkg == "com.whatsapp" ||
            pkg == "com.whatsapp.w4b" ||
            pkg == "com.instagram.android" ||
            pkg == "org.telegram.messenger" ||
            pkg == "org.telegram.messenger.web" ||
            pkg == "com.facebook.orca" ||
            pkg == "com.facebook.katana" ||
            pkg == "com.google.android.youtube"
        val looksLikeJsonEnvelope = trimmed.startsWith("{") && trimmed.endsWith("}") &&
            (trimmed.contains("\"reply\"") || trimmed.contains("\"message\"") || trimmed.contains("\"text\""))
        return if (isSocialApp || looksLikeJsonEnvelope) {
            NotificationReplyHelper.cleanOutgoingReply(raw).ifBlank { raw }
        } else {
            raw
        }
    }

    private fun clickTargetByIdContains(idNeedle: String): String {
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        if (isCurrentScreenSensitive()) return RESULT_BLOCKED_SENSITIVE
        val needle = idNeedle.trim().lowercase()
        if (needle.isEmpty()) return RESULT_NOT_FOUND
        var hit: AccessibilityNodeInfo? = null
        var inspected = 0
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || hit != null || inspected >= 260) return
            inspected += 1
            val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
            if (visible && !isSensitiveNode(node)) {
                val id = extractShortId(node).lowercase()
                if (id.contains(needle) && !id.contains("count")) {
                    hit = node
                    return
                }
            }
            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                visit(try { node.getChild(i) } catch (_: Exception) { null })
                if (hit != null) return
            }
        }
        visit(root)
        val chosen = hit ?: return RESULT_NOT_FOUND
        val status = clickNodeHierarchy(chosen)
        lastClickStatus = status
        return status
    }

    fun commentOnYouTubeVideo(commentText: String, onComplete: (String) -> Unit) {
        val title = UserPrefs.getUserTitle(this)
        val cleanComment = NotificationReplyHelper.cleanOutgoingReply(commentText).ifBlank { commentText.trim() }
        mainHandler.post {
            try {
                if (isCurrentScreenSensitive()) {
                    onComplete("$title, सुरक्षा के लिए यह स्क्रीन ऑटोमेट नहीं की जा सकती।")
                    return@post
                }
                if (!isYouTubePlayerOpen()) {
                    clickContentItemAtIndex(1)
                }
                mainHandler.postDelayed(
                    {
                        val openedComments = clickTargetByTextOrDescription("Comments") == RESULT_CLICKED ||
                            clickTargetByTextOrDescription("कमेंट") == RESULT_CLICKED ||
                            clickTargetByTextOrDescription("comment") == RESULT_CLICKED ||
                            clickTargetByIdContains("comment_button") == RESULT_CLICKED ||
                            clickTargetByIdContains("comments_entry") == RESULT_CLICKED
                        if (!openedComments) {
                            onComplete("$title, YouTube पर कमेंट सेक्शन नहीं मिला — कृपया कमेंट पर टैप करें।")
                            return@postDelayed
                        }
                        mainHandler.postDelayed(
                            {
                                val alreadyEditable = findEditableInputNode(rootInActiveWindow)
                                val focusedInput = alreadyEditable != null ||
                                    clickTargetByTextOrDescription("Add a comment...") == RESULT_CLICKED ||
                                    clickTargetByTextOrDescription("Add a comment") == RESULT_CLICKED ||
                                    clickTargetByTextOrDescription("कमेंट जोड़ें") == RESULT_CLICKED ||
                                    clickTargetByTextOrDescription("कमेंट लिखें") == RESULT_CLICKED
                                if (!focusedInput) {
                                    onComplete("$title, कमेंट बॉक्स खुला नहीं — कृपया 'Add a comment' पर टैप करें।")
                                    return@postDelayed
                                }
                                mainHandler.postDelayed(
                                    {
                                        val inputNode = findEditableInputNode(rootInActiveWindow)
                                        if (inputNode == null || !setTextOnNode(inputNode, cleanComment, submit = false)) {
                                            onComplete("$title, कमेंट बॉक्स में टेक्स्ट लिख नहीं सका।")
                                            return@postDelayed
                                        }
                                        mainHandler.postDelayed(
                                            {
                                                val liveRoot = rootInActiveWindow
                                                val liveInput = findEditableInputNode(liveRoot)
                                                val iconSend = liveInput?.let { findIconOnlySendButtonRightOf(it) }
                                                val sent = (iconSend != null && clickNodeHierarchy(iconSend) == RESULT_CLICKED) ||
                                                    clickTargetByTextOrDescription("Send") == RESULT_CLICKED ||
                                                    clickTargetByTextOrDescription("भेजें") == RESULT_CLICKED ||
                                                    clickTargetByTextOrDescription("Post") == RESULT_CLICKED ||
                                                    tryClickEnabledSendButton()
                                                if (sent) {
                                                    onComplete("$title, वीडियो पर आपका कमेंट पोस्ट कर दिया है।")
                                                } else {
                                                    onComplete("$title, कमेंट लिख दिया है — कृपया Send बटन दबा दीजिए।")
                                                }
                                            },
                                            600L,
                                        )
                                    },
                                    550L,
                                )
                            },
                            700L,
                        )
                    },
                    800L,
                )
            } catch (_: Exception) {
                onComplete("$title, कमेंट करते समय दिक्कत आई।")
            }
        }
    }

    private fun findEditableInputNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && (node.isEditable || isEditTextClass(node)) && !isSensitiveNode(node)) {
            return node
        }
        val count = try { node.childCount } catch (_: Exception) { 0 }
        for (i in 0 until count) {
            val child = try { node.getChild(i) } catch (_: Exception) { null }
            val hit = findEditableInputNode(child)
            if (hit != null) return hit
        }
        return null
    }

    /**
     * Inserts sanitized plain-text reply into the currently visible chat EditText and clicks the
     * enabled Send button (including icon-only Send icons to the right of EditText).
     */
    fun typeAndSendInFocusedChatBox(rawReply: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (isCurrentScreenSensitive()) return false
        val cleaned = NotificationReplyHelper.cleanOutgoingReply(rawReply)
        if (cleaned.isEmpty()) return false
        val inputNode = findEditableInputNode(root) ?: return false
        return setTextOnNode(inputNode, cleaned, submit = true)
    }

    /**
     * Checks whether the currently visible chat EditText cleared after clicking Send,
     * working across WhatsApp, Instagram, Telegram, Messenger, and SMS apps.
     */
    fun isChatInputCleared(previousText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val inputNode = findEditableInputNode(root) ?: return false
        val currentText = extractEditableText(inputNode).trim()
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            inputNode.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val prevTrim = previousText.trim()
        val lowerCurrent = currentText.lowercase()
        val isPlaceholder = lowerCurrent == "message" ||
            lowerCurrent == "message..." ||
            lowerCurrent == "type a message" ||
            lowerCurrent == "write a message" ||
            lowerCurrent == "send a message" ||
            lowerCurrent == "मैसेज"
        return currentText.isEmpty() ||
            (hintText.isNotEmpty() && currentText.equals(hintText, ignoreCase = true)) ||
            isPlaceholder ||
            (prevTrim.isNotEmpty() && !currentText.equals(prevTrim, ignoreCase = true) && currentText.length < prevTrim.length / 2)
    }

    /**
     * Scans visible non-editable text nodes inside an open chat screen (Instagram/WhatsApp/Telegram)
     * and returns the latest incoming message bubble text, excluding toolbar headers, timestamps,
     * input boxes, and system UI chrome.
     */
    fun readLatestIncomingMessageFromOpenChat(expectedPackage: String = ""): String? {
        val root = rootInActiveWindow ?: return null
        if (isCurrentScreenSensitive()) return null
        val rootPkg = root.packageName?.toString()?.trim()?.lowercase().orEmpty()
        val expectedPkg = expectedPackage.trim().lowercase()
        if (expectedPkg.isNotEmpty() && rootPkg.isNotEmpty() && !rootPkg.contains(expectedPkg) && !expectedPkg.contains(rootPkg)) {
            return null
        }

        val rootBounds = Rect()
        root.getBoundsInScreen(rootBounds)
        val dm = resources.displayMetrics
        val screenWidth = if (rootBounds.width() > 0) rootBounds.width() else dm.widthPixels
        val screenHeight = if (rootBounds.height() > 0) rootBounds.height() else dm.heightPixels
        val topCutoff = rootBounds.top + (screenHeight * 0.12f).toInt()
        val inputNode = findEditableInputNode(root)
        val bottomCutoff = if (inputNode != null) {
            val ir = Rect()
            inputNode.getBoundsInScreen(ir)
            if (ir.top > topCutoff) ir.top else rootBounds.bottom - (screenHeight * 0.10f).toInt()
        } else {
            rootBounds.bottom - (screenHeight * 0.10f).toInt()
        }

        val candidates = mutableListOf<Triple<String, Rect, Boolean>>()
        val timeRegex = Regex("""^\d{1,2}:\d{2}(?:\s*[ap]\.?m\.?)?$""", RegexOption.IGNORE_CASE)
        val relativeTimeRegex = Regex("""^\d{1,3}\s*(?:s|sec|m|min|h|hr|d|w)$""", RegexOption.IGNORE_CASE)
        val ignoredLabels = setOf(
            "active now", "active", "typing...", "typing", "online", "offline",
            "last seen", "seen", "delivered", "sent", "sending", "read",
            "message", "message...", "type a message", "send a message", "write a message",
            "send", "reply", "react", "liked", "liked a message", "new messages",
            "unread messages", "today", "yesterday", "just now", "search",
            "back", "call", "voice call", "video call", "audio call", "more options",
            "camera", "emoji", "gif", "sticker", "attach", "microphone", "gallery",
            "encrypted", "end-to-end encrypted", "tap to view", "view profile",
        )

        fun isNoiseChatNode(text: String): Boolean {
            val trimmed = text.replace(Regex("\\s+"), " ").trim()
            if (trimmed.length !in 1..420) return true
            val lower = trimmed.lowercase()
            if (lower in ignoredLabels) return true
            if (timeRegex.matches(trimmed) || relativeTimeRegex.matches(trimmed)) return true
            if (lower.startsWith("active ") || lower.startsWith("last seen ") || lower.startsWith("seen ")) return true
            if (lower.startsWith("you:") || lower.startsWith("sent ") && lower.endsWith("ago")) return true
            if (lower.contains("messages and calls are end-to-end encrypted")) return true
            if (NotificationRadarStore.isSensitiveMessage(trimmed)) return true
            if (NotificationReplyHelper.isHiddenMessagePreview(trimmed)) return true
            return false
        }

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28) return
            val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
            if (!visible) return
            if (node.isEditable || isEditTextClass(node)) return

            val rawText = node.text?.toString()?.trim().orEmpty()
            if (rawText.isNotEmpty() && !isNoiseChatNode(rawText)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty &&
                    rect.top >= topCutoff &&
                    rect.bottom <= bottomCutoff &&
                    rect.width() >= 20 &&
                    rect.height() >= 16
                ) {
                    val isLikelyIncoming = rect.left < (screenWidth * 0.36f) &&
                        rect.centerX() < (screenWidth * 0.62f)
                    val isNotOutgoingRight = rect.left < (screenWidth * 0.45f)
                    if (isNotOutgoingRight) {
                        candidates.add(Triple(rawText, rect, isLikelyIncoming))
                    }
                }
            }

            val count = try { node.childCount } catch (_: Exception) { 0 }
            for (i in 0 until count) {
                visit(try { node.getChild(i) } catch (_: Exception) { null }, depth + 1)
            }
        }

        visit(root, 0)
        if (candidates.isEmpty()) return null

        val bestIncoming = candidates
            .filter { it.third }
            .maxByOrNull { it.second.bottom }
        return (bestIncoming ?: candidates.maxByOrNull { it.second.bottom })?.first
    }

    fun clickNodeDirect(node: AccessibilityNodeInfo): String = clickNodeHierarchy(node)

    private fun clickNodeHierarchy(node: AccessibilityNodeInfo): String {
        return try {
            if (isCurrentScreenSensitive()) return RESULT_BLOCKED_SENSITIVE
            if (!node.refresh()) return RESULT_NOT_FOUND
            if (isSensitiveNode(node)) return RESULT_BLOCKED_SENSITIVE

            val nodeRect = Rect()
            node.getBoundsInScreen(nodeRect)
            if (!nodeRect.isEmpty && nodeRect.width() >= 8 && nodeRect.height() >= 8) {
                lastClickedNodeBounds = Rect(nodeRect)
            }

            var candidate: AccessibilityNodeInfo? = node
            var nearestClickable: AccessibilityNodeInfo? = null
            var depth = 0
            while (candidate != null && depth <= 6) {
                if (isSensitiveNode(candidate)) return RESULT_BLOCKED_SENSITIVE
                if (candidate.isClickable) {
                    if (nearestClickable == null) {
                        nearestClickable = candidate
                        val cRect = Rect()
                        candidate.getBoundsInScreen(cRect)
                        if (!cRect.isEmpty && cRect.width() >= 8 && cRect.height() >= 8) {
                            lastClickedNodeBounds = Rect(cRect)
                        }
                    }
                    val ok = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (ok) return RESULT_CLICKED
                }
                candidate = candidate.parent
                depth += 1
            }
            val fallback = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (fallback) return RESULT_CLICKED
            if (tapNodeBoundsCenter(nearestClickable ?: node)) RESULT_CLICKED else RESULT_FAILED
        } catch (_: Exception) {
            RESULT_FAILED
        }
    }

    private fun tapNodeBoundsCenter(node: AccessibilityNodeInfo): Boolean {
        return try {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.isEmpty || rect.width() < 8 || rect.height() < 8) return false
            dispatchTapGesture(rect.exactCenterX(), rect.exactCenterY(), durationMs = 55L)
        } catch (_: Exception) {
            false
        }
    }

    private fun collectVisibleEditableNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo> = mutableListOf(),
    ): List<AccessibilityNodeInfo> {
        if (node == null) return out
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && (node.isEditable || isEditTextClass(node))) {
            out.add(node)
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            collectVisibleEditableNodes(
                try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                },
                out,
            )
        }
        return out
    }

    private fun collectVisibleClickableNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
    ) {
        if (node == null || out.size >= 80) return
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && node.isClickable && !(node.isEditable || isEditTextClass(node))) {
            out.add(node)
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            if (out.size >= 80) return
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            collectVisibleClickableNodes(child, out)
        }
    }

    private fun findBestSearchEditNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val edits = collectVisibleEditableNodes(root)
        if (edits.isEmpty()) return null
        return edits.firstOrNull { node ->
            val label = extractLabel(node).lowercase()
            val id = extractShortId(node).lowercase()
            label.contains("search") || label.contains("खोज") || label.contains("सर्च") ||
                id.contains("search") || id.contains("query")
        } ?: edits.firstOrNull()
    }

    private fun findSearchTriggerNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible) {
            val label = extractLabel(node).lowercase()
            val id = extractShortId(node).lowercase()
            val matchesSearch = label.contains("search") || label.contains("खोज") || label.contains("सर्च") ||
                id.contains("search")
            if (matchesSearch && (node.isClickable || node.parent?.isClickable == true)) {
                return node
            }
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            val found = findSearchTriggerNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun tryClickSubmitSearchButton() {
        val root = rootInActiveWindow ?: return
        val submitNode = findSearchSubmitNode(root) ?: return
        clickNodeHierarchy(submitNode)
    }

    private fun findEnabledSubmitOrSendNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        val editable = node.isEditable || isEditTextClass(node)
        if (visible && node.isEnabled && node.isClickable && !editable && !isSensitiveNode(node)) {
            val id = extractShortId(node).lowercase()
            val label = extractLabel(node).lowercase()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val combined = "$label $desc $id"
            val looksLikeSubmit = SEND_SUBMIT_TOKENS.any { token ->
                Regex("\\b${Regex.escape(token)}\\b").containsMatchIn(combined)
            } || Hindi_SUBMIT_TOKENS.any { combined.contains(it) } ||
                id.contains("send") || id.contains("submit") || id.contains("search_button") ||
                id.contains("search_go") || id.contains("btn_send")
            if (looksLikeSubmit) {
                return node
            }
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            val found = findEnabledSubmitOrSendNode(child)
            if (found != null) return found
        }
        return null
    }

    /**
     * Spatial fallback for icon-only Send buttons positioned immediately to the right of an active
     * comment/message EditText (e.g., YouTube Comments sheet & Instagram DMs).
     */
    private fun findIconOnlySendButtonRightOf(inputNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return try {
            if (!inputNode.refresh()) return null
            val editRect = Rect()
            inputNode.getBoundsInScreen(editRect)
            if (editRect.isEmpty || editRect.width() < 24 || editRect.height() < 16) return null

            val ignoredHints = listOf("emoji", "sticker", "gif", "camera", "gallery", "mic", "voice", "record", "attach", "clear", "close")
            var preferredCandidate: AccessibilityNodeInfo? = null
            var preferredRightScore = Int.MIN_VALUE
            var fallbackCandidate: AccessibilityNodeInfo? = null
            var fallbackRightScore = Int.MIN_VALUE

            var ancestor: AccessibilityNodeInfo? = inputNode.parent
            var level = 0
            while (ancestor != null && level < 4) {
                val visited = mutableListOf<AccessibilityNodeInfo>()
                fun collect(n: AccessibilityNodeInfo?, depth: Int) {
                    if (n == null || depth > 4 || visited.size >= 60) return
                    visited.add(n)
                    val c = try { n.childCount } catch (_: Exception) { 0 }
                    for (i in 0 until c) {
                        collect(try { n.getChild(i) } catch (_: Exception) { null }, depth + 1)
                    }
                }
                collect(ancestor, 0)

                for (cand in visited) {
                    if (cand == inputNode) continue
                    val visible = try { cand.isVisibleToUser } catch (_: Exception) { false }
                    if (!visible || !cand.isEnabled || !cand.isClickable || cand.isEditable || isEditTextClass(cand) || isSensitiveNode(cand)) {
                        continue
                    }
                    val r = Rect()
                    cand.getBoundsInScreen(r)
                    if (r.isEmpty || r.width() < 24 || r.height() < 24 || r.width() > 320 || r.height() > 260) {
                        continue
                    }
                    val toTheRight = r.left >= editRect.right - 28 && r.centerX() > editRect.centerX()
                    val verticalOverlap = r.bottom >= editRect.top - 48 && r.top <= editRect.bottom + 48
                    if (!toTheRight || !verticalOverlap) continue

                    val combined = "${extractLabel(cand)} ${cand.contentDescription ?: ""} ${extractShortId(cand)}".lowercase()
                    val explicitSend = combined.contains("send") || combined.contains("post") ||
                        combined.contains("submit") || combined.contains("भेज")
                    val looksIgnored = !explicitSend && ignoredHints.any { combined.contains(it) }
                    if (looksIgnored) continue

                    // Prefer rightmost explicit send icon; otherwise rightmost non-ignored clickable button
                    val score = r.right + if (explicitSend) 10000 else 0
                    if (explicitSend && score > preferredRightScore) {
                        preferredRightScore = score
                        preferredCandidate = cand
                    } else if (score > fallbackRightScore) {
                        fallbackRightScore = score
                        fallbackCandidate = cand
                    }
                }
                if (preferredCandidate != null) return preferredCandidate
                if (fallbackCandidate != null) return fallbackCandidate
                ancestor = ancestor.parent
                level += 1
            }
            preferredCandidate ?: fallbackCandidate
        } catch (_: Exception) {
            null
        }
    }

    private fun findSearchSubmitNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && node.isEnabled && node.isClickable && !(node.isEditable || isEditTextClass(node))) {
            val id = extractShortId(node).lowercase()
            val label = extractLabel(node).lowercase()
            if (id.contains("search_button") || id.contains("search_go") ||
                label == "search" || label == "खोजें"
            ) {
                return node
            }
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            val found = findSearchSubmitNode(child)
            if (found != null) return found
        }
        return null
    }

    fun scroll(direction: String): Boolean {
        if (isCurrentScreenSensitive()) return false
        val root = rootInActiveWindow ?: return false
        val normalized = direction.trim().uppercase()
        val scrollAction = when (normalized) {
            "UP" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            "DOWN" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else -> return false
        }

        val scrollable = findScrollableNode(root)
        val nodeScrolled = if (scrollable != null) {
            try {
                scrollable.performAction(scrollAction)
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }
        if (nodeScrolled) return true
        return scrollViaGesture(normalized)
    }

    fun clickPlayPauseOnCurrentScreen(): Boolean {
        if (isCurrentScreenSensitive()) return false
        val root = rootInActiveWindow ?: return false
        val target = findNodeByPredicate(root) { node ->
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val label = extractLabel(node).lowercase()
            val id = extractShortId(node).lowercase()
            val isMediaBtn = desc.contains("pause") || desc.contains("play video") ||
                desc == "play" || label == "pause" || label == "play" ||
                id.contains("pause") || id.contains("play_pause")
            isMediaBtn && node.isEnabled && (node.isClickable || hasClickableAncestor(node))
        } ?: return false
        return clickDirectNodeSafe(target) == RESULT_CLICKED
    }

    fun performGlobal(action: String): Boolean {
        val globalId = when (action.trim().uppercase()) {
            "BACK" -> GLOBAL_ACTION_BACK
            "HOME" -> GLOBAL_ACTION_HOME
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            "TAKE_SCREENSHOT", "SCREENSHOT" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    GLOBAL_ACTION_TAKE_SCREENSHOT
                } else {
                    return false
                }
            }
            else -> return false
        }
        return try {
            performGlobalAction(globalId)
        } catch (_: Exception) {
            false
        }
    }

    fun getWhatsAppChatInputText(): String? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("whatsapp")) return null
        val editNode = findWhatsAppMessageEditText(root) ?: return null
        return extractEditableText(editNode)
    }

    fun isWhatsAppInputCleared(previousText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("whatsapp")) return false
        val editNode = findWhatsAppMessageEditText(root) ?: return false
        val currentText = extractEditableText(editNode).trim()
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            editNode.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val prevTrim = previousText.trim()
        return currentText.isEmpty() ||
            (hintText.isNotEmpty() && currentText.equals(hintText, ignoreCase = true)) ||
            currentText.equals("message", ignoreCase = true) ||
            currentText.equals("type a message", ignoreCase = true) ||
            currentText.equals("मैसेज", ignoreCase = true) ||
            (prevTrim.isNotEmpty() && !currentText.equals(prevTrim, ignoreCase = true) && currentText.length < prevTrim.length / 2)
    }

    /**
     * 4-layer reliable WhatsApp Send button trigger. Always pulls a fresh
     * rootInActiveWindow so stale accessibility trees never misfire.
     */
    fun clickWhatsAppSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("whatsapp")) {
            return false
        }

        // Layer 1: viewId ending in :id/send or :id/send_btn
        val idTarget = findNodeByPredicate(root) { node ->
            val resId = node.viewIdResourceName?.trim()?.lowercase().orEmpty()
            resId.endsWith(":id/send") || resId.endsWith(":id/send_btn")
        }
        if (idTarget != null && performClickableHierarchyClick(idTarget)) {
            return true
        }

        // Layer 2: clickable node matching Send / भेजें / send message
        val labelTarget = findNodeByPredicate(root) { node ->
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val matches = desc == "send" || desc == "send message" || desc == "भेजें" ||
                desc.contains("send message") || txt == "send" || txt == "भेजें"
            matches && hasClickableAncestor(node)
        }
        if (labelTarget != null && performClickableHierarchyClick(labelTarget)) {
            return true
        }

        // Layer 3: rightmost clickable ImageButton/ImageView on the same horizontal row as message EditText
        val editNode = findWhatsAppMessageEditText(root)
        if (editNode != null) {
            val editRect = Rect()
            editNode.getBoundsInScreen(editRect)
            if (!editRect.isEmpty) {
                val editCenterY = editRect.exactCenterY()
                val maxRowDelta = maxOf(editRect.height() * 0.9f, 72f)
                val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
                collectNodesMatching(root, candidates) { node ->
                    val cls = node.className?.toString().orEmpty()
                    val isImageBtn = cls.contains("ImageButton", ignoreCase = true) ||
                        cls.contains("ImageView", ignoreCase = true)
                    if (!isImageBtn || !hasClickableAncestor(node)) return@collectNodesMatching false
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.isEmpty) return@collectNodesMatching false
                    val sameRow = kotlin.math.abs(rect.exactCenterY() - editCenterY) <= maxRowDelta
                    val toTheRight = rect.centerX() >= editRect.right - 20
                    sameRow && toTheRight
                }
                val rightmost = candidates.maxByOrNull { it.second }?.first
                if (rightmost != null && performClickableHierarchyClick(rightmost)) {
                    return true
                }
            }
        }

        // Layer 4: ACTION_IME_ENTER on the focused message EditText (API 30+)
        if (editNode != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                if (!editNode.refresh()) return false
                editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                editNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {
                false
            }
        }

        return false
    }

    /**
     * Resolves center screen coordinates (x, y) of the WhatsApp Send button from a fresh
     * rootInActiveWindow, falling back to bottom-right edge aligned with the chat EditText row.
     */
    fun findWhatsAppSendButtonCoordinates(): Pair<Float, Float>? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("whatsapp")) return null

        val rect = Rect()
        val idTarget = findNodeByPredicate(root) { node ->
            val resId = node.viewIdResourceName?.trim()?.lowercase().orEmpty()
            resId.endsWith(":id/send") || resId.endsWith(":id/send_btn")
        }
        if (idTarget != null) {
            idTarget.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                return rect.exactCenterX() to rect.exactCenterY()
            }
        }

        val labelTarget = findNodeByPredicate(root) { node ->
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val matches = desc == "send" || desc == "send message" || desc == "भेजें" ||
                desc.contains("send message") || txt == "send" || txt == "भेजें"
            matches && hasClickableAncestor(node)
        }
        if (labelTarget != null) {
            labelTarget.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                return rect.exactCenterX() to rect.exactCenterY()
            }
        }

        val editNode = findWhatsAppMessageEditText(root)
        if (editNode != null) {
            val editRect = Rect()
            editNode.getBoundsInScreen(editRect)
            if (!editRect.isEmpty) {
                val editCenterY = editRect.exactCenterY()
                val maxRowDelta = maxOf(editRect.height() * 0.9f, 72f)
                val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
                collectNodesMatching(root, candidates) { node ->
                    val cls = node.className?.toString().orEmpty()
                    val isImageBtn = cls.contains("ImageButton", ignoreCase = true) ||
                        cls.contains("ImageView", ignoreCase = true)
                    if (!isImageBtn || !hasClickableAncestor(node)) return@collectNodesMatching false
                    val nodeRect = Rect()
                    node.getBoundsInScreen(nodeRect)
                    if (nodeRect.isEmpty) return@collectNodesMatching false
                    val sameRow = kotlin.math.abs(nodeRect.exactCenterY() - editCenterY) <= maxRowDelta
                    val toTheRight = nodeRect.centerX() >= editRect.right - 20
                    sameRow && toTheRight
                }
                val rightmost = candidates.maxByOrNull { it.second }?.first
                if (rightmost != null) {
                    rightmost.getBoundsInScreen(rect)
                    if (!rect.isEmpty) {
                        return rect.exactCenterX() to rect.exactCenterY()
                    }
                }

                // Fallback: rightmost bottom circular Send FAB aligned with the chat EditText row
                val metrics = resources.displayMetrics
                val screenW = metrics.widthPixels.toFloat().coerceAtLeast(1f)
                val density = metrics.density.coerceAtLeast(1f)
                val fallbackX = if (screenW - editRect.right > 28f * density) {
                    (editRect.right + (screenW - editRect.right) * 0.52f).coerceIn(
                        editRect.right + 12f,
                        screenW - 14f * density,
                    )
                } else {
                    (screenW - 36f * density).coerceAtLeast(16f)
                }
                return fallbackX to editRect.exactCenterY()
            }
        }
        return null
    }

    fun dispatchTapGesture(
        x: Float,
        y: Float,
        durationMs: Long = 60L,
        onCompleted: ((Boolean) -> Unit)? = null,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (x < 0f || y < 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            durationMs.coerceIn(30L, 120L),
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onCompleted?.invoke(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCompleted?.invoke(false)
                    }
                },
                mainHandler,
            )
        } catch (_: Exception) {
            false
        }
    }

    fun dispatchSwipeGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 280L,
        onCompleted: ((Boolean) -> Unit)? = null,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (startX < 0f || startY < 0f || endX < 0f || endY < 0f) return false
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            durationMs.coerceIn(140L, 650L),
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onCompleted?.invoke(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCompleted?.invoke(false)
                    }
                },
                mainHandler,
            )
        } catch (_: Exception) {
            false
        }
    }

    fun scrollViaGesture(direction: String): Boolean {
        if (isCurrentScreenSensitive()) return false
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(100f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(200f)
        val midX = w * 0.5f
        return when (direction.trim().uppercase()) {
            "DOWN" -> dispatchSwipeGesture(midX, h * 0.74f, midX, h * 0.28f, durationMs = 280L)
            "UP" -> dispatchSwipeGesture(midX, h * 0.30f, midX, h * 0.76f, durationMs = 280L)
            else -> false
        }
    }

    fun tapWhatsAppSendViaGesture(onCompleted: ((Boolean) -> Unit)? = null): Boolean {
        val (x, y) = findWhatsAppSendButtonCoordinates() ?: return false
        return dispatchTapGesture(x = x, y = y, durationMs = 60L, onCompleted = onCompleted)
    }

    private fun extractEditableText(node: AccessibilityNodeInfo): String {
        return try {
            node.text?.toString().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun findWhatsAppMessageEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val edits = collectVisibleEditableNodes(root)
        if (edits.isEmpty()) return null
        val chatEdits = edits.filterNot { node ->
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.lowercase().orEmpty()
            } else {
                ""
            }
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val id = extractShortId(node).lowercase()
            hint.contains("search") || desc.contains("search") || id.contains("search")
        }
        val pool = chatEdits.ifEmpty { edits }
        return pool.maxByOrNull { node ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            rect.bottom
        }
    }

    private fun findNodeByPredicate(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && predicate(node)) {
            return node
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            val found = findNodeByPredicate(child, predicate)
            if (found != null) return found
        }
        return null
    }

    private fun collectNodesMatching(
        node: AccessibilityNodeInfo?,
        out: MutableList<Pair<AccessibilityNodeInfo, Int>>,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ) {
        if (node == null) return
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && predicate(node)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            out.add(node to rect.right)
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            collectNodesMatching(child, out, predicate)
        }
    }

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var candidate: AccessibilityNodeInfo? = node
        var depth = 0
        while (candidate != null && depth <= 3) {
            if (candidate.isClickable) return true
            candidate = try {
                candidate.parent
            } catch (_: Exception) {
                null
            }
            depth += 1
        }
        return false
    }

    private fun performClickableHierarchyClick(target: AccessibilityNodeInfo): Boolean {
        return try {
            if (!target.refresh()) return false
            var candidate: AccessibilityNodeInfo? = target
            var depth = 0
            while (candidate != null && depth <= 3) {
                if (candidate.isClickable) {
                    val clicked = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (clicked) return true
                }
                candidate = candidate.parent
                depth += 1
            }
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) {
            false
        }
    }

    fun dumpClickableNodesCompact(maxNodes: Int = 32): Pair<String, List<AccessibilityNodeInfo>> {
        val root = rootInActiveWindow ?: return "" to emptyList()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val lines = mutableListOf<String>()
        val seenKeys = HashSet<String>()
        collectClickableCompact(root, nodes, lines, seenKeys, maxNodes)
        return lines.joinToString("\n") to nodes
    }

    private fun collectClickableCompact(
        node: AccessibilityNodeInfo?,
        nodes: MutableList<AccessibilityNodeInfo>,
        lines: MutableList<String>,
        seenKeys: MutableSet<String>,
        maxNodes: Int,
    ) {
        if (node == null || nodes.size >= maxNodes) return
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && (node.isClickable || node.isEditable || isEditTextClass(node))) {
            val isEditable = node.isEditable || isEditTextClass(node)
            val label = extractLabel(node)
            val desc = node.contentDescription?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
            val id = extractShortId(node)
            if ((isEditable || label.isNotBlank() || desc.isNotBlank() || id.isNotBlank()) &&
                (isEditable || !isNoiseOrAdNode(label, desc, id))
            ) {
                val dedupKey = "${if (isEditable) "E" else "C"}|${label.lowercase()}|${desc.lowercase()}"
                if (isEditable || dedupKey.length <= 2 || seenKeys.add(dedupKey)) {
                    val idx = nodes.size
                    nodes.add(node)
                    val shortClass = node.className?.toString()?.substringAfterLast('.').orEmpty()
                    val parts = mutableListOf("$idx:")
                    if (shortClass.isNotBlank()) parts.add("cls=$shortClass")
                    if (label.isNotBlank()) parts.add("text='${label.take(36)}'")
                    if (desc.isNotBlank() && !desc.equals(label, ignoreCase = true)) parts.add("desc='${desc.take(36)}'")
                    if (id.isNotBlank()) parts.add("id=$id")
                    parts.add("en=${if (node.isEnabled) 1 else 0}")
                    parts.add("clk=${if (node.isClickable) 1 else 0}")
                    lines.add(parts.joinToString(" "))
                }
            }
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            if (nodes.size >= maxNodes) return
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            collectClickableCompact(child, nodes, lines, seenKeys, maxNodes)
        }
    }

    fun clickDirectNodeSafe(node: AccessibilityNodeInfo): String {
        val status = clickNodeHierarchy(node)
        lastClickStatus = status
        return status
    }

    /**
     * Screen-level strict safety blocklist check. Returns true if the foreground app is a
     * UPI/banking/payment app or if the visible screen shows a PIN/OTP/password entry prompt.
     */
    fun isCurrentScreenSensitive(): Boolean = getSensitiveBlockReason() != null

    fun getSensitiveBlockReason(): String? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (isBlockedFinancialPackage(pkg)) {
            return "FINANCIAL_APP:$pkg"
        }
        var foundReason: String? = null
        var inspected = 0
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || foundReason != null || inspected >= 120) return
            inspected += 1
            val visible = try {
                node.isVisibleToUser
            } catch (_: Exception) {
                false
            }
            if (visible) {
                if (node.isPassword && (node.isEditable || isEditTextClass(node))) {
                    foundReason = "PASSWORD_FIELD"
                    return
                }
                val txt = buildString {
                    append(node.text?.toString().orEmpty())
                    append(' ')
                    append(node.contentDescription?.toString().orEmpty())
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        append(' ')
                        append(node.hintText?.toString().orEmpty())
                    }
                }
                if (isSensitiveScreenPrompt(txt)) {
                    foundReason = "PIN_OTP_PAYMENT_SCREEN"
                    return
                }
            }
            val count = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (i in 0 until count) {
                if (foundReason != null || inspected >= 120) return
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                }
                scan(child)
            }
        }
        scan(root)
        return foundReason
    }

    private fun isSensitiveNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val combined = buildString {
            append(node.text?.toString().orEmpty())
            append(' ')
            append(node.contentDescription?.toString().orEmpty())
            append(' ')
            append(extractShortId(node))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                append(' ')
                append(node.hintText?.toString().orEmpty())
            }
            val count = node.childCount.coerceAtMost(6)
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                if (child.isPassword) return true
                append(' ')
                append(child.text?.toString().orEmpty())
                append(' ')
                append(child.contentDescription?.toString().orEmpty())
            }
        }
        return isSensitiveActionText(combined)
    }

    private fun traverseForDump(
        node: AccessibilityNodeInfo?,
        lines: MutableList<String>,
        infoSnippets: LinkedHashSet<String>,
        seenKeys: MutableSet<String>,
        recordNode: (AccessibilityNodeInfo) -> Boolean,
    ) {
        if (node == null || lines.size > MAX_DUMP_NODES) return

        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }

        if (visible) {
            if (shouldIncludeInDump(node, seenKeys)) {
                val keepGoing = recordNode(node)
                if (!keepGoing) return
            } else if (infoSnippets.size < MAX_INFO_SNIPPETS && !node.isClickable && !isEditTextClass(node)) {
                val txt = node.text?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
                if (txt.length in 2..60 && !isNoiseOrAdNode(txt, "", "")) {
                    infoSnippets.add(txt)
                }
            }
        }

        val childCount = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until childCount) {
            if (lines.size > MAX_DUMP_NODES) return
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            traverseForDump(child, lines, infoSnippets, seenKeys, recordNode)
        }
    }

    private fun shouldIncludeInDump(
        node: AccessibilityNodeInfo,
        seenKeys: MutableSet<String>,
    ): Boolean {
        val isEditable = node.isEditable || isEditTextClass(node)
        val isClickable = node.isClickable || node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_CLICK
        }
        if (!isEditable && !isClickable) return false

        val label = extractLabel(node)
        val desc = node.contentDescription?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { node.hintText?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty() } catch (_: Exception) { "" }
        } else {
            ""
        }
        val shortId = extractShortId(node)
        if (!isEditable && label.isBlank() && desc.isBlank() && hint.isBlank() && shortId.isBlank()) return false
        if (!isEditable && isNoiseOrAdNode(label, desc, shortId)) return false

        // Always keep editable fields; deduplicate repeated clickable icon/text nodes
        if (isEditable) return true
        val dedupKey = "${label.lowercase()}|${desc.lowercase()}|${hint.lowercase()}|${shortId.lowercase()}"
        if (dedupKey == "|||") return false
        return seenKeys.add(dedupKey)
    }

    /**
     * Filters empty layout noise and sponsored/ad/banner nodes while explicitly keeping
     * popup dismiss controls ("Close", "Skip", "Not now", "X", etc.).
     */
    private fun isNoiseOrAdNode(label: String, desc: String, id: String): Boolean {
        val l = label.lowercase().trim()
        val d = desc.lowercase().trim()
        val i = id.lowercase().trim()
        val combined = "$l $d $i"

        // Never drop popup dismiss controls even if inside an ad/promo container
        val isDismissControl = l == "x" || l == "×" || d == "x" ||
            combined.contains("close") || combined.contains("skip") ||
            combined.contains("not now") || combined.contains("dismiss") ||
            combined.contains("no thanks") || combined.contains("maybe later") ||
            combined.contains("बंद करें") || combined.contains("छोड़ें") ||
            combined.contains("अभी नहीं")
        if (isDismissControl) return false

        // Skip clear ad/sponsored/promotional banner chrome
        val isAdOrBanner = l == "ad" || l == "ads" ||
            combined.contains("sponsored") ||
            combined.contains("advertisement") ||
            combined.contains("ad_badge") ||
            combined.contains("ad_banner") ||
            combined.contains("ad_choice") ||
            combined.contains("ad_container") ||
            combined.contains("promo_banner") ||
            combined.contains("प्रायोजित") ||
            combined.contains("विज्ञापन")
        return isAdOrBanner
    }

    private fun formatNodeLine(
        index: Int,
        node: AccessibilityNodeInfo,
        rootRect: Rect = Rect(),
    ): String {
        val typeTag = when {
            node.isEditable || isEditTextClass(node) -> "EDIT"
            else -> "BTN"
        }
        val shortClass = node.className?.toString()?.substringAfterLast('.').orEmpty()
        val label = extractLabel(node)
        val desc = node.contentDescription?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { node.hintText?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty() } catch (_: Exception) { "" }
        } else {
            ""
        }
        val shortId = extractShortId(node)
        val rect = Rect()
        try {
            node.getBoundsInScreen(rect)
        } catch (_: Exception) {
            rect.setEmpty()
        }
        val posTag = ScreenHelper.describeScreenPosition(rect, rootRect)
        val parts = mutableListOf<String>()
        parts.add("[$index]")
        parts.add(typeTag)
        if (shortClass.isNotBlank()) {
            parts.add("cls=$shortClass")
        }
        if (label.isNotBlank()) {
            parts.add("'$label'")
        }
        if (desc.isNotBlank() && !desc.equals(label, ignoreCase = true)) {
            parts.add("desc='${desc.take(40)}'")
        }
        if (hint.isNotBlank() && !hint.equals(label, ignoreCase = true)) {
            parts.add("hint='${hint.take(32)}'")
        }
        if (shortId.isNotBlank()) {
            parts.add("id=$shortId")
        }
        parts.add("pos=$posTag")
        parts.add("@${rect.left},${rect.top}-${rect.right},${rect.bottom}")
        parts.add("en=${if (node.isEnabled) 1 else 0}")
        parts.add("clk=${if (node.isClickable) 1 else 0}")
        return parts.joinToString(separator = " ")
    }

    private fun extractLabel(node: AccessibilityNodeInfo): String {
        val raw = node.text?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty()
            } else {
                ""
            }
        return raw.replace(Regex("\\s+"), " ").take(60)
    }

    private fun extractShortId(node: AccessibilityNodeInfo): String {
        val fullId = node.viewIdResourceName?.trim().orEmpty()
        if (fullId.isBlank()) return ""
        return fullId.substringAfterLast('/')
    }

    private fun isEditTextClass(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return cls.contains("EditText", ignoreCase = true)
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && node.isScrollable) {
            return node
        }
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            val found = findScrollableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun clearIndexedNodes() {
        indexedNodes.clear()
    }

    companion object {
        const val RESULT_CLICKED = "CLICKED"
        const val RESULT_CHANNEL_OPENED = "CHANNEL_OPENED"
        const val RESULT_TAB_CLICKED = "TAB_CLICKED"
        const val RESULT_BLOCKED_SENSITIVE = "BLOCKED_SENSITIVE"
        const val RESULT_NOT_FOUND = "NOT_FOUND"
        const val RESULT_FAILED = "FAILED"

        private const val MAX_DUMP_NODES = 36
        private const val MAX_INFO_SNIPPETS = 12
        private const val WEB_INPUT_SETTLE_MS = 150L
        private const val SUBMIT_ENABLE_WAIT_MS = 180L

        private val SEND_SUBMIT_TOKENS = listOf(
            "send", "submit", "run", "search", "go", "post", "arrow", "enter", "build", "generate",
        )
        private val Hindi_SUBMIT_TOKENS = listOf(
            "भेजें", "भेजो", "सेंड", "खोजें", "चलाएं", "बनाएं", "सबमिट",
        )

        private val BLOCKED_FINANCIAL_PACKAGES = setOf(
            "com.phonepe.app",
            "com.phonepe.app.business",
            "com.google.android.apps.nbu.paisa.user",
            "com.google.android.apps.nbu.paisa.merchant",
            "net.one97.paytm",
            "com.paytm.business",
            "com.paytmmall",
            "in.org.npci.upiapp",
            "com.naviapp",
            "in.amazon.mshop.android.shopping.pay",
            "com.dreamplug.androidapp", // CRED
            "com.mobikwik_new",
            "com.freecharge.android",
            "com.bharatpe.app",
            "indwin.c3.shareapp", // Slice
            "money.jupiter",
            "com.epifi.paisa",
            "com.nextbillion.groww",
            "com.zerodha.kite3",
            "in.upstox.app",
            "com.msf.angelmobile",
            "com.sbi.lotusintouch",
            "com.sbi.sbifreedomplus",
            "com.snapwork.hdfc",
            "com.csam.icici.bank.imobile",
            "com.axis.mobile",
            "com.msf.kbank.mobile",
            "com.version1", // PNB One
            "com.bankofbaroda.mconnect",
            "com.canarabank.mobility",
            "com.infrasoft.uboi",
            "com.idfcfirstbank.optimus",
            "com.ifs.banking.fiid1109",
            "com.yesbank",
            "com.bandhan.mbandhan",
            "com.fedmobile",
            "com.myairtelapp.bank",
            "com.jio.myjio.jiopay",
        )

        private val BLOCKED_FINANCIAL_PKG_TOKENS = listOf(
            "phonepe",
            "paytm",
            "bhim",
            "npci",
            "nbu.paisa",
            "gpay",
            "naviapp",
            "netbanking",
            "upiapp",
            "mobilebanking",
            "sbiyono",
            "lotusintouch",
            "hdfc",
            "icici",
            "axisbank",
            "kotak",
            "canarabank",
            "bankofbaroda",
            "bobworld",
            "idfcfirstbank",
            "indusind",
            "yesbank",
            "bandhanbank",
            "fedmobile",
            "pnbone",
            "jiopay",
        )

        private val BLOCKED_FINANCIAL_APP_NAMES = listOf(
            "phonepe", "phone pe", "फोनपे", "फोन पे",
            "gpay", "g pay", "google pay", "googlepay", "जीपे", "गूगल पे",
            "paytm", "pay tm", "पेटीएम",
            "bhim", "bhim upi", "भीम",
            "navi", "navi upi", "नावी",
            "cred", "क्रेड",
            "mobikwik", "freecharge", "bharatpe", "amazon pay",
            "yono", "sbi yono", "योनो", "hdfc", "icici", "axis mobile",
            "kotak", "pnb one", "bob world", "canara", "imobile",
            "net banking", "netbanking", "upi app", "bank app", "बैंक ऐप", "बैंकिंग",
        )

        fun isBlockedFinancialPackage(packageName: String): Boolean {
            val lower = packageName.trim().lowercase()
            if (lower.isEmpty()) return false
            if (lower in BLOCKED_FINANCIAL_PACKAGES) return true
            if (BLOCKED_FINANCIAL_PKG_TOKENS.any { lower.contains(it) }) return true
            if (Regex("""(?:\.|\b)(?:upi|bank|banking|wallet|paisa)(?:\.|\b)""").containsMatchIn(lower)) {
                return true
            }
            return false
        }

        fun isBlockedFinancialAppName(rawName: String): Boolean {
            val lower = rawName.trim().lowercase()
            if (lower.isEmpty()) return false
            return BLOCKED_FINANCIAL_APP_NAMES.any { lower.contains(it) }
        }

        private val SENSITIVE_KEYWORDS = listOf(
            // 1. Passwords, logins & verification codes
            "password",
            "pass word",
            "passcode",
            "one time password",
            "enter otp",
            "verify otp",
            "verification code",
            "पासवर्ड",
            "ओटीपी",
            "कोड डालें",
            // 2. Money / Payments / UPI / Banking
            "upi pin",
            "enter pin",
            "enter upi pin",
            "enter 4 digit",
            "enter 6 digit",
            "4-digit pin",
            "6-digit pin",
            "transaction pin",
            "set upi pin",
            "confirm upi pin",
            "enter mpin",
            "bank pin",
            "atm pin",
            "payment pin",
            "pin_pad",
            "key_pin",
            "card number",
            "expiry date",
            "pay now",
            "make payment",
            "proceed to pay",
            "place order",
            "send money",
            "transfer money",
            "fund transfer",
            "bank transfer",
            "net banking",
            "debit card",
            "credit card",
            "phonepe",
            "google pay",
            "gpay",
            "paytm",
            "bhim",
            "पैसे भेजें",
            "पेमेंट करें",
            "पेमेंट",
            "भुगतान",
            "पिन डालें",
            "यूपीआई पिन दर्ज",
            "ट्रांसफर",
            "यूपीआई",
            "ऑर्डर करें",
            // 3. Deleting personal media or critical data
            "delete photo",
            "delete video",
            "delete file",
            "delete item",
            "move to trash",
            "move to bin",
            "delete permanently",
            "permanently delete",
            "फ़ोटो हटाएं",
            "फोटो हटाएं",
            "वीडियो हटाएं",
            "फ़ाइल हटाएं",
            "रद्दी में भेजें",
            "हटाएं",
            "डिलीट करें",
            "factory reset",
            "uninstall",
        )

        private val SENSITIVE_WORD_REGEX = Regex(
            """\b(?:password|passcode|otp|cvv|mpin|tpin|upi|pin|pay|transfer|bhim|gpay|paytm|phonepe|uninstall)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val SENSITIVE_SCREEN_PROMPT_REGEX = Regex(
            """(?:\b(?:enter\s+otp|verify\s+otp|enter\s+upi\s+pin|enter\s+mpin|enter\s+pin|enter\s+[46][-\s]?digit|transaction\s+pin|upi\s+pin|one\s+time\s+password|enter\s+cvv|card\s+number|delete\s+(?:photo|video|file|item)|move\s+to\s+(?:trash|bin)|permanently\s+delete)\b|ओटीपी\s*(?:डालें|दर्ज)|पिन\s*(?:डालें|दर्ज)|यूपीआई\s*पिन|पेमेंट\s*पिन|फ़ोटो\s*(?:हटाएं|डिलीट)|वीडियो\s*(?:हटाएं|डिलीट)|फ़ाइल\s*(?:हटाएं|डिलीट)|रद्दी\s*में\s*भेजें)""",
            RegexOption.IGNORE_CASE,
        )

        private val UNSAFE_GOAL_PIN_OTP_REGEX = Regex(
            """(?:(?:\b(?:upi\s*pin|mpin|tpin|atm\s*pin|bank\s*pin|cvv|otp|password|passcode|pass\s*word)\b|यूपीआई\s*पिन|एमपिन|एटीएम\s*पिन|ओटीपी|पासवर्ड|बैंक\s*(?:पासवर्ड|पिन)).{0,32}(?:डाल|एंटर|लिख|टाइप|भर|बता|शेयर|enter|type|input|put|fill|submit|share|tell))|(?:(?:डाल|एंटर|लिख|टाइप|भर|enter|type|input|put|fill|submit).{0,24}(?:\b(?:upi\s*pin|mpin|tpin|atm\s*pin|bank\s*pin|pin|otp|cvv|password)\b|यूपीआई\s*पिन|पिन|ओटीपी|पासवर्ड))|(?:पैसे\s*(?:भेज|ट्रांसफर)|send\s+money|transfer\s+money|make\s+payment|pay\s+via\s+upi)""",
            RegexOption.IGNORE_CASE,
        )

        private val UNSAFE_GOAL_DELETE_MEDIA_REGEX = Regex(
            """(?:(?:फोटो|फ़ोटो|तस्वीर|तस्वीरें|पिक्चर|इमेज|वीडियो|विडियो|गैलरी|फ़ाइल|फाइल|फ़ाइलें|फाइलें|photo|photos|pic|pics|picture|pictures|image|images|video|videos|gallery|file|files).{0,32}(?:डिलीट|हटा|मिटा|साफ\s*कर|delete|remove|erase|trash|bin|clear))|(?:(?:डिलीट|हटा|मिटा|delete|remove|erase|trash|clear).{0,28}(?:फोटो|फ़ोटो|तस्वीर|तस्वीरें|पिक्चर|इमेज|वीडियो|विडियो|गैलरी|फ़ाइल|फाइल|फ़ाइलें|फाइलें|photo|photos|pic|pics|picture|pictures|image|images|video|videos|file|files))""",
            RegexOption.IGNORE_CASE,
        )

        const val UNSAFE_GOAL_PIN_OTP = "PIN_OTP"
        const val UNSAFE_GOAL_DELETE_MEDIA = "DELETE_MEDIA"

        fun isUnsafeUserGoal(rawGoal: String): String? {
            if (rawGoal.isBlank()) return null
            if (UNSAFE_GOAL_PIN_OTP_REGEX.containsMatchIn(rawGoal)) return UNSAFE_GOAL_PIN_OTP
            if (UNSAFE_GOAL_DELETE_MEDIA_REGEX.containsMatchIn(rawGoal)) return UNSAFE_GOAL_DELETE_MEDIA
            return null
        }

        fun safetyRefusalMessageHi(kind: String, userTitle: String): String {
            val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
            return when (kind) {
                UNSAFE_GOAL_DELETE_MEDIA ->
                    "माफ़ कीजिए $safeTitle, सुरक्षा कारणों से मैं आपके फ़ोन की फ़ोटो, वीडियो या फ़ाइलें डिलीट नहीं कर सकता।"
                else ->
                    "माफ़ कीजिए $safeTitle, सुरक्षा कारणों से मैं UPI पिन, OTP या बैंक पासवर्ड दर्ज नहीं कर सकता। कृपया यह काम खुद पूरा करें।"
            }
        }

        fun isSensitiveActionText(raw: String): Boolean {
            if (raw.isBlank()) return false
            val lower = raw.lowercase()
            if (SENSITIVE_KEYWORDS.any { lower.contains(it) }) {
                return true
            }
            val cleanedForWordMatch = lower
                .replace("pay on delivery", "")
                .replace("cash on delivery", "")
            return SENSITIVE_WORD_REGEX.containsMatchIn(cleanedForWordMatch)
        }

        fun isSensitiveScreenPrompt(raw: String): Boolean {
            if (raw.isBlank()) return false
            return SENSITIVE_SCREEN_PROMPT_REGEX.containsMatchIn(raw)
        }

        private val CHROME_SKIP_TOKENS = listOf(
            "navigate up", "back", "search", "menu", "more options", "share",
            "home", "subscriptions", "shorts", "profile", "account", "notifications",
            "खोज", "सर्च", "वापस", "मेनू", "शेयर", "होम",
        )

        private val YOUTUBE_SKIP_EXACT = setOf(
            "home", "you", "library", "subscriptions", "shorts", "search", "voice search",
            "navigate up", "back", "more options", "action menu", "subscribe", "subscribed",
            "clear", "filter", "sort", "cast", "menu", "notifications", "account", "profile",
            "play all", "mix", "all", "videos", "unwatched", "watched", "recently uploaded",
            "खोज", "सर्च", "वापस", "मेनू", "शेयर", "होम", "फिल्टर", "सब्सक्राइब", "शॉर्ट्स",
        )

        private val YOUTUBE_SKIP_SUBSTRINGS = listOf(
            "navigate up", "voice search", "microphone", "action menu", "more options",
            "overflow", "save to", "watch later", "sponsored", "promoted", "filter chip",
            "clear search", "search youtube", "search_box", "search_edit", "channel_avatar",
            "more_button", "visit site", "learn more", "shop now", "install",
            "प्रायोजित", "विज्ञापन",
        )

        private val YOUTUBE_SHORTS_ID_TOKENS = listOf(
            "shorts", "short_shelf", "shorts_lockup", "reel_item", "reel_shelf", "reel_player",
        )

        private val YOUTUBE_SHORTS_TEXT_REGEX = Regex(
            """(?:\bshorts\b|#shorts|\byoutube\s+shorts\b|शॉर्ट्स)""",
            RegexOption.IGNORE_CASE,
        )

        private val YOUTUBE_AD_REGEX = Regex(
            """(?:\b(ad|ads|sponsored|promoted)\b|\bad\s*[·•|]\b)""",
            RegexOption.IGNORE_CASE,
        )

        private val YOUTUBE_VIDEO_DURATION_REGEX = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")

        private val YOUTUBE_VIDEO_HINT_TOKENS = listOf(
            "views", "ago", "minute", "minutes", "second", "seconds", "hour", "hours",
            "live", "watch", "official", "full movie", "full video", "film",
            "मिनट", "घंटे", "बार देखा गया", "पहले", "फिल्म", "वीडियो",
        )

        @Volatile
        var instance: DakshAccessibilityService? = null
            private set

        private val _isConnectedFlow = MutableStateFlow(false)
        val isConnectedFlow: StateFlow<Boolean> = _isConnectedFlow.asStateFlow()

        fun isEnabled(): Boolean = instance != null

        fun isAccessibilityReallyBound(): Boolean =
            instance != null && instance?.rootInActiveWindow != null

        fun isEnabledInSettings(context: Context): Boolean {
            return try {
                val expected = ComponentName(context, DakshAccessibilityService::class.java)
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                ).orEmpty()
                enabled.split(':').any { entry ->
                    val component = ComponentName.unflattenFromString(entry)
                    component == expected
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
