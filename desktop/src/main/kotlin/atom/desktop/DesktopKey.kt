package atom.desktop

import atom.linked.LinkKey
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date

/**
 * This computer's key for linked devices: an EC key and its self-signed certificate in ATOM's own folder, readable
 * by this user only. Phones pin its fingerprint at pairing; deleting the folder means pairing every phone again.
 */
object DesktopKey {
    private const val ALIAS = "atom"
    private const val KEY_FILE = "link-key.p12"
    private const val PASS_FILE = "link-key.pass"
    private const val YEARS_20_MS = 20L * 365 * 24 * 60 * 60 * 1000

    fun load(dir: File): LinkKey {
        val keyFile = File(dir, KEY_FILE)
        val passFile = File(dir, PASS_FILE)
        if (!keyFile.isFile || !passFile.isFile) create(dir, keyFile, passFile)
        val pass = passFile.readText().trim().toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply { keyFile.inputStream().use { load(it, pass) } }
        return checkNotNull(LinkKey.of(store, ALIAS, pass)) { "the key in $keyFile cannot be read" }
    }

    private fun create(dir: File, keyFile: File, passFile: File) {
        dir.mkdirs()
        ownerOnly(dir)
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val name = X500Name("CN=ATOM computer")
        val holder = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 24L * 60 * 60 * 1000), Date(now + YEARS_20_MS), name, pair.public)
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private))
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        val pass = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also(SecureRandom()::nextBytes))
        passFile.writeText(pass)
        ownerOnly(passFile)
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        store.setKeyEntry(ALIAS, pair.private, pass.toCharArray(), arrayOf(cert))
        keyFile.outputStream().use { store.store(it, pass.toCharArray()) }
        ownerOnly(keyFile)
    }

    private fun ownerOnly(f: File) {
        runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString(if (f.isDirectory) "rwx------" else "rw-------")) }
            .onFailure {
                // Not a POSIX file system (Windows): the user's own profile folder already keeps others out.
                f.setReadable(false, false); f.setReadable(true, true)
                f.setWritable(false, false); f.setWritable(true, true)
            }
    }
}
