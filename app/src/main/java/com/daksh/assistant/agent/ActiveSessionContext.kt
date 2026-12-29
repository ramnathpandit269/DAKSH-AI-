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
    const val ACTION_LOCK_SHOPPING = "SHOPPING"

    private const val MAX_RECENT_STEPS = 5
    private const val MAX_SCREEN_SUMMARY_CHARS = 180

    data class ActionAttempt(
        val action: String,
        val targetLabel: String,
        val screenBefore: String,
        val screenAfter: String,
        val changedScreen: Boolean,
    )

    data class FollowUpSnapshot(
        val lastOpenedApp: String = "",
        val activePackage: String = "",
        val awaitingFollowUp: Boolean = false,
    )

    data class RelationContextSnapshot(
        val awaitingRelationDetails: Boolean = false,
        val active: Boolean = false,
        val personName: String = "",
        val relationship: String = "",
        val tone: String = "",
        val rawNote: String = "",
    )

    data class Snapshot(
        val originalGoal: String = "",
        val lockedActionType: String = ACTION_LOCK_NONE,
        val currentAppOrSite: String = "",
        val reasonOpened: String = "",
        val recentSteps: List<String> = emptyList(),
        val recentAttempts: List<ActionAttempt> = emptyList(),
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
    private val recentAttempts = ArrayDeque<ActionAttempt>()
    private var lastScreenSummary: String = ""

    @Volatile
    private var lastOpenedApp: String = ""

    @Volatile
    private var activePackage: String = ""

    @Volatile
    private var awaitingFollowUp: Boolean = false

    @Volatile
    private var followUpExpiresAtMs: Long = 0L

    private const val RELATION_TTL_MS = 20 * 60_000L

    @Volatile
    private var awaitingRelationDetails: Boolean = false

    @Volatile
    private var relationActive: Boolean = false

    @Volatile
    private var relationPersonName: String = ""

    @Volatile
    private var relationType: String = ""

    @Volatile
    private var relationTone: String = ""

    @Volatile
    private var relationRawNote: String = ""

    @Volatile
    private var relationExpiresAtMs: Long = 0L

    fun startAwaitingRelation() {
        synchronized(lock) {
            awaitingRelationDetails = true
            relationActive = false
            relationPersonName = ""
            relationType = ""
            relationTone = ""
            relationRawNote = ""
            relationExpiresAtMs = System.currentTimeMillis() + RELATION_TTL_MS
        }
    }

    fun isAwaitingRelationDetails(): Boolean {
        synchronized(lock) {
            if (!awaitingRelationDetails) return false
            if (System.currentTimeMillis() >= relationExpiresAtMs) {
                clearRelationLocked()
                return false
            }
            return true
        }
    }

    fun activateRelation(
        relationship: String,
        personName: String = "",
        tone: String = "",
        rawNote: String = "",
    ) {
        synchronized(lock) {
            awaitingRelationDetails = false
            relationActive = true
            relationPersonName = personName.trim().take(60)
            relationType = relationship.trim().take(120)
            relationTone = tone.trim().take(80)
            relationRawNote = rawNote.trim().take(200)
            relationExpiresAtMs = System.currentTimeMillis() + RELATION_TTL_MS
        }
    }

    fun isRelationModeActive(): Boolean {
        synchronized(lock) {
            if (!relationActive) return false
            if (System.currentTimeMillis() >= relationExpiresAtMs) {
                clearRelationLocked()
                return false
            }
            return true
        }
    }

    fun getRelationSnapshot(): RelationContextSnapshot = synchronized(lock) {
        val expired = System.currentTimeMillis() >= relationExpiresAtMs
        if (expired) {
            clearRelationLocked()
        }
        RelationContextSnapshot(
            awaitingRelationDetails = awaitingRelationDetails,
            active = relationActive,
            personName = relationPersonName,
            relationship = relationType,
            tone = relationTone,
            rawNote = relationRawNote,
        )
    }

    fun clearRelation() {
        synchronized(lock) {
            clearRelationLocked()
        }
    }

    private fun clearRelationLocked() {
        awaitingRelationDetails = false
        relationActive = false
        relationPersonName = ""
        relationType = ""
        relationTone = ""
        relationRawNote = ""
        relationExpiresAtMs = 0L
    }

    fun formatRelationPromptBlock(): String {
        val rel = getRelationSnapshot()
        if (!rel.active) return ""
        return buildString {
            appendLine("ACTIVE CONVERSATION / RELATION MODE (talk respectfully on the user's behalf):")
            if (rel.personName.isNotBlank()) appendLine("- Speaking with: ${rel.personName}")
            if (rel.relationship.isNotBlank()) appendLine("- Relationship to user: ${rel.relationship}")
            if (rel.tone.isNotBlank()) appendLine("- Required tone: ${rel.tone}")
            if (rel.rawNote.isNotBlank()) appendLine("- User instruction: ${rel.rawNote}")
            append("Reply naturally and appropriately to what the other person says in that relationship/tone. If anything important or unclear arises, politely ask the user.")
        }.trim()
    }

    fun startSession(
        goal: String,
        lockedAction: String = ACTION_LOCK_NONE,
        appOrSite: String = "",
        reason: String = "",
    ) {
        synchronized(lock) {
            originalGoal = goal.trim().take(240)
            lockedActionType = lockedAction.trim().uppercase()
            currentAppOrSite = appOrSite.trim().take(60)
            reasonOpened = reason.trim().take(140)
            recentSteps.clear()
            recentAttempts.clear()
            lastScreenSummary = ""
        }
    }

    fun setFollowUpApp(
        appLabel: String,
        packageName: String,
        ttlMs: Long = 180_000L,
    ) {
        synchronized(lock) {
            if (appLabel.isNotBlank()) {
                lastOpenedApp = appLabel.trim().take(60)
            }
            if (packageName.isNotBlank()) {
                activePackage = packageName.trim().take(120)
            }
            awaitingFollowUp = activePackage.isNotBlank() || lastOpenedApp.isNotBlank()
            followUpExpiresAtMs = if (awaitingFollowUp) System.currentTimeMillis() + ttlMs.coerceAtLeast(10_000L) else 0L
        }
    }

    fun refreshFollowUpWindow(ttlMs: Long = 180_000L) {
        synchronized(lock) {
            if (activePackage.isNotBlank() || lastOpenedApp.isNotBlank()) {
                awaitingFollowUp = true
                followUpExpiresAtMs = System.currentTimeMillis() + ttlMs.coerceAtLeast(10_000L)
            }
        }
    }

    fun isFollowUpWindowActive(): Boolean {
        synchronized(lock) {
            if (!awaitingFollowUp) return false
            if (System.currentTimeMillis() >= followUpExpiresAtMs) {
                awaitingFollowUp = false
                return false
            }
            return true
        }
    }

    fun getFollowUpSnapshot(): FollowUpSnapshot = synchronized(lock) {
        val active = isFollowUpWindowActive()
        FollowUpSnapshot(
            lastOpenedApp = if (active) lastOpenedApp else "",
            activePackage = if (active) activePackage else "",
            awaitingFollowUp = active,
        )
    }

    fun clearFollowUp() {
        synchronized(lock) {
            lastOpenedApp = ""
            activePackage = ""
            awaitingFollowUp = false
            followUpExpiresAtMs = 0L
        }
    }

    fun updateAppOrSite(appOrSite: String, reason: String = "") {
        synchronized(lock) {
            if (appOrSite.isNotBlank()) {
                currentAppOrSite = appOrSite.trim().take(60)
            }
            if (reason.isNotBlank()) {
                reasonOpened = reason.trim().take(140)
            }
        }
    }

    fun recordStep(stepSummary: String) {
        val clean = stepSummary.replace(Regex("\\s+"), " ").trim().take(100)
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (recentSteps.lastOrNull() == clean) return
            recentSteps.addLast(clean)
            while (recentSteps.size > MAX_RECENT_STEPS) {
                recentSteps.removeFirst()
            }
        }
    }

    fun recordActionAttempt(
        action: String,
        targetLabel: String,
        screenBefore: String,
        screenAfter: String,
    ) {
        val cleanAction = action.trim().uppercase().take(20)
        val cleanTarget = targetLabel.replace(Regex("\\s+"), " ").trim().take(36)
        val beforeShort = shortSig(screenBefore)
        val afterShort = shortSig(screenAfter)
        val changed = screenBefore != screenAfter
        val attempt = ActionAttempt(
            action = cleanAction,
            targetLabel = cleanTarget,
            screenBefore = beforeShort,
            screenAfter = afterShort,
            changedScreen = changed,
        )
        synchronized(lock) {
            recentAttempts.addLast(attempt)
            while (recentAttempts.size > MAX_RECENT_STEPS) {
                recentAttempts.removeFirst()
            }
        }
    }

    fun hasFailedOnCurrentScreen(
        action: String,
        targetLabel: String,
        currentScreenSig: String,
    ): Boolean {
        val cleanAction = action.trim().uppercase()
        val cleanTarget = targetLabel.replace(Regex("\\s+"), " ").trim().lowercase()
        val currentShort = shortSig(currentScreenSig)
        return synchronized(lock) {
            recentAttempts.any { attempt ->
                !attempt.changedScreen &&
                    attempt.action == cleanAction &&
                    attempt.screenBefore == currentShort &&
                    attempt.targetLabel.lowercase() == cleanTarget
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
            recentAttempts = recentAttempts.toList(),
            lastScreenSummary = lastScreenSummary,
        )
    }

    fun clearTaskProgressKeepFollowUp() {
        synchronized(lock) {
            originalGoal = ""
            lockedActionType = ACTION_LOCK_NONE
            currentAppOrSite = ""
            reasonOpened = ""
            recentSteps.clear()
            recentAttempts.clear()
            lastScreenSummary = ""
        }
    }

    fun clear() {
        synchronized(lock) {
            originalGoal = ""
            lockedActionType = ACTION_LOCK_NONE
            currentAppOrSite = ""
            reasonOpened = ""
            recentSteps.clear()
            recentAttempts.clear()
            lastScreenSummary = ""
            lastOpenedApp = ""
            activePackage = ""
            awaitingFollowUp = false
            followUpExpiresAtMs = 0L
            clearRelationLocked()
        }
    }

    private fun shortSig(raw: String): String =
        raw.substringAfterLast(':').take(6).ifBlank { raw.take(6) }

    fun formatForPrompt(): String {
        val snap = snapshot()
        val relationBlock = formatRelationPromptBlock()
        if (!snap.isActive && relationBlock.isBlank()) return ""
        return buildString {
            if (snap.isActive) {
                appendLine("SESSION:")
                appendLine("goal: ${snap.originalGoal}")
                if (snap.lockedActionType.isNotBlank()) {
                    appendLine("lock: ${snap.lockedActionType}")
                }
                if (snap.currentAppOrSite.isNotBlank()) {
                    appendLine("app: ${snap.currentAppOrSite}")
                }
                if (snap.reasonOpened.isNotBlank()) {
                    appendLine("why: ${snap.reasonOpened}")
                }
                if (snap.recentAttempts.isNotEmpty()) {
                    val formatted = snap.recentAttempts.joinToString(" | ") { a ->
                        val tgt = if (a.targetLabel.isNotBlank()) " '${a.targetLabel}'" else ""
                        val outcome = if (a.changedScreen) "OK" else "FAILED(no change-DO NOT REPEAT)"
                        "${a.action}$tgt [${a.screenBefore}->${a.screenAfter} $outcome]"
                    }
                    appendLine("last5: $formatted")
                } else if (snap.recentSteps.isNotEmpty()) {
                    appendLine("last5: ${snap.recentSteps.joinToString(" -> ")}")
                }
                if (snap.lastScreenSummary.isNotBlank()) {
                    appendLine("screen: ${snap.lastScreenSummary}")
                }
            }
            if (relationBlock.isNotBlank()) {
                append(relationBlock)
            }
        }.trim()
    }
}
