package atom.linked

/**
 * How a computer announces itself on the local network (DNS-SD over mDNS), so a phone can find it again when its
 * address changed. The announcement names the computer's key; trust still comes only from the pinned key in TLS, so a
 * false announcement can at most make one connection fail.
 */
object LinkDiscovery {
    const val SERVICE_TYPE = "_atomlink._tcp"

    /** The TXT key holding the computer's full key fingerprint, in hex. */
    const val TXT_FINGERPRINT = "f"

    /** The instance name a computer with [fingerprint] announces: short, and unique enough to resolve only the right one. */
    fun instanceName(fingerprint: ByteArray): String = instanceName(Fingerprints.hex(fingerprint))

    fun instanceName(fingerprintHex: String): String = "atom-" + fingerprintHex.lowercase().take(12)

    /** Whether a resolved announcement with TXT value [txt] is the computer whose fingerprint is [fingerprintHex]. */
    fun matches(fingerprintHex: String, txt: String?): Boolean =
        txt != null && txt.length == Fingerprints.BYTES * 2 && txt.equals(fingerprintHex, ignoreCase = true)
}
