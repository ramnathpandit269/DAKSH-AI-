package com.daksh.assistant.automation

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class DakshAccessibilityService : AccessibilityService() {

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
        lines.add("[0] pkg=$pkg")

        var nextIndex = 1
        traverseForDump(root, lines) { node ->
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

        return lines.joinToString(separator = "\n")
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

    fun typeText(index: Int, text: String): Boolean {
        val node = indexedNodes[index] ?: return false
        return try {
            if (!node.refresh()) return false
            if (!node.isEditable && !isEditTextClass(node)) return false

            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) {
            false
        }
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

    fun clickWhatsAppSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.isNotBlank() && !pkg.contains("whatsapp")) {
            return false
        }
        val target = findWhatsAppSendNode(root) ?: return false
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

    private fun findWhatsAppSendNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (visible) {
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val resId = node.viewIdResourceName?.trim()?.lowercase().orEmpty()
            val matchesDesc = desc.contains("send") || desc.contains("भेजें")
            val matchesId = resId.endsWith(":id/send")
            if (matchesDesc || matchesId) {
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
            val found = findWhatsAppSendNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun isSensitiveNode(node: AccessibilityNodeInfo): Boolean {
        val combined = buildString {
            append(node.text?.toString().orEmpty())
            append(' ')
            append(node.contentDescription?.toString().orEmpty())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                append(' ')
                append(node.hintText?.toString().orEmpty())
            }
            // Also inspect immediate child labels (e.g. a clickable container wrapping a TextView "Pay Now")
            val count = node.childCount.coerceAtMost(6)
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                append(' ')
                append(child.text?.toString().orEmpty())
                append(' ')
                append(child.contentDescription?.toString().orEmpty())
            }
        }.lowercase()

        return SENSITIVE_KEYWORDS.any { keyword -> combined.contains(keyword) }
    }

    private fun traverseForDump(
        node: AccessibilityNodeInfo?,
        lines: MutableList<String>,
        recordNode: (AccessibilityNodeInfo) -> Boolean,
    ) {
        if (node == null || lines.size > MAX_DUMP_NODES) return

        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            false
        }

        if (visible && shouldIncludeInDump(node)) {
            val keepGoing = recordNode(node)
            if (!keepGoing) return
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
            traverseForDump(child, lines, recordNode)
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
        const val RESULT_BLOCKED_SENSITIVE = "BLOCKED_SENSITIVE"
        const val RESULT_NOT_FOUND = "NOT_FOUND"
        const val RESULT_FAILED = "FAILED"

        private const val MAX_DUMP_NODES = 40

        private val SENSITIVE_KEYWORDS = listOf(
            "pay",
            "place order",
            "order now",
            "confirm order",
            "upi",
            "pin",
            "otp",
            "proceed to pay",
            "पेमेंट",
            "ऑर्डर करें",
            "भुगतान",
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
