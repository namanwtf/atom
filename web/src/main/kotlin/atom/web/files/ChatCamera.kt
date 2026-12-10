package atom.web.files

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * Take photo in the chat's + menu: a file the camera app writes the picture into. The chat keeps a smaller copy as an
 * attachment and deletes this file; leftovers from a camera that was closed are deleted the next time.
 */
object ChatCamera {
    private const val DIR = "chat_camera"

    /** A new, empty file for one photo and the content URI the camera app writes to. Older files are deleted. */
    fun newPhoto(context: Context): Pair<File, Uri> {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "photo-${UUID.randomUUID()}.jpg")
        return file to FileProvider.getUriForFile(context, Share.authority(context), file)
    }
}
