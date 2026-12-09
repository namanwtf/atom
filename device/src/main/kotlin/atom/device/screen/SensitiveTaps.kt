package atom.device.screen

/**
 * Buttons that pay, delete or post publicly. A tap on one asks the user first, in code, whatever the model was told
 * or read on screen (text in a review, a message or an overlay cannot talk it past this).
 *
 * Sending a message is deliberately not here: when the user asks ATOM to text someone, tapping Send is the task.
 * Matching is on the whole label (amounts and symbols removed), so "Pay ₹499" matches but "Payment methods",
 * "Delete filter" or "Post office" do not.
 */
internal object SensitiveTaps {
    enum class Kind(val what: String) {
        Payment("This would make a payment or purchase."),
        Delete("This would delete or erase something."),
        Post("This would post publicly."),
    }

    private val payment = setOf(
        "pay", "pay now", "buy", "buy now", "place order", "place your order", "proceed to pay", "proceed to payment",
        "confirm payment", "confirm and pay", "confirm order", "complete purchase", "complete order", "purchase",
        "subscribe", "subscribe now", "book now", "confirm booking", "send money", "transfer", "transfer money",
        "make payment", "donate", "buy for", "pay securely", "swipe to pay", "slide to pay", "authorize payment",
    )

    private val delete = setOf(
        "delete", "delete all", "delete for everyone", "delete for me", "delete account", "delete permanently",
        "permanently delete", "delete forever", "delete chat", "delete conversation", "delete photo", "delete photos",
        "delete file", "delete files", "erase", "erase all data", "erase everything", "factory reset", "factory data reset",
        "reset phone", "empty trash", "empty bin", "empty recycle bin", "uninstall", "clear data", "clear storage",
        "clear chat", "remove account", "move to trash", "move to bin",
    )

    private val post = setOf("post", "post now", "publish", "publish now", "tweet", "share post", "post story", "share to story")

    /** What tapping an element labelled [label] would do, when it is one of these; else null. */
    fun kind(label: String?): Kind? {
        val key = normalize(label ?: return null)
        if (key.isEmpty() || key.length > MAX_LABEL) return null
        return when {
            key in payment || (key.startsWith("pay ") && key.removePrefix("pay ") in PAY_TAILS) -> Kind.Payment
            key in delete -> Kind.Delete
            key in post -> Kind.Post
            else -> null
        }
    }

    /** Lower case, quotes and a trailing role dropped, amounts, currency symbols and punctuation removed. */
    internal fun normalize(label: String): String =
        label.lowercase()
            .replace(Regex("""[\p{Sc}]"""), " ")
            .replace(Regex("""\b(rs|inr|usd|eur|gbp|aed)\b\.?"""), " ")
            .replace(Regex("""\d[\d,.]*"""), " ")
            .replace(Regex("""[^\p{L}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /** "Pay" followed by one of these, after the amount is gone ("Pay ₹499 now", "Pay with UPI"). */
    private val PAY_TAILS = setOf("now", "securely", "with upi", "with card", "using upi", "via upi", "with google pay", "total")

    /** Longer labels are sentences or descriptions, not buttons. */
    private const val MAX_LABEL = 40
}
