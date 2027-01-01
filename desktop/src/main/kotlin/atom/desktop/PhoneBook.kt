package atom.desktop

import atom.linked.Fingerprints
import atom.linked.LinkedDevice
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** The phones this computer is linked with, in ATOM's own folder. */
class PhoneBook(private val file: File) {
    /**
     * A linked phone. [host] and [backPort]: where it last said it waits to be dialled ([atom.linked.DialBack]), so
     * this computer can reach it when the phone cannot reach this computer; null for a phone that never said so.
     */
    @Serializable
    data class Phone(val name: String, val fingerprint: String, val pairedAt: Long, val host: String? = null, val backPort: Int? = null)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Volatile
    private var phones: List<Phone> = read()

    fun all(): List<Phone> = phones

    fun devices(): List<LinkedDevice> = phones.mapNotNull { p -> Fingerprints.fromHex(p.fingerprint)?.let { LinkedDevice(p.name, it) } }

    fun nameOf(fingerprint: ByteArray): String? = phones.firstOrNull { it.fingerprint == Fingerprints.hex(fingerprint) }?.name

    @Synchronized
    fun add(device: LinkedDevice) {
        val hex = Fingerprints.hex(device.fingerprint)
        save(phones.filterNot { it.fingerprint == hex } + Phone(device.name, hex, System.currentTimeMillis()))
    }

    /** The phone with [fingerprint] waits to be dialled at [host]:[port]; kept for when it is away. */
    @Synchronized
    fun seen(fingerprint: ByteArray, host: String, port: Int) {
        val hex = Fingerprints.hex(fingerprint)
        val p = phones.firstOrNull { it.fingerprint == hex } ?: return
        if (p.host == host && p.backPort == port) return
        save(phones.map { if (it.fingerprint == hex) it.copy(host = host, backPort = port) else it })
    }

    @Synchronized
    fun remove(nameOrKey: String): Boolean {
        val left = phones.filterNot { it.name == nameOrKey || it.fingerprint.startsWith(nameOrKey.lowercase()) }
        if (left.size == phones.size) return false
        save(left)
        return true
    }

    private fun save(list: List<Phone>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(ListSerializer(Phone.serializer()), list))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        phones = list
    }

    private fun read(): List<Phone> =
        runCatching { json.decodeFromString(ListSerializer(Phone.serializer()), file.readText()) }.getOrDefault(emptyList())
}
