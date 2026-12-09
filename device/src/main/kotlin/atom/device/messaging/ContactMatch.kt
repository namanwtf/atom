package atom.device.messaging

import java.util.Locale

/**
 * Who "Sam" or "Mum" is, from the contacts the provider's fuzzy name filter returned. One person (one number, however
 * it is spelled) is sent to straight away; more than one distinct number means asking the user which, the only case
 * where sending stops to ask. Pure, so it is unit-tested.
 */
internal object ContactMatch {
    /** One phone number of one contact, as the provider returned it. */
    data class Candidate(val name: String, val number: String)

    sealed interface Pick {
        /** Send to [number] ([name] is the contact's, or null for a number given directly). */
        data class One(val name: String?, val number: String) : Pick

        /** Several distinct numbers fit: ask which. */
        data class Many(val options: List<Candidate>) : Pick

        /** Nobody fits. */
        data object None : Pick
    }

    /** At most this many options are listed when asking which one. */
    const val MAX_OPTIONS = 6

    /**
     * The recipient [query] names among [candidates]. A number is used as it is. Otherwise the closest names win:
     * the whole name the same (any case), else a word of the name the same as each word of the query ("Sam" for
     * "Sam Lee"), else every candidate the provider matched. Numbers are compared in international form, so one
     * person saved twice ("+91 98765 43210" and "098765 43210") is one.
     */
    fun pick(query: String, candidates: List<Candidate>, countryIso: String?): Pick {
        val q = query.trim()
        if (PhoneNumbers.looksLikeNumber(q)) return Pick.One(null, PhoneNumbers.clean(q))
        val usable = candidates.filter { it.number.count { c -> c in '0'..'9' } >= 3 && it.name.isNotBlank() }
        if (usable.isEmpty()) return Pick.None
        val qn = norm(q)
        val qWords = qn.split(' ').filter { it.isNotEmpty() }
        val exact = usable.filter { norm(it.name) == qn }
        val words = usable.filter { c -> norm(c.name).split(' ').let { w -> qWords.isNotEmpty() && qWords.all { it in w } } }
        val best = exact.ifEmpty { words }.ifEmpty { usable }
        val distinct = best.distinctBy { PhoneNumbers.key(it.number, countryIso) }
        return if (distinct.size == 1) {
            Pick.One(distinct[0].name, PhoneNumbers.clean(distinct[0].number))
        } else {
            Pick.Many(distinct.take(MAX_OPTIONS))
        }
    }

    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
