package atom.web.files

import android.content.Context
import androidx.core.content.FileProvider
import atom.core.llm.ContentPart
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.web.BaseTool
import atom.web.image.ImageCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.UUID

/**
 * take_photo: opens the phone's camera, the user takes the picture, and the model looks at it ("what plant is
 * this?", "read this label", "how much is this bill?"). The photo is read once and deleted; nothing is kept.
 */
internal class TakePhoto(private val context: Context) : BaseTool(
    NAME,
    "Open the phone's camera so the user can take a photo, then look at it. Use it when the user asks about " +
        "something in front of them (\"what plant is this?\", \"read this sign\", \"what does this label say?\"). " +
        "Not when the user already attached a photo. The user presses the shutter; this waits up to 2 minutes.",
    schema {
        string("hint", "A few words shown while the camera opens, e.g. \"Point at the plant\".")
    },
    Risk.Read,
) {
    override suspend fun exec(args: JsonObject, ctx: ToolContext): ToolResult {
        // A model that cannot see images would answer without looking: say so before the user takes a photo.
        if (!ctx.limits.vision) {
            return ToolResult.error(
                "The model in use cannot see photos, so the camera was not opened. Tell the user to pick a model " +
                    "marked Vision to ask about what is in front of them.",
            )
        }
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        // Earlier photos are never needed again (a stopped task can leave one behind).
        dir.listFiles()?.forEach { it.delete() }
        val id = UUID.randomUUID().toString()
        val file = File(dir, "photo-$id.jpg")
        val uri = FileProvider.getUriForFile(context, Share.authority(context), file)
        val hint = args.optString("hint")?.trim()?.take(80)
        val answer = withContext(Dispatchers.Main) { CapturePhotoActivity.start(context, id, uri, hint) }
        val result = withTimeoutOrNull(WAIT_MS) { answer.await() }
        try {
            return when (result) {
                null -> {
                    CapturePhotoActivity.forget(id)
                    ToolResult.error("No photo was taken within ${WAIT_MS / 60_000} minutes. Ask the user whether to try again.")
                }
                CapturePhotoActivity.Capture.Cancelled -> ToolResult.error(
                    "The user closed the camera without taking a photo. Do not open it again unless they ask.",
                )
                CapturePhotoActivity.Capture.NoCamera -> ToolResult.error("This phone has no camera app that can take a photo for ATOM.")
                is CapturePhotoActivity.Capture.Refused -> ToolResult.error("Android would not open the camera: ${result.why}")
                CapturePhotoActivity.Capture.Taken -> look(file)
            }
        } finally {
            withContext(Dispatchers.IO) { file.delete() }
        }
    }

    private suspend fun look(file: File): ToolResult {
        val bytes = withContext(Dispatchers.IO) { if (file.length() > 0) file.readBytes() else null }
            ?: return ToolResult.error("The camera app said the photo was taken but saved nothing. Ask the user to try again.")
        val enc = withContext(Dispatchers.Default) { ImageCodec.forModel(bytes) }
            ?: return ToolResult.error("The photo could not be read.")
        return ToolResult(
            text = "Photo the user just took (${enc.width}×${enc.height}). Answer from what it shows; say so if it is unclear.",
            images = listOf(ContentPart.Image(enc.mime, enc.base64)),
            sensitive = true,
        )
    }

    companion object {
        const val NAME = "take_photo"

        /** Cache folder the camera app writes to (served by [WebFileProvider], see web_file_paths.xml). */
        const val DIR = "captures"

        /** How long the user has to take the photo. */
        const val WAIT_MS = 120_000L

        fun create(context: Context): Tool = TakePhoto(context.applicationContext)
    }
}
