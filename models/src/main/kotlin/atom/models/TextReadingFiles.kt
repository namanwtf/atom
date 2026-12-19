package atom.models

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The files for reading text in pictures on the phone: PP-OCRv6 small (PaddlePaddle, Apache-2.0), converted for
 * LiteRT by litert-community, at one fixed revision. Each file is checked against its size and SHA-256 before use.
 * About 34 MB in all, kept in the app's private storage.
 */
object TextReadingFiles {
    const val REVISION = "aad5c6d75018aeba40523c2fcc20c3a4673f3c5c"
    private const val BASE = "https://huggingface.co/litert-community/PP-OCRv6-Small-LiteRT/resolve/$REVISION/"
    const val DIR = "text_reading"

    data class Spec(val name: String, val size: Long, val sha256: String) {
        val url: String get() = BASE + name
    }

    val DETECTOR = Spec("ppocrv6_small_det_640_fp32.tflite", 12_380_664, "ec9430b6e592ffb28e83b6bab539262a30d267d2475c136b193926ad83835768")
    val RECOGNIZER = Spec("ppocrv6_small_rec_640_fp32.tflite", 21_477_068, "904c9a589763123d8a4c01d205c78669cfe3723b2a23b2221bdeb26fccc66a5d")
    val VOCABULARY = Spec("characters.json", 168_510, "9c89db8aa95ad30c83ee305d53d366c6bba3f85ff2eab0375ef345fd50b0674a")
    val ALL = listOf(DETECTOR, RECOGNIZER, VOCABULARY)
    val TOTAL_BYTES: Long = ALL.sumOf { it.size }

    /** True when every file is in [dir] at its size (each was hash-checked when it was downloaded). */
    fun installed(dir: File): Boolean = ALL.all { File(dir, it.name).length() == it.size }

    /**
     * Downloads the files missing from [dir], resuming a partial one, and checks each. [onProgress] gets the bytes
     * done of [TOTAL_BYTES]. Throws [IOException] with a plain reason.
     */
    suspend fun download(dir: File, onProgress: suspend (done: Long, total: Long) -> Unit) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        var before = 0L
        for (spec in ALL) {
            val target = File(dir, spec.name)
            if (target.length() == spec.size) {
                before += spec.size
                onProgress(before, TOTAL_BYTES)
                continue
            }
            val part = File(dir, spec.name + ".part")
            if (part.length() > spec.size) part.delete()
            if (part.length() < spec.size) fetch(spec, part, before, onProgress)
            if (part.length() != spec.size || !DownloadIo.verifySha256(part, spec.sha256)) {
                part.delete()
                throw IOException("${spec.name} did not match its published checksum; try again.")
            }
            DownloadIo.promote(part, target)
            before += spec.size
            onProgress(before, TOTAL_BYTES)
        }
    }

    private suspend fun fetch(spec: Spec, part: File, before: Long, onProgress: suspend (Long, Long) -> Unit) {
        val offset = part.length()
        val conn = ModelHttp.open(spec.url, offset, token = null) {}
        try {
            val code = conn.responseCode
            val plan = DownloadIo.planFor(offset, code, conn.getHeaderField("Content-Range"), conn.contentLengthLong)
            val start = when (plan) {
                is DownloadIo.Plan.Write -> plan.offset
                is DownloadIo.Plan.AlreadyComplete -> return
                is DownloadIo.Plan.RestartFromZero -> {
                    part.delete()
                    throw IOException("The download of ${spec.name} had to restart; try again.")
                }
                else -> throw IOException("The download of ${spec.name} failed (HTTP $code).")
            }
            conn.inputStream.use { input ->
                FileOutputStream(part, start > 0).use { out ->
                    if (start == 0L) out.channel.truncate(0)
                    DownloadIo.copyWithProgress(input, out, start, DownloadIo.Throttle(500)) { written ->
                        onProgress(before + written, TOTAL_BYTES)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Removes the files (and any partial download) from [dir]. */
    fun delete(dir: File) {
        ALL.forEach {
            File(dir, it.name).delete()
            File(dir, it.name + ".part").delete()
        }
    }
}
