package atom.app.linked

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import atom.linked.LinkKey
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * The phone's own key for linked devices (docs/V5.md, decision 4): an EC key made inside the Android Keystore, so its
 * private part never leaves it, with the self-signed certificate the Keystore makes for it. Computers pin its
 * fingerprint at pairing. Removing every linked device does not change it; "Forget all" makes a new one.
 */
internal object PhoneKey {
    private const val ALIAS = "atom_linked_devices"
    private const val YEARS_20_MS = 20L * 365 * 24 * 60 * 60 * 1000

    @Synchronized
    fun get(): LinkKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        LinkKey.of(store, ALIAS)?.let { return it }
        make()
        return checkNotNull(LinkKey.of(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }, ALIAS)) { "no linked-devices key" }
    }

    /** A new key: every computer linked so far has to pair again. */
    @Synchronized
    fun forget() {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun make() {
        val now = System.currentTimeMillis()
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .setCertificateSubject(X500Principal("CN=ATOM phone"))
            .setCertificateSerialNumber(BigInteger.valueOf(now))
            .setCertificateNotBefore(Date(now - 24L * 60 * 60 * 1000))
            .setCertificateNotAfter(Date(now + YEARS_20_MS))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
    }
}
