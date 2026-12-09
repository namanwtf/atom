package atom.web.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * An invisible screen that opens the phone's own camera app for take_photo and reports back whether a photo was
 * taken. The photo goes straight to the file take_photo chose (through [WebFileProvider]); ATOM needs no camera
 * permission, since the camera app takes the picture and the user presses its shutter.
 */
class CapturePhotoActivity : ComponentActivity() {
    private var id: String? = null

    private val capture = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        finishWith(if (taken) Capture.Taken else Capture.Cancelled)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID)
        val uri = intent.getStringExtra(EXTRA_URI)?.let(Uri::parse)
        if (id == null || uri == null || !pending.containsKey(id)) {
            finish()
            return
        }
        // Recreated (rotation) while the camera is open: the launcher delivers the result to this new instance.
        if (savedInstanceState != null) return
        intent.getStringExtra(EXTRA_HINT)?.takeIf { it.isNotBlank() }?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        try {
            capture.launch(uri)
        } catch (e: ActivityNotFoundException) {
            finishWith(Capture.NoCamera)
        } catch (e: SecurityException) {
            finishWith(Capture.Refused(e.message.orEmpty()))
        }
    }

    override fun onDestroy() {
        // Closed without an answer (the task was stopped, or the screen was swiped away).
        if (isFinishing) id?.let { pending.remove(it)?.complete(Capture.Cancelled) }
        super.onDestroy()
    }

    private fun finishWith(result: Capture) {
        id?.let { pending.remove(it)?.complete(result) }
        finish()
    }

    /** How a request ended. */
    sealed interface Capture {
        data object Taken : Capture
        data object Cancelled : Capture
        data object NoCamera : Capture
        data class Refused(val why: String) : Capture
    }

    companion object {
        private const val EXTRA_ID = "atom.capture.id"
        private const val EXTRA_URI = "atom.capture.uri"
        private const val EXTRA_HINT = "atom.capture.hint"

        private val pending = ConcurrentHashMap<String, CompletableDeferred<Capture>>()

        /** Opens the camera for a photo saved to [uri]; the answer arrives on the returned deferred. */
        fun start(context: Context, id: String, uri: Uri, hint: String?): CompletableDeferred<Capture> {
            val answer = CompletableDeferred<Capture>()
            pending[id] = answer
            val intent = Intent(context, CapturePhotoActivity::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_URI, uri.toString())
                .putExtra(EXTRA_HINT, hint)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                pending.remove(id)
                answer.complete(Capture.Refused(e.message ?: e.javaClass.simpleName))
            }
            return answer
        }

        /** Forgets [id] (the tool gave up waiting). */
        fun forget(id: String) {
            pending.remove(id)
        }
    }
}
