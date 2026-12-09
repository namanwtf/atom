package atom.device.tools

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.TelephonyManager
import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.device.Accessibility
import atom.device.AtomAccessibilityService
import atom.device.messaging.ContactMatch
import atom.device.messaging.MessageLinks
import atom.device.messaging.MessageLinks.App
import atom.device.messaging.PhoneNumbers
import atom.device.messaging.SendButton
import atom.device.screen.UiController
import atom.device.screen.VisibleNode
import atom.ui.permission.PermissionAsk
import atom.ui.permission.PermissionAsks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * send_message: a text to a contact or number in one step. The recipient is found in the contacts, the app (SMS,
 * WhatsApp, Telegram) is opened on the chat with the text typed through its own link, and the app's Send button is
 * tapped through the accessibility service, then the chat is read again to see the message leave the box. Only a
 * recipient that fits more than one number stops to ask.
 */
internal class MessageTools(context: Context) {
    private val app = context.applicationContext

    fun all(): List<Tool> = listOf(UiTools.ScreenTool(sendMessage()))

    private fun sendMessage() = SimpleTool(
        name = "send_message",
        description = "Send a text message the user asked for, in one step: finds the contact (or takes a number), " +
            "opens the chat in the app with the text typed and taps Send, then checks it went out. Use it instead of " +
            "tapping through the messaging app. If it reports unconfirmed or failed, finish with read_screen and tap.",
        risk = Risk.Act,
        parameters = schema {
            string("to", "Contact name as the user said it, or a phone number.", required = true)
            string("text", "The message, exactly as it should be sent.", required = true)
            string("app", "sms (default), whatsapp or telegram. Use the app the user named.", enum = App.entries.map { it.id })
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val to = args.string("to").trim()
        val text = args.string("text").trim()
        val which = MessageLinks.app(args.optString("app"))
            ?: return@SimpleTool ToolResult.error("app must be sms, whatsapp or telegram. For another app, open it and use the screen tools.")
        if (to.isEmpty() || text.isEmpty()) return@SimpleTool ToolResult.error("Give both to (who) and text (the message).")
        val country = countryIso()
        val viaContacts = !PhoneNumbers.looksLikeNumber(to)
        val pick = if (viaContacts) {
            if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return@SimpleTool ToolResult.error(PermissionAsks.toolMessage(app, contactsAsk(), "Finding $to in the contacts"))
            }
            val candidates = try {
                withContext(Dispatchers.IO) { contactNumbers(to) }
            } catch (e: SecurityException) {
                return@SimpleTool ToolResult.error("Android refused access to the contacts: ${e.message}. Check Atom's Permissions page.")
            }
            ContactMatch.pick(to, candidates, country)
        } else {
            ContactMatch.pick(to, emptyList(), country)
        }
        val recipient = when (pick) {
            ContactMatch.Pick.None -> return@SimpleTool ToolResult.error(
                "No contact matches \"$to\", so nothing was sent. Ask the user for the number or the name as saved in their contacts.",
            )
            is ContactMatch.Pick.Many -> return@SimpleTool ToolResult.sensitive(
                "Nothing was sent: \"$to\" fits more than one number:\n" +
                    pick.options.joinToString("\n") { "- ${it.name}: ${it.number}" } +
                    "\nAsk the user which one, then call send_message again with that number as to.",
            )
            is ContactMatch.Pick.One -> pick
        }
        val who = recipient.name?.let { "$it (${recipient.number})" } ?: recipient.number
        val opened = open(which, recipient.number, text, country)
        if (opened.error != null) return@SimpleTool ToolResult.error(opened.error)
        val where = opened.label
        if (Accessibility.service == null) {
            return@SimpleTool result(
                ActionOutcome.Unconfirmed,
                "Opened $where on the chat with $who with the message typed; Atom's accessibility service is off, so " +
                    "Send could not be tapped. Ask the user to tap Send.",
                viaContacts,
            )
        }
        UiController.tool { svc -> tapSend(svc, opened, who, text, viaContacts) }
    }

    /** The app that was opened: its package (null when not known) and its name; or why it could not be opened. */
    private class Opened(val pkg: String?, val label: String, val error: String? = null)

    /** Opens [which] on the chat with [number], [text] typed. */
    private suspend fun open(which: App, number: String, text: String, country: String?): Opened {
        val pm = app.packageManager
        val intent = when (which) {
            App.Sms -> Intent(Intent.ACTION_SENDTO, Uri.parse(MessageLinks.sms(number))).putExtra(MessageLinks.SMS_BODY, text)
            App.WhatsApp -> Intent(Intent.ACTION_VIEW, Uri.parse(MessageLinks.whatsApp(PhoneNumbers.whatsAppDigits(number, country), text)))
            App.Telegram -> Intent(Intent.ACTION_VIEW, Uri.parse(MessageLinks.telegram(PhoneNumbers.international(number, country), text)))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (which.packages.isNotEmpty()) {
            val pkg = which.packages.firstOrNull { installed(it) }
                ?: return Opened(null, which.label, "${which.label} is not installed, so nothing was sent. Ask the user which app to use.")
            intent.setPackage(pkg)
        } else {
            Telephony.Sms.getDefaultSmsPackage(app)?.takeIf { pm.resolveActivity(Intent(intent).setPackage(it), 0) != null }?.let(intent::setPackage)
        }
        val pkg = intent.`package` ?: pm.resolveActivity(intent, 0)?.activityInfo?.packageName?.takeIf { it != "android" }
        val label = pkg?.let { p -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrNull() }
            ?.let { if (which == App.Sms) "$it (SMS)" else it } ?: which.label
        return try {
            withContext(Dispatchers.Main) { (Accessibility.service ?: app).startActivity(intent) }
            Opened(pkg, label)
        } catch (e: ActivityNotFoundException) {
            Opened(pkg, label, "No app on the phone opens ${which.label} messages, so nothing was sent.")
        } catch (e: Exception) {
            Opened(pkg, label, "Android would not open $label: ${e.message}. Nothing was sent.")
        }
    }

    private fun installed(pkg: String): Boolean = try {
        app.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * Waits for the chat with the text in its box and a Send button, taps Send (once more as a touch if the first
     * press changed nothing) and reads the chat again.
     */
    private suspend fun tapSend(svc: AtomAccessibilityService, opened: Opened, who: String, text: String, sensitive: Boolean): ToolResult {
        val screen = UiController.screenBox(svc)
        val start = now()
        var typed = false
        var nodes: List<VisibleNode> = emptyList()
        while (true) {
            delay(POLL_MS)
            val fg = UiController.foreground(svc)
            // Only the app just opened (or, when its package is not known, anything but Atom itself).
            val inApp = if (opened.pkg != null) fg == opened.pkg else fg != app.packageName && fg != "unknown"
            nodes = if (inApp) UiController.visibleNodes(svc) else emptyList()
            val holds = SendButton.composerHolds(nodes, text)
            if (holds && SendButton.pick(nodes, screen) != null) break
            if (inApp && !holds && !typed && now() - start > TYPE_AFTER_MS && SendButton.hasComposer(nodes)) {
                // The app opened the chat without the text (some versions ignore it): typed into the message box.
                typed = true
                UiController.setTextPicked(svc, this::lowestField, text)
                continue
            }
            if (now() - start > WAIT_MS) {
                val state = when {
                    !inApp -> "${opened.label} did not come to the front (foreground: $fg)"
                    holds -> "the chat is open with the message typed, but no Send button was found"
                    SendButton.hasComposer(nodes) -> "the chat is open, but the message is not in its box"
                    else -> "no chat with a message box showed (the number may not use ${opened.label}, or a prompt is in the way)"
                }
                return result(
                    ActionOutcome.Unconfirmed,
                    "Opened ${opened.label} for $who; $state after ${WAIT_MS / 1000} s, so nothing was sent yet. " +
                        "Call read_screen, then finish (type the text, tap Send) or say what is in the way.",
                    sensitive,
                )
            }
        }
        val before = SendButton.shownInChat(nodes, text)
        var pressed = UiController.clickPicked(svc, { SendButton.pick(it, screen) })
            ?: return result(
                ActionOutcome.Unconfirmed,
                "The Send button in ${opened.label} went away before it could be tapped. Call read_screen.",
                sensitive,
            )
        var seen = readBack(svc, text, before)
        if (seen.first == ActionOutcome.Failed && pressed.second == "click") {
            // Nothing happened: the other way, a touch on the button (some apps ignore the click action), and only
            // while the message is still in the box.
            val again = { n: List<VisibleNode> -> if (SendButton.composerHolds(n, text)) SendButton.pick(n, screen) else null }
            UiController.clickPicked(svc, again, touch = true)?.let {
                pressed = it
                seen = readBack(svc, text, before)
            }
        }
        val button = (pressed.first.description ?: pressed.first.text)?.takeIf { it.isNotBlank() && it.length <= 30 }?.let { "\"$it\"" } ?: "Send"
        val sent = "\"${clip(text)}\" to $who in ${opened.label}"
        return when (seen.first) {
            ActionOutcome.Confirmed -> result(
                ActionOutcome.Confirmed,
                "Sent $sent: tapped $button, the message left the message box and shows in the chat.",
                sensitive,
            )
            ActionOutcome.Failed -> result(
                ActionOutcome.Failed,
                "Tapped $button for $sent, but the message is still in the message box and not in the chat. Call " +
                    "read_screen to see what is in the way, then tap Send.",
                sensitive,
            )
            ActionOutcome.Unconfirmed -> result(
                ActionOutcome.Unconfirmed,
                "Tapped $button for $sent, but " +
                    (if (seen.second) "the message is still in the box" else "the message was not seen in the chat") +
                    ". Call read_screen to check; do not send it again unless it shows unsent.",
                sensitive,
            )
        }
    }

    /** Reads the chat until the message is seen sent or [CHECK_MS] pass: the outcome, and whether it is still in the box. */
    private suspend fun readBack(svc: AtomAccessibilityService, text: String, before: Int): Pair<ActionOutcome, Boolean> {
        val start = now()
        var last: Pair<ActionOutcome, Boolean>
        do {
            delay(POLL_MS)
            val nodes = UiController.visibleNodes(svc)
            val still = SendButton.composerHolds(nodes, text)
            last = SendButton.outcome(still, before, SendButton.shownInChat(nodes, text)) to still
            if (last.first == ActionOutcome.Confirmed) return last
        } while (now() - start < CHECK_MS)
        return last
    }

    /** The lowest text field on screen: a chat's message box (a "To" field sits above it). */
    private fun lowestField(nodes: List<VisibleNode>): Int? =
        nodes.indices.filter { nodes[it].editable && nodes[it].enabled }.maxByOrNull { nodes[it].box.bottom }

    private fun result(outcome: ActionOutcome, what: String, sensitive: Boolean): ToolResult {
        val word = when (outcome) {
            ActionOutcome.Confirmed -> "done"
            ActionOutcome.Unconfirmed -> "submitted, unconfirmed"
            ActionOutcome.Failed -> "failed"
        }
        return ToolResult("Outcome: $word. $what", isError = outcome == ActionOutcome.Failed, sensitive = sensitive, outcome = outcome)
    }

    /** Phone numbers of contacts the provider's name filter matches (display name and nicknames). */
    private fun contactNumbers(name: String): List<ContactMatch.Candidate> {
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(name))
        val columns = arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Phone.NUMBER)
        return app.contentResolver.query(uri, columns, null, null, null)?.use { c ->
            val out = ArrayList<ContactMatch.Candidate>()
            while (c.moveToNext() && out.size < MAX_ROWS) out += ContactMatch.Candidate(c.getString(0).orEmpty(), c.getString(1).orEmpty())
            out
        }.orEmpty()
    }

    /** The SIM's or network's country, for numbers saved without a country code. */
    private fun countryIso(): String? {
        val tm = app.getSystemService(TelephonyManager::class.java)
        return listOf(
            runCatching { tm?.networkCountryIso }.getOrNull(),
            runCatching { tm?.simCountryIso }.getOrNull(),
            Locale.getDefault().country,
        ).firstOrNull { !it.isNullOrBlank() }?.uppercase(Locale.ROOT)
    }

    private fun clip(s: String): String = if (s.length <= 60) s else s.take(59) + "…"

    private fun now(): Long = System.nanoTime() / 1_000_000

    private companion object {
        /** How long the chat may take to open with a Send button. */
        const val WAIT_MS = 8_000L

        /** After this, a chat whose box is still empty gets the text typed. */
        const val TYPE_AFTER_MS = 2_500L

        /** How long after the tap the message may take to leave the box and show in the chat. */
        const val CHECK_MS = 8_000L
        const val POLL_MS = 400L
        const val MAX_ROWS = 50
    }

    /** The same one-time prompt the contact tools raise (same key, so it is asked once). */
    private fun contactsAsk() = PermissionAsk(
        "contacts", "Contacts", "Atom looks up the people you name, only when you ask.", listOf(Manifest.permission.READ_CONTACTS),
    )
}
