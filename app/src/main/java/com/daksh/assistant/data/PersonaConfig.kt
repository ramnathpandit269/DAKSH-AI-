package com.daksh.assistant.data

import android.content.Context
import android.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PersonaVoiceGender {
    MALE,
    FEMALE,
}

enum class PersonaPulseStyle {
    CALM_SMOOTH,
    TECH_RADAR,
    FLUID_WAVE,
    AGGRESSIVE_JAGGED,
    COSMIC_STARDUST,
    EXTREME_THUNDER,
}

data class PersonaConfig(
    val id: String,
    val codeName: String,
    val hindiName: String,
    val styleBadge: String,
    val styleSubtitle: String,
    val primaryColorHex: Int,
    val secondaryColorHex: Int,
    val accentColorHex: Int,
    val defaultVoice: PersonaVoiceGender,
    val pulseStyle: PersonaPulseStyle,
    val taskPollDelayMs: Long = 250L,
    val appLaunchSettleMs: Long = 450L,
    val replyPaceHint: String = "Fast, crisp, concise replies.",
)

object PersonaRegistry {

    private const val PREFS_NAME = "daksh_persona_prefs"
    const val KEY_ACTIVE_PERSONA_ID = "active_persona_id"
    const val KEY_VOICE_PREFIX = "persona_voice_"
    const val KEY_CINEMATIC_ORB_DANCE = "cinematic_orb_dance"

    val presets: List<PersonaConfig> = listOf(
        PersonaConfig(
            id = "daksh",
            codeName = "DAKSH",
            hindiName = "दक्ष",
            styleBadge = "Normal",
            styleSubtitle = "Balanced",
            primaryColorHex = Color.parseColor("#00E676"),
            secondaryColorHex = Color.parseColor("#1DE9B6"),
            accentColorHex = Color.parseColor("#00BFA5"),
            defaultVoice = PersonaVoiceGender.MALE,
            pulseStyle = PersonaPulseStyle.CALM_SMOOTH,
            taskPollDelayMs = 200L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "FASTEST TURBO mode: ultra-short 1-line replies and immediate action.",
        ),
        PersonaConfig(
            id = "jarvis",
            codeName = "JARVIS",
            hindiName = "जार्विस",
            styleBadge = "Tech",
            styleSubtitle = "Precision",
            primaryColorHex = Color.parseColor("#00E5FF"),
            secondaryColorHex = Color.parseColor("#2979FF"),
            accentColorHex = Color.parseColor("#00B0FF"),
            defaultVoice = PersonaVoiceGender.FEMALE,
            pulseStyle = PersonaPulseStyle.TECH_RADAR,
            taskPollDelayMs = 250L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "Fast, crisp, tactical replies.",
        ),
        PersonaConfig(
            id = "maya",
            codeName = "MAYA",
            hindiName = "माया",
            styleBadge = "Warm",
            styleSubtitle = "Expressive",
            primaryColorHex = Color.parseColor("#FF4081"),
            secondaryColorHex = Color.parseColor("#D500F9"),
            accentColorHex = Color.parseColor("#FF80AB"),
            defaultVoice = PersonaVoiceGender.FEMALE,
            pulseStyle = PersonaPulseStyle.FLUID_WAVE,
            taskPollDelayMs = 350L,
            appLaunchSettleMs = 600L,
            replyPaceHint = "Warm, balanced, natural pacing.",
        ),
        PersonaConfig(
            id = "ultron",
            codeName = "ULTRON",
            hindiName = "अल्ट्रॉन",
            styleBadge = "Dangerous",
            styleSubtitle = "Aggressive",
            primaryColorHex = Color.parseColor("#FF1744"),
            secondaryColorHex = Color.parseColor("#D50000"),
            accentColorHex = Color.parseColor("#FF5252"),
            defaultVoice = PersonaVoiceGender.MALE,
            pulseStyle = PersonaPulseStyle.AGGRESSIVE_JAGGED,
            taskPollDelayMs = 250L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "Fast, sharp, commanding crisp replies.",
        ),
        PersonaConfig(
            id = "nova",
            codeName = "NOVA",
            hindiName = "नोवा",
            styleBadge = "Cosmic",
            styleSubtitle = "Smart",
            primaryColorHex = Color.parseColor("#7C4DFF"),
            secondaryColorHex = Color.parseColor("#18FFFF"),
            accentColorHex = Color.parseColor("#651FFF"),
            defaultVoice = PersonaVoiceGender.FEMALE,
            pulseStyle = PersonaPulseStyle.COSMIC_STARDUST,
            taskPollDelayMs = 250L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "Fast, crisp, intelligent replies.",
        ),
        PersonaConfig(
            id = "rudra",
            codeName = "RUDRA",
            hindiName = "रुद्र",
            styleBadge = "Extreme",
            styleSubtitle = "Thunder",
            primaryColorHex = Color.parseColor("#FFAB00"),
            secondaryColorHex = Color.parseColor("#FF3D00"),
            accentColorHex = Color.parseColor("#FFD740"),
            defaultVoice = PersonaVoiceGender.MALE,
            pulseStyle = PersonaPulseStyle.EXTREME_THUNDER,
            taskPollDelayMs = 250L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "Fast, crisp, energetic replies.",
        ),
        PersonaConfig(
            id = "friday",
            codeName = "FRIDAY",
            hindiName = "फ्राइडे",
            styleBadge = "Cyber",
            styleSubtitle = "Tactical",
            primaryColorHex = Color.parseColor("#00E5FF"),
            secondaryColorHex = Color.parseColor("#0091EA"),
            accentColorHex = Color.parseColor("#80D8FF"),
            defaultVoice = PersonaVoiceGender.FEMALE,
            pulseStyle = PersonaPulseStyle.TECH_RADAR,
            taskPollDelayMs = 220L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "Crisp, witty, hyper-efficient tactical replies.",
        ),
        PersonaConfig(
            id = "venom",
            codeName = "VENOM",
            hindiName = "वेनम",
            styleBadge = "Symbiote",
            styleSubtitle = "Intense",
            primaryColorHex = Color.parseColor("#00FF66"),
            secondaryColorHex = Color.parseColor("#0B5D2A"),
            accentColorHex = Color.parseColor("#69F0AE"),
            defaultVoice = PersonaVoiceGender.MALE,
            pulseStyle = PersonaPulseStyle.FLUID_WAVE,
            taskPollDelayMs = 230L,
            appLaunchSettleMs = 450L,
            replyPaceHint = "Deep, bold, sharp, concise replies.",
        ),
    )

    /**
     * Strict name-based gender slot mapping requested for voice sync:
     * - Female Voice Slot: Jarvis, Maya, Nabo/Nova, Friday
     * - Male Voice Slot: Ultron, Rudra, Venom
     */
    fun strictVoiceGenderFor(personaId: String?): PersonaVoiceGender? =
        when (personaId?.trim()?.lowercase()) {
            "jarvis", "maya", "nabo", "nova", "friday" -> PersonaVoiceGender.FEMALE
            "ultron", "rudra", "venom" -> PersonaVoiceGender.MALE
            else -> null
        }

    val livePersonaOrder: List<String> = listOf("daksh", "maya", "friday", "ultron", "rudra", "venom")

    val livePersonaPresets: List<PersonaConfig>
        get() = livePersonaOrder.mapNotNull { id -> presets.firstOrNull { it.id == id } }

    fun liveGreetingFor(persona: PersonaConfig, userTitle: String): String =
        when (persona.id.lowercase()) {
            "maya" -> "जी $userTitle, माया आ गई हूँ। बताइए क्या करना है?"
            "friday" -> "फ्राइडे ऑनलाइन है, $userTitle। सभी सिस्टम तैयार हैं।"
            "ultron" -> "अल्ट्रॉन एक्टिव है, $userTitle। आदेश दीजिए।"
            "rudra" -> "रुद्र तैयार है, $userTitle। बोलिए क्या काम पूरा करना है?"
            "venom" -> "वेनम मोड चालू है, $userTitle। बताओ, अभी क्या करें?"
            "jarvis" -> "जार्विस ऑनलाइन है, $userTitle। मैं सुन रहा हूँ।"
            else -> "दक्ष तैयार है, $userTitle। बोलिए क्या मदद करूँ?"
        }

    fun creatorIdentityReply(persona: PersonaConfig = getActivePersona()): String =
        "मेरा नाम ${persona.hindiName} है, मुझे अक्षय कुमार ने बनाया है और मैं आपका पर्सनल AI साथी (companion) हूँ।"

    fun matchVoicePersonaSwitch(rawInput: String): PersonaConfig? {
        val cleaned = rawInput.trim()
            .lowercase()
            .replace(Regex("""[।,.!?]+$"""), "")
            .trim()
        if (cleaned.length < 3 || cleaned.length > 120) return null

        val hasActionCue = Regex(
            """(?:से\s*बात|बात\s*करा|बात\s*कर|को\s*लगा|को\s*बुला|को\s*भेज|को\s*ला|कनेक्ट|आ\s*जा|बुलाओ|भेजो|लाओ|बदलो|स्विच|एक्टिवेट|एक्टिव|चालू|मोड|ai\s*को|एआई\s*को|ko\s*bulao|ko\s*bhejo|ko\s*lao|baat\s*kara|baat\s*karni|talk\s+to|speak\s+to|connect\s+(?:with|to)?|activate|switch|change|mode|summon|bring|on\s*karo|chalu\s*karo|active\s*karo|\bcall\s+(?:maya|friday|ultron|rudra|venom|nabo|nova|jarvis|daksh)\b)""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(cleaned)

        val exactOnly = setOf(
            "daksh", "दक्ष", "jarvis", "जार्विस",
            "maya", "माया", "मैया", "maya ai", "माया ai", "माया एआई", "माया जी",
            "nabo", "नबो", "नाबो", "नवो", "nova", "नोवा", "nabo ai", "नाबो ai", "नाबो एआई",
            "friday", "फ्राइडे", "फ्राईडे", "फ्रायडे", "फ्राई डे", "friday ai", "फ्राइडे ai", "फ्राइडे एआई", "फ्राइडे जी",
            "ultron", "अल्ट्रॉन", "अल्ट्रोन", "ultron ai", "अल्ट्रॉन ai", "अल्ट्रोन एआई",
            "rudra", "रुद्र", "रुद्रा", "rudra ai", "रुद्र ai", "रुद्र एआई",
            "venom", "वेनम", "वेनोम", "वीनम", "venom ai", "वेनम ai", "वेनम एआई",
        )
        if (!hasActionCue && cleaned !in exactOnly) return null

        // Avoid hijacking normal questions like "माया का मतलब क्या है" or "वेनम मूवी चलाओ"
        if (Regex("""(?:मतलब|मूवी|movie|song|गाना|वीडियो|video|कौन\s*है|क्या\s*है|history|story|कहानी)""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
            return null
        }

        // Avoid hijacking explicit app DM commands like "Instagram पर माया को मैसेज करो"
        if (Regex("""(?:मैसेज|मेसेज|message|msg|व्हाट्सएप|whatsapp|इंस्टाग्राम|instagram|टेलीग्राम|telegram)""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
            return null
        }

        val targetId = when {
            Regex("""(?:माया|मैया|\bmaya\b)""").containsMatchIn(cleaned) -> "maya"
            Regex("""(?:नबो|नाबो|नवो|नोवा|\bnabo\b|\bnova\b)""").containsMatchIn(cleaned) -> "nova"
            Regex("""(?:फ्राइडे|फ्राई\s*डे|फ्राय\s*डे|\bfriday\b)""").containsMatchIn(cleaned) -> "friday"
            Regex("""(?:अल्ट्रॉन|अल्ट्रोन|\bultron\b)""").containsMatchIn(cleaned) -> "ultron"
            Regex("""(?:रुद्र|रुद्रा|\brudra\b)""").containsMatchIn(cleaned) -> "rudra"
            Regex("""(?:वेनम|वेनोम|वीनम|\bvenom\b)""").containsMatchIn(cleaned) -> "venom"
            Regex("""(?:जार्विस|\bjarvis\b)""").containsMatchIn(cleaned) -> "jarvis"
            Regex("""(?:दक्ष|\bdaksh\b)""").containsMatchIn(cleaned) -> "daksh"
            else -> null
        } ?: return null

        return findById(targetId)
    }

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedActivePersona: PersonaConfig = presets.first()

    private val _activePersonaFlow = MutableStateFlow(presets.first())
    val activePersonaFlow: StateFlow<PersonaConfig> = _activePersonaFlow.asStateFlow()

    private val _voiceMapFlow = MutableStateFlow(
        presets.associate { it.id to it.defaultVoice },
    )
    val voiceMapFlow: StateFlow<Map<String, PersonaVoiceGender>> = _voiceMapFlow.asStateFlow()

    private val _cinematicOrbDanceFlow = MutableStateFlow(true)
    val cinematicOrbDanceFlow: StateFlow<Boolean> = _cinematicOrbDanceFlow.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedId = prefs.getString(KEY_ACTIVE_PERSONA_ID, presets.first().id)
            val resolved = findById(savedId)
            cachedActivePersona = resolved
            _activePersonaFlow.value = resolved

            val voices = presets.associate { preset ->
                val strict = strictVoiceGenderFor(preset.id)
                val parsed = if (strict != null) {
                    strict
                } else {
                    val raw = prefs.getString("$KEY_VOICE_PREFIX${preset.id}", preset.defaultVoice.name)
                    parseGender(raw, preset.defaultVoice)
                }
                preset.id to parsed
            }
            _voiceMapFlow.value = voices
            _cinematicOrbDanceFlow.value = prefs.getBoolean(KEY_CINEMATIC_ORB_DANCE, true)
            initialized = true
        }
    }

    fun findById(id: String?): PersonaConfig {
        val normalized = id?.trim()?.lowercase()
        val resolvedId = if (normalized == "nabo") "nova" else normalized
        return presets.firstOrNull { it.id.equals(resolvedId, ignoreCase = true) } ?: presets.first()
    }

    fun getActivePersona(context: Context? = null): PersonaConfig {
        if (context != null) {
            init(context)
        }
        return cachedActivePersona
    }

    fun setActivePersona(context: Context, personaId: String) {
        init(context)
        val resolved = findById(personaId)
        val strictGender = strictVoiceGenderFor(resolved.id)
        if (strictGender != null) {
            val updated = _voiceMapFlow.value.toMutableMap().apply {
                put(resolved.id, strictGender)
            }
            _voiceMapFlow.value = updated
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE_PERSONA_ID, resolved.id)
                .putString("$KEY_VOICE_PREFIX${resolved.id}", strictGender.name)
                .apply()
        } else {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE_PERSONA_ID, resolved.id)
                .apply()
        }
        cachedActivePersona = resolved
        _activePersonaFlow.value = resolved
        val effectiveGender = strictGender ?: (_voiceMapFlow.value[resolved.id] ?: resolved.defaultVoice)
        com.daksh.assistant.voice.GeminiTtsClient.onAvatarGenderChanged(context.applicationContext, effectiveGender)
    }

    fun getVoiceForPersona(context: Context? = null, personaId: String): PersonaVoiceGender {
        if (context != null) {
            init(context)
        }
        val preset = findById(personaId)
        return strictVoiceGenderFor(preset.id) ?: (_voiceMapFlow.value[preset.id] ?: preset.defaultVoice)
    }

    fun getActiveVoiceGender(context: Context? = null): PersonaVoiceGender {
        val active = getActivePersona(context)
        return strictVoiceGenderFor(active.id) ?: getVoiceForPersona(context, active.id)
    }

    fun setVoiceForPersona(context: Context, personaId: String, gender: PersonaVoiceGender) {
        init(context)
        val preset = findById(personaId)
        val enforced = strictVoiceGenderFor(preset.id) ?: gender
        val updated = _voiceMapFlow.value.toMutableMap().apply {
            put(preset.id, enforced)
        }
        _voiceMapFlow.value = updated
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_VOICE_PREFIX${preset.id}", enforced.name)
            .apply()
    }

    fun isCinematicOrbDanceEnabled(context: Context? = null): Boolean {
        if (context != null) {
            init(context)
        }
        return _cinematicOrbDanceFlow.value
    }

    fun setCinematicOrbDanceEnabled(context: Context, enabled: Boolean) {
        init(context)
        _cinematicOrbDanceFlow.value = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CINEMATIC_ORB_DANCE, enabled)
            .apply()
    }

    private fun parseGender(raw: String?, fallback: PersonaVoiceGender): PersonaVoiceGender =
        when (raw?.trim()?.uppercase()) {
            PersonaVoiceGender.MALE.name -> PersonaVoiceGender.MALE
            PersonaVoiceGender.FEMALE.name -> PersonaVoiceGender.FEMALE
            else -> fallback
        }
}
