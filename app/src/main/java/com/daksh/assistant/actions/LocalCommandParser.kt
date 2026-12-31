package com.daksh.assistant.actions

import android.content.Context
import android.content.Intent
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.media.DownloadsShareHelper
import com.daksh.assistant.memory.WorkflowMemoryStore
import com.daksh.assistant.scheduler.ScheduledActionManager

data class LocalCommand(
    val action: DakshAction,
    val shouldMinimize: Boolean = false,
)

object LocalCommandParser {

    // Local 0-API action codes executed directly by IntentActionRouter
    const val ACTION_OPEN_APP = "OPEN_APP"
    const val ACTION_TORCH_ON = "TORCH_ON"
    const val ACTION_TORCH_OFF = "TORCH_OFF"
    const val ACTION_VOLUME_UP = "VOLUME_UP"
    const val ACTION_VOLUME_DOWN = "VOLUME_DOWN"
    const val ACTION_VOLUME_MAX = "VOLUME_MAX"
    const val ACTION_VOLUME_MUTE = "VOLUME_MUTE"
    const val ACTION_OPEN_SETTINGS = "OPEN_SETTINGS"
    const val ACTION_GLOBAL_ACTION = "GLOBAL_ACTION"
    const val ACTION_SET_ALARM = "SET_ALARM"
    const val ACTION_DISMISS_ALARM = "DISMISS_ALARM"
    const val ACTION_SET_TIMER = "SET_TIMER"
    const val ACTION_DISMISS_TIMER = "DISMISS_TIMER"
    const val ACTION_SET_REMINDER = "SET_REMINDER"
    const val ACTION_BRIGHTNESS_UP = "BRIGHTNESS_UP"
    const val ACTION_BRIGHTNESS_DOWN = "BRIGHTNESS_DOWN"
    const val ACTION_BRIGHTNESS_MAX = "BRIGHTNESS_MAX"
    const val ACTION_BRIGHTNESS_LOW = "BRIGHTNESS_LOW"
    const val ACTION_YOUTUBE_SEARCH = "YOUTUBE_SEARCH"
    const val ACTION_WHATSAPP_MESSAGE = "WHATSAPP_MESSAGE"
    const val ACTION_WHATSAPP_TYPE_SEND = "WHATSAPP_TYPE_SEND"
    const val ACTION_WHATSAPP_SHARE_DOWNLOAD = "WHATSAPP_SHARE_DOWNLOAD"
    const val ACTION_DISMISS_FOLLOW_UP = "DISMISS_FOLLOW_UP"
    const val ACTION_IN_APP_SCROLL = "IN_APP_SCROLL"
    const val ACTION_IN_APP_SEARCH = "IN_APP_SEARCH"
    const val ACTION_IN_APP_CLICK_FIRST = "IN_APP_CLICK_FIRST"
    const val ACTION_IN_APP_CLICK_TARGET = "IN_APP_CLICK_TARGET"
    const val ACTION_YOUTUBE_COMMENT = "YOUTUBE_COMMENT"
    const val ACTION_GMAIL = "OPEN_GMAIL"
    const val ACTION_MEDIA_PAUSE = "MEDIA_PAUSE"
    const val ACTION_READ_NOTIFICATIONS = "READ_NOTIFICATIONS"
    const val ACTION_TAKE_SELFIE = "TAKE_SELFIE"
    const val ACTION_TAKE_PHOTO = "TAKE_PHOTO"
    const val REMINDER_SEPARATOR = "||"
    const val WHATSAPP_TARGET_SEPARATOR = "||"
    const val YOUTUBE_AUTOPLAY_MARKER = "||AUTOPLAY"
    const val YOUTUBE_CHANNEL_LATEST_MARKER = "||CHANNEL_LATEST"
    const val YOUTUBE_ASK_MARKER = "||ASK_AFTER_SEARCH"
    const val PLAY_STORE_SEARCH_PREFIX = "playstore_search:"
    const val RELATION_ASK_PROMPT_HI = "यह कौन हैं और आपके क्या लगते हैं? मुझे इनसे किस लहजे में बात करनी है?"
    private val YOUTUBE_INDEX_MARKER_REGEX = Regex("""__YT_IDX_(\d+)__""")

    fun buildYouTubeTargetWithMarkers(parsed: QueryCleaner.ParsedYouTubeCommand): String = buildString {
        append(parsed.searchQuery)
        if (parsed.autoPlay) append(YOUTUBE_AUTOPLAY_MARKER)
        if (parsed.preferChannelLatest) append(YOUTUBE_CHANNEL_LATEST_MARKER)
        if (parsed.askAfterSearch) append(YOUTUBE_ASK_MARKER)
        if (parsed.targetIndex > 1) append(" __YT_IDX_${parsed.targetIndex}__")
    }

    fun extractYouTubeIndexFromTarget(rawTarget: String): Int? =
        YOUTUBE_INDEX_MARKER_REGEX.find(rawTarget)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private const val PURPOSE_REPLY_HI =
        "मुझे अक्षय कुमार ने कोडिंग, पढ़ाई में मदद और आपके मोबाइल के स्मार्ट काम तेज़ी से पूरा करने के लिए बनाया है।"

    fun bestMatchingCandidate(candidates: List<String>): Pair<String, LocalCommand?> {
        val cleanedList = candidates.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedList.isEmpty()) return "" to null
        // Pass 1: exact / typo-normalized full command parse across all STT candidates
        for (candidate in cleanedList) {
            val parsed = parse(candidate)
            if (parsed != null) {
                return candidate to parsed
            }
        }
        // Pass 2: fuzzy known-app match across all STT candidates (handles bare/noisy app names)
        for (candidate in cleanedList) {
            val fuzzy = parseKnownAppAliasOrFuzzy(candidate)
            if (fuzzy != null) {
                return candidate to fuzzy
            }
        }
        return cleanedList[0] to null
    }

    /**
     * Parses ONLY deterministic device/hardware controls (torch, volume, dismissal,
     * notification reader, global actions, settings panels, alarms, timers) without
     * intercepting chat, WhatsApp, YouTube, calls, or app launches.
     */
    fun parseHardwareOrSystemOnly(rawInput: String): LocalCommand? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null
        val normalizedInput = normalizeHindiSttTypos(input)
        val lower = normalizedInput.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val title = UserPrefs.getUserTitle()

        com.daksh.assistant.automation.DakshAccessibilityService.isUnsafeUserGoal(input)?.let { kind ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = com.daksh.assistant.automation.DakshAccessibilityService.safetyRefusalMessageHi(kind, title),
                    action = GeminiBrainClient.ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        if (isPureQuestionWithoutActionVerb(lower, latin)) {
            return null
        }

        if (matchesTorchOff(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, टॉर्च बंद कर दी।", ACTION_TORCH_OFF, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesTorchOn(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, टॉर्च चालू कर दी।", ACTION_TORCH_ON, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeMax(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, आवाज़ फुल कर दी।", ACTION_VOLUME_MAX, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeMute(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, आवाज़ म्यूट कर दी।", ACTION_VOLUME_MUTE, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeUp(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, आवाज़ बढ़ा दी।", ACTION_VOLUME_UP, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeDown(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, आवाज़ कम कर दी।", ACTION_VOLUME_DOWN, "", false),
                shouldMinimize = false,
            )
        }
        if (isDismissalTrigger(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, ठीक है।", ACTION_DISMISS_FOLLOW_UP, "", false),
                shouldMinimize = false,
            )
        }
        if (isReadNotificationsCommand(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, पर्सनल मैसेज चेक कर रहा हूँ।", ACTION_READ_NOTIFICATIONS, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesTakeSelfie(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    "अच्छा सा पोज़ दे दीजिए, $title—अभी खींच रहा हूँ!",
                    ACTION_TAKE_SELFIE,
                    "FRONT",
                    false,
                ),
                shouldMinimize = true,
            )
        }
        if (matchesTakePhoto(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    "अच्छा सा पोज़ दे दीजिए, $title—अभी खींच रहा हूँ!",
                    ACTION_TAKE_PHOTO,
                    "BACK",
                    false,
                ),
                shouldMinimize = true,
            )
        }
        parseInAppScroll(lower, latin)?.let { direction ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (direction == "DOWN") "नीचे स्क्रॉल कर दिया $title।" else "ऊपर स्क्रॉल कर दिया $title।",
                    action = ACTION_IN_APP_SCROLL,
                    target = direction,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }
        parseInAppClickOrdinal(lower, latin)?.let { ordinal ->
            val ordLabel = when (ordinal) {
                2 -> "दूसरा"
                3 -> "तीसरा"
                4 -> "चौथा"
                else -> "पहला"
            }
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी $title, $ordLabel चला रहा हूँ।",
                    action = ACTION_IN_APP_CLICK_FIRST,
                    target = ordinal.toString(),
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }
        detectGlobalAction(lower, latin)?.let { globalKey ->
            return LocalCommand(
                action = DakshAction("जी $title, कर दिया।", ACTION_GLOBAL_ACTION, globalKey, false),
                shouldMinimize = globalKey == "HOME" || globalKey == "RECENTS",
            )
        }
        detectBrightnessCommand(lower, latin)?.let { brightnessAction ->
            val reply = when (brightnessAction) {
                ACTION_BRIGHTNESS_MAX -> "जी $title, ब्राइटनेस फुल कर रहा हूँ।"
                ACTION_BRIGHTNESS_LOW -> "जी $title, ब्राइटनेस कम कर रहा हूँ।"
                ACTION_BRIGHTNESS_UP -> "जी $title, ब्राइटनेस बढ़ा रहा हूँ।"
                else -> "जी $title, ब्राइटनेस कम कर रहा हूँ।"
            }
            return LocalCommand(
                action = DakshAction(reply, brightnessAction, "", false),
                shouldMinimize = false,
            )
        }
        detectSettingsPanel(lower, latin)?.let { settingsKey ->
            return LocalCommand(
                action = DakshAction("जी $title, सेटिंग्स खोल रहा हूँ।", ACTION_OPEN_SETTINGS, settingsKey, false),
                shouldMinimize = true,
            )
        }
        if (matchesDismissAlarm(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, अलार्म बंद कर रहा हूँ।", ACTION_DISMISS_ALARM, "", false),
                shouldMinimize = true,
            )
        }
        if (matchesDismissTimer(lower, latin)) {
            return LocalCommand(
                action = DakshAction("जी $title, टाइमर बंद कर रहा हूँ।", ACTION_DISMISS_TIMER, "", false),
                shouldMinimize = true,
            )
        }
        parseAlarm(lower, latin)?.let { (hour, minute) ->
            return LocalCommand(
                action = DakshAction("जी $title, अलार्म सेट कर रहा हूँ।", ACTION_SET_ALARM, "$hour:$minute", false),
                shouldMinimize = true,
            )
        }
        parseTimerSeconds(lower, latin)?.let { seconds ->
            return LocalCommand(
                action = DakshAction("जी $title, टाइमर लगा रहा हूँ।", ACTION_SET_TIMER, seconds.toString(), false),
                shouldMinimize = true,
            )
        }
        parseReminder(normalizedInput, lower, latin)?.let { (reminderTitle, startTimeMs) ->
            return LocalCommand(
                action = DakshAction(
                    "जी $title, रिमाइंडर सेट करने के लिए कैलेंडर खोल रहा हूँ।",
                    ACTION_SET_REMINDER,
                    "$reminderTitle$REMINDER_SEPARATOR$startTimeMs",
                    false,
                ),
                shouldMinimize = true,
            )
        }
        return null
    }

    /**
     * Parses short deictic / follow-up commands while an external app is foreground or
     * a post-launch follow-up window is active:
     * - "scroll", "scroll down", "इसको स्क्रॉल करो", "नीचे करो"
     * - "scroll up", "ऊपर करो"
     * - "back", "go back", "वापस"
     * - "open first one", "click first video", "पहला वाला खोलो"
     * - "pause", "pause it", "रोको"
     * - "done", "stop", "बस", "हो गया" -> ACTION_DISMISS_FOLLOW_UP
     */
    fun parseBareFollowUpAction(raw: String, title: String = UserPrefs.getUserTitle()): LocalCommand? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null
        val normalized = normalizeHindiSttTypos(cleaned)
        val lower = normalized.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size > 12) return null

        if (isDismissalTrigger(lower, latin) ||
            lower == "बस" ||
            latin == "bas" ||
            latin == "done" ||
            latin == "ok done"
        ) {
            return LocalCommand(
                action = DakshAction("Done, $title.", ACTION_DISMISS_FOLLOW_UP, "", false),
                shouldMinimize = false,
            )
        }

        val wantsUp = hasAny(lower, "ऊपर", "scroll up") || hasAny(latin, "scroll up", "upar", "oopar")
        val wantsScroll = hasAny(lower, "स्क्रॉल", "नीचे", "अगला", "नेक्स्ट") ||
            hasAny(latin, "scroll", "niche", "neeche", "next reel", "next video", "swipe down") ||
            lower == "next"
        if (wantsScroll || wantsUp) {
            val dir = if (wantsUp) "UP" else "DOWN"
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (dir == "UP") "Scrolled up, $title." else "Scrolled down, $title.",
                    action = ACTION_IN_APP_SCROLL,
                    target = dir,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        if (hasAny(lower, "वापस", "पीछे जाओ", "बैक") ||
            hasAny(latin, "go back", "wapas", "vapas", "piche") ||
            latin == "back"
        ) {
            return LocalCommand(
                action = DakshAction("Going back, $title.", ACTION_GLOBAL_ACTION, "BACK", false),
                shouldMinimize = false,
            )
        }

        parseYouTubeCommentText(cleaned, lower, latin)?.let { commentText ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "वीडियो पर कमेंट कर रहा हूँ।",
                    action = ACTION_YOUTUBE_COMMENT,
                    target = commentText,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        parseInAppClickTarget(cleaned, lower, latin)?.let { clickTarget ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "$clickTarget पर क्लिक कर रहा हूँ।",
                    action = ACTION_IN_APP_CLICK_TARGET,
                    target = clickTarget,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        parseInAppClickOrdinal(lower, latin)?.let { ordinal ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "Opening item #$ordinal, $title.",
                    action = ACTION_IN_APP_CLICK_FIRST,
                    target = ordinal.toString(),
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        val wantsPause = lower == "pause" ||
            latin == "pause" ||
            hasAny(latin, "pause video", "pause it", "pause this", "video pause", "roko") ||
            hasAny(lower, "पॉज़", "वीडियो रोको", "रोको")
        if (wantsPause) {
            return LocalCommand(
                action = DakshAction("Paused, $title.", ACTION_MEDIA_PAUSE, "", false),
                shouldMinimize = false,
            )
        }

        return null
    }

    /**
     * 0ms local fallback for identity, creator/owner, and purpose/capabilities questions.
     * Invoked when OFFLINE or when ALL Gemini API models fail/429.
     * When ONLINE, these questions are routed directly to the Gemini API instead.
     */
    fun parseOfflineIdentityFallback(
        rawInput: String,
        userTitle: String = UserPrefs.getUserTitle(),
    ): DakshAction? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null
        val normalizedInput = normalizeHindiSttTypos(input)
        val lower = normalizedInput.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val title = userTitle.trim().ifBlank { UserPrefs.DEFAULT_USER_TITLE }

        if (isCreatorQuestion(lower, latin)) {
            val activePersona = PersonaRegistry.getActivePersona()
            return DakshAction(
                replyHi = PersonaRegistry.creatorIdentityReply(activePersona),
                action = GeminiBrainClient.ACTION_REPLY_ONLY,
                target = "",
                needsConfirm = false,
            )
        }
        if (isPurposeQuestion(lower, latin)) {
            return DakshAction(
                replyHi = PURPOSE_REPLY_HI,
                action = GeminiBrainClient.ACTION_REPLY_ONLY,
                target = "",
                needsConfirm = false,
            )
        }
        if (isIdentityQuestion(lower, latin)) {
            val activePersona = PersonaRegistry.getActivePersona()
            return DakshAction(
                replyHi = "मेरा नाम ${activePersona.hindiName} है, $title!",
                action = GeminiBrainClient.ACTION_REPLY_ONLY,
                target = "",
                needsConfirm = false,
            )
        }
        return null
    }

    /**
     * Zero-API fast router for simple YouTube search requests (e.g., "YouTube खोलो और <X> सर्च करो").
     * Launches the search directly and asks the user for the next step without calling Gemini.
     */
    fun parseFastYouTubeSearchOnly(rawInput: String): LocalCommand? {
        val input = rawInput.trim()
        if (input.isEmpty() || ScheduledActionManager.hasTimeDelayCue(input)) return null
        val normalizedInput = normalizeHindiSttTypos(input)
        val lower = normalizedInput.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val mentionsYouTube = hasAny(lower, "यूट्यूब") || hasAny(latin, "youtube")
        if (!mentionsYouTube) return null
        val parsed = parseYouTubeSearchParsed(normalizedInput, lower, latin) ?: return null
        val query = parsed.searchQuery
        val targetWithMarkers = buildYouTubeTargetWithMarkers(parsed)
        val reply = when {
            parsed.askAfterSearch -> QueryCleaner.SEARCH_FOLLOW_UP_HI
            parsed.preferChannelLatest -> "YouTube पर $query का लेटेस्ट वीडियो खोल रहा हूँ।"
            parsed.autoPlay -> "YouTube पर $query खोल रहा हूँ।"
            else -> QueryCleaner.SEARCH_FOLLOW_UP_HI
        }
        return LocalCommand(
            action = DakshAction(
                replyHi = reply,
                action = ACTION_YOUTUBE_SEARCH,
                target = targetWithMarkers,
                needsConfirm = false,
            ),
            shouldMinimize = true,
        )
    }

    fun parse(rawInput: String): LocalCommand? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null
        if (ScheduledActionManager.hasTimeDelayCue(input)) return null

        val normalizedInput = normalizeHindiSttTypos(input)
        val lower = normalizedInput.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val norm = normalizeName(normalizedInput)
        val title = UserPrefs.getUserTitle()

        // Strict upfront safety boundary: refuse UPI PIN / OTP / bank password entry & photo/video/file deletion
        com.daksh.assistant.automation.DakshAccessibilityService.isUnsafeUserGoal(input)?.let { kind ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = com.daksh.assistant.automation.DakshAccessibilityService.safetyRefusalMessageHi(kind, title),
                    action = GeminiBrainClient.ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 0. Identity, Creator & Purpose (0-API instant replies when offline)
        parseOfflineIdentityFallback(normalizedInput, title)?.let { action ->
            return LocalCommand(action = action, shouldMinimize = false)
        }

        // 1. Greetings (0-API instant reply)
        if (isGreeting(lower, norm)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "हाँ $title, बोलिए क्या बात है?",
                    action = GeminiBrainClient.ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 1b. Camera Selfie / Photo Capture
        if (matchesTakeSelfie(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    "अच्छा सा पोज़ दे दीजिए, $title—अभी खींच रहा हूँ!",
                    ACTION_TAKE_SELFIE,
                    "FRONT",
                    false,
                ),
                shouldMinimize = true,
            )
        }
        if (matchesTakePhoto(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    "अच्छा सा पोज़ दे दीजिए, $title—अभी खींच रहा हूँ!",
                    ACTION_TAKE_PHOTO,
                    "BACK",
                    false,
                ),
                shouldMinimize = true,
            )
        }

        // 2. Flashlight / Torch
        if (matchesTorchOff(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "टॉर्च बंद कर दी।",
                    action = ACTION_TORCH_OFF,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }
        if (matchesTorchOn(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "टॉर्च चालू कर दी।",
                    action = ACTION_TORCH_ON,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 3. Volume Controls
        if (matchesVolumeMax(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "आवाज़ फुल कर दी।",
                    action = ACTION_VOLUME_MAX,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeMute(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "आवाज़ म्यूट कर दी।",
                    action = ACTION_VOLUME_MUTE,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeUp(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "आवाज़ बढ़ा दी।",
                    action = ACTION_VOLUME_UP,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }
        if (matchesVolumeDown(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "आवाज़ कम कर दी।",
                    action = ACTION_VOLUME_DOWN,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 3.5 Stay-Open Follow-Up Dismissal / Stop Triggers (0-API instant exit)
        if (isDismissalTrigger(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "ठीक है, $title।",
                    action = ACTION_DISMISS_FOLLOW_UP,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 3.6 On-Demand Personal Notification Check (0-API, checked BEFORE global shade pull)
        if (isReadNotificationsCommand(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "पर्सनल मैसेज चेक कर रहा हूँ।",
                    action = ACTION_READ_NOTIFICATIONS,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 4. Global Accessibility Controls
        detectGlobalAction(lower, latin)?.let { globalKey ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "हो गया।",
                    action = ACTION_GLOBAL_ACTION,
                    target = globalKey,
                    needsConfirm = false,
                ),
                shouldMinimize = globalKey == "HOME" || globalKey == "RECENTS",
            )
        }

        // 5. System Settings Panels
        detectSettingsPanel(lower, latin)?.let { settingsKey ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "सेटिंग्स खोल रहा हूँ।",
                    action = ACTION_OPEN_SETTINGS,
                    target = settingsKey,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 6. Alarms, Timers, Reminders & Brightness
        detectBrightnessCommand(lower, latin)?.let { brightnessAction ->
            val reply = when (brightnessAction) {
                ACTION_BRIGHTNESS_MAX -> "ब्राइटनेस फुल कर रहा हूँ।"
                ACTION_BRIGHTNESS_LOW -> "ब्राइटनेस कम कर रहा हूँ।"
                ACTION_BRIGHTNESS_UP -> "ब्राइटनेस बढ़ा रहा हूँ।"
                else -> "ब्राइटनेस कम कर रहा हूँ।"
            }
            return LocalCommand(
                action = DakshAction(reply, brightnessAction, "", false),
                shouldMinimize = false,
            )
        }
        if (matchesDismissAlarm(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "अलार्म बंद कर रहा हूँ।",
                    action = ACTION_DISMISS_ALARM,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }
        if (matchesDismissTimer(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "टाइमर बंद कर रहा हूँ।",
                    action = ACTION_DISMISS_TIMER,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }
        parseAlarm(lower, latin)?.let { (hour, minute) ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "अलार्म सेट कर रहा हूँ।",
                    action = ACTION_SET_ALARM,
                    target = "$hour:$minute",
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }
        parseTimerSeconds(lower, latin)?.let { seconds ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "टाइमर लगा रहा हूँ।",
                    action = ACTION_SET_TIMER,
                    target = seconds.toString(),
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }
        parseReminder(normalizedInput, lower, latin)?.let { (reminderTitle, startTimeMs) ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "रिमाइंडर सेट करने के लिए कैलेंडर खोल रहा हूँ।",
                    action = ACTION_SET_REMINDER,
                    target = "$reminderTitle$REMINDER_SEPARATOR$startTimeMs",
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 6.4 Direct Downloaded File Share via WhatsApp ACTION_SEND (0 API calls)
        parseWhatsAppShareDownloadOnly(normalizedInput)?.let { return it }

        // 6.45 Never route persona-activation phrases (e.g. "माया को भेजो", "माया AI को बुलाओ") into contacts/WhatsApp
        if (PersonaRegistry.matchVoicePersonaSwitch(normalizedInput) != null) {
            return null
        }

        // 6.5 WhatsApp Auto-Message (handle BEFORE multi-step guard so it runs 0-API)
        parseWhatsAppMessage(normalizedInput, lower, latin)?.let { (recipient, message) ->
            val confirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend()
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (confirmBeforeSend) {
                        "$recipient के लिए व्हाट्सएप मैसेज तैयार कर रहा हूँ।"
                    } else {
                        "$recipient को व्हाट्सएप मैसेज भेज रहा हूँ।"
                    },
                    action = ACTION_WHATSAPP_MESSAGE,
                    target = "$recipient$WHATSAPP_TARGET_SEPARATOR$message",
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 6.6 In-App WhatsApp Follow-Up Message ("इसको मैसेज करो <msg>" / "मैसेज भेजो <msg>")
        parseInAppWhatsAppFollowUp(normalizedInput, lower, latin)?.let { message ->
            val confirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend()
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (confirmBeforeSend) {
                        "मैसेज टाइप कर रहा हूँ, भेजने से पहले देख लीजिए।"
                    } else {
                        "मैसेज टाइप करके भेज रहा हूँ।"
                    },
                    action = ACTION_WHATSAPP_TYPE_SEND,
                    target = message,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 6.7 In-App Scroll ("नीचे स्क्रॉल करो" / "ऊपर स्क्रॉल करो")
        parseInAppScroll(lower, latin)?.let { direction ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (direction == "DOWN") "नीचे स्क्रॉल कर रहा हूँ $title।" else "ऊपर स्क्रॉल कर रहा हूँ $title।",
                    action = ACTION_IN_APP_SCROLL,
                    target = direction,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 6.75 YouTube Comment ("इस वीडियो पर कमेंट करो कि नाइस वीडियो")
        parseYouTubeCommentText(normalizedInput, lower, latin)?.let { commentText ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "वीडियो पर कमेंट कर रहा हूँ।",
                    action = ACTION_YOUTUBE_COMMENT,
                    target = commentText,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 6.78 Explicit In-App Icon / Button Click Target ("WhatsApp आइकन पर क्लिक करो")
        parseInAppClickTarget(normalizedInput, lower, latin)?.let { clickTarget ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "$clickTarget पर क्लिक कर रहा हूँ।",
                    action = ACTION_IN_APP_CLICK_TARGET,
                    target = clickTarget,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 6.8 In-App Video / Result / Product Click (1st/2nd/3rd/4th)
        parseInAppClickOrdinal(lower, latin)?.let { ordinal ->
            val ordLabel = when (ordinal) {
                2 -> "दूसरा"
                3 -> "तीसरा"
                4 -> "चौथा"
                else -> "पहला"
            }
            return LocalCommand(
                action = DakshAction(
                    replyHi = "$ordLabel आइटम खोल रहा हूँ।",
                    action = ACTION_IN_APP_CLICK_FIRST,
                    target = ordinal.toString(),
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 6.9 YouTube Search / Song / Movie / Channel Latest Video Play
        parseYouTubeSearchParsed(normalizedInput, lower, latin)?.let { parsed ->
            val query = parsed.searchQuery
            val targetWithMarkers = buildYouTubeTargetWithMarkers(parsed)
            return LocalCommand(
                action = DakshAction(
                    replyHi = when {
                        parsed.askAfterSearch -> QueryCleaner.SEARCH_FOLLOW_UP_HI
                        parsed.preferChannelLatest -> "YouTube पर $query का लेटेस्ट वीडियो खोल रहा हूँ।"
                        parsed.autoPlay -> "YouTube पर $query खोल रहा हूँ।"
                        else -> QueryCleaner.SEARCH_FOLLOW_UP_HI
                    },
                    action = ACTION_YOUTUBE_SEARCH,
                    target = targetWithMarkers,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 6.95 Multi-Step App / E-Commerce / Browser Smart Task (e.g., "Meesho खोलो और ब्लैक हुडी सर्च करो", "Chrome खोलो और ...")
        parseMultiStepAppTask(normalizedInput, lower, latin)?.let { appTarget ->
            val displayApp = getDisplayNameForApp(appTarget)
            return LocalCommand(
                action = DakshAction(
                    replyHi = "$title, $displayApp खोल रहा हूँ।",
                    action = GeminiBrainClient.ACTION_APP_TASK,
                    target = appTarget,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // Skip greedy local routing when user gives a multi-step in-app command
        if (containsInAppActionKeywords(lower, latin)) {
            return null
        }

        // 7. Call Contact / Digits
        parseCallTarget(input, lower)?.let { target ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "$target को कॉल लगा रहा हूँ।",
                    action = GeminiBrainClient.ACTION_CALL,
                    target = target,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 8.5 Gmail open / compose
        parseGmailCommand(normalizedInput, lower, latin)?.let { mailTarget ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (mailTarget.isNotBlank()) "Gmail में ईमेल कंपोज़ खोल रहा हूँ।" else "Gmail खोल रहा हूँ।",
                    action = ACTION_GMAIL,
                    target = mailTarget,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 9. Maps navigation / search
        parseMapsQuery(normalizedInput, lower, latin)?.let { query ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = if (query.isNotBlank()) "Maps पर $query का रास्ता खोल रहा हूँ।" else "Maps खोल रहा हूँ।",
                    action = GeminiBrainClient.ACTION_MAPS,
                    target = query,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 10. Explicit Chrome URL or Google/Chrome Web Search
        parseChromeQuery(normalizedInput, lower, latin)?.let { query ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "Chrome में खोल रहा हूँ।",
                    action = GeminiBrainClient.ACTION_CHROME,
                    target = query,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 10.5 In-App Search ("ये सर्च करो <x>", "सर्च करो <x>") with automatic Chrome fallback if no external app open
        parseInAppSearch(normalizedInput, lower, latin)?.let { query ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "$query सर्च कर रहा हूँ $title।",
                    action = ACTION_IN_APP_SEARCH,
                    target = query,
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 10.7 Play Store App / Game Download Task
        parsePlayStoreDownloadTask(normalizedInput)?.let { return it }

        // 11. Dynamic Open App (matches ANY installed app via PackageManager)
        parseOpenAppTarget(normalizedInput, lower)?.let { appName ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "खोल रहा हूँ $title: $appName",
                    action = ACTION_OPEN_APP,
                    target = appName,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 12. Bare / fuzzy known-app utterance (strictly offline, 1-2 words only)
        parseKnownAppAliasOrFuzzy(normalizedInput)?.let { return it }

        return null
    }

    private fun parseKnownAppAliasOrFuzzy(rawInput: String): LocalCommand? {
        val normalized = normalizeHindiSttTypos(rawInput.trim())
        val cleaned = stripStopWords(normalized).trim()
        if (cleaned.isEmpty()) return null
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        // Guard: only treat compact 1-2 word utterances as direct app-launch intents
        if (words.size > 2) return null

        val normKey = normalizeName(cleaned)
        if (normKey.length < 3) return null

        val matchedCanonical = CANONICAL_APP_TARGETS.firstOrNull { it == normKey }
            ?: run {
                val maxDist = if (normKey.length >= 6) 2 else 1
                CANONICAL_APP_TARGETS
                    .filter { it.length >= 4 }
                    .map { it to levenshteinDistance(normKey, it) }
                    .filter { (target, dist) ->
                        dist <= maxDist && dist < target.length / 2
                    }
                    .minByOrNull { it.second }
                    ?.first
            }
            ?: return null

        val displayName = CANONICAL_DISPLAY_NAMES[matchedCanonical] ?: matchedCanonical
        return LocalCommand(
            action = DakshAction(
                replyHi = "$displayName खोल रहा हूँ।",
                action = ACTION_OPEN_APP,
                target = matchedCanonical,
                needsConfirm = false,
            ),
            shouldMinimize = true,
        )
    }

    /**
     * Layer 1 (0 API calls): Parses ONLY simple, unambiguous app-launch commands
     * (never hijacks multi-step tasks, Q&A, searches, messaging, calling, or sensitive apps).
     */
    fun parseLocalAppLaunchOnly(rawInput: String): LocalCommand? {
        val input = rawInput.trim()
        if (input.isEmpty() || ScheduledActionManager.hasTimeDelayCue(input)) return null
        if (!WorkflowMemoryStore.isSimpleLaunchUtterance(input)) return null
        val normalizedInput = normalizeHindiSttTypos(input)
        val lower = normalizedInput.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        if (containsInAppActionKeywords(lower, latin)) return null
        val title = UserPrefs.getUserTitle()

        parseOpenAppTarget(normalizedInput, lower)?.let { appName ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "खोल रहा हूँ $title: $appName",
                    action = ACTION_OPEN_APP,
                    target = appName,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        return parseKnownAppAliasOrFuzzy(normalizedInput)
    }

    /**
     * Prevents online "chat" classification or casual-greeting fast paths from hijacking
     * commands that explicitly reference an installed/known app or deterministic action.
     */
    fun parseExplicitAppOrActionFallback(context: Context, rawInput: String): LocalCommand? {
        val input = rawInput.trim()
        if (input.isEmpty() || ScheduledActionManager.hasTimeDelayCue(input)) return null

        val parsed = parse(input)
        if (parsed != null && parsed.action.action != GeminiBrainClient.ACTION_REPLY_ONLY) {
            return parsed
        }

        val normalizedInput = normalizeHindiSttTypos(input)
        val lower = normalizedInput.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        if (isPureQuestionWithoutActionVerb(lower, latin)) return null
        val title = UserPrefs.getUserTitle(context)

        val matchedCanonical = CANONICAL_APP_TARGETS.firstOrNull { appKey ->
            Regex("""\b${Regex.escape(appKey)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(latin) ||
                Regex("""\b${Regex.escape(appKey)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        }
        val matchedInstalledLabel: String? = if (matchedCanonical == null) {
            runCatching {
                val pm = context.packageManager
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val normWords = latin.split(Regex("\\s+")).map { normalizeName(it) }.filter { it.length >= 3 }
                pm.queryIntentActivities(mainIntent, 0)
                    .mapNotNull { info -> info.loadLabel(pm)?.toString()?.trim()?.takeIf { it.length >= 3 } }
                    .distinct()
                    .firstOrNull { label ->
                        val labelNorm = normalizeName(label)
                        labelNorm.length >= 3 && (
                            normalizeName(normalizedInput).contains(labelNorm) ||
                                normWords.any { it == labelNorm }
                            )
                    }
            }.getOrNull()
        } else {
            null
        }

        val targetApp = matchedCanonical ?: matchedInstalledLabel ?: return null
        val displayApp = getDisplayNameForApp(targetApp)
        val hasOpenTrigger = hasAny(
            lower,
            "खोलो", "खोल दो", "खोलिए", "खोल", "ओपन", "चालू", "ऑन",
        ) || hasAny(latin, "open", "launch", "start", "kholo", "khol do")
        val hasMultiStepAction = hasAny(
            lower,
            "बुक", "ऑर्डर", "खरीद", "सर्च", "ढूंढ", "खोज", "चला", "प्ले", "भेज", "मैसेज", "क्लिक", "स्क्रॉल", "दिखा",
        ) || hasAny(
            latin,
            "book", "order", "buy", "search", "find", "play", "send", "message", "click", "scroll", "dhundo", "khojo",
        )

        return if (hasMultiStepAction) {
            LocalCommand(
                action = DakshAction(
                    replyHi = "$title, $displayApp खोलकर काम शुरू कर रहा हूँ।",
                    action = GeminiBrainClient.ACTION_APP_TASK,
                    target = targetApp,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        } else if (hasOpenTrigger || WorkflowMemoryStore.isSimpleLaunchUtterance(input)) {
            LocalCommand(
                action = DakshAction(
                    replyHi = "खोल रहा हूँ $title: $displayApp",
                    action = ACTION_OPEN_APP,
                    target = targetApp,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        } else {
            null
        }
    }

    fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = minOf(
                    curr[j] + 1,
                    prev[j + 1] + 1,
                    prev[j] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private fun isIdentityQuestion(lower: String, latin: String): Boolean {
        val hiMatch = hasAny(
            lower,
            "तुम कौन हो",
            "आप कौन हो",
            "आप कौन हैं",
            "तू कौन है",
            "तुम क्या हो",
            "अपना नाम बताओ",
            "अपना नाम बता",
            "तुम्हारा नाम बताओ",
            "तुम्हारा नाम क्या",
            "आपका नाम क्या",
            "तेरा नाम क्या",
            "अपना परिचय",
        )
        val enMatch = hasAny(
            latin,
            "who are you",
            "what is your name",
            "whats your name",
            "tell me your name",
            "tell me about yourself",
            "tum kaun ho",
            "aap kaun ho",
            "aap kaun hain",
            "apna naam batao",
            "apna naam bata",
            "tumhara naam batao",
            "tumhara naam kya",
            "aapka naam kya",
        )
        return hiMatch || enMatch
    }

    private fun isCreatorQuestion(lower: String, latin: String): Boolean {
        val hiMatch = hasAny(
            lower,
            "तुमको किसने बनाया",
            "तुम्हें किसने बनाया",
            "तुम्हे किसने बनाया",
            "आपको किसने बनाया",
            "तुझे किसने बनाया",
            "किसने बनाया",
            "तुम्हारे मालिक",
            "तेरे मालिक",
            "आपके मालिक",
            "मालिक कौन",
            "क्रिएटर कौन",
        )
        val enMatch = hasAny(
            latin,
            "who made you",
            "who created you",
            "who built you",
            "who is your creator",
            "who is your owner",
            "tumko kisne banaya",
            "tumhe kisne banaya",
            "aapko kisne banaya",
            "tujhe kisne banaya",
            "kisne banaya",
            "tumhare malik",
            "malik kaun",
        )
        return hiMatch || enMatch
    }

    private fun isPurposeQuestion(lower: String, latin: String): Boolean {
        val hiMatch = hasAny(
            lower,
            "क्यों बनाया",
            "तुम्हें क्यों बनाया",
            "तुम्हे क्यों बनाया",
            "तुमको क्यों बनाया",
            "आपको क्यों बनाया",
            "तुझे क्यों बनाया",
            "किसलिए बनाया",
            "तुम्हारा काम क्या है",
            "तुम क्या कर सकते हो",
            "तुम क्या कर सकती हो",
            "आप क्या कर सकते हो",
            "आप क्या कर सकती हो",
            "क्या क्या कर सकते",
            "क्या कर सकते हो",
        )
        val enMatch = hasAny(
            latin,
            "why were you made",
            "why were you created",
            "why were you built",
            "why did he make you",
            "kyon banaya",
            "kyu banaya",
            "kyun banaya",
            "kisliye banaya",
            "what can you do",
            "tum kya kar sakte",
            "tum kya kar sakti",
            "aap kya kar sakte",
            "kya kar sakte ho",
        )
        return hiMatch || enMatch
    }

    private fun isGreeting(lower: String, norm: String): Boolean {
        val exactGreetings = setOf(
            "hi", "hii", "hiii", "hello", "helo", "hey", "hlo",
            "hellodaksh", "hidaksh", "heydaksh", "namaste", "namaskar",
            "pranam", "goodmorning", "goodevening", "goodafternoon",
            "kaiseho", "kaisehodaksh", "kyaahaalhai", "kyahaalhai",
        )
        if (norm in exactGreetings) return true
        val hindiWords = listOf("हेलो", "हैलो", "नमस्ते", "नमस्कार", "प्रणाम", "सुप्रभात")
        if (hindiWords.any { lower == it || lower == "$it दक्ष" || lower == "हे दक्ष $it" }) {
            return true
        }
        return false
    }

    private fun matchesTorchOn(lower: String, latin: String): Boolean =
        (hasAny(lower, "टॉर्च", "फ्लैशलाइट", "फ्लैश", "बत्ती") ||
            hasAny(latin, "torch", "flashlight", "flash light", "flash")) &&
            (hasAny(lower, "चालू", "ऑन", "जलाओ", "जला", "खोलो", "लगाओ") ||
                hasAny(latin, "on", "chalu", "jalao", "start"))

    private fun matchesTorchOff(lower: String, latin: String): Boolean =
        (hasAny(lower, "टॉर्च", "फ्लैशलाइट", "फ्लैश", "बत्ती") ||
            hasAny(latin, "torch", "flashlight", "flash light", "flash")) &&
            (hasAny(lower, "बंद", "ऑफ", "बुझाओ", "बुझा") ||
                hasAny(latin, "off", "band", "bujhao", "stop"))

    private fun matchesVolumeMax(lower: String, latin: String): Boolean =
        (hasAny(lower, "वॉल्यूम", "आवाज़", "आवाज", "साउंड") || hasAny(latin, "volume", "sound", "awaz")) &&
            (hasAny(lower, "फुल", "मैक्स", "पूरी", "पूरा", "अधिकतम") || hasAny(latin, "max", "full", "hundred", "100"))

    private fun matchesVolumeMute(lower: String, latin: String): Boolean =
        hasAny(lower, "म्यूट", "साइलेंट") ||
            hasAny(latin, "mute", "silent", "silence") ||
            ((hasAny(lower, "आवाज़", "आवाज", "वॉल्यूम") || hasAny(latin, "volume", "awaz")) &&
                hasAny(lower, "बंद", "जीरो", "zero"))

    private fun matchesVolumeUp(lower: String, latin: String): Boolean =
        (hasAny(lower, "वॉल्यूम", "आवाज़", "आवाज", "साउंड") || hasAny(latin, "volume", "sound", "awaz")) &&
            (hasAny(lower, "बढ़ा", "तेज", "ज्यादा", "ऊपर", "अप", "बड़ा") ||
                hasAny(latin, "up", "badha", "badhao", "increase", "raise", "high", "tez", "zyada"))

    private fun matchesVolumeDown(lower: String, latin: String): Boolean =
        (hasAny(lower, "वॉल्यूम", "आवाज़", "आवाज", "साउंड") || hasAny(latin, "volume", "sound", "awaz")) &&
            (hasAny(lower, "कम", "धीमी", "धीमा", "नीचे", "डाउन", "घटा") ||
                hasAny(latin, "down", "kam", "decrease", "lower", "low", "dheema", "dheemi", "ghata"))

    private fun detectGlobalAction(lower: String, latin: String): String? {
        val cleanLower = lower.replace(Regex("[.,!?;:'\"|।]+"), " ").replace(Regex("\\s+"), " ").trim()
        val cleanLatin = latin.replace(Regex("[.,!?;:'\"|।]+"), " ").replace(Regex("\\s+"), " ").trim()
        return when {
            hasAny(cleanLower, "स्क्रीनशॉट", "स्क्रीन शॉट") || hasAny(cleanLatin, "screenshot", "screen shot") -> "TAKE_SCREENSHOT"
            hasAny(cleanLower, "क्विक सेटिंग", "कंट्रोल सेंटर") || hasAny(cleanLatin, "quick settings", "control center") -> "QUICK_SETTINGS"
            hasAny(cleanLower, "नोटिफिकेशन", "सूचना") || hasAny(cleanLatin, "notifications", "notification") -> "NOTIFICATIONS"
            hasAny(cleanLower, "रीसेंट", "हाल के ऐप", "हाल के एप") || hasAny(cleanLatin, "recent apps", "recents", "recent") -> "RECENTS"
            cleanLower in listOf("बैक", "पीछे जाओ", "पीछे", "वापस जाओ", "वापस", "जरा पीछे जाओ", "थोड़ा पीछे जाओ", "बैक करो", "पीछे चलो") ||
                cleanLatin in listOf("back", "go back", "go back please", "please go back", "back karo", "back please", "piche", "piche jao", "wapas jao", "wapas") -> "BACK"
            cleanLower in listOf("होम", "होम स्क्रीन", "होम पर जाओ") ||
                cleanLatin in listOf("home", "home screen", "go home") -> "HOME"
            else -> null
        }
    }

    private fun isReadNotificationsCommand(lower: String, latin: String): Boolean {
        val isSendIntent = hasAny(
            lower,
            "को मैसेज करो", "को मेसेज करो", "को मैसेज भेज", "को मेसेज भेज",
            "को लिखो", "लिख दो", "टाइप करो",
        ) || hasAny(
            latin,
            "ko message karo", "ko maisej karo", "ko message bhej", "send message to",
        )
        if (isSendIntent) return false

        val directHi = hasAny(
            lower,
            "कोई मैसेज आया",
            "कोई मेसेज आया",
            "कोई नया मैसेज",
            "कोई नया मेसेज",
            "नया मैसेज आया",
            "छूटा हुआ मैसेज",
            "छूटा हुआ मेसेज",
            "छूटे हुए मैसेज",
            "छूटे हुए मेसेज",
            "मिस हुआ मैसेज",
            "मिस हुए मैसेज",
            "नोटिफिकेशन पढ़",
            "नोटिफिकेशन सुना",
            "नोटिफ़िकेशन पढ़",
            "नोटिफ़िकेशन सुना",
            "मैसेज पढ़",
            "मेसेज पढ़",
            "मैसेज सुना",
            "मेसेज सुना",
            "किसका मैसेज आया",
            "किसका मेसेज आया",
            "किस किस का मैसेज",
            "मैसेज किसका आया",
            "नोटिफिकेशन चेक",
            "मैसेज चेक",
        )
        if (directHi) return true

        val directEn = hasAny(
            latin,
            "koi message aaya",
            "koi maisej aaya",
            "koi mesej aaya",
            "koi naya message",
            "chhoota hua",
            "chhuta hua",
            "notification padh",
            "notifikeshan padh",
            "notification suna",
            "notifikeshan suna",
            "read notification",
            "read notifications",
            "read missed message",
            "read messages",
            "missed message",
            "missed messages",
            "any message",
            "any new message",
            "kiska message",
            "kiska maisej",
            "kiska mesej",
            "message padho",
            "maisej padho",
            "message sunao",
        )
        if (directEn) return true

        val mentionsChatApp = hasAny(lower, "व्हाट्सएप", "इंस्टाग्राम") ||
            hasAny(latin, "whatsapp", "instagram")
        val asksIncomingMsg = hasAny(lower, "मैसेज आया", "मेसेज आया", "किसका मैसेज", "कोई मैसेज") ||
            hasAny(latin, "message aaya", "maisej aaya", "kiska message", "koi message")
        return mentionsChatApp && asksIncomingMsg
    }

    private fun detectSettingsPanel(lower: String, latin: String): String? {
        val wantsSettings = hasAny(lower, "सेटिंग", "खोलो", "ऑन", "चालू", "दिखाओ") ||
            hasAny(latin, "setting", "open", "show", "kholo", "dikhao", "turn on")
        if (!wantsSettings && lower !in listOf("वाईफाई", "ब्लूटूथ", "हॉटस्पॉट", "बैटरी", "डिस्प्ले")) {
            return null
        }
        return when {
            hasAny(lower, "वाईफाई", "वाई-फाई", "वाइफाइ") || hasAny(latin, "wifi", "wi-fi", "wi fi") -> "WIFI"
            hasAny(lower, "ब्लूटूथ") || hasAny(latin, "bluetooth") -> "BLUETOOTH"
            hasAny(lower, "हॉटस्पॉट") || hasAny(latin, "hotspot", "tether") -> "HOTSPOT"
            hasAny(lower, "मोबाइल डेटा", "डेटा सेटिंग") || hasAny(latin, "mobile data", "cellular data") -> "DATA"
            hasAny(lower, "बैटरी") || hasAny(latin, "battery") -> "BATTERY"
            hasAny(lower, "डिस्प्ले", "ब्राइटनेस") || hasAny(latin, "display", "brightness") -> "DISPLAY"
            hasAny(lower, "एक्सेसिबिलिटी") || hasAny(latin, "accessibility") -> "ACCESSIBILITY"
            hasAny(lower, "ऐप सेटिंग", "एप सेटिंग", "ऐप्स सेटिंग") || hasAny(latin, "app settings", "manage apps") -> "APPS"
            hasAny(lower, "सेटिंग्स", "सेटिंग") || hasAny(latin, "settings", "setting") -> "GENERAL"
            else -> null
        }
    }

    private fun detectBrightnessCommand(lower: String, latin: String): String? {
        val mentionsBrightness = hasAny(lower, "ब्राइटनेस", "चमक", "रोशनी") ||
            hasAny(latin, "brightness", "screen light", "display light")
        if (!mentionsBrightness) return null
        return when {
            hasAny(lower, "फुल", "पूरा", "अधिकतम", "मैक्स") ||
                hasAny(latin, "full", "max", "maximum", "100") -> ACTION_BRIGHTNESS_MAX
            hasAny(lower, "मिनिमम", "सबसे कम", "बहुत कम", "धीमी", "लो") ||
                hasAny(latin, "min", "minimum", "lowest", "dim") -> ACTION_BRIGHTNESS_LOW
            hasAny(lower, "बढ़ा", "तेज", "ज्यादा", "ऊपर", "बड़ा") ||
                hasAny(latin, "up", "increase", "raise", "higher", "badha") -> ACTION_BRIGHTNESS_UP
            hasAny(lower, "कम", "घटा", "नीचे") ||
                hasAny(latin, "down", "decrease", "lower", "reduce", "kam", "ghata") -> ACTION_BRIGHTNESS_DOWN
            else -> null
        }
    }

    private fun matchesDismissAlarm(lower: String, latin: String): Boolean {
        val mentionsAlarm = hasAny(lower, "अलार्म") || hasAny(latin, "alarm")
        if (!mentionsAlarm) return false
        return hasAny(lower, "बंद", "ऑफ", "रोक", "हटा", "डिलीट", "कैंसल", "रद्द", "खत्म") ||
            hasAny(latin, "off", "stop", "dismiss", "cancel", "disable", "band", "hatado", "hatao", "delete")
    }

    private fun matchesDismissTimer(lower: String, latin: String): Boolean {
        val mentionsTimer = hasAny(lower, "टाइमर") || hasAny(latin, "timer")
        if (!mentionsTimer) return false
        return hasAny(lower, "बंद", "ऑफ", "रोक", "हटा", "डिलीट", "कैंसल", "रद्द", "खत्म") ||
            hasAny(latin, "off", "stop", "dismiss", "cancel", "disable", "band", "hatado", "hatao", "delete")
    }

    private fun parseAlarm(lower: String, latin: String): Pair<Int, Int>? {
        if (!hasAny(lower, "अलार्म") && !hasAny(latin, "alarm")) return null
        if (matchesDismissAlarm(lower, latin)) return null
        val match = Regex("(\\d{1,2})(?::|\\s|\\.)?(\\d{2})?").find(lower) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        if (hour > 23 || minute > 59) return null

        val isPm = hasAny(lower, "शाम", "रात", "दोपहर") || hasAny(latin, "pm", "shaam", "raat", "dopahar")
        val isAm = hasAny(lower, "सुबह") || hasAny(latin, "am", "subah")
        if (isPm && hour in 1..11) hour += 12
        if (isAm && hour == 12) hour = 0
        return hour to minute
    }

    private fun parseTimerSeconds(lower: String, latin: String): Int? {
        if (!hasAny(lower, "टाइमर") && !hasAny(latin, "timer")) return null
        if (matchesDismissTimer(lower, latin)) return null
        val match = Regex("(\\d{1,4})").find(lower) ?: return null
        val value = match.groupValues[1].toIntOrNull() ?: return null
        if (value <= 0) return null
        return when {
            hasAny(lower, "घंटे", "घंटा") || hasAny(latin, "hour", "hr") -> value * 3600
            hasAny(lower, "मिनट") || hasAny(latin, "minute", "min") -> value * 60
            else -> value
        }.coerceIn(1, 86400)
    }

    private fun parseReminder(raw: String, lower: String, latin: String): Pair<String, Long>? {
        val hasCancelCue = hasAny(lower, "हटा", "कैंसल", "रद्द", "डिलीट", "मिटा", "बंद", "रोक") ||
            hasAny(latin, "cancel", "delete", "remove", "clear", "dismiss", "hatado", "hatao", "band")
        if (hasCancelCue) return null
        val mentionsReminder = hasAny(lower, "रिमाइंडर", "याद दिला", "शेड्यूल", "कैलेंडर में", "मीटिंग सेट") ||
            hasAny(latin, "reminder", "remind me", "schedule", "calendar event", "yaad dila")
        if (!mentionsReminder) return null

        val cal = java.util.Calendar.getInstance()
        val isTomorrow = hasAny(lower, "कल") || hasAny(latin, "tomorrow", "kal")
        if (isTomorrow) {
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        val timeMatch = Regex("(\\d{1,2})(?::|\\.)?(\\d{2})?").find(lower)
        if (timeMatch != null) {
            var hour = timeMatch.groupValues[1].toIntOrNull() ?: 9
            val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
            val isPm = hasAny(lower, "शाम", "रात", "दोपहर") || hasAny(latin, "pm", "shaam", "raat", "dopahar")
            val isAm = hasAny(lower, "सुबह") || hasAny(latin, "am", "subah")
            if (isPm && hour in 1..11) hour += 12
            if (isAm && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                cal.set(java.util.Calendar.HOUR_OF_DAY, hour)
                cal.set(java.util.Calendar.MINUTE, minute)
                cal.set(java.util.Calendar.SECOND, 0)
                if (!isTomorrow && cal.timeInMillis < System.currentTimeMillis()) {
                    cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
                }
            }
        } else {
            cal.add(java.util.Calendar.HOUR_OF_DAY, 1)
            cal.set(java.util.Calendar.MINUTE, 0)
            cal.set(java.util.Calendar.SECOND, 0)
        }

        val cleanedTitle = raw
            .replace(Regex("(हे दक्ष|दक्ष|कल|आज|सुबह|शाम|रात|दोपहर|बजे|का|की|के लिए|रिमाइंडर|याद दिलाना|याद दिलाओ|याद दिला दो|लगाओ|सेट करो|बना दो|कैलेंडर में|शेड्यूल करो|करो)"), " ")
            .replace(Regex("(?i)\\b(hey daksh|daksh|remind me to|remind me|set a reminder|reminder|tomorrow|today|at|am|pm|morning|evening|night|schedule|calendar|event|for|to)\\b"), " ")
            .replace(Regex("\\d{1,2}(?::\\d{2})?"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "रिमाइंडर" }

        return cleanedTitle to cal.timeInMillis
    }

    private fun containsInAppActionKeywords(lower: String, latin: String): Boolean {
        val keywordsHi = listOf("भेजो", "टाइप", "क्लिक", "ऑर्डर", "बुक", "मैसेज", "कमेंट", "लाइक")
        val keywordsEn = listOf("send ", "type ", "click ", "order ", "book ", "message ")
        val hasAction = hasAny(lower, *keywordsHi.toTypedArray()) ||
            hasAny(latin, *keywordsEn.toTypedArray())
        val hasConnector = lower.contains(" और ") || latin.contains(" and ") || latin.contains(" aur ")
        return hasAction && hasConnector
    }

    private fun parseMultiStepAppTask(raw: String, lower: String, latin: String): String? {
        if (isYouTubeOrMediaCommand(lower, latin)) return null
        val mentionsWhatsApp = hasAny(lower, "व्हाट्सएप", "व्हाट्सऐप", "वाट्सएप") ||
            hasAny(latin, "whatsapp")
        if (mentionsWhatsApp) return null

        val matchedApp = TASK_APP_TARGETS.firstOrNull { appKey ->
            Regex("""\b${Regex.escape(appKey)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(latin)
        } ?: return null

        val isCrossAppCopyPaste = hasAny(
            lower,
            "कॉपी", "पेस्ट", "प्रॉम्प्ट", "एआई स्टूडियो", "दूसरा ऐप", "दूसरे ऐप", "चैट",
        ) || hasAny(
            latin,
            "copy", "paste", "prompt", "ai studio", "new chat", "switch app",
        )

        val hasTaskAction = isCrossAppCopyPaste || hasAny(
            lower,
            "सर्च", "ढूंढ", "खोज", "खरीद", "ऑर्डर", "बुक", "क्लिक", "स्क्रॉल",
            "दिखा", "कंपेयर", "चेक", "प्राइस", "साइज", "कार्ट", "बनवा", "बनाओ", "बना ", "गेम", "ऐप बना",
        ) || hasAny(
            latin,
            "search", "find", "dhundo", "khojo", "buy", "order", "book", "click",
            "scroll", "compare", "check", "price", "size", "cart", "dikhao",
            "build", "create", "banwao", "banao", "game", "app",
        ) || Regex("""https?://\S+|\b[a-z0-9-]+\.(?:com|in|org|net)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(raw)

        if (!hasTaskAction) return null

        val hasConnector = lower.contains(" और ") || lower.contains(" फिर ") ||
            latin.contains(" and ") || latin.contains(" aur ") || latin.contains(" then ")
        val hasPrep = hasAny(lower, " पर ", " पे ", " में ", " से ") ||
            Regex("""\b(?:on|in|par|pe|mein|se|from)\b""", RegexOption.IGNORE_CASE).containsMatchIn(latin)
        val hasOpenTrigger = hasAny(lower, "खोल", "ओपन", "चला") ||
            hasAny(latin, "open", "launch", "khol")

        val isAiStudioTarget = matchedApp == "google ai studio" || matchedApp == "ai studio" || matchedApp == "aistudio"
        val isShoppingOrBookingApp = matchedApp in ECOMMERCE_APP_TARGETS ||
            matchedApp in setOf("ola", "uber", "rapido", "makemytrip", "irctc", "bookmyshow")
        val hasDirectVerbTask = hasAny(
            lower,
            "सर्च", "ढूंढ", "खोज", "खरीद", "ऑर्डर", "बुक", "कार्ट", "बनवा", "बनाओ",
        ) || hasAny(
            latin,
            "search", "find", "dhundo", "khojo", "buy", "order", "book", "cart", "build", "create", "banwao", "banao",
        )
        return when {
            isAiStudioTarget && (hasTaskAction || hasOpenTrigger || hasPrep) -> "google ai studio"
            matchedApp == "gemini" && (hasConnector || isCrossAppCopyPaste || hasOpenTrigger) -> "gemini"
            matchedApp == "chrome" && (hasConnector || (hasOpenTrigger && hasTaskAction)) -> "chrome"
            matchedApp != "chrome" && (
                hasConnector ||
                    isCrossAppCopyPaste ||
                    (isShoppingOrBookingApp && (hasOpenTrigger || hasPrep || hasDirectVerbTask)) ||
                    (hasOpenTrigger && hasTaskAction)
                ) -> matchedApp
            else -> null
        }
    }

    fun getDisplayNameForApp(appKey: String): String {
        val cleaned = appKey.trim()
        if (cleaned.isEmpty()) return "App"
        val normalized = normalizeName(cleaned)
        return CANONICAL_DISPLAY_NAMES[normalized]
            ?: CANONICAL_DISPLAY_NAMES[cleaned.lowercase()]
            ?: cleaned.replaceFirstChar { it.uppercase() }
    }

    fun extractSearchQueryForAppTask(rawGoal: String, targetApp: String): String? {
        val explicitHintIdx = rawGoal.indexOf("SEARCH_QUERY:")
        if (explicitHintIdx >= 0) {
            val hinted = rawGoal.substring(explicitHintIdx + "SEARCH_QUERY:".length)
                .substringBefore('|')
                .trim()
            if (hinted.length >= 2) return hinted
        }
        val normalized = normalizeHindiSttTypos(rawGoal.trim())
        if (normalized.isEmpty()) return null
        val lower = normalized.lowercase()
        val latin = transliterateDevanagariToLatin(lower)

        val urlMatch = Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(normalized)
        if (urlMatch != null) return urlMatch.value

        val domainMatch = Regex("""\b([a-z0-9-]+\.(?:com|in|org|net|co\.in))\b""", RegexOption.IGNORE_CASE)
            .find(normalized)
        if (domainMatch != null && !lower.contains("सर्च") && !latin.contains("search")) {
            return "https://${domainMatch.groupValues[1]}"
        }

        val appNorm = normalizeName(targetApp)
        val isShoppingApp = appNorm in ECOMMERCE_APP_TARGETS ||
            lower.contains("meesho") || lower.contains("amazon") || lower.contains("flipkart") || lower.contains("myntra")
        val hasShoppingVerb = hasAny(lower, "बुक", "मँगा", "मंगा", "ऑर्डर", "खरीद", "चाहिए", "देखो") ||
            hasAny(latin, "book", "order", "buy", "shop", "mangao", "mangana", "dekho")
        val hasSearchIntent = hasAny(lower, "सर्च", "ढूंढ", "खोज", "दिखाओ", "दिखा") ||
            hasAny(latin, "search", "find", "dhundo", "khojo", "dikhao", "show") ||
            (isShoppingApp && hasShoppingVerb) ||
            hasShoppingVerb
        if (!hasSearchIntent) return null

        // Focus on the segment up to "सर्च करो" / "search" so trailing steps like "और पहला खोलो" don't pollute query
        val searchCutRegex = Regex(
            """(?:सर्च\s*(?:करो|कर\s*दो|कर)|ढूंढो|खोजो|search(?:\s*for)?|find)""",
            RegexOption.IGNORE_CASE,
        )
        val searchMatch = searchCutRegex.find(normalized)
        var slice = if (searchMatch != null && searchMatch.range.first > 3) {
            normalized.substring(0, searchMatch.range.first)
        } else {
            normalized
        }

        if (appNorm.isNotEmpty()) {
            slice = slice.replace(Regex("""\b${Regex.escape(appNorm)}\b""", RegexOption.IGNORE_CASE), " ")
        }
        if (targetApp.isNotBlank()) {
            slice = slice.replace(Regex("""\b${Regex.escape(targetApp.trim())}\b""", RegexOption.IGNORE_CASE), " ")
        }

        val cleaned = slice
            .replace(
                Regex("(हे दक्ष|दक्ष|मेरे लिए|कृपया|प्लीज़|प्लीज|जरा|क्रोम|गूगल|ब्राउज़र|ब्राउजर|मीशो|अमेज़न|अमेजन|फ्लिपकार्ट|मिंत्रा|ऐप|एप|खोल दो|खोलिए|खोलो|खोल|ओपन करो|ओपन|सर्च करो|सर्च कर दो|सर्च|ढूंढो|खोजो|दिखाओ|दिखा|देखो|बुक करो|बुक कर दो|बुक|ऑर्डर करो|ऑर्डर कर दो|ऑर्डर|मँगाना है|मंगाना है|मँगाओ|मंगाओ|खरीदना है|खरीदो|चाहिए|कर दो|करो|और|पर|पे|में|से|को|की|का|के|है)", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(
                Regex("\\b(hey daksh|daksh|please|for me|chrome|google|browser|meesho|amazon|flipkart|myntra|app|open|launch|kholo|khol do|khol|search|find|dhundo|khojo|show|dikhao|dekho|book|order|buy|shop|mangao|mangana|karo|kar do|and|aur|then|on|in|par|pe|mein|se|for|to)\\b", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(Regex("[.,!?;:'\"|।]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.length >= 2 }
    }

    private fun parseCallTarget(raw: String, lower: String): String? {
        if (PersonaRegistry.matchVoicePersonaSwitch(raw) != null) return null
        val latin = transliterateDevanagariToLatin(lower)
        val isVideoCall = hasAny(lower, "वीडियो", "चेहरा देख") || hasAny(latin, "video", "chehra dekh")
        if (isVideoCall) return null
        val hasCallIntent = hasAny(
            lower,
            "कॉल", "फ़ोन लगा", "फोन लगा", "फ़ोन मिला", "फोन मिला", "बात करा", "नंबर डायल", "डायल कर", "डायल करो",
        ) || hasAny(
            latin,
            "call ", "call karo", "call lagao", "baat kara", "dial karo", "dial ", "phone laga",
        ) || lower.endsWith(" call") || lower.contains("को कॉल") || lower.contains("ko call")
        if (!hasCallIntent) return null
        val cleaned = raw
            .replace(Regex("(हे दक्ष|दक्ष|मेरे लिए|कृपया|प्लीज|प्लीज़|जरा|से|को|की|का|कॉल|लगाओ|लगा दो|करो|कर दो|कराओ|करा दो|मिलाओ|मिला दो|डायल|नंबर|फ़ोन|फोन|बात)", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(hey daksh|daksh|please|call|dial|karo|karao|lagao|milao|ko|se|phone|number|baat|for me)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun parseWhatsAppMessage(raw: String, lower: String, latin: String): Pair<String, String>? {
        if (isStudyOrKnowledgeQuery(raw)) return null
        if (PersonaRegistry.matchVoicePersonaSwitch(raw) != null) return null
        val mentionsWhatsApp = hasAny(lower, "व्हाट्सएप", "व्हाट्सऐप", "वाट्सएप", "वॉट्सऐप", "वॉट्सएप") ||
            hasAny(latin, "whatsapp", "whats app", "watsapp")
        // Strictly NEVER substitute WhatsApp when the user explicitly named Instagram / Telegram / Messenger / SMS
        val mentionsOtherMessagingApp = hasAny(
            lower,
            "इंस्टाग्राम", "इन्स्टाग्राम", "इंस्टा", "टेलीग्राम", "मेसेंजर", "मैसेंजर", "फेसबुक", "एसएमएस",
        ) || hasAny(
            latin,
            "instagram", "insta", "telegram", "messenger", "facebook", "sms",
        )
        if (mentionsOtherMessagingApp && !mentionsWhatsApp) return null
        val hasMsgIntent = hasAny(lower, "मैसेज", "मेसेज", "संदेश", "भेजो", "भेज दो") ||
            hasAny(latin, "message", "msg", "bhejo", "send")
        if (!hasMsgIntent) return null

        val rawTrimmed = raw.trim()
        val pronounRecipients = setOf(
            "इसको", "इसे", "उसे", "उसको", "इन्हें", "उन्हें", "उनको", "इनको",
            "isko", "ise", "use", "usko", "this", "them", "him", "her",
        )

        // Primary Hindi/Hinglish patterns (explicit WhatsApp first, then natural implicit "<name> को <topic> मैसेज करो")
        val patterns = listOf(
            // 1. "WhatsApp पर <name> को मैसेज करो <msg>"
            Regex(
                """(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सऐप|वॉट्सएप|whatsapp|whats\s*app|watsapp)\s*(?:पर|पे|में|par|pe|on|in)?\s*(.+?)\s*(?:को|ko)\s*((?:मैसेज|मेसेज|संदेश|message|msg)?\s*(?:करो|कर दो|भेजो|भेज दो|लिखो|likho|karo|kar do|bhejo|bhej do|send)?)\s*(?:कि|ki|that|:|-)?\s*(.+)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            // 2. "मैसेज करो <name> को WhatsApp पर <msg>"
            Regex(
                """(?:मैसेज|मेसेज|message|msg)\s*(?:करो|कर दो|भेजो|send|karo|bhejo)?\s*(.+?)\s*(?:को|ko)\s*(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|whatsapp)\s*(?:पर|पे|par|pe|on)?\s*(.+)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            // 3. Natural implicit: "पापा जी को खाना खाने के लिए मैसेज करो" / "प्रिंस ब्रो को जॉब पर चलने का मैसेज भेज दो"
            Regex(
                """^(.+?)\s*(?:को|ko)\s+(.+?)\s*(?:मैसेज|मेसेज|संदेश|message|msg)\s*(?:करो|कर दो|कर देना|भेजो|भेज दो|भेज देना|लिखो|लिख दो|सेंड करो|सेंड|karo|kar do|bhejo|bhej do|send)\s*$""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            // 4. Natural implicit with verb before text: "पापा जी को मैसेज करो कि खाना खा लीजिए"
            Regex(
                """^(.+?)\s*(?:को|ko)\s+(?:मैसेज|मेसेज|संदेश|message|msg)\s*(?:करो|कर दो|भेजो|भेज दो|लिखो|likho|karo|kar do|bhejo|bhej do|send)\s*(?:कि|ki|that|:|-)?\s*(.+)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
        )

        val candidatePatterns = if (mentionsWhatsApp) patterns else patterns.drop(2)
        for ((idxOffset, pattern) in candidatePatterns.withIndex()) {
            val index = if (mentionsWhatsApp) idxOffset else idxOffset + 2
            val match = pattern.find(rawTrimmed) ?: continue
            val rawRecipient = match.groupValues[1]
                .replace(Regex("(हे दक्ष|दक्ष|मेरे लिए|कृपया|प्लीज़|प्लीज|जरा|व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सऐप|वॉट्सएप|पर|पे)", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\b(hey daksh|daksh|please|for me|whatsapp|whats app|watsapp|par|pe|to)\\b", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (rawRecipient.isEmpty() || rawRecipient.lowercase() in pronounRecipients) continue

            val msgGroupIndex = if (index == 0) 3 else 2
            val verbPrefix = if (index == 0) match.groupValues[2].trim() else "pre"
            var rawMessage = match.groupValues[msgGroupIndex]
                .replace(Regex("^(?:मैसेज|मेसेज|संदेश|करो|कर दो|भेजो|भेज दो|लिखो|कि|:|-|\\s)+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^(?:message|msg|karo|kar do|bhejo|bhej do|send|likho|ki|that|:|-|\\s)+", RegexOption.IGNORE_CASE), "")
                .trim()
            if (verbPrefix.isEmpty()) {
                val trimmedEnd = rawMessage
                    .replace(Regex("(?:\\s+(?:मैसेज|मेसेज)?\\s*(?:भेज दो|भेजो|सेंड करो|सेंड|bhej do|bhejo|send))$", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (trimmedEnd.isNotEmpty()) {
                    rawMessage = trimmedEnd
                }
            }
            if (rawRecipient.isNotEmpty() && rawMessage.isNotEmpty()) {
                // Skip if the message itself is a question about notifications or another app
                val msgLower = rawMessage.lowercase()
                if (index >= 2 && (msgLower.contains("नोटिफिकेशन") || msgLower.contains("notification"))) {
                    continue
                }
                return rawRecipient to rawMessage
            }
        }
        return null
    }

    /**
     * Detects command-style WhatsApp instructions (e.g., "खाना खाने के लिए", "जॉब पर चलने के लिए")
     * that should be rewritten into natural, polite messages instead of being sent verbatim.
     */
    fun looksLikeCommandStyleMessage(rawMessage: String): Boolean {
        val lower = rawMessage.trim().lowercase()
        if (lower.isEmpty()) return false
        val cues = listOf(
            "के लिए", "की याद", "बोल दो", "बोल देना", "बोलो", "पूछ लो", "पूछ लेना", "पूछो",
            "याद दिला", "खाने के", "चलने के", "आने के", "जाने के", "लेने के", "करने के",
            "ke liye", "ki yaad", "bol do", "bol dena", "puch lo", "puch lena", "yaad dila",
            "khane ke", "chalne ke", "aane ke", "jane ke", "lene ke",
        )
        return cues.any { lower.contains(it) }
    }

    /**
     * Fast 0ms local Hindi/Hinglish natural message composer fallback (used offline or when LLM times out).
     */
    fun composeNaturalMessageLocal(recipient: String, rawInstruction: String): String {
        val cleaned = rawInstruction.trim()
            .replace(Regex("\\s*(?:बोल दो|बोल देना|बोलो|पूछ लो|पूछ लेना|कह दो|कह देना|मैसेज|भेज दो|भेजो|सेंड करो|bol do|bol dena|puch lo|keh do)$", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.isEmpty()) return rawInstruction.trim()

        val recLower = recipient.trim().lowercase()
        val isRespected = listOf(
            "पापा", "मम्मी", "ममी", "दादा", "दादी", "नाना", "नानी", "चाचा", "चाची",
            "मामा", "मामी", "दीदी", "भैया", "भईया", "सर", "मैम", "अंकल", "आंटी",
            "papa", "dad", "mummy", "mom", "dada", "dadi", "nana", "nani", "chacha",
            "mama", "didi", "bhaiya", "sir", "maam", "uncle", "aunty",
        ).any { recLower.contains(it) }
        val isBroOrFriend = listOf("ब्रो", "भाई", "दोस्त", "bro", "bhai", "dost", "buddy")
            .any { recLower.contains(it) }

        val prefix = when {
            isRespected && !recipient.contains("जी") && !recLower.endsWith("ji") -> "$recipient जी, "
            isRespected -> "$recipient, "
            isBroOrFriend -> "भाई, "
            else -> ""
        }

        val lower = cleaned.lowercase()
        return when {
            lower.contains("खाना खाने") || lower.contains("khana khane") ->
                "${prefix.ifEmpty { "" }}खाना खा लीजिए।".let { if (isBroOrFriend) "भाई, खाना खा ले।" else it }
            lower.contains("जॉब पर चलने") || lower.contains("ऑफिस चलने") || lower.contains("job par chalne") ->
                if (isRespected) "${prefix}जॉब पर चलने का समय हो गया है, चलें?" else "भाई, जॉब पर चलने के लिए तैयार हैं?"
            lower.contains("दवाई लेने") || lower.contains("dawai lene") || lower.contains("medicine") ->
                "${prefix}दवाई ले लीजिएगा।"
            lower.contains("चाय पीने") || lower.contains("chai pine") ->
                if (isBroOrFriend) "भाई, चाय पीने चलें?" else "${prefix}चाय पी लीजिए।"
            lower.contains("कॉल करने") || lower.contains("call karne") ->
                "${prefix}जब फ्री हों तो कॉल कर लीजिएगा।"
            lower.endsWith("के लिए") -> {
                val core = cleaned.removeSuffix("के लिए").trim()
                if (isRespected) "${prefix}$core के बारे में बताइएगा।" else "${prefix.ifEmpty { "" }}$core के लिए तैयार हैं?"
            }
            lower.endsWith("ke liye") -> {
                val core = cleaned.dropLast("ke liye".length).trim()
                if (isRespected) "${prefix}$core ke liye taiyar hain?" else "${prefix.ifEmpty { "" }}$core ke liye ready ho?"
            }
            else -> cleaned
        }
    }

    private fun looksLikeCallOrVideoCall(lower: String, latin: String): Boolean {
        return hasAny(
            lower,
            "कॉल", "फ़ोन", "फोन", "बात करा", "बात करनी", "चेहरा देख", "डायल", "व्हाट्सएप वीडियो", "वाट्सएप वीडियो",
        ) || hasAny(
            latin,
            "call", "dial", "baat kara", "baat karni", "chehra dekh", "whatsapp video",
        )
    }

    fun isYouTubeOrMediaCommand(lower: String, latin: String): Boolean {
        if (looksLikeCallOrVideoCall(lower, latin)) return false
        val hiMatch = hasAny(lower, "यूट्यूब", "गाना", "गाण", "गाने", "सॉन्ग", "वीडियो", "विडियो")
        val enMatch = hasAny(latin, "youtube", "song", "songs", "video", "videos", "gana", "gane", "music")
        return hiMatch || enMatch
    }

    fun cleanYouTubeQuery(raw: String): String = QueryCleaner.cleanYouTubeQuery(raw)

    fun extractRequestedResultOrdinal(raw: String): Int =
        QueryCleaner.extractTargetOrdinalOrNull(raw) ?: 1

    fun wantsYouTubeChannelLatest(raw: String): Boolean {
        val lower = raw.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val hasLatest = hasAny(lower, "लेटेस्ट", "ताज़ा", "ताजा", "नया वीडियो", "नई वीडियो", "नए वीडियो", "सबसे नया") ||
            hasAny(latin, "latest", "newest", "recent video", "naya video", "taza video")
        val hasChannel = hasAny(lower, "चैनल") || hasAny(latin, "channel")
        return hasLatest || (hasChannel && wantsYouTubeAutoPlay(lower, latin))
    }

    fun wantsYouTubeAutoPlay(lower: String, latin: String): Boolean {
        if (QueryCleaner.hasAskAfterSearchCue(lower)) return false
        return hasAny(lower, "प्ले", "चलाओ", "चलाव", "चलावा", "चला दो", "चला देना", "लगा दो", "लगाओ", "बजाओ", "बजा दो", "पहला", "पहली", "दूसरा", "दूसरी", "तीसरा", "तीसरी", "चौथा", "चौथी", "सुनाओ", "सुना दो", "लेटेस्ट", "ताज़ा", "ताजा") ||
            hasAny(latin, "play", "chalao", "chalaw", "chalaaw", "chala de", "chalade", "chala do", "chala dena", "lagao", "laga do", "bajao", "baja de", "baja do", "pehla", "pahla", "first", "second", "2nd", "third", "3rd", "fourth", "4th", "doosra", "dusra", "teesra", "chautha", "sunao", "latest", "newest")
    }

    private fun parseYouTubeSearchParsed(
        raw: String,
        lower: String,
        latin: String,
    ): QueryCleaner.ParsedYouTubeCommand? {
        if (looksLikeCallOrVideoCall(lower, latin)) return null
        if (!isYouTubeOrMediaCommand(lower, latin)) return null

        val mentionsYouTube = hasAny(lower, "यूट्यूब") || hasAny(latin, "youtube")
        val hasMediaWord = hasAny(lower, "गाना", "गाण", "गाने", "सॉन्ग", "वीडियो", "विडियो", "चैनल", "फिल्म", "मूवी", "सिनेमा", "भजन", "भोजपुरी") ||
            hasAny(latin, "song", "songs", "video", "videos", "gana", "gane", "channel", "film", "movie", "filam", "cinema", "bhajan", "bhojpuri")
        val hasSearchIntent = hasAny(lower, "सर्च", "ढूंढो", "खोजो", "बजाओ", "बजा दो", "चलाओ", "चलाव", "चलावा", "चला दो", "दिखाओ", "लगाओ", "लगा दो", "सुनना", "सुनाओ", "प्ले", "पहला", "दूसरा", "तीसरा", "चौथा", "लेटेस्ट", "ताज़ा") ||
            hasAny(latin, "search", "play", "find", "dikhao", "chalao", "chalaw", "chalaaw", "chala de", "chalade", "bajao", "baja de", "lagao", "laga do", "sunao", "first", "second", "third", "latest")

        if (!hasSearchIntent && !hasMediaWord) return null
        if (!mentionsYouTube && !hasMediaWord) return null

        val parsed = QueryCleaner.parseYouTubeCommand(raw)
        if (parsed.searchQuery.isBlank() && !mentionsYouTube) return null
        return parsed
    }

    private fun parseMapsQuery(raw: String, lower: String, latin: String): String? {
        if (isPureQuestionWithoutActionVerb(lower, latin)) return null
        val hasMapsIntent = hasAny(lower, "मैप", "मैप्स", "रास्ता", "नेविगेट", "लोकेशन", "दिशा") ||
            hasAny(latin, "maps", "map ", "navigate", "route to", "directions", "location")
        if (!hasMapsIntent) return null
        val query = stripStopWords(
            raw
                .replace(
                    Regex("(गूगल मैप्स|गूगल मैप|मैप्स|मैप|लोकेशन सेट करो|लोकेशन सेट कर दो|लोकेशन लगाओ|लोकेशन लगा दो|लोकेशन दिखाओ|लोकेशन|रास्ता दिखाओ|रास्ता बताओ|रास्ता|दिशा निर्देश|दिशा|नेविगेट करो|नेविगेट|सेट करो|सेट कर दो|लगाओ|लगा दो|दिखाओ|बताओ|जाने के लिए|के लिए|का|की)", RegexOption.IGNORE_CASE),
                    " ",
                )
                .replace(
                    Regex("\\b(google maps|maps|map|set location|location set karo|location|navigate to|navigate|directions to|directions|route to|route|near me|to go|for going|set|karo|kar do)\\b", RegexOption.IGNORE_CASE),
                    " ",
                ),
        ).replace(Regex("\\s+"), " ").trim()
        return query.takeIf { it.isNotBlank() } ?: ""
    }

    fun parseGmailCommand(raw: String, lower: String, latin: String): String? {
        if (isPureQuestionWithoutActionVerb(lower, latin)) return null
        val mentionsGmail = hasAny(lower, "जीमेल", "ईमेल", "ई-मेल", "मेल") ||
            hasAny(latin, "gmail", "email", "e-mail", "mail")
        if (!mentionsGmail) return null
        val hasAction = hasAny(lower, "खोल", "भेज", "लिख", "कंपोज", "बनाओ") ||
            hasAny(latin, "open", "send", "write", "compose", "khol", "bhejo", "likho")
        if (!hasAction) return null
        // Extract email address if present, otherwise return empty string to open Gmail/compose
        val emailMatch = Regex("""[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}""").find(raw)
        if (emailMatch != null) return emailMatch.value
        val wantsCompose = hasAny(lower, "भेज", "लिख", "कंपोज") || hasAny(latin, "send", "write", "compose", "bhejo", "likho")
        return if (wantsCompose) "COMPOSE" else ""
    }

    fun parseYouTubeCommentText(raw: String, lower: String, latin: String): String? {
        val hasCommentWord = hasAny(lower, "कमेंट", "कॉमेंट", "कमेन्ट") || hasAny(latin, "comment", "kament")
        if (!hasCommentWord) return null
        val hasVerb = hasAny(lower, "करो", "कर दो", "लिखो", "लिख दो", "डालो", "डाल दो", "भेजो") ||
            hasAny(latin, "karo", "kar do", "likho", "likh do", "dalo", "dal do", "post", "add", "write")
        if (!hasVerb) return null
        val afterCue = Regex(
            """(?:कमेंट|कॉमेंट|कमेन्ट|comment|kament)\s*(?:करो|कर\s*दो|लिखो|लिख\s*दो|डालो|डाल\s*दो|भेजो|karo|kar\s*do|likho|dalo|post|add)?\s*(?:कि|ki|that|:|-)?\s*(.+)""",
            RegexOption.IGNORE_CASE,
        ).find(raw)?.groupValues?.getOrNull(1)?.trim()
        val candidate = afterCue?.takeIf { it.isNotBlank() } ?: run {
            Regex("""^(.+?)\s*(?:कमेंट|कॉमेंट|कमेन्ट|comment|kament)\b""", RegexOption.IGNORE_CASE)
                .find(raw)?.groupValues?.getOrNull(1)
                ?.replace(Regex("(इस वीडियो पर|वीडियो पर|पर|पे|me|mein|par|pe|this video|on this video|video|pe|on|a)", RegexOption.IGNORE_CASE), " ")
                ?.trim()
        } ?: return null
        val cleaned = candidate
            .replace(Regex("^(?:कि|ki|that|:|-|['\"“”])+"), "")
            .replace(Regex("(?:['\"“”]|करो|कर दो|लिखो|डालो|भेजो|karo|kar do|likho|dalo|post)$", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.takeIf { it.length >= 2 }
    }

    fun parseInAppClickTarget(raw: String, lower: String, latin: String): String? {
        val hasClickVerb = hasAny(lower, "क्लिक", "टैप", "दबाओ", "दबा दो") ||
            hasAny(latin, "click", "tap", "press")
        if (!hasClickVerb) return null
        // Skip ordinal clicks handled by parseInAppClickOrdinal ("पहला क्लिक करो")
        if (parseInAppClickOrdinal(lower, latin) != null) return null
        // Skip selfie/photo capture handled elsewhere
        if (matchesTakePhoto(lower, latin) || matchesTakeSelfie(lower, latin)) return null
        val cleaned = raw
            .replace(
                Regex("(हे दक्ष|दक्ष|कृपया|प्लीज़|प्लीज|जरा|इस|उस|आइकन|बटन|ऑप्शन|विकल्प|लिंक|कार्ड|पर|पे|को|क्लिक करो|क्लिक कर दो|क्लिक|टैप करो|टैप कर दो|टैप|दबाओ|दबा दो)", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(
                Regex("\\b(hey daksh|daksh|please|icon|button|option|link|card|tab|on|the|par|pe|ko|click karo|click kar do|click|tap karo|tap on|tap|press)\\b", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(Regex("[.,!?;:'\"|।]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.length >= 2 && it.split(" ").size <= 5 }
    }

    private fun parseChromeQuery(raw: String, lower: String, latin: String): String? {
        if (isPureQuestionWithoutActionVerb(lower, latin)) return null
        val isUrl = raw.contains("http://", ignoreCase = true) || raw.contains("https://", ignoreCase = true)
        if (isUrl) {
            val urlMatch = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(raw)
            val url = urlMatch?.value
            if (url != null && !url.contains("youtube.com", ignoreCase = true) && !url.contains("youtu.be", ignoreCase = true)) {
                return url
            }
        }
        // NEVER send song/video/youtube commands to Chrome
        if (isYouTubeOrMediaCommand(lower, latin)) {
            return null
        }
        val explicitWebBrowser = hasAny(lower, "गूगल", "क्रोम", "ब्राउज़र", "ब्राउजर", "वेबसाइट", "पोर्टल") ||
            hasAny(latin, "google", "chrome", "browser", "website", "portal", "site")
        if (!explicitWebBrowser) return null
        val hasSearchIntent = hasAny(lower, "सर्च", "गूगल पर", "क्रोम में", "ढूंढो", "खोलो", "ले चलो", "ले जाओ", "वेबसाइट", "पोर्टल") ||
            hasAny(latin, "google par", "search ", "open chrome", "chrome kholo", "find ", "website", "portal", "site", "take me to", "le chalo", "le jao")
        if (!hasSearchIntent) return null
        val query = stripStopWords(
            raw
                .replace(Regex("(गूगल|क्रोम|ब्राउज़र|ब्राउजर|वेबसाइट|पोर्टल|साइट|में|पर|पे|सर्च|ढूंढो|ले चलो|ले जाओ|जाओ|खोलो)", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\b(google|chrome|browser|website|portal|site|search|for|on|in|me|mein|and|aur|take me to|go to|open|le chalo|le jao)\\b", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""(?<![\p{L}\p{M}])और(?![\p{L}\p{M}])"""), " "),
        )
        return query.takeIf { it.isNotBlank() }
    }

    private fun isDismissalTrigger(lower: String, latin: String): Boolean {
        if (hasAny(lower, "वाईफाई", "ब्लूटूथ", "हॉटस्पॉट", "डेटा") ||
            hasAny(latin, "wifi", "bluetooth", "hotspot", "data")
        ) {
            return false
        }
        val hiTriggers = arrayOf(
            "रहने दो", "बस हो गया", "हो गया", "बंद करो", "बंद कर दो", "टास्क बंद करो",
            "टास्क रोको", "रुको", "रुको ज़रा", "रुको जरा", "रुक जाओ", "छोड़ दो", "छोड़ो",
            "कुछ नहीं", "बाय", "चुप हो जाओ", "स्टॉप", "कैंसल", "कैंसिल करो", "कैंसिल कर दो",
        )
        val enTriggers = arrayOf(
            "rehne do", "rahene do", "bas ho gaya", "ho gaya", "band karo", "band kar do",
            "task band karo", "ruko", "ruko zara", "ruk jao", "chhod do", "chhodo",
            "kuch nahi", "kuchh nahi", "nothing else", "bye", "chup ho jao",
            "stop", "stop karo", "cancel", "cancel karo", "cancel kar do",
            "done", "ok done", "thats it", "that's it",
        )
        if (hasAny(lower, *hiTriggers)) return true
        val latinWords = latin.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (latinWords.size <= 4 && enTriggers.any { latin == it || latin.contains(" $it") || latin.startsWith("$it ") }) {
            return true
        }
        return false
    }

    fun parsePlayStoreDownloadTask(rawInput: String): LocalCommand? {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return null
        val normalized = normalizeHindiSttTypos(raw)
        val lower = normalized.lowercase()
        val latin = transliterateDevanagariToLatin(lower)

        val hasDownloadCue = hasAny(
            lower,
            "डाउनलोड", "इंस्टॉल", "इन्सटॉल", "प्ले स्टोर", "प्लेस्टोर",
        ) || hasAny(
            latin,
            "download", "install", "play store", "playstore",
        )
        if (!hasDownloadCue) return null

        // Do not hijack file/document/media/YouTube song downloads
        if (hasAny(
                lower,
                "फाइल", "पीडीएफ", "इमेज", "तस्वीर", "गाना", "सोंग", "मूवी", "फिल्म", "रील", "शॉर्ट",
            ) || hasAny(
                latin,
                "pdf", "song", "audio", "mp3", "mp4", "movie", "film", "reel", "document", "file",
            )
        ) {
            return null
        }

        val query = stripPlayStoreNoiseWords(normalized)
        if (query.length < 2) return null

        val title = UserPrefs.getUserTitle()
        return LocalCommand(
            action = DakshAction(
                replyHi = "$title, Google Play Store पर $query खोज रहा हूँ।",
                action = GeminiBrainClient.ACTION_APP_TASK,
                target = "$PLAY_STORE_SEARCH_PREFIX$query",
                needsConfirm = false,
            ),
            shouldMinimize = true,
        )
    }

    fun stripPlayStoreNoiseWords(raw: String): String {
        return raw
            .replace(
                Regex("(हे दक्ष|दक्ष|मेरे लिए|कृपया|प्लीज़|प्लीज|जरा|Google\\s*Play\\s*Store|Play\\s*Store|playstore|प्ले\\s*स्टोर|प्लेस्टोर|डाउनलोड|इंस्टॉल|इन्सटॉल|खोजो|खोलो|खोल दो|खोल|कर दो|करो|चाहिए|एक|पर|में|से)", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(
                Regex("\\b(hey daksh|daksh|please|for me|my|the|google|play|store|download|install|search|open|find|app|karo|kar do|krdo|chahiye|ek|on|in|from|par|pe|me|mein)\\b", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(Regex("[.,!?;:'\"|।]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    data class ParsedRelationDetails(
        val personName: String,
        val relationship: String,
        val tone: String,
    )

    fun isRelationTalkTrigger(rawInput: String): Boolean {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return false
        val normalized = normalizeHindiSttTypos(raw)
        val lower = normalized.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        // Exclude normal phone/video call commands that name WhatsApp/Phone
        if (hasAny(lower, "वीडियो कॉल", "कॉल लगा", "फोन लगा") ||
            hasAny(latin, "video call", "phone call", "call lagao")
        ) {
            return false
        }
        return hasAny(
            lower,
            "इस बंदे से बात करो",
            "इस व्यक्ति से बात करो",
            "इनसे बात करो",
            "इन से बात करो",
            "इससे बात करो",
            "उनसे बात करो",
            "उन से बात करो",
            "मेरी तरफ से बात करो",
            "मेरी जगह बात करो",
            "बात संभालो",
        ) || hasAny(
            latin,
            "is bande se baat karo",
            "is vyakti se baat karo",
            "in se baat karo",
            "inse baat karo",
            "isse baat karo",
            "unse baat karo",
            "meri taraf se baat karo",
            "talk to this person",
            "talk to him",
            "talk to her",
            "talk on my behalf",
            "speak to this person",
        )
    }

    fun parseRelationDetails(rawInput: String): ParsedRelationDetails {
        val raw = rawInput.trim()
        val lower = raw.lowercase()
        val latin = transliterateDevanagariToLatin(lower)

        val relationship = when {
            hasAny(lower, "पापा", "पिता", "अब्बू", "डैड") || hasAny(latin, "papa", "pita", "dad", "father") -> "Father / पापा"
            hasAny(lower, "मम्मी", "माँ", "मां", "अम्मी", "मॉम") || hasAny(latin, "mummy", "maa", "mom", "mother") -> "Mother / मम्मी"
            hasAny(lower, "भाई", "भैया", "ब्रदर") || hasAny(latin, "bhai", "bhaiya", "brother") -> "Brother / भाई"
            hasAny(lower, "बहन", "दीदी", "सिस्टर") || hasAny(latin, "behan", "didi", "sister") -> "Sister / बहन"
            hasAny(lower, "दोस्त", "मित्र", "यार", "फ्रेंड") || hasAny(latin, "dost", "yaar", "friend") -> "Friend / दोस्त"
            hasAny(lower, "बॉस", "सर", "मैम", "मैडम", "टीचर", "क्लाइंट") || hasAny(latin, "boss", "sir", "maam", "madam", "teacher", "client") -> "Senior / Boss / Client"
            hasAny(lower, "चाचा", "मामा", "अंकल", "आंटी", "रिश्तेदार") || hasAny(latin, "chacha", "mama", "uncle", "aunty", "relative") -> "Relative / रिश्तेदार"
            hasAny(lower, "पत्नी", "वाइफ", "हसबैंड", "पति", "गर्लफ्रेंड", "बॉयफ्रेंड") || hasAny(latin, "wife", "husband", "girlfriend", "boyfriend", "partner") -> "Partner"
            else -> raw.take(100)
        }

        val tone = when {
            hasAny(lower, "अदब", "इज्जत", "सम्मान", "औपचारिक", "सीरियस", "गंभीर") ||
                hasAny(latin, "adab", "izzat", "respectful", "formal", "serious", "polite") ->
                "Polite, respectful & formal"
            hasAny(lower, "मजाक", "मज़ाक", "हंसी", "चिल", "फ्री") ||
                hasAny(latin, "mazak", "funny", "casual", "chill", "friendly") ->
                "Warm, friendly & casual"
            hasAny(lower, "प्यार", "आराम", "मीठे", "नरम", "साफ") ||
                hasAny(latin, "pyar", "aaram", "sweet", "gentle", "calm") ->
                "Sweet, gentle & calm"
            else -> raw.take(80).ifBlank { "Polite, warm & helpful" }
        }

        val nameMatch = Regex(
            """(?:नाम\s+([A-Za-z\u0900-\u097F]+)|name\s+is\s+([A-Za-z\u0900-\u097F]+)|ये\s+([A-Za-z\u0900-\u097F]+)\s+(?:हैं|है))""",
            RegexOption.IGNORE_CASE,
        ).find(raw)
        val personName = nameMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }.orEmpty()
        return ParsedRelationDetails(
            personName = personName,
            relationship = relationship,
            tone = tone,
        )
    }

    private fun parseInAppWhatsAppFollowUp(raw: String, lower: String, latin: String): String? {
        if (isStudyOrKnowledgeQuery(raw)) return null
        val patterns = listOf(
            Regex(
                """(?:इसको|इसे|इनको|उसे|उसको)\s*(?:मैसेज|मेसेज|संदेश|message|msg)?\s*(?:करो|कर दो|भेजो|भेज दो|लिखो|टाइप करो|type|karo|bhejo|send)?\s*(?:कि|ki|that|:|-)?\s*(.+)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            Regex(
                """(?:isko|ise|inko|use|usko)\s*(?:message|msg)?\s*(?:karo|kar do|bhejo|bhej do|type|send|likho)?\s*(?:ki|that|:|-)?\s*(.+)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            Regex(
                """(?:ये|यह)?\s*(?:मैसेज|मेसेज|message|msg)\s*(?:टाइप करो|टाइप कर दो|भेजो|भेज दो|करो|type karo|bhejo|send|karo)\s*(?:कि|ki|:|-)?\s*(.+)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
        )
        for (pattern in patterns) {
            val match = pattern.find(raw.trim()) ?: continue
            val msg = match.groupValues[1]
                .replace(Regex("^(?:मैसेज|मेसेज|संदेश|करो|कर दो|भेजो|भेज दो|लिखो|टाइप|कि|:|-|\\s)+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^(?:message|msg|karo|kar do|bhejo|bhej do|send|type|likho|ki|that|:|-|\\s)+", RegexOption.IGNORE_CASE), "")
                .trim()
            if (msg.isNotBlank()) return msg
        }
        return null
    }

    private fun parseInAppScroll(lower: String, latin: String): String? {
        val downMatch = hasAny(lower, "नीचे स्क्रॉल", "स्क्रॉल डाउन", "नीचे करो", "नीचे जाओ", "नीचे दिखाओ", "थोड़ा नीचे") ||
            hasAny(latin, "scroll down", "niche scroll", "neeche scroll", "niche karo", "neeche karo")
        if (downMatch) return "DOWN"
        val upMatch = hasAny(lower, "ऊपर स्क्रॉल", "स्क्रॉल अप", "ऊपर करो", "ऊपर जाओ", "ऊपर दिखाओ", "थोड़ा ऊपर") ||
            hasAny(latin, "scroll up", "upar scroll", "oopar scroll", "upar karo", "oopar karo")
        if (upMatch) return "UP"
        return null
    }

    private fun parseInAppClickOrdinal(lower: String, latin: String): Int? {
        val hasClickIntent = hasAny(
            lower,
            "चलाओ", "चला दो", "चला", "खोलो", "खोल दो", "दिखाओ", "देखो", "प्ले", "क्लिक",
            "वीडियो", "गाना", "वाला", "नंबर", "रिजल्ट", "प्रोडक्ट",
        ) || hasAny(
            latin,
            "play", "open", "click", "video", "song", "result", "product", "wala", "number", "chalao", "kholo",
        )
        if (!hasClickIntent && lower.split(Regex("\\s+")).size > 3) return null
        // Avoid hijacking a full YouTube search command like "YouTube खोलो और खेसारी लाल..."
        if (hasAny(lower, "यूट्यूब", "सर्च") || hasAny(latin, "youtube", "search")) return null

        return when {
            hasAny(lower, "दूसरा", "दूसरी", "दूसरे", "2nd", "second") ||
                hasAny(latin, "doosra", "dusra", "doosri", "dusri", "second", "2nd") -> 2
            hasAny(lower, "तीसरा", "तीसरी", "तीसरे", "3rd", "third") ||
                hasAny(latin, "teesra", "teesri", "third", "3rd") -> 3
            hasAny(lower, "चौथा", "चौथी", "चौथे", "4th", "fourth") ||
                hasAny(latin, "chautha", "chauthi", "fourth", "4th") -> 4
            hasAny(lower, "पहला", "पहली", "पहले", "1st", "first") ||
                hasAny(latin, "pehla", "pahla", "pehli", "pahli", "first", "1st") -> 1
            else -> null
        }
    }

    private fun parseInAppSearch(raw: String, lower: String, latin: String): String? {
        if (isPureQuestionWithoutActionVerb(lower, latin)) return null
        if (isYouTubeOrMediaCommand(lower, latin)) return null
        if (hasAny(lower, "गूगल", "क्रोम", "मैप", "मैप्स") || hasAny(latin, "google", "chrome", "maps")) {
            return null
        }
        // Live-info queries (gold price, weather, score, news) without an explicit in-app cue belong in (d) Google Search Q&A
        if (GeminiBrainClient.isLiveInfoQuery(raw) &&
            !hasAny(lower, "इसमें", "यहाँ", "यहा") &&
            !hasAny(latin, "isme", "here")
        ) {
            return null
        }
        val hasSearchIntent = hasAny(lower, "सर्च", "ढूंढो", "खोजो") ||
            hasAny(latin, "search", "find ", "dhundo", "khojo")
        if (!hasSearchIntent) return null
        val cleaned = raw
            .replace(Regex("(हे दक्ष|दक्ष|ये|यह|इसमें|यहाँ|यहा|पर|पे|में|सर्च करो|सर्च कर दो|सर्च|ढूंढो|खोजो|करो|दिखाओ)", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(hey daksh|daksh|ye|yeh|isme|is me|here|search|find|dhundo|khojo|karo|for)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("[.,!?;:'\"|।]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.isNotBlank() }
    }

    fun isStudyOrKnowledgeQuery(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val explicitMessaging = hasAny(lower, "व्हाट्सएप", "व्हाट्सऐप", "वाट्सएप", "मैसेज भेजो", "मेसेज भेजो", "मैसेज करो", "मेसेज करो") ||
            hasAny(latin, "whatsapp", "send message", "msg karo", "message karo")
        if (explicitMessaging) return false
        val hasStudyTerm = hasAny(
            lower,
            "सूत्र", "फार्मूला", "फ़ॉर्मूला", "त्रिकोणमिति", "बीजगणित", "ज्यामिति",
            "समीकरण", "प्रमेय", "अवकलन", "समाकलन", "परिभाषा", "नियम", "इतिहास",
            "सिलेबस", "नोट्स", "उदाहरण", "अंतर", "सिद्धान्त", "सिद्धांत", "भौतिक", "रसायन", "गणित",
        ) || hasAny(
            latin,
            "formula", "formulas", "trigonometry", "algebra", "geometry", "calculus",
            "equation", "theorem", "definition", "syllabus", "notes", "derivation",
            "integration", "differentiation", "physics", "chemistry", "maths", "math",
            "biology", "history", "geography", "difference between", "sutra", "trikonmiti",
            "explain", "samjhao", "samjhaiye", "python", "kotlin", "java", "javascript", "sql", "html", "css",
        )
        return hasStudyTerm
    }

    fun isPureQuestionWithoutActionVerb(lower: String, latin: String): Boolean {
        if (isStudyOrKnowledgeQuery(lower)) return true
        val hasQuestionCue = hasAny(
            lower,
            "क्या है", "क्या होता", "क्या होती", "कैसे काम", "क्यों ", "किसने बनाया",
            "कौन है", "क्या मतलब", "के बारे में बता",
        ) || hasAny(
            latin,
            "what is ", "what are ", "who is ", "who made ", "how does ", "why does ",
            "kya hai", "kya hota", "kya hoti", "kaise kaam", "kisne banaya", "kaun hai",
        )
        if (!hasQuestionCue) return false
        val hasExplicitCommandVerb = hasAny(
            lower,
            "खोलो", "खोल दो", "ओपन", "चालू", "बंद करो", "चलाओ", "चला दो", "प्ले",
            "भेजो", "भेज दो", "कॉल", "सर्च करो", "स्क्रॉल", "क्लिक", "सेट करो",
            "लगाओ", "हटाओ", "डिलीट", "खींच",
        ) || hasAny(
            latin,
            "open ", "launch ", "start ", "turn on", "turn off", "play ", "send ",
            "call ", "search karo", "scroll ", "click ", "set ", "take ", "kholo", "bhejo",
        )
        return !hasExplicitCommandVerb
    }

    private fun parseOpenAppTarget(raw: String, lower: String): String? {
        val openTriggers = listOf(
            "खोलो", "खोल दो", "खोलिए", "खोल", "चालू करो", "चालू कर", "ऑन करो", "ओपन करो", "ओपन",
            "open", "launch", "start", "kholo", "khol do", "kholiye", "chalao", "chalu karo",
        )
        val hasOpenTrigger = openTriggers.any { lower.contains(it) }
        if (!hasOpenTrigger) return null
        val cleaned = stripStopWords(raw)
        return cleaned.takeIf { it.length >= 2 }
    }

    fun stripStopWords(raw: String): String {
        return raw
            .replace(
                Regex("(हे दक्ष|दक्ष|मेरे लिए|कृपया|प्लीज़|प्लीज|जरा|ऐप|एप|खोल दो|खोलिए|खोलो|खोल|दिखाओ|सर्च करो|सर्च|ढूंढो|चलाओ|बजाओ|चालू करो|ऑन करो|ओपन करो|ओपन|कर दो|करो|लगाओ|वाला)", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(
                Regex("\\b(hey daksh|daksh|please|for me|my|the|app|open|launch|start|show|search|play|find|kholo|khol do|kholiye|dikhao|chalao|bajao|chalu karo|karo|kar do|on)\\b", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(Regex("[.,!?;:'\"|।]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun normalizeHindiSttTypos(input: String): String {
        if (input.isBlank()) return input
        var text = input
        val lower = text.lowercase()
        if ((lower.contains("म्यूजिक एप्लिकेशन") || lower.contains("म्यूजिक ऐप्लिकेशन") ||
                lower.contains("music application")) &&
            SHOPPING_CONTEXT_REGEX.containsMatchIn(lower)
        ) {
            text = text
                .replace("म्यूजिक एप्लिकेशन", "meesho")
                .replace("म्यूजिक ऐप्लिकेशन", "meesho")
                .replace(Regex("(?i)music\\s+application"), "meesho")
        }
        for ((pattern, replacement) in HINDI_STT_TYPO_RULES) {
            text = pattern.replace(text, replacement)
        }
        return text
    }

    private val SHOPPING_CONTEXT_REGEX = Regex(
        "(शर्ट|टी-शर्ट|टीशर्ट|हुडी|कुर्ती|साड़ी|सूट|जूते|चप्पल|ऑर्डर|खरीद|कार्ट|साइज|साइज़|रुपये|रुपए|कपड़े|प्रोडक्ट|डिलीवरी|order|shirt|t-shirt|tshirt|hoodie|kurti|saree|shoes|buy|cart|size|price|product)",
        RegexOption.IGNORE_CASE,
    )

    fun normalizeName(input: String): String {
        val typoNormalized = normalizeHindiSttTypos(input.lowercase())
        val latin = transliterateDevanagariToLatin(typoNormalized)
        return latin.replace(Regex("[^a-z0-9]"), "")
    }

    fun transliterateDevanagariToLatin(input: String): String {
        // Check well-known common Hindi phonetic app names & STT typos first for ultra-accurate matching
        var text = normalizeHindiSttTypos(input)
        KNOWN_HINDI_APP_MAP.forEach { (hi, en) ->
            if (text.contains(hi, ignoreCase = true)) {
                text = text.replace(hi, en, ignoreCase = true)
            }
        }
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val mapped = DEVANAGARI_MAP[ch]
            if (mapped != null) {
                out.append(mapped)
            } else {
                out.append(ch)
            }
            i += 1
        }
        return out.toString()
    }

    private fun hasAny(text: String, vararg tokens: String): Boolean =
        tokens.any { text.contains(it) }

    // Ordered longest-first so full app names are replaced before shorter stems (e.g., क्वाट्सएप before क्वाट्स)
    private val KNOWN_HINDI_APP_MAP = listOf(
        "व्हाट्सऐप" to "whatsapp",
        "व्हाट्सएप" to "whatsapp",
        "व्हाट्स एप" to "whatsapp",
        "व्हाट्स ऐप" to "whatsapp",
        "क्वाट्सऐप" to "whatsapp",
        "क्वाट्सएप" to "whatsapp",
        "क्वाट्स एप" to "whatsapp",
        "क्वाटसप" to "whatsapp",
        "वॉट्सऐप" to "whatsapp",
        "वॉट्सएप" to "whatsapp",
        "वॉट्स एप" to "whatsapp",
        "वाट्सऐप" to "whatsapp",
        "वाट्सएप" to "whatsapp",
        "वाट्स एप" to "whatsapp",
        "वटसऐप" to "whatsapp",
        "वटसेप" to "whatsapp",
        "वॉटसेप" to "whatsapp",
        "क्वाटसेप" to "whatsapp",
        "क्वाट्सप" to "whatsapp",
        "व्हाटसप" to "whatsapp",
        "वटसप" to "whatsapp",
        "वाटसप" to "whatsapp",
        "क्वाट्स" to "whatsapp",
        "वॉट्स" to "whatsapp",
        "इंस्टाग्राम" to "instagram",
        "इन्स्टाग्राम" to "instagram",
        "इन्सटाग्राम" to "instagram",
        "इंसटाग्राम" to "instagram",
        "इंस्टा ग्राम" to "instagram",
        "इंस्टाग्रम" to "instagram",
        "इंस्टागरम" to "instagram",
        "इन्स्टाग्रम" to "instagram",
        "इंस्टा" to "instagram",
        "इन्स्टा" to "instagram",
        "इंसटा" to "instagram",
        "यूट्यूब" to "youtube",
        "युट्यूब" to "youtube",
        "यूटीयूब" to "youtube",
        "यू ट्यूब" to "youtube",
        "यू ट्युब" to "youtube",
        "यूटुब" to "youtube",
        "युटुब" to "youtube",
        "युटूब" to "youtube",
        "युट्युब" to "youtube",
        "टेलीग्राम" to "telegram",
        "टेलीग्रम" to "telegram",
        "टेलिग्राम" to "telegram",
        "टेली ग्राम" to "telegram",
        "पे टी एम" to "paytm",
        "पेटियम" to "paytm",
        "पेटीएम" to "paytm",
        "मीशो" to "meesho",
        "मिशो" to "meesho",
        "मिंत्रा" to "myntra",
        "मिन्त्रा" to "myntra",
        "अजियो" to "ajio",
        "आजियो" to "ajio",
        "नायका" to "nykaa",
        "स्नैपडील" to "snapdeal",
        "जियोमार्ट" to "jiomart",
        "बिगबास्केट" to "bigbasket",
        "मेकमाईट्रिप" to "makemytrip",
        "आईआरसीटीसी" to "irctc",
        "बुकमायशो" to "bookmyshow",
        "शॉप्सी" to "shopsy",
        "फेसबुक" to "facebook",
        "फेसबूक" to "facebook",
        "फेस बुक" to "facebook",
        "स्नैपचैट" to "snapchat",
        "स्नेपचैट" to "snapchat",
        "ट्विटर" to "twitter",
        "क्रोम ब्राउज़र" to "chrome",
        "क्रोम ब्राउजर" to "chrome",
        "क्रोम" to "chrome",
        "क्रॉम" to "chrome",
        "स्विगी" to "swiggy",
        "ज़ोमैटो" to "zomato",
        "जोमैटो" to "zomato",
        "जोमेटो" to "zomato",
        "अमेज़न" to "amazon",
        "अमेजन" to "amazon",
        "अमज़ोन" to "amazon",
        "फ्लिपकार्ट" to "flipkart",
        "फ्लिप्कार्ट" to "flipkart",
        "फोनपे" to "phonepe",
        "फ़ोनपे" to "phonepe",
        "फोन पे" to "phonepe",
        "फ़ोन पे" to "phonepe",
        "जीपे" to "gpay",
        "गूगल पे" to "googlepay",
        "स्पॉटिफाई" to "spotify",
        "स्पोटिफाई" to "spotify",
        "स्पॉटीफाई" to "spotify",
        "नेटफ्लिक्स" to "netflix",
        "हॉटस्टार" to "hotstar",
        "कैलकुलेटर" to "calculator",
        "कैलेंडर" to "calendar",
        "गैलरी" to "gallery",
        "कैमरा" to "camera",
        "सेटिंग्स" to "settings",
        "सेटिंग" to "settings",
        "जीमेल" to "gmail",
        "ड्राइव" to "drive",
        "मैप्स" to "maps",
        "मैप" to "maps",
        "ओला" to "ola",
        "उबर" to "uber",
        "रैपिडो" to "rapido",
        "ज़ेप्टो" to "zepto",
        "जेप्टो" to "zepto",
        "ब्लिंकिट" to "blinkit",
    )

    // Pre-compiled STT typo regex rules applied before command parsing and app matching.
    // Sorted longest-first; uses Unicode letter/mark boundaries so Devanagari matras are respected.
    private val HINDI_STT_TYPO_RULES: List<Pair<Regex, String>> = listOf(
        // WhatsApp Hindi/Hinglish STT typos
        "व्हाट्सऐप" to "whatsapp",
        "व्हाट्सएप" to "whatsapp",
        "व्हाट्स एप" to "whatsapp",
        "व्हाट्स ऐप" to "whatsapp",
        "क्वाट्सऐप" to "whatsapp",
        "क्वाट्सएप" to "whatsapp",
        "क्वाट्स एप" to "whatsapp",
        "क्वाटसप" to "whatsapp",
        "वॉट्सऐप" to "whatsapp",
        "वॉट्सएप" to "whatsapp",
        "वॉट्स एप" to "whatsapp",
        "वाट्सऐप" to "whatsapp",
        "वाट्सएप" to "whatsapp",
        "वाट्स एप" to "whatsapp",
        "वटसऐप" to "whatsapp",
        "वटसेप" to "whatsapp",
        "वॉटसेप" to "whatsapp",
        "क्वाटसेप" to "whatsapp",
        "क्वाट्सप" to "whatsapp",
        "व्हाटसप" to "whatsapp",
        "वटसप" to "whatsapp",
        "वाटसप" to "whatsapp",
        "क्वाट्स" to "whatsapp",
        "वॉट्स" to "whatsapp",
        "whats app" to "whatsapp",
        "watsapp" to "whatsapp",
        "whatsap" to "whatsapp",
        "watsap" to "whatsapp",
        "whatsup" to "whatsapp",
        "whastapp" to "whatsapp",
        "whtsapp" to "whatsapp",
        // Instagram Hindi/Hinglish STT typos
        "इंस्टाग्राम" to "instagram",
        "इन्स्टाग्राम" to "instagram",
        "इन्सटाग्राम" to "instagram",
        "इंसटाग्राम" to "instagram",
        "इंस्टा ग्राम" to "instagram",
        "इंस्टाग्रम" to "instagram",
        "इंस्टागरम" to "instagram",
        "इन्स्टाग्रम" to "instagram",
        "इन्स्टा" to "instagram",
        "इंसटा" to "instagram",
        "इंस्टा" to "instagram",
        "insta gram" to "instagram",
        "instagrm" to "instagram",
        "instgram" to "instagram",
        "istagram" to "instagram",
        "insta" to "instagram",
        // YouTube Hindi/Hinglish STT typos
        "यूट्यूब" to "youtube",
        "युट्यूब" to "youtube",
        "यूटीयूब" to "youtube",
        "यू ट्यूब" to "youtube",
        "यू ट्युब" to "youtube",
        "यूटुब" to "youtube",
        "युटुब" to "youtube",
        "युटूब" to "youtube",
        "युट्युब" to "youtube",
        "you tube" to "youtube",
        "youtbe" to "youtube",
        "youtub" to "youtube",
        "utube" to "youtube",
        "utub" to "youtube",
        // Other frequent app STT typos
        "टेलीग्राम" to "telegram",
        "टेलीग्रम" to "telegram",
        "टेलिग्राम" to "telegram",
        "टेली ग्राम" to "telegram",
        "पे टी एम" to "paytm",
        "पेटियम" to "paytm",
        "फेस बुक" to "facebook",
        "फेसबूक" to "facebook",
        "फोन पे" to "phonepe",
        "फ़ोन पे" to "phonepe",
        "क्रोम ब्राउज़र" to "chrome",
        "क्रोम ब्राउजर" to "chrome",
        "क्रॉम" to "chrome",
        "स्पॉटीफाई" to "spotify",
        "फ्लिप्कार्ट" to "flipkart",
        "जोमेटो" to "zomato",
        "अमज़ोन" to "amazon",
        "स्नेपचैट" to "snapchat",
        "मिशो" to "meesho",
        "मिंत्रा" to "myntra",
        "मिन्त्रा" to "myntra",
        "अजियो" to "ajio",
        "आजियो" to "ajio",
        "नायका" to "nykaa",
        "स्नैपडील" to "snapdeal",
        "जियोमार्ट" to "jiomart",
        "बिगबास्केट" to "bigbasket",
        "मेकमाईट्रिप" to "makemytrip",
        "आईआरसीटीसी" to "irctc",
        "बुकमायशो" to "bookmyshow",
        "शॉप्सी" to "shopsy",
        "जेमिनी" to "gemini",
        "जेमिनाई" to "gemini",
        "जेमीनी" to "gemini",
        "एआई स्टूडियो" to "ai studio",
        "गूगल एआई स्टूडियो" to "google ai studio",
    )
        .sortedByDescending { it.first.length }
        .map { (typo, canonical) ->
            val regex = Regex(
                """(?<![\p{L}\p{M}])${Regex.escape(typo)}(?![\p{L}\p{M}])""",
                setOf(RegexOption.IGNORE_CASE),
            )
            regex to canonical
        }

    private val ECOMMERCE_APP_TARGETS = setOf(
        "meesho", "amazon", "flipkart", "myntra", "ajio", "nykaa",
        "snapdeal", "jiomart", "bigbasket", "shopsy", "swiggy",
        "zomato", "zepto", "blinkit",
    )

    private val TASK_APP_TARGETS = listOf(
        "google ai studio", "ai studio", "aistudio",
        "gemini", "meesho", "amazon", "flipkart", "myntra", "ajio", "nykaa",
        "snapdeal", "jiomart", "bigbasket", "shopsy", "swiggy", "zomato",
        "zepto", "blinkit", "chrome", "makemytrip", "irctc", "bookmyshow",
        "ola", "uber", "rapido", "instagram", "facebook", "telegram",
        "spotify", "netflix", "hotstar",
    )

    private val CANONICAL_APP_TARGETS = listOf(
        "whatsapp", "instagram", "youtube", "telegram", "paytm", "phonepe",
        "gpay", "googlepay", "facebook", "snapchat", "twitter", "chrome",
        "gemini", "maps", "spotify", "netflix", "hotstar", "flipkart", "amazon",
        "meesho", "myntra", "ajio", "nykaa", "snapdeal", "jiomart",
        "bigbasket", "shopsy", "makemytrip", "irctc", "bookmyshow",
        "zomato", "swiggy", "zepto", "blinkit", "gmail",
        "drive", "gallery", "camera", "calculator", "calendar", "settings",
        "ola", "uber", "rapido",
    )

    private val CANONICAL_DISPLAY_NAMES = mapOf(
        "gemini" to "Gemini",
        "aistudio" to "Google AI Studio",
        "ai studio" to "Google AI Studio",
        "whatsapp" to "WhatsApp",
        "instagram" to "Instagram",
        "youtube" to "YouTube",
        "telegram" to "Telegram",
        "paytm" to "Paytm",
        "phonepe" to "PhonePe",
        "gpay" to "GPay",
        "googlepay" to "Google Pay",
        "facebook" to "Facebook",
        "snapchat" to "Snapchat",
        "twitter" to "Twitter",
        "chrome" to "Chrome",
        "maps" to "Maps",
        "spotify" to "Spotify",
        "netflix" to "Netflix",
        "hotstar" to "Hotstar",
        "flipkart" to "Flipkart",
        "amazon" to "Amazon",
        "meesho" to "Meesho",
        "myntra" to "Myntra",
        "ajio" to "Ajio",
        "nykaa" to "Nykaa",
        "snapdeal" to "Snapdeal",
        "jiomart" to "JioMart",
        "bigbasket" to "BigBasket",
        "shopsy" to "Shopsy",
        "makemytrip" to "MakeMyTrip",
        "irctc" to "IRCTC",
        "bookmyshow" to "BookMyShow",
        "zomato" to "Zomato",
        "swiggy" to "Swiggy",
        "zepto" to "Zepto",
        "blinkit" to "Blinkit",
        "gmail" to "Gmail",
        "drive" to "Drive",
        "gallery" to "Gallery",
        "camera" to "Camera",
        "calculator" to "Calculator",
        "calendar" to "Calendar",
        "settings" to "Settings",
        "ola" to "Ola",
        "uber" to "Uber",
        "rapido" to "Rapido",
    )

    private val DEVANAGARI_MAP: Map<Char, String> = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri",
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'क़' to "q", 'ख़' to "kh", 'ग़' to "g", 'ज़' to "z", 'ड़' to "r", 'ढ़' to "rh", 'फ़' to "f",
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ृ' to "ri",
        'ं' to "n", 'ँ' to "n", 'ः' to "h", '्' to "", '़' to "", 'ॅ' to "e", 'ॉ' to "o",
        '०' to "0", '१' to "1", '२' to "2", '३' to "3", '४' to "4",
        '५' to "5", '६' to "6", '७' to "7", '८' to "8", '९' to "9",
    )

    fun matchesTakeSelfie(lower: String, latin: String): Boolean {
        val isVisionAsk = lower.contains("क्या दिख") || lower.contains("देखकर बता") ||
            lower.contains("ये क्या है") || lower.contains("पढ़ो") || latin.contains("kya dikh")
        if (isVisionAsk) return false
        return lower.contains("सेल्फी") ||
            lower.contains("selfie") ||
            lower.contains("फ्रंट कैमरा") ||
            lower.contains("front camera") ||
            lower.contains("आगे वाला कैमरा") ||
            latin.contains("selfi")
    }

    fun matchesTakePhoto(lower: String, latin: String): Boolean {
        val isVisionAsk = lower.contains("क्या दिख") || lower.contains("देखकर बता") ||
            lower.contains("ये क्या है") || lower.contains("पढ़ो") || latin.contains("kya dikh") ||
            lower.contains("बनाओ") || lower.contains("एडिट") || lower.contains("edit")
        if (isVisionAsk) return false
        val hasPhotoWord = lower.contains("फोटो") || lower.contains("फ़ोटो") ||
            lower.contains("तस्वीर") || lower.contains("photo") ||
            lower.contains("picture") || latin.contains("foto") ||
            latin.contains("photo") || latin.contains("tasveer")
        val hasCaptureVerb = lower.contains("खींच") || lower.contains("क्लिक") ||
            lower.contains("कैप्चर") || lower.contains("ले लो") ||
            lower.contains("लो") || lower.contains("take") ||
            lower.contains("click") || lower.contains("capture") ||
            lower.contains("snap") || latin.contains("khich") ||
            latin.contains("kheech") || latin.contains("le lo")
        return hasPhotoWord && hasCaptureVerb
    }

    fun parseWhatsAppShareDownloadOnly(rawInput: String): LocalCommand? {
        val parsed = DownloadsShareHelper.parseShareRequest(rawInput) ?: return null
        val title = UserPrefs.getUserTitle()
        val reply = if (parsed.recipientHint.isNotBlank()) {
            "डाउनलोड फ़ाइल निकालकर ${parsed.recipientHint} के लिए WhatsApp पर तैयार कर रहा हूँ।"
        } else {
            "डाउनलोड फ़ाइल निकालकर WhatsApp में शेयर कर रहा हूँ।"
        }
        return LocalCommand(
            action = DakshAction(
                replyHi = reply,
                action = ACTION_WHATSAPP_SHARE_DOWNLOAD,
                target = parsed.recipientHint,
                needsConfirm = false,
            ),
            shouldMinimize = true,
        )
    }
}
