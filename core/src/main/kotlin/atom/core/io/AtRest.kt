package atom.core.io

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encryption at rest for the user's own data (chats, memory, learned routines, notification history, the day story):
 * AES-256-GCM with a key the app installs at start ([install]); on the phone that key is itself sealed by a
 * non-exportable Android Keystore key, so a copy of the files is unreadable off the phone.
 *
 * Reading accepts both forms: a file written before encryption (or by a test with no key) is plain text and is read
 * as it is, then sealed the next time it is written. Without an installed key, writes stay plain, so nothing is lost
 * when the key store is briefly unavailable; the next write seals it.
 */
object AtRest {
    /** Thrown when sealed data cannot be opened (missing key, damaged file). The data is left where it is. */
    open class Unreadable(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * The key is not available right now (the key store did not answer), so sealed data cannot be opened yet. Often
     * brief: callers must neither set the data aside nor write over it, only try again later.
     */
    class KeyUnavailable(message: String) : Unreadable(message)

    @Volatile
    private var keys: (() -> SecretKey?)? = null
    private val random = SecureRandom()

    private val MAGIC = byteArrayOf('A'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte(), 1)
    private const val IV = 12
    private const val TAG_BITS = 128
    private const val TRANSFORM = "AES/GCM/NoPadding"

    /** Text values (preferences, database columns) carry this prefix when sealed. */
    private const val TEXT_PREFIX = "\u0001ats1:"

    /** [key] may return null when no key is available right now; it is asked again on the next use. */
    fun install(key: () -> SecretKey?) {
        keys = key
    }

    /** For tests. */
    fun uninstall() {
        keys = null
    }

    private fun key(): SecretKey? = runCatching { keys?.invoke() }.getOrNull()

    /** True when a key is available now, so writes are sealed. */
    fun ready(): Boolean = key() != null

    /** True when [value] came from [sealText] with a key (an empty value is never sealed). */
    fun isSealedText(value: String): Boolean = value.startsWith(TEXT_PREFIX)

    fun isSealed(bytes: ByteArray): Boolean = bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    /** [plain] sealed with the installed key, or unchanged when no key is available. */
    fun seal(plain: ByteArray): ByteArray {
        val key = key() ?: return plain
        val iv = ByteArray(IV).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return MAGIC + iv + cipher.doFinal(plain)
    }

    /** The plain bytes of [data]: opened when sealed, unchanged when it was never sealed. */
    fun open(data: ByteArray): ByteArray {
        if (!isSealed(data)) return data
        val key = key() ?: throw KeyUnavailable("the key for saved data is not available right now")
        if (data.size < MAGIC.size + IV + TAG_BITS / 8) throw Unreadable("saved data is cut short")
        return try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, MAGIC.size, IV))
            cipher.doFinal(data, MAGIC.size + IV, data.size - MAGIC.size - IV)
        } catch (e: Exception) {
            throw Unreadable("saved data could not be opened", e)
        }
    }

    fun sealText(plain: String): String {
        if (plain.isEmpty()) return plain
        val sealed = seal(plain.toByteArray(Charsets.UTF_8))
        return if (isSealed(sealed)) TEXT_PREFIX + Base64.getEncoder().encodeToString(sealed) else plain
    }

    /** Opens a value from [sealText]; a value that was never sealed is returned as it is. */
    fun openText(value: String): String {
        if (!value.startsWith(TEXT_PREFIX)) return value
        val bytes = try {
            Base64.getDecoder().decode(value.substring(TEXT_PREFIX.length))
        } catch (e: IllegalArgumentException) {
            throw Unreadable("saved text is damaged", e)
        }
        return open(bytes).toString(Charsets.UTF_8)
    }

    /** [openText], or [fallback] when it cannot be opened. */
    fun openTextOr(value: String, fallback: String): String = try {
        openText(value)
    } catch (e: Unreadable) {
        fallback
    }

    fun readText(file: File): String = open(file.readBytes()).toString(Charsets.UTF_8)

    fun readTextOrNull(file: File): String? = if (file.isFile) readText(file) else null

    /**
     * Seals [text] and writes it through a sibling temp file, a sync and a rename, so a crash never leaves a
     * half-written file.
     */
    fun writeTextAtomic(file: File, text: String) = writeAtomic(file, seal(text.toByteArray(Charsets.UTF_8)))

    /** Seals a file written before encryption at rest. True when it was rewritten sealed just now. */
    fun sealInPlace(file: File): Boolean {
        if (!file.isFile || key() == null) return false
        val bytes = file.readBytes()
        if (isSealed(bytes)) return false
        val sealed = seal(bytes)
        if (!isSealed(sealed)) return false
        writeAtomic(file, sealed)
        return true
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw IOException("could not replace ${file.name}")
        }
        file.parentFile?.let { dir -> runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } } }
    }

    /**
     * Moves a file that cannot be opened out of the way (to `<name>.unreadable`) so the app can start fresh without
     * destroying it; if the key comes back it can still be recovered by hand.
     */
    fun setAside(file: File) {
        setAsideInner(file)
    }

    /** Deletes every copy of [file] that [setAside] kept, for when the user deletes what the file held. */
    fun dropSetAside(file: File) {
        file.parentFile?.listFiles()?.forEach { f ->
            val rest = f.name.removePrefix(file.name + ".unreadable")
            if (rest != f.name && (rest.isEmpty() || (rest.startsWith(".") && rest.drop(1).all(Char::isDigit)))) f.delete()
        }
    }

    private fun setAsideInner(file: File) {
        // An earlier copy set aside is never replaced: each gets a name of its own.
        var aside = File(file.parentFile, file.name + ".unreadable")
        var n = 1
        while (aside.exists()) aside = File(file.parentFile, file.name + ".unreadable." + n++)
        file.renameTo(aside)
    }
}
