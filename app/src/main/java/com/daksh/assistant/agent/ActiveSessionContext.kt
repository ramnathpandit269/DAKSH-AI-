package com.daksh.assistant.agent

/**
 * Lightweight active-task session memory shared across Gemini calls during a session.
 * Keeps Daksh aware of the original user goal, locked action type, why the current app
 * or website was opened, recent completed steps, and the latest visible screen summary.
 */
object ActiveSessionContext {

    const val ACTION_LOCK_NONE = ""
    const val ACTION_LOCK_VIDEO_CALL = "VIDEO_CALL"
    const val ACTION_LOCK_VOICE_CALL = "VOICE_CALL"
    const val ACTION_LOCK_READ_MESSAGE = "READ_MESSAGE"
    const val ACTION_LOCK_SEND_MESSAGE = "SEND_MESSAGE"
    const val ACTION_LOCK_GOAL_TOOL = "GOAL_TOOL"

    private const val MAX_RECENT_STEPS = 5
    private const val MAX_SCREEN_SUMMARY_CHARS = 280

    data class Snapshot(
        val originalGoal: String = "",
        val lockedActionType: String = ACTION_LOCK_NONE,
        val currentAppOrSite: String = "",
        val reasonOpened: String = "",
        val recentSteps: List<String> = emptyList(),
        val lastScreenSummary: String = "",
    ) {
        val isActive: Boolean get() = originalGoal.isNotBlank()
    }

    private val lock = Any()
    private var originalGoal: String = ""
    private var lockedActionType: String = ACTION_LOCK_NONE
    private var currentAppOrSite: String = ""
    private var reasonOpened: String = ""
    private val recentSteps = ArrayDeque<String>()
    private var lastScreenSummary: String = ""

    fun startSession(
        goal: String,
        lockedAction: String = ACTION_LOCK_NONE,
        appOrSite: String = "",
        reason: String = "",
    ) {
        synchronized(lock) {
            originalGoal = goal.trim().take(280)
            lockedActionType = lockedAction.trim().uppercase()
            currentAppOrSite = appOrSite.trim().take(80)
            reasonOpened = reason.trim().take(180)
            recentSteps.clear()
            lastScreenSummary = ""
        }
    }

    fun updateAppOrSite(appOrSite: String, reason: String = "") {
        synchronized(lock) {
            if (appOrSite.isNotBlank()) {
                currentAppOrSite = appOrSite.trim().take(80)
            }
            if (reason.isNotBlank()) {
                reasonOpened = reason.trim().take(180)
            }
        }
    }

    fun recordStep(stepSummary: String) {
        val clean = stepSummary.replace(Regex("\\s+"), " ").trim().take(120)
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (recentSteps.lastOrNull() == clean) return
            recentSteps.addLast(clean)
            while (recentSteps.size > MAX_RECENT_STEPS) {
                recentSteps.removeFirst()
            }
        }
    }

    fun updateScreenSummary(summary: String) {
        val clean = summary.replace(Regex("\\s+"), " ").trim().take(MAX_SCREEN_SUMMARY_CHARS)
        synchronized(lock) {
            lastScreenSummary = clean
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            originalGoal = originalGoal,
            lockedActionType = lockedActionType,
            currentAppOrSite = currentAppOrSite,
            reasonOpened = reasonOpened,
            recentSteps = recentSteps.toList(),
            lastScreenSummary = lastScreenSummary,
        )
    }

    fun clear() {
        synchronized(lock) {
            originalGoal = ""
            lockedActionType = ACTION_LOCK_NONE
            currentAppOrSite = ""
            reasonOpened = ""
            recentSteps.clear()
            lastScreenSummary = ""
        }
    }

    fun formatForPrompt(): String {
        val snap = snapshot()
        if (!snap.isActive) return ""
        return buildString {
            appendLine("ACTIVE SESSION MEMORY:")
            appendLine("- Original goal: ${snap.originalGoal}")
            if (snap.lockedActionType.isNotBlank()) {
                appendLine("- Locked action type: ${snap.lockedActionType}")
            }
            if (snap.currentAppOrSite.isNotBlank()) {
                appendLine("- Current app/site: ${snap.currentAppOrSite}")
            }
            if (snap.reasonOpened.isNotBlank()) {
                appendLine("- Why opened: ${snap.reasonOpened}")
            }
            if (snap.recentSteps.isNotEmpty()) {
                appendLine("- Recent completed steps: ${snap.recentSteps.joinToString(" -> ")}")
            }
            if (snap.lastScreenSummary.isNotBlank()) {
                append("- Current screen summary: ${snap.lastScreenSummary}")
            }
        }.trim()
    }
}
