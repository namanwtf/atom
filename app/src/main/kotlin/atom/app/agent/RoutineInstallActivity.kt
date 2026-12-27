package atom.app.agent

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import atom.app.R

/**
 * Asks before a routine someone shared is added: what it is for, the apps, and every step, with Add and Cancel. Started
 * by ATOM only (not exported): from a message shared to ATOM ([atom.app.ui.chat.ShareReceiverActivity]) or from
 * Settings > Advanced > Add a shared routine, with the message as [EXTRA_TEXT].
 */
class RoutineInstallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        val r = RoutineShare.decode(text, System.currentTimeMillis())
        if (r == null) {
            Toast.makeText(this, R.string.routine_share_unreadable, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val steps = r.steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.routine_add_title)
            .setMessage(getString(R.string.routine_add_body, r.request, r.apps.joinToString(", "), steps))
            .setPositiveButton(R.string.routine_add) { _, _ ->
                LearnedSteps.install(this, r)
                Toast.makeText(this, R.string.routine_added, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { finish() }
            .show()
            .also { d ->
                // A window drawn over this one cannot steer the person's tap onto Add.
                d.getButton(AlertDialog.BUTTON_POSITIVE)?.filterTouchesWhenObscured = true
            }
    }

    companion object {
        const val EXTRA_TEXT = "atom.app.extra.ROUTINE_TEXT"

        fun start(context: Context, text: String) {
            context.startActivity(
                Intent(context, RoutineInstallActivity::class.java).putExtra(EXTRA_TEXT, text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
