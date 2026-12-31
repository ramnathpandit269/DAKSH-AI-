package com.daksh.assistant.skills

import android.content.Context
import com.daksh.assistant.actions.ClipboardUtility
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommand
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.PendingTaskManager
import com.daksh.assistant.agent.ActiveSessionContext
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.ToolPreferences
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.device.StatQueryType
import com.daksh.assistant.memory.CachedWorkflow
import com.daksh.assistant.memory.UserNotesStore
import com.daksh.assistant.memory.WorkflowMemoryStore
import com.daksh.assistant.notifications.NotificationRadarStore
import com.daksh.assistant.notifications.RadarQuery
import com.daksh.assistant.scheduler.ParsedScheduledCommand
import com.daksh.assistant.scheduler.ScheduledActionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clean, extensible, single-source First-Match-Wins SkillRegistry for Daksh.
 *
 * Replaces duplicate/fragmented routing across Overlay, Home/Voice/Chat ViewModel,
 * and Agent Runner with 6 ordered modular skill categories:
 *  1. SYSTEM_CONTROL      (Device specs/stats + hardware/settings controls)
 *  2. TIME_ROUTINE        (Scheduled alarms, timers, reminders, delayed actions & cancel)
 *  3. COMMUNICATION       (1:1 WhatsApp Notification Radar, PendingFollowUp, Calls/WhatsApp/Share)
 *  4. POWER_USER_UTILITY  (Local Notes save/recall/delete, Clipboard read/copy, Reference face share)
 *  5. UNIVERSAL_APP_HANDS (Cached workflows, YouTube, PackageManager launch, Observe->Act->Verify)
 *  6. WEB_KNOWLEDGE       (On-demand grounded Google Search & Q&A)
 */
object SkillRegistry {

    enum class SkillCategory(val badgeHi: String) {
        SYSTEM_CONTROL("Device"),
        TIME_ROUTINE("Schedule"),
        COMMUNICATION("Comms"),
        POWER_USER_UTILITY("Utility"),
        UNIVERSAL_APP_HANDS("Apps"),
        WEB_KNOWLEDGE("Web"),
    }

    sealed interface PowerUserAction {
        data class Note(val command: UserNotesStore.NoteCommand) : PowerUserAction
        data class ClipboardOrFace(val command: ClipboardUtility.PowerUserCommand) : PowerUserAction
    }

    sealed class SkillDecision(val category: SkillCategory) {
        data object Empty : SkillDecision(SkillCategory.WEB_KNOWLEDGE)
        data class DismissActiveTask(val command: LocalCommand) : SkillDecision(SkillCategory.SYSTEM_CONTROL)
        data class DismissFollowUp(val command: LocalCommand) : SkillDecision(SkillCategory.SYSTEM_CONTROL)
        data class SameScreenFollowUp(val command: LocalCommand, val foregroundPackage: String) : SkillDecision(SkillCategory.UNIVERSAL_APP_HANDS)
        data class SafetyRefusal(val replyHi: String) : SkillDecision(SkillCategory.SYSTEM_CONTROL)

        // 1. System Info & Quick Controls
        data class DeviceStat(val statType: StatQueryType) : SkillDecision(SkillCategory.SYSTEM_CONTROL)
        data class HardwareOrSystem(val command: LocalCommand) : SkillDecision(SkillCategory.SYSTEM_CONTROL)

        // 2. Time & Routine
        data class ScheduleCancel(val rawPrompt: String) : SkillDecision(SkillCategory.TIME_ROUTINE)
        data class ScheduleCreate(val parsed: ParsedScheduledCommand) : SkillDecision(SkillCategory.TIME_ROUTINE)

        // 3. Communication
        data class NotificationRadar(val query: RadarQuery) : SkillDecision(SkillCategory.COMMUNICATION)
        data class PendingFollowUp(val rawPrompt: String) : SkillDecision(SkillCategory.COMMUNICATION)
        data object RelationConversationTrigger : SkillDecision(SkillCategory.COMMUNICATION)
        data class RelationDetailsProvided(
            val details: LocalCommandParser.ParsedRelationDetails,
            val rawPrompt: String,
        ) : SkillDecision(SkillCategory.COMMUNICATION)

        // 4. Power-User Utilities
        data class PowerUserUtility(val action: PowerUserAction) : SkillDecision(SkillCategory.POWER_USER_UTILITY)

        // 5. Universal App Hands (plus Communication send/call intents parsed deterministically)
        data class CachedAppLaunch(val workflow: CachedWorkflow) : SkillDecision(SkillCategory.UNIVERSAL_APP_HANDS)
        data class DirectAppOrAction(
            val command: LocalCommand,
            val skillCategory: SkillCategory = categoryForLocalAction(command.action.action),
        ) : SkillDecision(skillCategory)

        // Guarded tool disable
        data class ToolDisabled(val tool: DakshTool, val replyHi: String) : SkillDecision(SkillCategory.SYSTEM_CONTROL)

        // 6. On-Demand Web Knowledge
        data class OnlineChatOrLlm(val enableGoogleSearch: Boolean) : SkillDecision(SkillCategory.WEB_KNOWLEDGE)
    }

    private data class SkillContext(
        val appCtx: Context,
        val prompt: String,
        val userTitle: String,
        val isTaskRunning: Boolean,
        val allowDirectAppActions: Boolean,
        val preferSemanticLlm: Boolean,
    )

    private fun interface RegisteredSkill {
        fun match(ctx: SkillContext): SkillDecision?
    }

    private val orderedSkills: List<RegisteredSkill> = listOf(
        // Active task or relation session cancel/dismiss takes immediate priority
        RegisteredSkill { ctx ->
            val anyRunning = ctx.isTaskRunning ||
                com.daksh.assistant.agent.DakshTaskLoop.isRunningAny() ||
                ActiveSessionContext.isAwaitingRelationDetails() ||
                ActiveSessionContext.isRelationModeActive()
            if (!anyRunning) return@RegisteredSkill null
            val hwStop = LocalCommandParser.parseHardwareOrSystemOnly(ctx.prompt)
                ?: LocalCommandParser.parseBareFollowUpAction(ctx.prompt, ctx.userTitle)
            if (hwStop?.action?.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                SkillDecision.DismissActiveTask(hwStop)
            } else {
                null
            }
        },

        // Strict upfront safety boundary (UPI PIN / OTP / bank passwords / photo or video deletion)
        RegisteredSkill { ctx ->
            DakshAccessibilityService.isUnsafeUserGoal(ctx.prompt)?.let { unsafeKind ->
                SkillDecision.SafetyRefusal(
                    DakshAccessibilityService.safetyRefusalMessageHi(unsafeKind, ctx.userTitle),
                )
            }
        },

        // Smart Conversation / Relation Mode (ask who it is before replying on user's behalf)
        RegisteredSkill { ctx ->
            if (ActiveSessionContext.isAwaitingRelationDetails()) {
                SkillDecision.RelationDetailsProvided(
                    details = LocalCommandParser.parseRelationDetails(ctx.prompt),
                    rawPrompt = ctx.prompt,
                )
            } else if (LocalCommandParser.isRelationTalkTrigger(ctx.prompt)) {
                SkillDecision.RelationConversationTrigger
            } else {
                null
            }
        },

        // 1. System Info & Quick Controls (0 API calls)
        RegisteredSkill { ctx ->
            DeviceStatsReader.classify(ctx.prompt)?.let { SkillDecision.DeviceStat(it) }
        },

        // 1.5 Same-Screen Follow-Up Continuity (CRITICAL: acts directly on current foreground screen before launching anything else)
        RegisteredSkill { ctx ->
            val liveSvc = DakshAccessibilityService.instance
            val fgPkg = liveSvc?.getForegroundPackage().orEmpty()
            val inExternalApp = fgPkg.isNotBlank() && !IntentActionRouter.isSelfOrLauncherPackage(ctx.appCtx, fgPkg)
            val followUpActive = ActiveSessionContext.isFollowUpWindowActive()
            if (!inExternalApp && !followUpActive) return@RegisteredSkill null

            val followUpCmd = LocalCommandParser.parseBareFollowUpAction(ctx.prompt, ctx.userTitle)
                ?: return@RegisteredSkill null

            if (followUpCmd.action.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                SkillDecision.DismissFollowUp(followUpCmd)
            } else {
                SkillDecision.SameScreenFollowUp(
                    command = followUpCmd,
                    foregroundPackage = fgPkg.ifBlank { ActiveSessionContext.getFollowUpSnapshot().activePackage },
                )
            }
        },

        // 3. Communication (0-API local Notification Radar & Pending Follow-Up)
        RegisteredSkill { ctx ->
            NotificationRadarStore.classifyQuery(ctx.prompt)?.let { SkillDecision.NotificationRadar(it) }
        },
        RegisteredSkill { ctx ->
            if (LocalCommandParser.isStudyOrKnowledgeQuery(ctx.prompt) ||
                com.daksh.assistant.brain.SmartModelRouter.isCasualGreeting(ctx.prompt)
            ) {
                PendingTaskManager.clear()
                return@RegisteredSkill null
            }
            val pending = PendingTaskManager.getActive()
            val isPendingMatch = pending != null && (
                PendingTaskManager.looksLikeCancel(ctx.prompt) ||
                    PendingTaskManager.extractPhoneDigits(ctx.prompt) != null ||
                    PendingTaskManager.looksLikeDisambiguationReply(ctx.prompt, pending)
                )
            if (isPendingMatch && pending != null) {
                val requiredTool = if (pending.actionKind == PendingTaskManager.ACTION_KIND_CALL) {
                    DakshTool.PHONE_CONTACTS_CALLING
                } else {
                    DakshTool.WHATSAPP_TOOLS
                }
                if (!ToolPreferences.isEnabled(requiredTool, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        requiredTool,
                        ToolPreferences.disabledMessageHi(requiredTool, ctx.userTitle),
                    )
                } else {
                    SkillDecision.PendingFollowUp(ctx.prompt)
                }
            } else {
                null
            }
        },

        // Hardware / Settings / Scroll / Global Controls (0 API calls)
        RegisteredSkill { ctx ->
            LocalCommandParser.parseHardwareOrSystemOnly(ctx.prompt)?.let { hwCmd ->
                val reqTool = toolForLocalAction(hwCmd.action.action)
                if (reqTool != null && !ToolPreferences.isEnabled(reqTool, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        reqTool,
                        ToolPreferences.disabledMessageHi(reqTool, ctx.userTitle),
                    )
                } else {
                    SkillDecision.HardwareOrSystem(hwCmd)
                }
            }
        },

        // 2. Time & Routine (exact alarms, timers, reminders, delayed actions & cancel — before App Hands)
        RegisteredSkill { ctx ->
            if (ScheduledActionManager.isCancelCommand(ctx.prompt)) {
                SkillDecision.ScheduleCancel(ctx.prompt)
            } else {
                null
            }
        },
        RegisteredSkill { ctx ->
            ScheduledActionManager.parse(ctx.prompt)?.let { SkillDecision.ScheduleCreate(it) }
        },

        // 4. Power-User Utilities (local Notes/Memory, Clipboard read/copy, Reference Face share)
        RegisteredSkill { ctx ->
            UserNotesStore.classifyCommand(ctx.prompt)?.let { noteCmd ->
                SkillDecision.PowerUserUtility(PowerUserAction.Note(noteCmd))
            }
        },
        RegisteredSkill { ctx ->
            ClipboardUtility.classifyCommand(ctx.prompt)?.let { clipCmd ->
                SkillDecision.PowerUserUtility(PowerUserAction.ClipboardOrFace(clipCmd))
            }
        },

        // 5. Universal App Hands & Deterministic Communication Actions
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions) return@RegisteredSkill null
            LocalCommandParser.parseWhatsAppShareDownloadOnly(ctx.prompt)?.let { shareCmd ->
                if (!ToolPreferences.isEnabled(DakshTool.WHATSAPP_TOOLS, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        DakshTool.WHATSAPP_TOOLS,
                        ToolPreferences.disabledMessageHi(DakshTool.WHATSAPP_TOOLS, ctx.userTitle),
                    )
                } else {
                    SkillDecision.DirectAppOrAction(shareCmd, SkillCategory.COMMUNICATION)
                }
            }
        },
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions || ctx.preferSemanticLlm) return@RegisteredSkill null
            LocalCommandParser.parseFastYouTubeSearchOnly(ctx.prompt)?.let { ytCmd ->
                if (!ToolPreferences.isEnabled(DakshTool.YOUTUBE_CONTROL, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        DakshTool.YOUTUBE_CONTROL,
                        ToolPreferences.disabledMessageHi(DakshTool.YOUTUBE_CONTROL, ctx.userTitle),
                    )
                } else {
                    SkillDecision.DirectAppOrAction(ytCmd, SkillCategory.UNIVERSAL_APP_HANDS)
                }
            }
        },
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions) return@RegisteredSkill null
            WorkflowMemoryStore.lookup(ctx.appCtx, ctx.prompt)?.let { cached ->
                if (!ToolPreferences.isEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        DakshTool.UNIVERSAL_APPS_PLAY_STORE,
                        ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, ctx.userTitle),
                    )
                } else {
                    SkillDecision.CachedAppLaunch(cached)
                }
            }
        },
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions) return@RegisteredSkill null
            LocalCommandParser.parsePlayStoreDownloadTask(ctx.prompt)?.let { playCmd ->
                if (!ToolPreferences.isEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        DakshTool.UNIVERSAL_APPS_PLAY_STORE,
                        ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, ctx.userTitle),
                    )
                } else {
                    SkillDecision.DirectAppOrAction(playCmd, SkillCategory.UNIVERSAL_APP_HANDS)
                }
            }
        },
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions) return@RegisteredSkill null
            LocalCommandParser.parseLocalAppLaunchOnly(ctx.prompt)?.let { launchCmd ->
                if (!ToolPreferences.isEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        DakshTool.UNIVERSAL_APPS_PLAY_STORE,
                        ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, ctx.userTitle),
                    )
                } else {
                    SkillDecision.DirectAppOrAction(launchCmd, SkillCategory.UNIVERSAL_APP_HANDS)
                }
            }
        },
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions || ctx.preferSemanticLlm) return@RegisteredSkill null
            LocalCommandParser.parse(ctx.prompt)
                ?.takeIf { it.action.action != GeminiBrainClient.ACTION_REPLY_ONLY }
                ?.let { cmd ->
                    val reqTool = toolForLocalAction(cmd.action.action)
                    if (reqTool != null && !ToolPreferences.isEnabled(reqTool, ctx.appCtx)) {
                        SkillDecision.ToolDisabled(
                            reqTool,
                            ToolPreferences.disabledMessageHi(reqTool, ctx.userTitle),
                        )
                    } else {
                        SkillDecision.DirectAppOrAction(cmd)
                    }
                }
        },
        RegisteredSkill { ctx ->
            if (!ctx.allowDirectAppActions || ctx.preferSemanticLlm) return@RegisteredSkill null
            LocalCommandParser.parseExplicitAppOrActionFallback(ctx.appCtx, ctx.prompt)?.let { explicitCmd ->
                val reqTool = toolForLocalAction(explicitCmd.action.action)
                if (reqTool != null && !ToolPreferences.isEnabled(reqTool, ctx.appCtx)) {
                    SkillDecision.ToolDisabled(
                        reqTool,
                        ToolPreferences.disabledMessageHi(reqTool, ctx.userTitle),
                    )
                } else {
                    SkillDecision.DirectAppOrAction(explicitCmd)
                }
            }
        },

        // 6. On-Demand Web Knowledge (live web facts via grounded Search or online LLM)
        RegisteredSkill { ctx ->
            val isLiveInfo = GeminiBrainClient.isLiveInfoQuery(ctx.prompt)
            if (isLiveInfo && !ToolPreferences.isEnabled(DakshTool.GOOGLE_LIVE_SEARCH, ctx.appCtx)) {
                SkillDecision.ToolDisabled(
                    DakshTool.GOOGLE_LIVE_SEARCH,
                    ToolPreferences.disabledMessageHi(DakshTool.GOOGLE_LIVE_SEARCH, ctx.userTitle),
                )
            } else {
                SkillDecision.OnlineChatOrLlm(enableGoogleSearch = isLiveInfo)
            }
        },
    )

    fun route(
        context: Context,
        rawInput: String,
        isTaskRunning: Boolean = false,
        allowDirectAppActions: Boolean = true,
        preferSemanticLlm: Boolean = false,
    ): SkillDecision {
        val prompt = rawInput.trim()
        if (prompt.isEmpty()) return SkillDecision.Empty

        val appCtx = context.applicationContext
        val skillCtx = SkillContext(
            appCtx = appCtx,
            prompt = prompt,
            userTitle = UserPrefs.getUserTitle(appCtx),
            isTaskRunning = isTaskRunning,
            allowDirectAppActions = allowDirectAppActions,
            preferSemanticLlm = preferSemanticLlm,
        )

        for (skill in orderedSkills) {
            skill.match(skillCtx)?.let { return it }
        }
        return SkillDecision.OnlineChatOrLlm(enableGoogleSearch = false)
    }

    suspend fun executePowerUserUtility(
        context: Context,
        action: PowerUserAction,
        userTitle: String,
    ): String {
        val appCtx = context.applicationContext
        return when (action) {
            is PowerUserAction.Note -> withContext(Dispatchers.IO) {
                UserNotesStore.executeCommandIo(appCtx, action.command, userTitle)
            }

            is PowerUserAction.ClipboardOrFace -> when (val cmd = action.command) {
                ClipboardUtility.PowerUserCommand.ReadClipboard ->
                    ClipboardUtility.readClipboard(appCtx, userTitle)

                is ClipboardUtility.PowerUserCommand.CopyExplicitText ->
                    ClipboardUtility.copyToClipboardVerified(
                        context = appCtx,
                        label = "DAKSH Text",
                        textToCopy = cmd.text,
                        userTitle = userTitle,
                        isLastReply = false,
                    )

                ClipboardUtility.PowerUserCommand.CopyLastReply -> {
                    val lastReply = withContext(Dispatchers.IO) {
                        ClipboardUtility.fetchLastAssistantReplyIo(appCtx)
                    }
                    ClipboardUtility.copyToClipboardVerified(
                        context = appCtx,
                        label = "DAKSH Reply",
                        textToCopy = lastReply,
                        userTitle = userTitle,
                        isLastReply = true,
                    )
                }

                is ClipboardUtility.PowerUserCommand.ShareReferenceFace -> {
                    val lastReply = withContext(Dispatchers.IO) {
                        ClipboardUtility.fetchLastAssistantReplyIo(appCtx)
                    }
                    ClipboardUtility.shareSavedReferenceFace(
                        context = appCtx,
                        command = cmd,
                        lastReplyText = lastReply,
                        userTitle = userTitle,
                    )
                }
            }
        }
    }

    fun toolForLocalAction(action: String): DakshTool? = when (action) {
        LocalCommandParser.ACTION_SET_ALARM,
        LocalCommandParser.ACTION_DISMISS_ALARM,
        LocalCommandParser.ACTION_SET_TIMER,
        LocalCommandParser.ACTION_DISMISS_TIMER,
        LocalCommandParser.ACTION_SET_REMINDER,
        -> DakshTool.ALARMS_TIMERS_CALENDAR

        LocalCommandParser.ACTION_TAKE_SELFIE,
        LocalCommandParser.ACTION_TAKE_PHOTO,
        -> DakshTool.CAMERA_SELFIE

        LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
        LocalCommandParser.ACTION_WHATSAPP_TYPE_SEND,
        LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD,
        -> DakshTool.WHATSAPP_TOOLS

        LocalCommandParser.ACTION_YOUTUBE_SEARCH,
        LocalCommandParser.ACTION_YOUTUBE_COMMENT,
        -> DakshTool.YOUTUBE_CONTROL

        GeminiBrainClient.ACTION_CALL,
        -> DakshTool.PHONE_CONTACTS_CALLING

        LocalCommandParser.ACTION_OPEN_APP,
        LocalCommandParser.ACTION_GMAIL,
        GeminiBrainClient.ACTION_CHROME,
        GeminiBrainClient.ACTION_APP_TASK,
        -> DakshTool.UNIVERSAL_APPS_PLAY_STORE

        else -> null
    }

    private fun categoryForLocalAction(action: String): SkillCategory = when (action) {
        LocalCommandParser.ACTION_SET_ALARM,
        LocalCommandParser.ACTION_DISMISS_ALARM,
        LocalCommandParser.ACTION_SET_TIMER,
        LocalCommandParser.ACTION_DISMISS_TIMER,
        LocalCommandParser.ACTION_SET_REMINDER,
        -> SkillCategory.TIME_ROUTINE

        LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
        LocalCommandParser.ACTION_WHATSAPP_TYPE_SEND,
        LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD,
        LocalCommandParser.ACTION_GMAIL,
        GeminiBrainClient.ACTION_CALL,
        -> SkillCategory.COMMUNICATION

        LocalCommandParser.ACTION_OPEN_APP,
        LocalCommandParser.ACTION_YOUTUBE_SEARCH,
        LocalCommandParser.ACTION_YOUTUBE_COMMENT,
        LocalCommandParser.ACTION_IN_APP_CLICK_TARGET,
        GeminiBrainClient.ACTION_CHROME,
        GeminiBrainClient.ACTION_APP_TASK,
        -> SkillCategory.UNIVERSAL_APP_HANDS

        else -> SkillCategory.SYSTEM_CONTROL
    }
}
