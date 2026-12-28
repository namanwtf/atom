package atom.linked

import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * This device's own key for the link: one private key and its self-signed certificate. Only that one key is ever
 * presented, even from a store that holds others (the Android Keystore holds ATOM's other keys too). On the phone the
 * private key stays inside the Android Keystore; on a computer it is in ATOM's own key file.
 */
class LinkKey private constructor(private val alias: String, private val key: PrivateKey, private val chain: Array<X509Certificate>) {
    /** The SHA-256 fingerprint other devices pin. */
    val fingerprint: ByteArray = Fingerprints.of(chain.first())

    internal fun managers(): Array<KeyManager> = arrayOf(Single())

    private inner class Single : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = alias
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = chain
        override fun getPrivateKey(alias: String?): PrivateKey = key
    }

    override fun toString(): String = "LinkKey(${Fingerprints.short(fingerprint)})"

    companion object {
        /** The key [alias] in [store]; null when it is missing or not a private key with a certificate. */
        fun of(store: KeyStore, alias: String, password: CharArray? = null): LinkKey? = runCatching {
            val key = store.getKey(alias, password) as? PrivateKey ?: return null
            val chain = store.getCertificateChain(alias)?.map { it as X509Certificate }?.toTypedArray()
            if (chain.isNullOrEmpty()) return null
            LinkKey(alias, key, chain)
        }.getOrNull()
    }
}
