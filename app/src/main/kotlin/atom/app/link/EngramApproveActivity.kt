package atom.app.link

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opens Engram's approval screen for ATOM and reports the person's answer. Engram learns who is asking only from
 * `startActivityForResult` (the system names the caller; an intent cannot), so a tool running in the background goes
 * through this invisible screen. It shows nothing of its own and is not exported.
 */
class EngramApproveActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // Engram's screen is already open; its answer still comes here
        val action = intent.getStringExtra(EXTRA_ACTION)
        if (action == null) {
            done(false)
            return
        }
        val ask = Intent(action).setPackage(EngramMemory.pkg(this))
        intent.getStringExtra(EngramMemory.EXTRA_DATA_CLASS)?.let { ask.putExtra(EngramMemory.EXTRA_DATA_CLASS, it) }
        if (runCatching { startActivityForResult(ask, REQUEST) }.isFailure) done(false)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST) done(resultCode == RESULT_OK)
    }

    private fun done(allowed: Boolean) {
        waiting?.complete(allowed)
        finish()
    }

    companion object {
        private const val REQUEST = 7
        private const val EXTRA_ACTION = "action"

        @Volatile private var waiting: CompletableDeferred<Boolean>? = null

        /** Shows Engram's approval for [dataClass]; true once the person allowed it, false if they did not or nobody answered. */
        internal suspend fun ask(context: Context, action: String, dataClass: String?, timeoutMs: Long): Boolean {
            val answer = CompletableDeferred<Boolean>()
            waiting?.complete(false)
            waiting = answer
            val intent = Intent(context, EngramApproveActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_ACTION, action)
                .putExtra(EngramMemory.EXTRA_DATA_CLASS, dataClass)
            if (runCatching { context.startActivity(intent) }.isFailure) return false
            return withTimeoutOrNull(timeoutMs) { answer.await() } ?: false
        }
    }
}
