package atom.device.messaging

import java.util.Locale

/**
 * Phone numbers in the shape messaging apps want. WhatsApp and Telegram need the international form (country code,
 * no trunk 0); SMS takes the number as the user has it. No full numbering-plan library: the country calling code
 * comes from the SIM or network country ([PhoneNumbers.international]) and a small table of common countries. Pure,
 * so it is unit-tested.
 */
internal object PhoneNumbers {
    /** Calling code and the length of a national number without its trunk prefix, where it is fixed. */
    private class Plan(val code: String, val nationalLength: Int?)

    private val PLANS: Map<String, Plan> = mapOf(
        "IN" to Plan("91", 10), "US" to Plan("1", 10), "CA" to Plan("1", 10), "GB" to Plan("44", 10),
        "AE" to Plan("971", 9), "SG" to Plan("65", 8), "AU" to Plan("61", 9), "NZ" to Plan("64", null),
        "IE" to Plan("353", 9), "DE" to Plan("49", null), "FR" to Plan("33", 9), "ES" to Plan("34", 9),
        "IT" to Plan("39", null), "NL" to Plan("31", 9), "BR" to Plan("55", 11), "MX" to Plan("52", 10),
        "PK" to Plan("92", 10), "BD" to Plan("880", 10), "NP" to Plan("977", 10), "LK" to Plan("94", 9),
        "SA" to Plan("966", 9), "QA" to Plan("974", 8), "KW" to Plan("965", 8), "OM" to Plan("968", 8),
        "BH" to Plan("973", 8), "MY" to Plan("60", null), "ID" to Plan("62", null), "PH" to Plan("63", 10),
        "NG" to Plan("234", 10), "ZA" to Plan("27", 9), "KE" to Plan("254", 9), "JP" to Plan("81", 10),
        "KR" to Plan("82", null), "CN" to Plan("86", 11), "HK" to Plan("852", 8),
    )

    /** The calling code for a two-letter country, or null when it is not in the table. */
    fun callingCode(countryIso: String?): String? = countryIso?.trim()?.uppercase(Locale.ROOT)?.let { PLANS[it]?.code }

    /** Digits only, with a leading "+" kept and an international "00" prefix turned into "+". */
    fun clean(raw: String): String {
        val t = raw.trim()
        val digits = t.filter { it in '0'..'9' }
        return when {
            t.startsWith("+") -> "+$digits"
            digits.startsWith("00") && digits.length > 4 -> "+" + digits.drop(2)
            else -> digits
        }
    }

    /**
     * [raw] in international form ("+919876543210"). A number that already has its country code is kept; otherwise
     * the trunk 0 is dropped and the code of [countryIso] (the SIM's or network's country) is put in front. When the
     * country is unknown the cleaned number is returned as it is, without a "+".
     */
    fun international(raw: String, countryIso: String?): String {
        val c = clean(raw)
        if (c.startsWith("+") || c.isEmpty()) return c
        val plan = countryIso?.trim()?.uppercase(Locale.ROOT)?.let { PLANS[it] } ?: return c
        val national = c.trimStart('0')
        // Written with the country code but no "+" ("919876543210", "15551234567").
        if (plan.nationalLength != null && national.length == plan.code.length + plan.nationalLength && national.startsWith(plan.code)) {
            return "+$national"
        }
        return "+" + plan.code + national
    }

    /** The digits WhatsApp's link takes: the international form without the "+". */
    fun whatsAppDigits(raw: String, countryIso: String?): String = international(raw, countryIso).removePrefix("+")

    /**
     * The key two spellings of one number share ("+91 98765 43210", "098765-43210"): the international form when the
     * country is known, else the last ten digits.
     */
    fun key(raw: String, countryIso: String?): String {
        val i = international(raw, countryIso)
        return if (i.startsWith("+")) i else i.takeLast(10)
    }

    /** True when [s] is a phone number rather than a name: mostly digits, at least three of them. */
    fun looksLikeNumber(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty()) return false
        val digits = t.count { it in '0'..'9' }
        return digits >= 3 && t.all { it in '0'..'9' || it in "+-() ." }
    }
}
