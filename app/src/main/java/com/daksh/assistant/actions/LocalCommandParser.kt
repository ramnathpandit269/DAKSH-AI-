package com.daksh.assistant.actions

import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient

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
    const val ACTION_SET_TIMER = "SET_TIMER"
    const val ACTION_YOUTUBE_SEARCH = "YOUTUBE_SEARCH"

    fun bestMatchingCandidate(candidates: List<String>): Pair<String, LocalCommand?> {
        val cleanedList = candidates.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedList.isEmpty()) return "" to null
        for (candidate in cleanedList) {
            val parsed = parse(candidate)
            if (parsed != null) {
                return candidate to parsed
            }
        }
        return cleanedList[0] to null
    }

    fun parse(rawInput: String): LocalCommand? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null

        val lower = input.lowercase()
        val latin = transliterateDevanagariToLatin(lower)
        val norm = normalizeName(input)

        // 1. Greetings (0-API instant reply)
        if (isGreeting(lower, norm)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी बॉस, बताइए क्या काम है?",
                    action = GeminiBrainClient.ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
                shouldMinimize = false,
            )
        }

        // 2. Flashlight / Torch
        if (matchesTorchOff(lower, latin)) {
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी बॉस, टॉर्च बंद कर दी।",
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
                    replyHi = "जी बॉस, टॉर्च चालू कर दी।",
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
                    replyHi = "जी बॉस, आवाज़ फुल कर दी।",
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
                    replyHi = "जी बॉस, आवाज़ म्यूट कर दी।",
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
                    replyHi = "जी बॉस, आवाज़ बढ़ा दी।",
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
                    replyHi = "जी बॉस, आवाज़ कम कर दी।",
                    action = ACTION_VOLUME_DOWN,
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
                    replyHi = "जी बॉस, कर दिया।",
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
                    replyHi = "जी बॉस, सेटिंग्स खोल रहा हूँ।",
                    action = ACTION_OPEN_SETTINGS,
                    target = settingsKey,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 6. Alarms & Timers
        parseAlarm(lower, latin)?.let { (hour, minute) ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी बॉस, अलार्म सेट कर रहा हूँ।",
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
                    replyHi = "जी बॉस, टाइमर लगा रहा हूँ।",
                    action = ACTION_SET_TIMER,
                    target = seconds.toString(),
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
                    replyHi = "जी बॉस, $target को कॉल लगा रहा हूँ।",
                    action = GeminiBrainClient.ACTION_CALL,
                    target = target,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 8. YouTube search
        parseYouTubeSearch(input, lower, latin)?.let { query ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी बॉस, YouTube पर $query ढूंढ रहा हूँ।",
                    action = ACTION_YOUTUBE_SEARCH,
                    target = query,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 9. Maps navigation / search
        parseMapsQuery(input, lower, latin)?.let { query ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी बॉस, Maps खोल रहा हूँ।",
                    action = GeminiBrainClient.ACTION_MAPS,
                    target = query,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 10. Chrome URL or Web Search
        parseChromeQuery(input, lower, latin)?.let { query ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "जी बॉस, Chrome में खोल रहा हूँ।",
                    action = GeminiBrainClient.ACTION_CHROME,
                    target = query,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        // 11. Dynamic Open App (matches ANY installed app via PackageManager)
        parseOpenAppTarget(input, lower)?.let { appName ->
            return LocalCommand(
                action = DakshAction(
                    replyHi = "खोल रहा हूँ बॉस: $appName",
                    action = ACTION_OPEN_APP,
                    target = appName,
                    needsConfirm = false,
                ),
                shouldMinimize = true,
            )
        }

        return null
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
        hasAny(lower, "म्यूट", "साइलेंट", "चुप") ||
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

    private fun detectGlobalAction(lower: String, latin: String): String? = when {
        hasAny(lower, "स्क्रीनशॉट", "स्क्रीन शॉट") || hasAny(latin, "screenshot", "screen shot") -> "TAKE_SCREENSHOT"
        hasAny(lower, "क्विक सेटिंग", "कंट्रोल सेंटर") || hasAny(latin, "quick settings", "control center") -> "QUICK_SETTINGS"
        hasAny(lower, "नोटिफिकेशन", "सूचना") || hasAny(latin, "notifications", "notification") -> "NOTIFICATIONS"
        hasAny(lower, "रीसेंट", "हाल के ऐप", "हाल के एप") || hasAny(latin, "recent apps", "recents", "recent") -> "RECENTS"
        lower in listOf("बैक", "पीछे जाओ", "पीछे", "वापस जाओ", "वापस") ||
            latin in listOf("back", "go back", "piche", "piche jao", "wapas jao", "wapas") -> "BACK"
        lower in listOf("होम", "होम स्क्रीन", "होम पर जाओ") ||
            latin in listOf("home", "home screen", "go home") -> "HOME"
        else -> null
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

    private fun parseAlarm(lower: String, latin: String): Pair<Int, Int>? {
        if (!hasAny(lower, "अलार्म") && !hasAny(latin, "alarm")) return null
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
        val match = Regex("(\\d{1,4})").find(lower) ?: return null
        val value = match.groupValues[1].toIntOrNull() ?: return null
        if (value <= 0) return null
        return when {
            hasAny(lower, "घंटे", "घंटा") || hasAny(latin, "hour", "hr") -> value * 3600
            hasAny(lower, "मिनट") || hasAny(latin, "minute", "min") -> value * 60
            else -> value
        }.coerceIn(1, 86400)
    }

    private fun containsInAppActionKeywords(lower: String, latin: String): Boolean {
        val keywordsHi = listOf("भेजो", "टाइप", "क्लिक", "ऑर्डर", "बुक", "मैसेज", "कमेंट", "लाइक")
        val keywordsEn = listOf("send ", "type ", "click ", "order ", "book ", "message ")
        val hasAction = hasAny(lower, *keywordsHi.toTypedArray()) ||
            hasAny(latin, *keywordsEn.toTypedArray())
        val hasConnector = lower.contains(" और ") || latin.contains(" and ") || latin.contains(" aur ")
        return hasAction && hasConnector
    }

    private fun parseCallTarget(raw: String, lower: String): String? {
        val hasCallIntent = hasAny(lower, "कॉल", "फ़ोन लगा", "फोन लगा", "call ") ||
            lower.endsWith(" call") || lower.contains("को कॉल") || lower.contains("ko call")
        if (!hasCallIntent) return null
        val cleaned = raw
            .replace(Regex("(हे दक्ष|दक्ष|मेरे लिए|कृपया|प्लीज|प्लीज़|जरा|को|की|का|कॉल|लगाओ|लगा दो|करो|कर दो|मिलाओ|फ़ोन|फोन)", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(hey daksh|daksh|please|call|dial|karo|lagao|ko|phone|for me)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun parseYouTubeSearch(raw: String, lower: String, latin: String): String? {
        val mentionsYouTube = hasAny(lower, "यूट्यूब") || hasAny(latin, "youtube")
        if (!mentionsYouTube) return null
        val hasSearchIntent = hasAny(lower, "सर्च", "ढूंढो", "बजाओ", "चलाओ", "दिखाओ", "लगाओ") ||
            hasAny(latin, "search", "play", "find", "dikhao", "chalao", "bajao")
        if (!hasSearchIntent) return null
        val query = stripStopWords(
            raw
                .replace(Regex("(यूट्यूब|youtube)", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\b(par|pe|in|on|per)\\b", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("(पर|पे|में)", RegexOption.IGNORE_CASE), " "),
        )
        return query.takeIf { it.isNotBlank() }
    }

    private fun parseMapsQuery(raw: String, lower: String, latin: String): String? {
        val hasMapsIntent = hasAny(lower, "मैप", "मैप्स", "रास्ता", "नेविगेट") ||
            hasAny(latin, "maps", "map ", "navigate", "route to", "directions")
        if (!hasMapsIntent) return null
        val query = stripStopWords(
            raw
                .replace(Regex("(गूगल मैप्स|गूगल मैप|मैप्स|मैप|रास्ता|नेविगेट|दिखाओ|बताओ|के लिए|का|की)", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\b(google maps|maps|map|navigate to|navigate|directions to|directions|route to|route|near me)\\b", RegexOption.IGNORE_CASE), " "),
        )
        return query.takeIf { it.isNotBlank() } ?: ""
    }

    private fun parseChromeQuery(raw: String, lower: String, latin: String): String? {
        val isUrl = raw.contains("http://", ignoreCase = true) || raw.contains("https://", ignoreCase = true)
        if (isUrl) {
            val urlMatch = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(raw)
            return urlMatch?.value
        }
        val hasSearchIntent = hasAny(lower, "सर्च", "गूगल पर", "क्रोम में", "ढूंढो") ||
            hasAny(latin, "google ", "search ", "chrome mein", "search on")
        if (!hasSearchIntent) return null
        val query = stripStopWords(
            raw
                .replace(Regex("(गूगल|क्रोम|में|पर|पे|सर्च|ढूंढो)", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\b(google|chrome|search|for|on|in|me|mein)\\b", RegexOption.IGNORE_CASE), " "),
        )
        return query.takeIf { it.isNotBlank() }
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

    fun normalizeName(input: String): String {
        val latin = transliterateDevanagariToLatin(input.lowercase())
        return latin.replace(Regex("[^a-z0-9]"), "")
    }

    fun transliterateDevanagariToLatin(input: String): String {
        // Check well-known common Hindi phonetic app names first for ultra-accurate matching
        var text = input
        KNOWN_HINDI_APP_MAP.forEach { (hi, en) ->
            if (text.contains(hi)) {
                text = text.replace(hi, en)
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

    private val KNOWN_HINDI_APP_MAP = listOf(
        "इंस्टाग्राम" to "instagram",
        "इंस्टा" to "instagram",
        "टेलीग्राम" to "telegram",
        "पेटीएम" to "paytm",
        "मीशो" to "meesho",
        "व्हाट्सएप" to "whatsapp",
        "व्हाट्सऐप" to "whatsapp",
        "वाट्सएप" to "whatsapp",
        "यूट्यूब" to "youtube",
        "फेसबुक" to "facebook",
        "स्नैपचैट" to "snapchat",
        "ट्विटर" to "twitter",
        "क्रोम" to "chrome",
        "स्विगी" to "swiggy",
        "ज़ोमैटो" to "zomato",
        "जोमैटो" to "zomato",
        "अमेज़न" to "amazon",
        "अमेजन" to "amazon",
        "फ्लिपकार्ट" to "flipkart",
        "फोनपे" to "phonepe",
        "फ़ोनपे" to "phonepe",
        "जीपे" to "gpay",
        "गूगल पे" to "googlepay",
        "स्पॉटिफाई" to "spotify",
        "स्पोटिफाई" to "spotify",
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
}
