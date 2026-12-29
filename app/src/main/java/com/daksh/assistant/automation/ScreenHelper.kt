package com.daksh.assistant.automation

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest

/**
 * Lightweight UI Tree Extractor & Anti-Loop Guard for the Fast Agent Engine.
 *
 * Extracts a compact structured text map of clickable/editable/labeled controls
 * from AccessibilityNodeInfo so the agent does NOT spam heavy screenshots on every step.
 * Only falls back to screenshot capture when the extracted screen text is completely empty.
 */
object ScreenHelper {

    const val DEFAULT_MAX_NODES = 65
    const val DEFAULT_MAX_REPEATS = 2
    const val DEFAULT_MAX_STEPS = 5
    const val DUPLICATE_ACTION_WINDOW_MS = 3_000L
    const val SCREEN_CHANGE_MAX_WAIT_MS = 1_500L
    const val SCREEN_CHANGE_POLL_MS = 250L
    const val POST_ACTION_VERIFY_WAIT_MS = 550L
    const val LOOP_STOP_MESSAGE_HI = "स्क्रीन आगे नहीं बढ़ रही है, टास्क रोक दिया गया है।"

    fun isLauncherPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        return pkg.contains("launcher") ||
            pkg.contains("trebuchet") ||
            pkg.contains("quickstep") ||
            pkg == "com.miui.home" ||
            pkg == "com.sec.android.app.launcher" ||
            pkg == "com.oppo.launcher" ||
            pkg == "com.bbk.launcher2" ||
            pkg == "com.realme.launcher"
    }

    fun friendlyScreenNameHi(packageName: String): String {
        val pkg = packageName.trim().lowercase()
        return when {
            pkg.isEmpty() || pkg == "unknown" -> "अज्ञात स्क्रीन"
            isLauncherPackage(pkg) -> "Home Screen"
            pkg.contains("youtube") -> "YouTube"
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("meesho") -> "Meesho"
            pkg.contains("chrome") -> "Chrome"
            pkg.contains("flipkart") -> "Flipkart"
            pkg.contains("amazon") -> "Amazon"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("settings") -> "Settings"
            pkg.contains("vending") -> "Play Store"
            else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    fun buildExactStopMessageHi(
        userTitle: String,
        currentPackage: String,
        expectedApp: String = "",
        lastFailedAction: String = "",
        lastErrorNote: String = "",
        isMaxSteps: Boolean = false,
    ): String {
        val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
        val screenLabel = friendlyScreenNameHi(currentPackage)
        val cleanExpected = expectedApp.trim()
        val cleanFailed = lastFailedAction.trim().take(48)

        if (isLauncherPackage(currentPackage) && cleanExpected.isNotEmpty()) {
            return "अभी फ़ोन की Home Screen खुली है — $cleanExpected ऐप अपने आप नहीं खुल पाया, आप उसे टैप करके खोल दें।"
        }
        val missingHint = lastErrorNote.contains("not found", ignoreCase = true) ||
            lastErrorNote.contains("मिला नहीं", ignoreCase = true)
        if (cleanFailed.isNotEmpty() && missingHint) {
            return "अभी $screenLabel स्क्रीन खुली है, लेकिन '$cleanFailed' बटन स्क्रीन पर नहीं मिला — इसे आप खुद टैप कर दें।"
        }
        if (cleanFailed.isNotEmpty()) {
            return "अभी $screenLabel स्क्रीन खुली है, लेकिन '$cleanFailed' पर क्लिक करने के बाद भी स्क्रीन आगे नहीं बढ़ी।"
        }
        if (missingHint) {
            return "अभी $screenLabel स्क्रीन खुली है, लेकिन ज़रूरी बटन या बॉक्स नहीं मिला — इसे आप खुद चुन लें।"
        }
        if (isMaxSteps) {
            return "अभी $screenLabel स्क्रीन खुली है — तय कोशिशों में काम पूरा नहीं हो सका, बाकी हिस्सा आप खुद टैप कर दें।"
        }
        return "अभी $screenLabel स्क्रीन खुली है — स्क्रीन आगे नहीं बढ़ रही, कृपया अगला स्टेप खुद टैप कर दें।"
    }

    data class UiElement(
        val id: Int,
        val label: String,
        val type: String,
        val clickable: Boolean,
        val editable: Boolean,
        val enabled: Boolean,
        val bounds: String,
        val position: String = "",
        val contentDescription: String = "",
        val viewId: String = "",
        val hintText: String = "",
    )

    data class ScreenSnapshot(
        val packageName: String,
        val elements: List<UiElement>,
        val structuredText: String,
        val stateHash: String,
        val hasMeaningfulText: Boolean,
    )

    data class LastActionSignature(
        val screenPackage: String,
        val actionType: String,
        val targetKey: String,
        val screenHash: String,
        val timestampMs: Long,
    )

    sealed class GuardResult {
        data object Continue : GuardResult()
        data class StopLoop(val messageHi: String) : GuardResult()
        data class StopMaxSteps(val messageHi: String) : GuardResult()
    }

    /**
     * Tracks step count, SHA-256 screen state hashes, and last executed action signature.
     * - Stops immediately if the exact same screen repeats [maxRepeats] times or exceeds [maxSteps].
     * - Blocks repeating the exact same tap or search within [DUPLICATE_ACTION_WINDOW_MS] on an unchanged screen.
     */
    class AntiLoopGuard(
        private val maxRepeats: Int = DEFAULT_MAX_REPEATS,
        private val maxSteps: Int = DEFAULT_MAX_STEPS,
    ) {
        private var lastHash: String = ""
        private var consecutiveRepeatCount: Int = 0
        private var stepCount: Int = 0
        private val seenCounts = mutableMapOf<String, Int>()
        private var lastExecutedAction: LastActionSignature? = null

        fun reset() {
            lastHash = ""
            consecutiveRepeatCount = 0
            stepCount = 0
            seenCounts.clear()
            lastExecutedAction = null
        }

        fun recordExecutedAction(
            screenPackage: String,
            actionType: String,
            targetKey: String,
            screenHash: String,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            lastExecutedAction = LastActionSignature(
                screenPackage = screenPackage.trim().lowercase(),
                actionType = actionType.trim().lowercase(),
                targetKey = targetKey.trim().lowercase(),
                screenHash = screenHash,
                timestampMs = nowMs,
            )
        }

        fun isDuplicateAction(
            screenPackage: String,
            actionType: String,
            targetKey: String,
            screenHash: String,
            windowMs: Long = DUPLICATE_ACTION_WINDOW_MS,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            val prev = lastExecutedAction ?: return false
            val samePkg = prev.screenPackage == screenPackage.trim().lowercase()
            val sameAction = prev.actionType == actionType.trim().lowercase()
            val sameTarget = prev.targetKey == targetKey.trim().lowercase()
            val sameScreen = screenHash.isNotBlank() && prev.screenHash == screenHash
            val withinWindow = (nowMs - prev.timestampMs) in 0L..windowMs
            return samePkg && sameAction && sameTarget && sameScreen && withinWindow
        }

        fun checkScreen(stateHash: String, stepNumber: Int): GuardResult {
            stepCount = stepNumber
            if (stepCount > maxSteps) {
                return GuardResult.StopMaxSteps(LOOP_STOP_MESSAGE_HI)
            }
            if (stateHash.isBlank()) {
                return GuardResult.Continue
            }
            val totalSeen = (seenCounts[stateHash] ?: 0) + 1
            seenCounts[stateHash] = totalSeen

            if (stateHash == lastHash) {
                consecutiveRepeatCount += 1
            } else {
                lastHash = stateHash
                consecutiveRepeatCount = 1
            }

            return if (consecutiveRepeatCount > maxRepeats || totalSeen > maxRepeats + 1) {
                GuardResult.StopLoop(LOOP_STOP_MESSAGE_HI)
            } else {
                GuardResult.Continue
            }
        }
    }

    /**
     * Extracts a compact structured UI map of clickable/editable/labeled controls.
     * Explicitly preserves icon-only buttons whose `text` is empty when they have
     * `contentDescription`, `viewIdResourceName`, or `hintText`, along with screen position/bounds.
     */
    fun extractScreenSnapshot(
        root: AccessibilityNodeInfo?,
        maxNodes: Int = DEFAULT_MAX_NODES,
    ): ScreenSnapshot {
        if (root == null) {
            return ScreenSnapshot(
                packageName = "unknown",
                elements = emptyList(),
                structuredText = "",
                stateHash = sha256("empty_root"),
                hasMeaningfulText = false,
            )
        }

        val pkg = root.packageName?.toString().orEmpty().ifBlank { "unknown" }
        val rootRect = Rect()
        try {
            root.getBoundsInScreen(rootRect)
        } catch (_: Exception) {
            rootRect.setEmpty()
        }
        val elements = mutableListOf<UiElement>()
        val seenSignatures = HashSet<String>()
        val textContentBuilder = StringBuilder()

        walkNode(
            node = root,
            rootRect = rootRect,
            elements = elements,
            seenSignatures = seenSignatures,
            textContentBuilder = textContentBuilder,
            maxNodes = maxNodes,
        )

        val structuredText = buildString {
            appendLine("pkg=$pkg")
            for (el in elements) {
                val flags = buildString {
                    if (el.clickable) append("clk ")
                    if (el.editable) append("edit ")
                    if (!el.enabled) append("dis ")
                }.trim()
                append("[${el.id}] ${el.type}: \"${el.label}\"")
                if (el.contentDescription.isNotBlank() && !el.contentDescription.equals(el.label, ignoreCase = true)) {
                    append(" desc=\"${el.contentDescription}\"")
                }
                if (el.viewId.isNotBlank()) {
                    append(" id=${el.viewId}")
                }
                if (el.hintText.isNotBlank() && !el.hintText.equals(el.label, ignoreCase = true)) {
                    append(" hint=\"${el.hintText}\"")
                }
                if (flags.isNotEmpty()) append(" ($flags)")
                if (el.position.isNotEmpty()) append(" pos=${el.position}")
                append(" @${el.bounds}")
                appendLine()
            }
        }.trim()

        val hasMeaningfulText = elements.any {
            it.label.isNotBlank() || it.contentDescription.isNotBlank() ||
                it.viewId.isNotBlank() || it.hintText.isNotBlank()
        } || textContentBuilder.toString().trim().isNotEmpty()

        val hashInput = "$pkg|${
            elements.joinToString("|") {
                "${it.type}:${it.label}:${it.viewId}:${it.clickable}:${it.editable}"
            }
        }"

        return ScreenSnapshot(
            packageName = pkg,
            elements = elements,
            structuredText = structuredText,
            stateHash = sha256(hashInput),
            hasMeaningfulText = hasMeaningfulText,
        )
    }

    /**
     * Strict rule: fall back to a heavy screenshot ONLY when the extracted screen text is completely empty
     * (for example inside a game, video canvas, or custom OpenGL surface).
     */
    fun shouldFallbackToScreenshot(snapshot: ScreenSnapshot): Boolean =
        !snapshot.hasMeaningfulText

    /**
     * Hybrid Rule: evaluate Accessibility UI nodes FIRST (0 screenshots, 0 Vision API calls).
     * Fall back to a Vision screenshot ONLY when:
     * 1) Accessibility extracted no meaningful text or zero clickable controls, OR
     * 2) Accessibility got stuck or failed to find/click the needed control.
     */
    fun shouldFallbackToScreenshot(
        snapshot: ScreenSnapshot,
        clickableCount: Int,
        isAccessibilityStuck: Boolean,
    ): Boolean {
        if (!snapshot.hasMeaningfulText || clickableCount == 0) return true
        return isAccessibilityStuck
    }

    fun computeScreenHash(packageName: String, dumpText: String): String {
        val normalized = dumpText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("|")
        return sha256("$packageName|$normalized")
    }

    fun describeScreenPosition(rect: Rect, rootRect: Rect): String {
        val width = rootRect.width().takeIf { it > 0 } ?: 1080
        val height = rootRect.height().takeIf { it > 0 } ?: 2400
        val cx = rect.centerX() - rootRect.left
        val cy = rect.centerY() - rootRect.top
        val vertical = when {
            cy < height * 0.22f -> "top"
            cy > height * 0.78f -> "bottom"
            else -> "mid"
        }
        val horizontal = when {
            cx < width * 0.30f -> "left"
            cx > width * 0.70f -> "right"
            else -> "center"
        }
        return if (vertical == "mid" && horizontal == "center") "center" else "$vertical-$horizontal"
    }

    private fun walkNode(
        node: AccessibilityNodeInfo?,
        rootRect: Rect,
        elements: MutableList<UiElement>,
        seenSignatures: MutableSet<String>,
        textContentBuilder: StringBuilder,
        maxNodes: Int,
    ) {
        if (node == null || elements.size >= maxNodes) return
        val visible = try {
            node.isVisibleToUser
        } catch (_: Exception) {
            true
        }
        if (!visible) return

        val text = node.text?.toString()?.trim()?.replace("\n", " ").orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ").orEmpty()
        val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            try { node.hintText?.toString()?.trim()?.replace("\n", " ").orEmpty() } catch (_: Exception) { "" }
        } else {
            ""
        }
        val shortId = try {
            node.viewIdResourceName?.trim()?.substringAfterLast('/').orEmpty()
        } catch (_: Exception) {
            ""
        }
        val label = text.ifBlank { desc }.ifBlank { hint }.ifBlank { shortId }
        val isClickable = node.isClickable || node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_CLICK
        }
        val isEditable = node.isEditable || node.className?.toString()?.contains("EditText", ignoreCase = true) == true
        val isEnabled = node.isEnabled
        val hasIdentity = text.isNotBlank() || desc.isNotBlank() || hint.isNotBlank() || shortId.isNotBlank()

        if (label.isNotBlank() && textContentBuilder.length < 600) {
            textContentBuilder.append(label).append(' ')
        }

        // DO NOT skip clickable/editable icon-only nodes whose `text` is empty!
        if ((isClickable || isEditable) && (hasIdentity || isEditable) || text.isNotBlank() || desc.isNotBlank()) {
            val shouldRecord = if (isClickable || isEditable) {
                hasIdentity || isEditable
            } else {
                label.isNotBlank()
            }
            if (shouldRecord) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val bounds = "${rect.left},${rect.top}-${rect.right},${rect.bottom}"
                val posTag = describeScreenPosition(rect, rootRect)
                val shortType = node.className?.toString()?.substringAfterLast('.').orEmpty().ifBlank { "View" }
                val sig = "$shortType|$label|$shortId|$isClickable|$isEditable|$posTag"
                if (seenSignatures.add(sig)) {
                    elements.add(
                        UiElement(
                            id = elements.size + 1,
                            label = label.take(80),
                            type = shortType,
                            clickable = isClickable,
                            editable = isEditable,
                            enabled = isEnabled,
                            bounds = bounds,
                            position = posTag,
                            contentDescription = desc.take(60),
                            viewId = shortId.take(50),
                            hintText = hint.take(50),
                        ),
                    )
                }
            }
        }

        val childCount = try { node.childCount } catch (_: Exception) { 0 }
        for (i in 0 until childCount) {
            if (elements.size >= maxNodes) break
            walkNode(
                node = try { node.getChild(i) } catch (_: Exception) { null },
                rootRect = rootRect,
                elements = elements,
                seenSignatures = seenSignatures,
                textContentBuilder = textContentBuilder,
                maxNodes = maxNodes,
            )
        }
    }

    private fun sha256(input: String): String = try {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        digest.joinToString("") { "%02x".format(it) }.take(16)
    } catch (_: Exception) {
        input.hashCode().toString()
    }
}
