package atom.app.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import atom.app.ChatRequest
import atom.app.data.Attachment
import atom.app.data.Attachments
import atom.app.graph
import atom.app.ui.MainActivity
import kotlinx.coroutines.launch

/** Opens one conversation from a notification: hands the id to the chat and brings the app forward. */
class ChatLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_CONVERSATION_ID)?.let { graph.postChatRequest(ChatRequest.Open(it)) }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    companion object {
        private const val EXTRA_CONVERSATION_ID = "atom.app.EXTRA_CONVERSATION_ID"

        fun intent(context: Context, conversationId: String): Intent =
            Intent(context, ChatLinkActivity::class.java)
                .putExtra(EXTRA_CONVERSATION_ID, conversationId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * Runs a prompt ATOM itself scheduled, such as the Today brief's "Brief me" button. Not exported, so no other app can
 * start it; a PendingIntent can, even after the process was gone, and it hands the prompt on to [MainActivity] with a
 * token this process issued ([atom.app.ui.TrustedPrompts]).
 */
class PromptActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_PROMPT)?.takeIf { it.isNotBlank() }?.let { startActivity(MainActivity.promptIntent(this, it)) }
        finish()
    }

    companion object {
        private const val EXTRA_PROMPT = "atom.app.EXTRA_SCHEDULED_PROMPT"

        fun intent(context: Context, prompt: String): Intent =
            Intent(context, PromptActivity::class.java)
                .putExtra(EXTRA_PROMPT, prompt)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * Share-to-Atom: accepts one or many items of any type. Images become image attachments, other files become
 * paths (copied into Atom's shared folder, since share grants are temporary), text prefills the composer. Text
 * selected in another app arrives the same way, from its text menu.
 */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val share = intent
        val app = applicationContext
        val uris = when (share.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(share, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        val text = listOfNotNull(
            share.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() },
            share.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() },
            // Text selected in another app, from its text menu ("Ask ATOM").
            share.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.takeIf { it.isNotBlank() },
        ).joinToString("\n")
        val type = share.type.orEmpty()
        // A routine someone shared (its message ends in ATOM's routine line): every step is shown before it is added,
        // and nothing goes to the chat.
        if (uris.isEmpty() && atom.app.agent.RoutineShare.carries(text)) {
            atom.app.agent.RoutineInstallActivity.start(this, text)
            finish()
            return
        }
        // Grants on shared URIs last only as long as this activity, so read them before it finishes.
        graph.appScope.launch {
            val attachments = ArrayList<Attachment>()
            var rejected = 0
            var images = 0
            for (uri in uris) {
                val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull() ?: type
                val outcome = if (mime.startsWith("image/") && images < Attachments.MAX_IMAGES) {
                    images++
                    Attachments.importImage(app, uri)
                } else {
                    Attachments.importFile(app, uri)
                }
                when (outcome) {
                    is Attachments.Outcome.Added -> attachments += outcome.attachment
                    is Attachments.Outcome.Rejected -> rejected++
                }
            }
            if (text.isNotEmpty() || attachments.isNotEmpty() || rejected > 0) {
                app.graph.postChatRequest(ChatRequest.Share(text, attachments, rejected))
            }
        }.invokeOnCompletion {
            runOnUiThread {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        }
    }
}
