package com.daksh.assistant.automation

/**
 * Exact shopping variant / size / color / quantity parser and strict token matcher.
 * Never clicks a wrong size (e.g. "XL" when "M" was requested) and detects checkout/buy buttons
 * so explicit user confirmation is always required before purchase.
 */
object VariantMatcher {

    data class VariantRequest(
        val size: String? = null,
        val color: String? = null,
        val quantity: Int? = null,
    )

    private val SIZE_ALPHA_TOKENS = listOf("XXXL", "3XL", "XXL", "2XL", "XL", "XS", "FREE SIZE", "FREESIZE", "S", "M", "L")

    private val SIZE_ALPHA_EXPLICIT_REGEX = Regex(
        "(?:साइज|साइज़|size)\\s*(?:is|हो)?\\s*(xxxl|3xl|xxl|2xl|xl|xs|free\\s*size|freesize|small|medium|large|s|m|l)\\b|" +
            "\\b(xxxl|3xl|xxl|2xl|xl|xs|free\\s*size|freesize|s|m|l)\\s*(?:साइज|साइज़|size)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val SIZE_NUMERIC_REGEX = Regex(
        "(?:साइज|साइज़|size|नंबर|number|uk|us)\\s*(\\d{1,2})\\b|" +
            "\\b(\\d{1,2})\\s*(?:साइज|साइज़|size|नंबर|number)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val COLOR_MAP = linkedMapOf(
        "काला" to "black",
        "ब्लैक" to "black",
        "black" to "black",
        "सफ़ेद" to "white",
        "सफेद" to "white",
        "व्हाइट" to "white",
        "white" to "white",
        "लाल" to "red",
        "रेड" to "red",
        "red" to "red",
        "नीला" to "blue",
        "ब्लू" to "blue",
        "blue" to "blue",
        "हरा" to "green",
        "ग्रीन" to "green",
        "green" to "green",
        "पीला" to "yellow",
        "yellow" to "yellow",
        "गुलाबी" to "pink",
        "पिंक" to "pink",
        "pink" to "pink",
        "ग्रे" to "grey",
        "grey" to "grey",
        "gray" to "grey",
    )

    private val QTY_REGEX = Regex(
        "(?:qty|quantity|मात्रा|संख्या)\\s*(\\d{1,2})\\b|\\b(\\d{1,2})\\s*(?:पीस|pieces?|pcs|items?)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val CHECKOUT_BUY_REGEX = Regex(
        "(\\bbuy\\s*now\\b|\\bplace\\s*(?:your\\s*)?order\\b|\\bproceed\\s*to\\s*(?:buy|checkout|pay)\\b|\\bcheckout\\b|\\bpay\\s*now\\b|\\bmake\\s*payment\\b|\\bcontinue\\s*to\\s*pay\\b|\\bconfirm\\s*order\\b|" +
            "अभी\\s*खरीदें|खरीदें|ऑर्डर\\s*करें|ऑर्डर\\s*प्लेस|चेकआउट|पेमेंट\\s*करें|भुगतान\\s*करें)",
        RegexOption.IGNORE_CASE,
    )

    private val FINAL_PAYMENT_REGEX = Regex(
        "(\\bplace\\s*(?:your\\s*)?order\\b|\\bproceed\\s*to\\s*pay\\b|\\bpay\\s*now\\b|\\bmake\\s*payment\\b|\\bcontinue\\s*to\\s*pay\\b|\\bconfirm\\s*(?:and\\s*)?pay\\b|\\bconfirm\\s*order\\b|\\bpay\\s*using\\b|\\bupi\\s*pin\\b|" +
            "ऑर्डर\\s*करें|ऑर्डर\\s*प्लेस|पेमेंट\\s*करें|भुगतान\\s*करें|अभी\\s*पे\\s*करें)",
        RegexOption.IGNORE_CASE,
    )

    private val OUT_OF_STOCK_REGEX = Regex(
        "(out\\s*of\\s*stock|sold\\s*out|unavailable|currently\\s*unavailable|not\\s*available|notify\\s*me|स्टॉक\\s*में\\s*नहीं|उपलब्ध\\s*नहीं|खत्म)",
        RegexOption.IGNORE_CASE,
    )

    private val SIZE_CHIP_CANDIDATE_REGEX = Regex(
        "^\\s*(?:size\\s*[:\\-]?\\s*)?(xxxl|3xl|xxl|2xl|xl|xs|free\\s*size|small|medium|large|s|m|l|\\d{1,2})\\s*(?:\\s*[-–|•]\\s*.*)?$",
        RegexOption.IGNORE_CASE,
    )

    fun parseVariantRequest(goal: String): VariantRequest {
        val clean = goal.trim()
        if (clean.isEmpty()) return VariantRequest()

        var size: String? = null
        SIZE_ALPHA_EXPLICIT_REGEX.find(clean)?.let { m ->
            val raw = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim().uppercase()
            size = normalizeSizeToken(raw)
        }
        if (size == null) {
            SIZE_NUMERIC_REGEX.find(clean)?.let { m ->
                val num = m.groupValues[1].ifBlank { m.groupValues[2] }.trim()
                if (num.isNotEmpty()) size = num
            }
        }

        val lower = clean.lowercase()
        val color = COLOR_MAP.entries.firstOrNull { lower.contains(it.key) }?.value

        val qty = QTY_REGEX.find(clean)?.let { m ->
            (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull()?.takeIf { it in 1..20 }
        }

        return VariantRequest(size = size, color = color, quantity = qty)
    }

    fun normalizeSizeToken(raw: String): String {
        return when (raw.trim().uppercase().replace(Regex("\\s+"), " ")) {
            "2XL" -> "XXL"
            "3XL" -> "XXXL"
            "FREESIZE", "FREE SIZE" -> "FREE SIZE"
            "SMALL" -> "S"
            "MEDIUM" -> "M"
            "LARGE" -> "L"
            else -> raw.trim().uppercase()
        }
    }

    fun looksLikeSizeChip(nodeText: String): Boolean {
        val trimmed = nodeText.trim()
        if (trimmed.isEmpty() || trimmed.length > 36) return false
        return SIZE_CHIP_CANDIDATE_REGEX.matches(trimmed)
    }

    /**
     * Strict exact token match:
     * - "M" matches "M", "Size M", "Size: M", "M - In stock"
     * - "M" does NOT match "XL", "L", "S", "Medium" (unless Medium is normalized on chip match strictly) or "ML" or "CM"
     */
    fun isExactSizeTokenMatch(nodeText: String, requestedSize: String): Boolean {
        val req = normalizeSizeToken(requestedSize)
        if (req.isEmpty()) return false
        val upper = nodeText.trim().uppercase().replace(Regex("\\s+"), " ")
        if (upper.isEmpty() || upper.length > 48) return false

        if (req == "FREE SIZE") {
            return Regex("\\bFREE\\s*SIZE\\b|\\bFREESIZE\\b").containsMatchIn(upper)
        }

        // Exact standalone token match (rejects substrings like M inside MEDIUM/SMALL/ML/CM, or L inside XL/XXL)
        val escaped = Regex.escape(req)
        val pattern = Regex("^(?:SIZE\\s*[:\\-]?\\s*|UK\\s*|US\\s*)?$escaped(?:\\s*[-–|•,(]\\s*.*|\\s+IN\\s+STOCK|\\s+LEFT|\\s+ONLY|\\s+AVAILABLE|\\s+OUT\\s+OF\\s+STOCK)?$")
        if (pattern.matches(upper)) return true

        // Handle explicit single token inside "Selected size M" / "Option M"
        val containsStandalone = Regex("(?<![A-Z0-9])$escaped(?![A-Z0-9])").containsMatchIn(upper)
        if (containsStandalone && upper.length <= req.length + 14) {
            // Make sure no competing size token is also in the same label
            val otherSizes = SIZE_ALPHA_TOKENS.filter { it != req && it != "FREE SIZE" }
            if (otherSizes.none { Regex("(?<![A-Z0-9])$it(?![A-Z0-9])").containsMatchIn(upper) }) {
                return true
            }
        }
        return false
    }

    fun isOutOfStockLabel(nodeText: String): Boolean =
        OUT_OF_STOCK_REGEX.containsMatchIn(nodeText)

    fun isCheckoutOrBuyButton(nodeText: String): Boolean =
        CHECKOUT_BUY_REGEX.containsMatchIn(nodeText)

    fun isFinalPaymentButton(nodeText: String): Boolean =
        FINAL_PAYMENT_REGEX.containsMatchIn(nodeText)
}
