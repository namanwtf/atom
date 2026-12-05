package atom.app.data

import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Only failures that can never pass may drop a stored secret; a keystore hiccup must keep it. */
class KeyVaultDecryptFailureTest {
    @Test
    fun wrongKeyOrMissingKeyIsPermanent() {
        assertTrue(KeyVault.isPermanentDecryptFailure(AEADBadTagException()))
        assertTrue(KeyVault.isPermanentDecryptFailure(KeyVault.VaultKeyMissingException()))
    }

    @Test
    fun permanentCauseIsFoundUnderWrappers() {
        val wrapped = ProviderException("doFinal failed", IllegalStateException("cipher", AEADBadTagException()))
        assertTrue(KeyVault.isPermanentDecryptFailure(wrapped))
    }

    @Test
    fun passingKeystoreErrorsKeepTheValue() {
        assertFalse(KeyVault.isPermanentDecryptFailure(KeyStoreException("System error")))
        assertFalse(KeyVault.isPermanentDecryptFailure(ProviderException("Keystore operation failed", KeyStoreException("System error"))))
        assertFalse(KeyVault.isPermanentDecryptFailure(KeyStoreException("vault key present but not returned")))
        assertFalse(KeyVault.isPermanentDecryptFailure(IllegalStateException()))
    }
}
