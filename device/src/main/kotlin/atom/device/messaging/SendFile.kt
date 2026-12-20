package atom.device.messaging

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import atom.device.R
import java.io.File
import java.util.Locale

/** Serves the copies send_file and share_to_app hand to another app. */
class SendFileProvider : FileProvider(R.xml.atom_send_file_paths)

/**
 * The file send_file sends: its type, the link to the copy the messaging app reads, and the WhatsApp chat it goes
 * to. The rules are pure so they are unit-tested; [atom.device.tools.MessageTools] opens the app and taps Send.
 */
internal object SendFile {
    /** Larger files are refused: chat apps cap them anyway, and the copy would fill the cache. */
    const val MAX_BYTES = 100L * 1024 * 1024

    private const val DIR = "send_files"
    private const val KEEP_MS = 60 * 60_000L

    /** The MIME type of [name] by its extension; a general type when unknown. */
    fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic", "heif" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "3gp" -> "video/3gpp"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "amr" -> "audio/amr"
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "txt" -> "text/plain"
        "csv" -> "text/csv"
        "zip" -> "application/zip"
        "apk" -> "application/vnd.android.package-archive"
        else -> "application/octet-stream"
    }

    /** "the photo", "the video", "the audio file" or "the file": how the result names what was sent. */
    fun kind(mime: String): String = when {
        mime.startsWith("image/") -> "the photo"
        mime.startsWith("video/") -> "the video"
        mime.startsWith("audio/") -> "the audio file"
        else -> "the file"
    }

    /** The WhatsApp chat of [digits] (international, no "+"), for the share intent's "jid" extra. */
    fun jid(digits: String): String = digits.filter { it in '0'..'9' } + "@s.whatsapp.net"

    /** Why [file] cannot be sent by [tool], or null when it can. */
    fun problem(file: File, bytes: Long = file.length(), tool: String = "send_file"): String? = when {
        !file.exists() -> "There is no file at ${file.path}. Use files_search to find it."
        file.isDirectory -> "${file.path} is a folder; $tool sends one file."
        !file.canRead() -> "ATOM cannot read ${file.path}. It may need All files access (Permissions page)."
        bytes > MAX_BYTES -> "${file.name} is ${bytes / (1024 * 1024)} MB; $tool takes files up to ${MAX_BYTES / (1024 * 1024)} MB."
        else -> null
    }

    /** A copy of [file] the receiving app may read through the link returned; copies over an hour old are deleted. */
    fun share(context: Context, file: File): Uri {
        val app = context.applicationContext
        val dir = File(app.cacheDir, DIR).apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - KEEP_MS
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val copy = File(dir, file.name.ifBlank { "file" })
        // A photo kept with a chat is encrypted at rest: the app it goes to gets the plain picture.
        val head = ByteArray(8).let { buf -> buf.copyOf(file.inputStream().use { it.read(buf) }.coerceAtLeast(0)) }
        if (atom.core.io.AtRest.isSealed(head)) copy.writeBytes(atom.core.io.AtRest.open(file.readBytes())) else file.copyTo(copy, overwrite = true)
        return FileProvider.getUriForFile(app, app.packageName + ".device.files", copy)
    }
}
