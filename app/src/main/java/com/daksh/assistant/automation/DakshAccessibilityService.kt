package com.daksh.assistant.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class DakshAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val indexedNodes = mutableMapOf<Int, AccessibilityNodeInfo>()

    @Volatile
    var lastClickStatus: String = ""
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event-driven updates kept lightweight; screen dumps are executed on demand only.
    }

    override fun onInterrupt() {
        clearIndexedNodes()
    }

    override fun onDestroy() {
        clearIndexedNodes()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun dumpScreenElements(): String {
        val root = rootInActiveWindow ?: return "[0] pkg=unknown (no active window)"
        clearIndexedNodes()

        val pkg = root.packageName?.toString().orEmpty().ifBlank { "unknown" }
        val lines = mutableListOf<String>()
        val infoSnippets = LinkedHashSet<String>()
        lines.add("[0] pkg=$pkg")

        var nextIndex = 1
        traverseForDump(root, lines, infoSnippets) { node ->
            if (nextIndex > MAX_DUMP_NODES) {
                false
            } else {
                val index = nextIndex
                indexedNodes[index] = node
                lines.add(formatNodeLine(index, node))
                nextIndex += 1
                true
            }
        }

        if (infoSnippets.isNotEmpty()) {
            val compactInfo = infoSnippets.joinToString(" | ").take(360)
            lines.add("INFO: $compactInfo")
        }

        return lines.joinToString(separator = "\n")
    }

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
        val submitNode = findSearchSubmitNode(root) ?: return false
        return clickNodeHierarchy(submitNode) == RESULT_CLICKED
    }

    fun clickNode(index: Int): Boolean {
        val result = clickNodeSafe(index)
        lastClickStatus = result
        return result == RESULT_CLICKED
    }

    fun clickNodeSafe(index: Int): String {
        val node = indexedNodes[index] ?: return RESULT_NOT_FOUND
        return try {
            if (!node.refresh()) {
                return RESULT_NOT_FOUND
            }
            if (isSensitiveNode(node)) {
                lastClickStatus = RESULT_BLOCKED_SENSITIVE
                return RESULT_BLOCKED_SENSITIVE
            }

            // Try clicking the node directly, or walk up briefly to a clickable ancestor
            var candidate: AccessibilityNodeInfo? = node
            var depth = 0
            while (candidate != null && depth <= 3) {
                if (isSensitiveNode(candidate)) {
                    lastClickStatus = RESULT_BLOCKED_SENSITIVE
                    return RESULT_BLOCKED_SENSITIVE
                }
                if (candidate.isClickable) {
                    val ok = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    val status = if (ok) RESULT_CLICKED else RESULT_FAILED
                    lastClickStatus = status
                    return status
                }
                candidate = candidate.parent
                depth += 1
            }

            val fallbackOk = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val status = if (fallbackOk) RESULT_CLICKED else RESULT_FAILED
            lastClickStatus = status
            status
        } catch (_: Exception) {
            lastClickStatus = RESULT_FAILED
            RESULT_FAILED
        }
    }

    fun typeText(index: Int, text: String, submit: Boolean = false): Boolean {
        val node = indexedNodes[index] ?: return false
        return setTextOnNode(node, text, submit)
    }

    private fun setTextOnNode(node: AccessibilityNodeInfo, text: String, submit: Boolean): Boolean {
        return try {
            if (!node.refresh()) return false
            if (!node.isEditable && !isEditTextClass(node)) return false

            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val typed = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (typed && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                mainHandler.postDelayed(
                    {
                        try {
                            if (node.refresh()) {
                                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                        } catch (_: Exception) {
                            // Ignore IME enter failure.
                        }
                    },
                    250L,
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
        val existingEdit = findBestSearchEditNode(root)
        if (existingEdit != null) {
            val ok = setTextOnNode(existingEdit, query, submit = true)
            if (ok) {
                mainHandler.postDelayed({ tryClickSubmitSearchButton() }, 450L)
            }
            onComplete(ok)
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

        mainHandler.postDelayed(
            {
                val updatedRoot = rootInActiveWindow
                val openedEdit = if (updatedRoot != null) findBestSearchEditNode(updatedRoot) else null
                if (openedEdit != null) {
                    val ok = setTextOnNode(openedEdit, query, submit = true)
                    if (ok) {
                        mainHandler.postDelayed({ tryClickSubmitSearchButton() }, 450L)
                    }
                    onComplete(ok)
                } else {
                    onComplete(false)
                }
            },
            700L,
        )
    }

    fun clickFirstContentItem(): String {
        val pkg = getForegroundPackage().lowercase()
        if (pkg.contains("youtube")) {
            val ytRes = clickFirstYouTubeVideoResult()
            if (ytRes == RESULT_CLICKED || ytRes == RESULT_BLOCKED_SENSITIVE) {
                return ytRes
            }
        }
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        val boundsOut = Rect()
        val displayHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val topChromeCutoff = (displayHeight * 0.19f).toInt()

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleClickableNodes(root, candidates)

        for (node in candidates) {
            if (isSensitiveNode(node)) continue
            val label = extractLabel(node).lowercase()
            val shortId = extractShortId(node).lowercase()
            if (CHROME_SKIP_TOKENS.any { label.contains(it) || shortId.contains(it) }) {
                continue
            }
            try {
                node.getBoundsInScreen(boundsOut)
            } catch (_: Exception) {
                continue
            }
            // Skip tiny utility icons or top toolbar buttons
            if (boundsOut.top < topChromeCutoff && boundsOut.height() < (displayHeight * 0.12f)) {
                continue
            }
            if (boundsOut.width() < 120 || boundsOut.height() < 60) {
                continue
            }
            val res = clickNodeHierarchy(node)
            if (res == RESULT_CLICKED || res == RESULT_BLOCKED_SENSITIVE) {
                return res
            }
        }
        return RESULT_NOT_FOUND
    }

    fun clickYouTubeChannelOrFirstVideo(
        channelQuery: String,
        preferChannelLatest: Boolean,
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

        return clickFirstYouTubeVideoResult()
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
        val sb = StringBuilder()
        sb.append(extractLabel(node))
        val count = try {
            node.childCount.coerceAtMost(8)
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            val t = extractLabel(child)
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(t)
            }
        }
        return sb.toString()
    }

    fun clickFirstYouTubeVideoResult(): String {
        val root = rootInActiveWindow ?: return RESULT_NOT_FOUND
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("youtube")) {
            return RESULT_NOT_FOUND
        }

        val displayWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val displayHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val topCutoff = (displayHeight * 0.15f).toInt()
        val bottomCutoff = (displayHeight * 0.90f).toInt()
        val minCardWidth = (displayWidth * 0.42f).toInt()
        val minCardHeight = (displayHeight * 0.085f).toInt()
        val boundsOut = Rect()

        val allClickable = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleClickableNodes(root, allClickable)

        val rankedCards = allClickable.mapNotNull { node ->
            if (isSensitiveNode(node)) return@mapNotNull null
            val label = extractLabel(node).lowercase()
            val shortId = extractShortId(node).lowercase()
            if (YOUTUBE_SKIP_TOKENS.any { token ->
                    label.contains(token) || shortId.contains(token)
                }
            ) {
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
            node to rect
        }.sortedWith(
            compareBy<Pair<AccessibilityNodeInfo, Rect>> { it.second.top }
                .thenByDescending { it.second.width() * it.second.height() },
        )

        for ((node, _) in rankedCards) {
            val res = clickNodeHierarchy(node)
            if (res == RESULT_CLICKED || res == RESULT_BLOCKED_SENSITIVE) {
                return res
            }
        }
        return RESULT_NOT_FOUND
    }

    private fun clickNodeHierarchy(node: AccessibilityNodeInfo): String {
        return try {
            if (!node.refresh()) return RESULT_NOT_FOUND
            if (isSensitiveNode(node)) return RESULT_BLOCKED_SENSITIVE
            var candidate: AccessibilityNodeInfo? = node
            var depth = 0
            while (candidate != null && depth <= 3) {
                if (isSensitiveNode(candidate)) return RESULT_BLOCKED_SENSITIVE
                if (candidate.isClickable) {
                    val ok = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return if (ok) RESULT_CLICKED else RESULT_FAILED
                }
                candidate = candidate.parent
                depth += 1
            }
            val fallback = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (fallback) RESULT_CLICKED else RESULT_FAILED
        } catch (_: Exception) {
            RESULT_FAILED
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

    private fun findSearchSubmitNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && node.isClickable && !(node.isEditable || isEditTextClass(node))) {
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
        val root = rootInActiveWindow ?: return false
        val scrollAction = when (direction.trim().uppercase()) {
            "UP" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            "DOWN" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else -> return false
        }

        val scrollable = findScrollableNode(root) ?: return false
        return try {
            scrollable.performAction(scrollAction)
        } catch (_: Exception) {
            false
        }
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

    fun dumpClickableNodesCompact(maxNodes: Int = 35): Pair<String, List<AccessibilityNodeInfo>> {
        val root = rootInActiveWindow ?: return "" to emptyList()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val lines = mutableListOf<String>()
        collectClickableCompact(root, nodes, lines, maxNodes)
        return lines.joinToString("\n") to nodes
    }

    private fun collectClickableCompact(
        node: AccessibilityNodeInfo?,
        nodes: MutableList<AccessibilityNodeInfo>,
        lines: MutableList<String>,
        maxNodes: Int,
    ) {
        if (node == null || nodes.size >= maxNodes) return
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible && (node.isClickable || node.isEditable || isEditTextClass(node))) {
            val label = extractLabel(node)
            val desc = node.contentDescription?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
            val id = extractShortId(node)
            if (label.isNotBlank() || desc.isNotBlank() || id.isNotBlank()) {
                val idx = nodes.size
                nodes.add(node)
                val parts = mutableListOf("$idx:")
                if (label.isNotBlank()) parts.add("text='${label.take(40)}'")
                if (desc.isNotBlank() && !desc.equals(label, ignoreCase = true)) parts.add("desc='${desc.take(40)}'")
                if (id.isNotBlank()) parts.add("id=$id")
                lines.add(parts.joinToString(" "))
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
            collectClickableCompact(child, nodes, lines, maxNodes)
        }
    }

    fun clickDirectNodeSafe(node: AccessibilityNodeInfo): String {
        return try {
            if (!node.refresh()) return RESULT_NOT_FOUND
            if (isSensitiveNode(node)) {
                lastClickStatus = RESULT_BLOCKED_SENSITIVE
                return RESULT_BLOCKED_SENSITIVE
            }
            var candidate: AccessibilityNodeInfo? = node
            var depth = 0
            while (candidate != null && depth <= 3) {
                if (isSensitiveNode(candidate)) {
                    lastClickStatus = RESULT_BLOCKED_SENSITIVE
                    return RESULT_BLOCKED_SENSITIVE
                }
                if (candidate.isClickable) {
                    val ok = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    val status = if (ok) RESULT_CLICKED else RESULT_FAILED
                    lastClickStatus = status
                    return status
                }
                candidate = candidate.parent
                depth += 1
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val status = if (ok) RESULT_CLICKED else RESULT_FAILED
            lastClickStatus = status
            status
        } catch (_: Exception) {
            lastClickStatus = RESULT_FAILED
            RESULT_FAILED
        }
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
        recordNode: (AccessibilityNodeInfo) -> Boolean,
    ) {
        if (node == null || lines.size > MAX_DUMP_NODES) return

        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }

        if (visible) {
            if (shouldIncludeInDump(node)) {
                val keepGoing = recordNode(node)
                if (!keepGoing) return
            } else if (infoSnippets.size < MAX_INFO_SNIPPETS && !node.isClickable && !isEditTextClass(node)) {
                val txt = node.text?.toString()?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
                if (txt.length in 2..70) {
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
            traverseForDump(child, lines, infoSnippets, recordNode)
        }
    }

    private fun shouldIncludeInDump(node: AccessibilityNodeInfo): Boolean {
        val isEditable = node.isEditable || isEditTextClass(node)
        val isClickable = node.isClickable
        if (!isEditable && !isClickable) return false

        val label = extractLabel(node)
        val shortId = extractShortId(node)
        return isEditable || label.isNotBlank() || shortId.isNotBlank()
    }

    private fun formatNodeLine(index: Int, node: AccessibilityNodeInfo): String {
        val typeTag = when {
            node.isEditable || isEditTextClass(node) -> "EDIT"
            else -> "BTN"
        }
        val label = extractLabel(node)
        val shortId = extractShortId(node)
        val parts = mutableListOf<String>()
        parts.add("[$index]")
        parts.add(typeTag)
        if (label.isNotBlank()) {
            parts.add("'$label'")
        }
        if (shortId.isNotBlank()) {
            parts.add("id=$shortId")
        }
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

        private const val MAX_DUMP_NODES = 40
        private const val MAX_INFO_SNIPPETS = 12

        private val SENSITIVE_KEYWORDS = listOf(
            // 1. Passwords & logins
            "password",
            "pass word",
            "पासवर्ड",
            // 2. Money / Payments / UPI
            "upi pin",
            "enter pin",
            "enter upi pin",
            "mpin",
            "bank pin",
            "atm pin",
            "payment pin",
            "pay now",
            "send money",
            "transfer",
            "पैसे भेजें",
            "पेमेंट करें",
            "पिन डालें",
            // 3. Deleting personal media or critical data
            "delete photo",
            "delete video",
            "move to trash",
            "delete permanently",
            "permanently delete",
            "हटाएं",
            "डिलीट करें",
            "factory reset",
            "uninstall",
        )

        private val SENSITIVE_WORD_REGEX = Regex(
            """\b(?:password|mpin|uninstall)\b""",
            RegexOption.IGNORE_CASE,
        )

        fun isSensitiveActionText(raw: String): Boolean {
            if (raw.isBlank()) return false
            val lower = raw.lowercase()
            if (SENSITIVE_KEYWORDS.any { lower.contains(it) }) {
                return true
            }
            return SENSITIVE_WORD_REGEX.containsMatchIn(lower)
        }

        private val CHROME_SKIP_TOKENS = listOf(
            "navigate up", "back", "search", "menu", "more options", "share",
            "home", "subscriptions", "shorts", "profile", "account", "notifications",
            "खोज", "सर्च", "वापस", "मेनू", "शेयर", "होम",
        )

        private val YOUTUBE_SKIP_TOKENS = listOf(
            "navigate up", "back", "search", "voice search", "microphone", "cast",
            "menu", "more options", "action menu", "overflow", "filter", "chip",
            "sort", "clear", "subscribe", "save to", "watch later", "share",
            "home", "subscriptions", "library", "you", "account", "profile",
            "notifications", "shorts", "sponsored", "ad ", "promoted",
            "खोज", "सर्च", "वापस", "मेनू", "शेयर", "होम", "फिल्टर", "सब्सक्राइब",
        )

        @Volatile
        var instance: DakshAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null

        fun isEnabledInSettings(context: Context): Boolean {
            if (instance != null) return true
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
