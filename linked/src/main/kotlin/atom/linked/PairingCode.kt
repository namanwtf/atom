package atom.linked

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * What the computer's QR code carries (docs/V5.md, decision 3): where to reach it, a one-time secret that proves the
 * phone saw the code, and the SHA-256 fingerprint of the computer's certificate, so the phone trusts that key and no
 * other. Written as `atom-link:1?h=<host>&p=<port>&s=<secret>&f=<fingerprint>&n=<name>[&a=<host>,<host>…]`.
 *
 * A computer often has more than one address (home Wi-Fi, a VPN such as Tailscale, a virtual adapter), and the first
 * one is not always the one the phone can reach, so [alsoAt] lists the others; the phone tries them all at once. Older
 * phones read only `h` and ignore `a`.
 */
data class PairingCode(
    val host: String,
    val port: Int,
    val secret: ByteArray,
    val fingerprint: ByteArray,
    val name: String,
    val alsoAt: List<String> = emptyList(),
) {
    init {
        require(goodHost(host)) { "bad host" }
        require(alsoAt.size <= MAX_ALSO && alsoAt.all(::goodHost)) { "bad extra host" }
        require(port in 1..65535) { "bad port" }
        require(secret.size == SECRET_BYTES) { "bad secret" }
        require(fingerprint.size == Fingerprints.BYTES) { "bad fingerprint" }
        require(name.length in 1..MAX_NAME) { "bad name" }
    }

    /** Every address to try, [host] first, without repeats. */
    val hosts: List<String> get() = (listOf(host) + alsoAt).distinct()

    fun encode(): String {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        val also = alsoAt.filter { it != host }.distinct()
        val tail = if (also.isEmpty()) "" else "&a=" + also.joinToString(",") { enc(it) }
        return "$SCHEME:$VERSION?h=${enc(host)}&p=$port&s=${b64.encodeToString(secret)}&f=${b64.encodeToString(fingerprint)}&n=${enc(name)}$tail"
    }

    override fun equals(other: Any?): Boolean = other is PairingCode && host == other.host && port == other.port &&
        secret.contentEquals(other.secret) && fingerprint.contentEquals(other.fingerprint) && name == other.name &&
        alsoAt == other.alsoAt

    override fun hashCode(): Int = listOf(host, port, secret.contentHashCode(), fingerprint.contentHashCode(), name, alsoAt).hashCode()

    /** Never the secret: a code can end up in a log. */
    override fun toString(): String = "PairingCode($name at ${hosts.joinToString("/")}:$port, key ${Fingerprints.short(fingerprint)})"

    companion object {
        const val SCHEME = "atom-link"
        const val VERSION = "1"
        const val SECRET_BYTES = 16
        const val MAX_NAME = 64
        const val MAX_ALSO = 7

        private fun goodHost(h: String) = h.isNotBlank() && h.length <= 253 && h.none { it.isWhitespace() || it in "/?#&=@," }

        fun newSecret(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(SECRET_BYTES).also(random::nextBytes)

        /** The code in [text], or null when it is not an ATOM pairing code of this version. Never throws. */
        fun parse(text: String): PairingCode? = runCatching {
            val t = text.trim()
            val prefix = "$SCHEME:$VERSION?"
            if (!t.startsWith(prefix) || t.length > 1024) return null
            val fields = t.removePrefix(prefix).split('&').associate {
                val i = it.indexOf('=')
                require(i > 0)
                it.substring(0, i) to it.substring(i + 1)
            }
            val b64 = Base64.getUrlDecoder()
            PairingCode(
                host = dec(fields.getValue("h")),
                port = fields.getValue("p").toInt(),
                secret = b64.decode(fields.getValue("s")),
                fingerprint = b64.decode(fields.getValue("f")),
                name = dec(fields.getValue("n")),
                alsoAt = fields["a"]?.split(',')?.filter { it.isNotEmpty() }?.map(::dec)?.take(MAX_ALSO).orEmpty(),
            )
        }.getOrNull()

        private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
        private fun dec(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
    }
}

/** SHA-256 fingerprints of certificates, compared in constant time. */
object Fingerprints {
    const val BYTES = 32

    fun of(cert: X509Certificate): ByteArray = MessageDigest.getInstance("SHA-256").digest(cert.encoded)

    fun same(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** The first 8 bytes in hex, for screens and logs ("Details" in Settings). */
    fun short(fp: ByteArray): String = fp.take(8).joinToString("") { "%02x".format(it) }

    fun hex(fp: ByteArray): String = fp.joinToString("") { "%02x".format(it) }

    fun fromHex(s: String): ByteArray? = runCatching {
        require(s.length == BYTES * 2)
        ByteArray(BYTES) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }.getOrNull()
}
