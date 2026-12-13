package atom.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import atom.core.io.AtRest
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The key behind [AtRest]: a random AES-256 data key, kept on disk only sealed by a non-exportable Android Keystore
 * key, in the no-backup folder. The plain data key lives only in this process's memory. Software AES with the data
 * key keeps large chats fast; the Keystore key never leaves the phone, so copied files cannot be opened elsewhere.
 */
object AtRestKey {
    private const val TAG = "AtRestKey"
    private const val ALIAS = "atom4_atrest"
    private const val FILE = "atom4_atrest.key"
    private const val IV = 12

    @Volatile
    private var cached: SecretKey? = null

    fun install(context: Context) {
        val app = context.applicationContext
        AtRest.install { cached ?: load(app) }
    }

    @Synchronized
    private fun load(context: Context): SecretKey? {
        cached?.let { return it }
        return try {
            val file = File(context.noBackupFilesDir, FILE)
            // One lock file, so two components starting at once can never create two different keys.
            RandomAccessFile(File(context.noBackupFilesDir, "$FILE.lock"), "rw").channel.use { ch ->
                ch.lock().use {
                    val raw = if (file.isFile) unwrapOrRenew(file) else create(file)
                    SecretKeySpec(raw, "AES").also { cached = it }
                }
            }
        } catch (e: Exception) {
            // Not cached: asked again on the next read or write. Writes stay plain meanwhile; nothing is lost.
            Log.w(TAG, "data key unavailable: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun create(file: File): ByteArray {
        val raw = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey(create = true))
        val sealed = cipher.iv + cipher.doFinal(raw)
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.outputStream().use { it.write(sealed); it.fd.sync() }
        check(tmp.renameTo(file)) { "could not save the data key" }
        return raw
    }

    /**
     * The data key from [file]. When it can never be opened again (the Keystore key was removed or invalidated, or
     * the file does not match it), the old file is kept beside as `.lost` and a new key is made: files sealed with the
     * old one then read as damaged and are set aside (never deleted) instead of leaving everything unavailable for
     * good. A failure that may pass (a busy Keystore) is thrown, so the next read tries again.
     */
    private fun unwrapOrRenew(file: File): ByteArray = try {
        unwrap(file.readBytes())
    } catch (e: Exception) {
        if (!KeyVault.isPermanentDecryptFailure(e)) throw e
        Log.w(TAG, "data key can no longer be opened (${e.javaClass.simpleName}); starting a new one")
        // An invalidated Keystore key can never be used again: it is removed so a new one can take its place. A key
        // that is merely not returned right now never reaches here (see [keystoreKey]).
        if (generateSequence<Throwable>(e) { it.cause }.take(16).any { it is android.security.keystore.KeyPermanentlyInvalidatedException }) {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        }
        var lost = File(file.parentFile, "$FILE.lost")
        var n = 1
        while (lost.exists()) lost = File(file.parentFile, "$FILE.lost.${n++}")
        check(file.renameTo(lost)) { "could not keep the old data key" }
        create(file)
    }

    private fun unwrap(sealed: ByteArray): ByteArray {
        val key = keystoreKey(create = false) ?: throw KeyVault.VaultKeyMissingException()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV))
        return cipher.doFinal(sealed, IV, sealed.size - IV)
    }

    private fun keystoreKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        // Present but not returned (often for a moment after boot or unlock): never treated as gone, and never
        // replaced, or the data key it wraps could not be opened again.
        if (ks.containsAlias(ALIAS)) throw java.security.KeyStoreException("the Keystore key is present but not available right now")
        if (!create) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }
}
