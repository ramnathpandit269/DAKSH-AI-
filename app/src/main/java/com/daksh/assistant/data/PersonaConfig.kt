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
            defaultVoice = PersonaVoiceGender.MALE,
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
    )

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
                val raw = prefs.getString("$KEY_VOICE_PREFIX${preset.id}", preset.defaultVoice.name)
                val parsed = parseGender(raw, preset.defaultVoice)
                preset.id to parsed
            }
            _voiceMapFlow.value = voices
            _cinematicOrbDanceFlow.value = prefs.getBoolean(KEY_CINEMATIC_ORB_DANCE, true)
            initialized = true
        }
    }

    fun findById(id: String?): PersonaConfig =
        presets.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: presets.first()

    fun getActivePersona(context: Context? = null): PersonaConfig {
        if (context != null) {
            init(context)
        }
        return cachedActivePersona
    }

    fun setActivePersona(context: Context, personaId: String) {
        init(context)
        val resolved = findById(personaId)
        cachedActivePersona = resolved
        _activePersonaFlow.value = resolved
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTIVE_PERSONA_ID, resolved.id)
            .apply()
    }

    fun getVoiceForPersona(context: Context? = null, personaId: String): PersonaVoiceGender {
        if (context != null) {
            init(context)
        }
        val preset = findById(personaId)
        return _voiceMapFlow.value[preset.id] ?: preset.defaultVoice
    }

    fun getActiveVoiceGender(context: Context? = null): PersonaVoiceGender {
        val active = getActivePersona(context)
        return getVoiceForPersona(context, active.id)
    }

    fun setVoiceForPersona(context: Context, personaId: String, gender: PersonaVoiceGender) {
        init(context)
        val preset = findById(personaId)
        val updated = _voiceMapFlow.value.toMutableMap().apply {
            put(preset.id, gender)
        }
        _voiceMapFlow.value = updated
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_VOICE_PREFIX${preset.id}", gender.name)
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
