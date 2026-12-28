package atom.linked

import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager

/**
 * TLS 1.3 between two ATOM devices with no certificate authority (docs/V5.md, decision 4). Each end presents its own
 * self-signed certificate and accepts the other's only if its SHA-256 fingerprint is one it was told to trust:
 * the one saved at pairing, or, for a phone pairing now, the one in the QR code. A computer waiting for a new phone
 * accepts any client certificate while [Trust.pairing] is on; that connection then has to prove the one-time secret
 * (see [LinkPeer]) before anything else, and its fingerprint is what gets saved.
 */
object PinnedTls {
    const val PROTOCOL = "TLSv1.3"

    /** Which peer certificates a connection accepts. */
    fun interface Trust {
        fun accepts(fingerprint: ByteArray): Boolean

        companion object {
            fun only(vararg fingerprints: ByteArray): Trust = Trust { fp -> fingerprints.any { Fingerprints.same(it, fp) } }

            fun of(known: () -> Collection<ByteArray>): Trust = Trust { fp -> known().any { Fingerprints.same(it, fp) } }

            /** Any certificate: only for a computer's listening socket while a pairing code is showing. */
            fun pairing(known: () -> Collection<ByteArray>, pairingOpen: () -> Boolean): Trust =
                Trust { fp -> pairingOpen() || known().any { Fingerprints.same(it, fp) } }
        }
    }

    /** An SSLContext presenting the key [alias] in [keyStore] and trusting peers by [trust]. */
    fun context(keyStore: KeyStore, password: CharArray?, trust: Trust): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, password) }
        return SSLContext.getInstance(PROTOCOL).apply { init(kmf.keyManagers, arrayOf(PinningTrustManager(trust)), null) }
    }

    /** Requires the client's certificate and TLS 1.3 only. */
    fun configure(server: SSLServerSocket): SSLServerSocket = server.apply {
        enabledProtocols = arrayOf(PROTOCOL)
        needClientAuth = true
    }

    fun configure(socket: SSLSocket): SSLSocket = socket.apply { enabledProtocols = arrayOf(PROTOCOL) }

    /** The peer's certificate fingerprint after the handshake. */
    fun peerFingerprint(socket: SSLSocket): ByteArray =
        Fingerprints.of(socket.session.peerCertificates.first() as X509Certificate)

    private class PinningTrustManager(private val trust: Trust) : X509ExtendedTrustManager() {
        private fun check(chain: Array<out X509Certificate>?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
            leaf.checkValidity()
            if (!trust.accepts(Fingerprints.of(leaf))) throw CertificateException("not a linked device")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
