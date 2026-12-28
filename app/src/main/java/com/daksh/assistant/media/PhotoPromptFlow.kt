package com.daksh.assistant.media

/**
 * Lightweight 0-API detector & 2-step state helper for photo/image generation prompt flow.
 * Asks 2 quick Hindi questions first, then produces a copy-ready fenced prompt block with
 * dedicated Gemini / ChatGPT ACTION_SEND buttons.
 */
object PhotoPromptFlow {

    const val FENCE_PROMPT_ONLY = "photo_prompt"
    const val FENCE_PROMPT_WITH_FACE = "photo_prompt_face"

    const val QUESTIONS_HI =
        "ज़रूर! बस 2 छोटी बातें बताइए:\n" +
            "1. किस तरह / सीन की फोटो बनवानी है?\n" +
            "2. क्या आपका सेव किया हुआ फोटो (चेहरा) साथ जोड़ना है? (हाँ / नहीं)"

    private val PHOTO_GEN_REGEX = Regex(
        "(फोटो\\s*(?:बनवा|बना|जनरेट|जेनरेट)|इमेज\\s*(?:बनवा|बना|जनरेट)|तस्वीर\\s*(?:बनवा|बना)|" +
            "photo\\s*(?:banwa|banao|bana\\s*do|generate|create|make)|" +
            "image\\s*(?:banwa|banao|bana\\s*do|generate|create|make)|" +
            "generate\\s+(?:an?\\s+)?(?:photo|image|picture|portrait)|" +
            "create\\s+(?:an?\\s+)?(?:photo|image|picture|portrait))",
        RegexOption.IGNORE_CASE,
    )

    private val CANCEL_REGEX = Regex(
        "(कैंसल|रद्द|छोड़ो|रहने\\s*दो|cancel|stop|never\\s*mind)",
        RegexOption.IGNORE_CASE,
    )

    private val YES_FACE_REGEX = Regex(
        "(\\bहाँ\\b|\\bहां\\b|\\bहा\\b|चेहरा\\s*जोड़|फोटो\\s*जोड़|साथ\\s*जोड़|मेरा\\s*चेहरा|\\byes\\b|\\bwith\\s+face\\b|\\binclude\\b|\\bhaan\\b|\\bha\\b)",
        RegexOption.IGNORE_CASE,
    )

    private val NO_FACE_REGEX = Regex(
        "(\\bनहीं\\b|\\bनही\\b|मत\\s*जोड़|बिना\\s*चेहरे|\\bno\\b|\\bwithout\\b|\\bnahi\\b|\\bnah\\b)",
        RegexOption.IGNORE_CASE,
    )

    fun isPhotoGenerationRequest(rawText: String): Boolean {
        val clean = rawText.trim()
        if (clean.isEmpty()) return false
        return PHOTO_GEN_REGEX.containsMatchIn(clean)
    }

    fun isCancelReply(rawText: String): Boolean = CANCEL_REGEX.containsMatchIn(rawText)

    fun parseIncludeFace(rawReply: String): Boolean {
        val clean = rawReply.trim()
        if (NO_FACE_REGEX.containsMatchIn(clean)) return false
        return YES_FACE_REGEX.containsMatchIn(clean)
    }

    fun cleanSceneDescription(rawReply: String): String {
        return rawReply
            .replace(Regex("(\\bहाँ\\b|\\bहां\\b|\\bनहीं\\b|\\bनही\\b|\\byes\\b|\\bno\\b|चेहरा\\s*(?:जोड़ना|जोड़|लगाओ)|फोटो\\s*(?:जोड़ना|जोड़|साथ))", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("^[12][.):\\s]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', ',', '.', '।', '-', '—')
            .ifBlank { rawReply.trim() }
    }

    fun buildFallbackPrompt(scene: String, includeFace: Boolean): String {
        val cleanScene = cleanSceneDescription(scene)
        return buildString {
            if (includeFace) {
                append("Ultra-realistic candid portrait photograph featuring the exact person from the attached reference photo (preserve natural face, skin tone, hair, and likeness). ")
            } else {
                append("Ultra-realistic cinematic photograph. ")
            }
            append("Scene & vibe: $cleanScene. ")
            append("Shot on 85mm lens, shallow depth of field, natural golden-hour lighting, crisp textures, balanced composition, photorealistic editorial quality, no text, no watermark, no distortion.")
        }
    }

    fun formatReplyWithPromptCard(
        promptText: String,
        includeFace: Boolean,
        hasSavedFace: Boolean,
        userTitle: String,
    ): String {
        val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
        val useFaceFence = includeFace && hasSavedFace
        val fenceTag = if (useFaceFence) FENCE_PROMPT_WITH_FACE else FENCE_PROMPT_ONLY
        val faceNote = when {
            useFaceFence -> "आपका सेव किया हुआ रेफरेंस फोटो शेयर बटन से सीधे ऐप में जुड़ जाएगा।"
            includeFace && !hasSavedFace -> "नोट: अभी Settings → अवतार में कोई रेफरेंस फोटो सेव नहीं है, इसलिए पहले सिर्फ़ प्रॉम्प्ट कॉपी होगा।"
            else -> "नीचे से 1-टैप में कॉपी करें या सीधे Gemini / ChatGPT में खोलें।"
        }
        return "$safeTitle, आपका इमेज प्रॉम्प्ट तैयार है!\n$faceNote\n```$fenceTag\n${promptText.trim()}\n```"
    }
}
