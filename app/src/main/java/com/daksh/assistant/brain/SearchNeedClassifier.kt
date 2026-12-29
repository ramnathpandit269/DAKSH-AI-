package com.daksh.assistant.brain

import com.daksh.assistant.device.DeviceStatsReader

/**
 * Lightweight 0-API local classifier controlling on-demand Google Search grounding.
 * Attaches "tools": [{"google_search": {}}] ONLY when the prompt genuinely requires
 * live, current, or external factual web info — never for casual chat, device stats,
 * app automation, math/formulas, or coding help.
 */
object SearchNeedClassifier {

    private val NON_SEARCH_EXCLUSIONS = Regex(
        "(youtube|यूट्यूब|chrome|क्रोम|whatsapp|व्हाट्सएप|instagram|इंस्टाग्राम|play\\s*store|" +
            "alarm|अलार्म|timer|टाइमर|camera|कैमरा|selfie|सेल्फ़ी|सेल्फी|scroll|स्क्रॉल|" +
            "\\bopen\\b|खोलो|कॉल|मैसेज|भेजो|sin|cos|tan|formula|formulas|सूत्र|equation|समीकरण|" +
            "प्रमेय|अवकलन|समाकलन|trigonometry|algebra|geometry|kotlin|python|java|javascript|" +
            "html|css|sql|code|program|debug|प्रोग्राम|कोड|लूडो|कैलकुलेटर)",
        RegexOption.IGNORE_CASE,
    )

    private val LIVE_OR_WEB_INFO_REGEX = Regex(
        "(आज|अभी|ताज़ा|ताजा|लेटेस्ट|कीमत|भाव|सोना|सोने|चाँदी|चांदी|पेट्रोल|डीज़ल|डीजल|मौसम|" +
            "तापमान|खबर|ख़बर|न्यूज़|न्यूज|स्कोर|मैच|रिजल्ट|रिज़ल्ट|एग्जाम|परीक्षा|तारीख|कब\\s*(?:है|हैं|होगा|होगी|होंगे)|कौन\\s*(?:जीता|है|हैं|था|थे|थी)|" +
            "प्रधानमंत्री|पीएम|मुख्यमंत्री|राष्ट्रपति|राजधानी|" +
            "gold\\s*rate|silver\\s*rate|petrol\\s*price|diesel\\s*price|price|rate|weather|forecast|" +
            "news|headline|score|live|today|latest|current|exam\\s*date|result\\s*date|release\\s*date|" +
            "prime\\s*minister|president|chief\\s*minister|capital\\s*of|" +
            "who\\s+won|who\\s+is\\s+the\\s+(?:current\\s+)?(?:pm|prime\\s+minister|president|cm)|when\\s+is|breaking|update|stock\\s*price|crypto|bitcoin|sensex|nifty)",
        RegexOption.IGNORE_CASE,
    )

    fun needsGoogleSearch(prompt: String): Boolean {
        val clean = prompt.trim()
        if (clean.isEmpty()) return false
        if (DeviceStatsReader.classify(clean) != null) return false
        if (SmartModelRouter.isCasualGreeting(clean)) return false
        if (com.daksh.assistant.actions.LocalCommandParser.isStudyOrKnowledgeQuery(clean)) return false
        if (NON_SEARCH_EXCLUSIONS.containsMatchIn(clean)) return false
        return LIVE_OR_WEB_INFO_REGEX.containsMatchIn(clean)
    }
}
