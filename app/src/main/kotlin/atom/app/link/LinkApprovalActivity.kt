package atom.app.link

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import atom.app.R
import java.text.DateFormat
import java.util.Date

/**
 * The person decides here whether an app may use ATOM's AI over Cosmos Link. A caller that got `approval_required` starts
 * it (action [CosmosAi.APPROVE_ACTION], explicitly in ATOM's package); it asks about the app that asked last, read from
 * the system when it asked, never from the intent. Opened from ATOM's settings (action [MANAGE_ACTION]), it lists the apps
 * decided so far, each with a switch, and the log of calls (no content).
 */
class LinkApprovalActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pending = LinkCallers.pending(this)
        if (intent?.action == CosmosAi.APPROVE_ACTION && pending != null) ask(pending) else manage()
    }

    private fun ask(p: LinkCallers.Pending) {
        val known = LinkCallers.pins(this)[p.pkg]?.contains(p.cert) == true
        val message = getString(R.string.link_ai_ask_body, p.label) +
            (if (known) "" else "\n\n" + getString(R.string.link_ai_ask_unknown, p.pkg))
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.link_ai_ask_title, p.label))
            .setMessage(message)
            .setPositiveButton(R.string.link_ai_allow) { _, _ ->
                LinkCallers.decide(this, p.pkg, p.cert, allowed = true)
                setResult(RESULT_OK)
            }
            .setNegativeButton(R.string.link_ai_refuse) { _, _ ->
                LinkCallers.decide(this, p.pkg, p.cert, allowed = false)
                setResult(RESULT_CANCELED)
            }
            .setOnDismissListener { finish() }
            .show()
            .also { d ->
                // A window drawn over this one cannot steer the person's tap onto Allow.
                d.getButton(AlertDialog.BUTTON_POSITIVE)?.filterTouchesWhenObscured = true
            }
    }

    private fun manage() {
        val decided = LinkCallers.decided(this)
        val names = decided.map { (key, _) -> label(key.substringBefore(':')) }.toTypedArray()
        val checked = decided.map { it.second }.toBooleanArray()
        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(R.string.link_ai_manage_title)
        if (decided.isEmpty()) {
            builder.setMessage(R.string.link_ai_manage_empty)
        } else {
            builder.setMultiChoiceItems(names, checked) { _, which, on -> LinkCallers.setEnabled(this, decided[which].first, on) }
        }
        builder
            .setNeutralButton(R.string.link_ai_log) { _, _ -> showLog() }
            .setPositiveButton(R.string.link_ai_done, null)
            .setOnDismissListener { if (!showingLog) finish() }
            .show()
    }

    private var showingLog = false

    private fun showLog() {
        showingLog = true
        val rows = LinkCallers.log(this)
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val text = if (rows.isEmpty()) {
            getString(R.string.link_ai_log_empty)
        } else {
            rows.take(50).joinToString("\n\n") { r ->
                buildString {
                    append(time.format(Date(r.at))).append(" · ").append(label(r.pkg)).append('\n')
                    append(r.task).append(" · ").append(r.result)
                    if (r.items > 0) append(" · ").append(getString(R.string.link_ai_log_size, r.items, r.chars))
                    r.model?.let { append(" · ").append(it) }
                    r.where?.let { append(" (").append(if (it == "cloud") getString(R.string.link_ai_where_cloud) else getString(R.string.link_ai_where_phone)).append(')') }
                }
            }
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.link_ai_log)
            .setMessage(text)
            .setPositiveButton(R.string.link_ai_done, null)
            .setOnDismissListener { finish() }
            .show()
    }

    private fun label(pkg: String): String =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    companion object {
        const val MANAGE_ACTION = "atom.app.action.MANAGE_AI_FOR_APPS"
    }
}
