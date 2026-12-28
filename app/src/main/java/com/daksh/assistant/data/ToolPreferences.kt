package com.daksh.assistant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DakshTool(
    val prefKey: String,
    val labelHi: String,
    val captionHi: String,
    val testTag: String,
) {
    GOOGLE_LIVE_SEARCH(
        prefKey = "tool_google_live_search",
        labelHi = "Google Live Search",
        captionHi = "सोने-चाँदी का भाव, मौसम, न्यूज़, स्कोर जैसे ताज़ा जवाब सीधे चैट में (बिल्ट-इन API)",
        testTag = "tool_switch_google_search",
    ),
    YOUTUBE_CONTROL(
        prefKey = "tool_youtube_control",
        labelHi = "YouTube कंट्रोल",
        captionHi = "YouTube पर गाने, वीडियो, मूवी खोजना और चलाना",
        testTag = "tool_switch_youtube",
    ),
    WHATSAPP_TOOLS(
        prefKey = "tool_whatsapp_tools",
        labelHi = "WhatsApp टूल्स",
        captionHi = "मैसेज भेजना, पढ़ना व कॉल (Confirm Before Send का पालन करते हुए)",
        testTag = "tool_switch_whatsapp",
    ),
    PHONE_CONTACTS_CALLING(
        prefKey = "tool_phone_contacts_calling",
        labelHi = "फ़ोन और कॉन्टैक्ट कॉलिंग",
        captionHi = "डायलर व कॉन्टैक्ट से ऑडियो/वीडियो कॉल लगाना",
        testTag = "tool_switch_phone",
    ),
    CAMERA_SELFIE(
        prefKey = "tool_camera_selfie",
        labelHi = "कैमरा और सेल्फ़ी",
        captionHi = "कैमरा विज़न, फोटो और सेल्फ़ी कैप्चर",
        testTag = "tool_switch_camera",
    ),
    ALARMS_TIMERS_CALENDAR(
        prefKey = "tool_alarms_timers_calendar",
        labelHi = "अलार्म, टाइमर और कैलेंडर",
        captionHi = "अलार्म, टाइमर और रिमाइंडर सेट करना या बंद करना",
        testTag = "tool_switch_alarms",
    ),
    UNIVERSAL_APPS_PLAY_STORE(
        prefKey = "tool_universal_apps_play_store",
        labelHi = "यूनिवर्सल ऐप्स और Play Store",
        captionHi = "कोई भी ऐप खोलना, Play Store सर्च और स्क्रीन ऑटोमेशन",
        testTag = "tool_switch_apps",
    ),
    GMAIL_TOOLS(
        prefKey = "tool_gmail_tools",
        labelHi = "Gmail",
        captionHi = "ईमेल पढ़ना, ड्राफ्ट करना और इनबॉक्स खोलने में मदद",
        testTag = "tool_switch_gmail",
    ),
    WEB_BROWSER(
        prefKey = "tool_web_browser",
        labelHi = "Web Browser",
        captionHi = "वेबसाइट खोलना, वेब सर्च और ब्राउज़र ऑटोमेशन",
        testTag = "tool_switch_browser",
    ),
}

data class ToolsConfig(
    val googleLiveSearch: Boolean = true,
    val youtubeControl: Boolean = true,
    val whatsappTools: Boolean = true,
    val phoneContactsCalling: Boolean = true,
    val cameraSelfie: Boolean = true,
    val alarmsTimersCalendar: Boolean = true,
    val universalAppsPlayStore: Boolean = true,
    val gmailTools: Boolean = true,
    val webBrowser: Boolean = true,
) {
    fun isEnabled(tool: DakshTool): Boolean = when (tool) {
        DakshTool.GOOGLE_LIVE_SEARCH -> googleLiveSearch
        DakshTool.YOUTUBE_CONTROL -> youtubeControl
        DakshTool.WHATSAPP_TOOLS -> whatsappTools
        DakshTool.PHONE_CONTACTS_CALLING -> phoneContactsCalling
        DakshTool.CAMERA_SELFIE -> cameraSelfie
        DakshTool.ALARMS_TIMERS_CALENDAR -> alarmsTimersCalendar
        DakshTool.UNIVERSAL_APPS_PLAY_STORE -> universalAppsPlayStore
        DakshTool.GMAIL_TOOLS -> gmailTools
        DakshTool.WEB_BROWSER -> webBrowser
    }

    fun withTool(tool: DakshTool, enabled: Boolean): ToolsConfig = when (tool) {
        DakshTool.GOOGLE_LIVE_SEARCH -> copy(googleLiveSearch = enabled)
        DakshTool.YOUTUBE_CONTROL -> copy(youtubeControl = enabled)
        DakshTool.WHATSAPP_TOOLS -> copy(whatsappTools = enabled)
        DakshTool.PHONE_CONTACTS_CALLING -> copy(phoneContactsCalling = enabled)
        DakshTool.CAMERA_SELFIE -> copy(cameraSelfie = enabled)
        DakshTool.ALARMS_TIMERS_CALENDAR -> copy(alarmsTimersCalendar = enabled)
        DakshTool.UNIVERSAL_APPS_PLAY_STORE -> copy(universalAppsPlayStore = enabled)
        DakshTool.GMAIL_TOOLS -> copy(gmailTools = enabled)
        DakshTool.WEB_BROWSER -> copy(webBrowser = enabled)
    }
}

object ToolPreferences {
    private const val PREFS_NAME = "daksh_tools_prefs"

    @Volatile
    private var initialized = false

    private val _configFlow = MutableStateFlow(ToolsConfig())
    val configFlow: StateFlow<ToolsConfig> = _configFlow.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _configFlow.value = ToolsConfig(
                googleLiveSearch = prefs.getBoolean(DakshTool.GOOGLE_LIVE_SEARCH.prefKey, true),
                youtubeControl = prefs.getBoolean(DakshTool.YOUTUBE_CONTROL.prefKey, true),
                whatsappTools = prefs.getBoolean(DakshTool.WHATSAPP_TOOLS.prefKey, true),
                phoneContactsCalling = prefs.getBoolean(DakshTool.PHONE_CONTACTS_CALLING.prefKey, true),
                cameraSelfie = prefs.getBoolean(DakshTool.CAMERA_SELFIE.prefKey, true),
                alarmsTimersCalendar = prefs.getBoolean(DakshTool.ALARMS_TIMERS_CALENDAR.prefKey, true),
                universalAppsPlayStore = prefs.getBoolean(DakshTool.UNIVERSAL_APPS_PLAY_STORE.prefKey, true),
                gmailTools = prefs.getBoolean(DakshTool.GMAIL_TOOLS.prefKey, true),
                webBrowser = prefs.getBoolean(DakshTool.WEB_BROWSER.prefKey, true),
            )
            initialized = true
        }
    }

    fun getConfig(context: Context? = null): ToolsConfig {
        if (!initialized && context != null) {
            init(context)
        }
        return _configFlow.value
    }

    fun isEnabled(tool: DakshTool, context: Context? = null): Boolean =
        getConfig(context).isEnabled(tool)

    fun setEnabled(context: Context, tool: DakshTool, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(tool.prefKey, enabled)
            .apply()
        _configFlow.value = _configFlow.value.withTool(tool, enabled)
    }

    fun disabledMessageHi(tool: DakshTool, userTitle: String): String =
        "${tool.labelHi} अभी सेटिंग्स में बंद है, $userTitle। कृपया सेटिंग्स → 'टूल्स और कनेक्टेड ऐप्स' में जाकर इसे चालू करें, फिर मैं यह काम तुरंत कर दूँगा।"
}
