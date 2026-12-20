package atom.device.tools

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.device.Accessibility
import atom.device.apps.AppResolver
import atom.device.control.ControlError
import atom.device.messaging.EmailAddresses
import atom.device.messaging.PhoneNumbers
import atom.device.messaging.SendFile
import atom.device.screen.UiController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * One-step tools that open the right app already filled in through a plain Android intent, then check the screen
 * that opened: a new contact (add_contact), an email draft (compose_email) and sharing text or a file to a named app
 * (share_to_app). The new contact is saved here (the user asked for it); for the others the user's app does the
 * final step (Send); the result tells the model what is left.
 */
internal class DirectTools(context: Context) {
    private val app = context.applicationContext

    private companion object {
        const val POLL_MS = 400L
        const val FORM_WAIT_MS = 10_000L
        const val SAVE_CHECK_MS = 4_000L
    }

    fun all(): List<Tool> = listOf(UiTools.ScreenTool(addContact()), UiTools.ScreenTool(composeEmail()), UiTools.ScreenTool(shareToApp()))

    private fun addContact() = SimpleTool(
        name = "add_contact",
        description = "Add a new contact in one step: opens the contacts app's new-contact form filled in with the name " +
            "and any phone, email, company and note, taps Save itself and checks the contact was saved. Use it for " +
            "\"add Priya to my contacts\", \"save this number as Sam\"; no need to open the Contacts app first.",
        risk = Risk.Act,
        parameters = schema {
            string("name", "The contact's name as the user said it.", required = true)
            string("phone", "Phone number, if given.")
            string("email", "Email address, if given.")
            string("company", "Company, if given.")
            string("note", "A note to keep with the contact, if given.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val name = args.string("name").trim()
        if (name.isEmpty()) return@SimpleTool ToolResult.error("Give name: who to add.")
        val phone = args.optString("phone")?.trim().orEmpty()
        val email = args.optString("email")?.trim().orEmpty()
        val company = args.optString("company")?.trim().orEmpty()
        val note = args.optString("note")?.trim().orEmpty()
        if (phone.isNotEmpty() && !PhoneNumbers.looksLikeNumber(phone)) return@SimpleTool ToolResult.error("phone \"$phone\" is not a phone number.")
        if (email.isNotEmpty() && !EmailAddresses.isAddress(email)) return@SimpleTool ToolResult.error("email \"$email\" is not an email address.")
        val intent = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (phone.isNotEmpty()) intent.putExtra(ContactsContract.Intents.Insert.PHONE, phone)
        if (email.isNotEmpty()) intent.putExtra(ContactsContract.Intents.Insert.EMAIL, email)
        if (company.isNotEmpty()) intent.putExtra(ContactsContract.Intents.Insert.COMPANY, company)
        if (note.isNotEmpty()) intent.putExtra(ContactsContract.Intents.Insert.NOTES, note)
        // With two contacts apps and no default, Android would ask which one; the phone's own contacts app is used.
        if (packageFor(intent) == null) contactsApp(intent)?.let { intent.setPackage(it) }
        val pkg = packageFor(intent)
        start(intent, "the contacts app")?.let { return@SimpleTool it }
        val filled = listOfNotNull(phone.ifEmpty { null }, email.ifEmpty { null }, company.ifEmpty { null }).joinToString(", ")
        val what = "Opened the new-contact form for \"$name\"" + (if (filled.isNotEmpty()) " ($filled)" else "")
        val svc = Accessibility.service
            ?: return@SimpleTool checked("$what. It is not saved yet: tap Save on that screen (read_screen first if needed)", pkg, "$what; it is not saved yet. Ask the user to tap Save.")
        saveContact(svc, pkg, name, what)
    }

    /**
     * The user asked for the contact, so the form is finished here as send_message finishes a message: waits for the
     * form, taps its Save button and checks the form closed. A small model sent to the Contacts app instead got lost in
     * its screens on the phone tests; with the form filled by the intent only Save is left.
     */
    private suspend fun saveContact(svc: atom.device.AtomAccessibilityService, pkg: String?, name: String, what: String): ToolResult {
        val inForm = { fg: String -> if (pkg != null) fg == pkg else fg != app.packageName && fg != "unknown" }
        val start = System.currentTimeMillis()
        var ready = false
        while (System.currentTimeMillis() - start < FORM_WAIT_MS) {
            delay(POLL_MS)
            if (!inForm(UiController.foreground(svc))) continue
            val nodes = UiController.visibleNodes(svc)
            if (ContactForm.stillOpen(nodes, name)) {
                ready = true
                break
            }
        }
        if (!ready) {
            return ToolResult(
                "Outcome: submitted, unconfirmed. $what, but the form with its Save button did not show within " +
                    "${FORM_WAIT_MS / 1000} s (a question from the contacts app may be in the way). Call read_screen, then tap Save.",
                outcome = ActionOutcome.Unconfirmed,
            )
        }
        val pressed = UiController.clickPicked(svc, ContactForm::saveButton)
            ?: return ToolResult("Outcome: submitted, unconfirmed. $what; its Save button went away before it could be tapped. Call read_screen.", outcome = ActionOutcome.Unconfirmed)
        var closed = false
        val tapped = System.currentTimeMillis()
        while (System.currentTimeMillis() - tapped < SAVE_CHECK_MS) {
            delay(POLL_MS)
            if (!ContactForm.stillOpen(UiController.visibleNodes(svc), name)) {
                closed = true
                break
            }
        }
        if (!closed && pressed.second == "click") {
            // The click action changed nothing: once more as a touch on the button.
            UiController.clickPicked(svc, ContactForm::saveButton, touch = true)
            delay(SAVE_CHECK_MS)
            closed = !ContactForm.stillOpen(UiController.visibleNodes(svc), name)
        }
        val button = (pressed.first.text ?: pressed.first.description)?.takeIf { it.isNotBlank() && it.length <= 20 } ?: "Save"
        return if (closed) {
            ToolResult("Outcome: done. Added \"$name\" to the contacts: $what, tapped \"$button\" and the form closed.", outcome = ActionOutcome.Confirmed)
        } else {
            ToolResult(
                "Outcome: submitted, unconfirmed. $what and tapped \"$button\", but the form is still open. Call read_screen " +
                    "to see what is in the way (a choice of account, a missing field), then tap Save.",
                outcome = ActionOutcome.Unconfirmed,
            )
        }
    }

    private fun composeEmail() = SimpleTool(
        name = "compose_email",
        description = "Write an email in one step: opens the email app on a new draft with the addresses, subject and " +
            "body filled in. to must be email addresses; for a person's name, find the address with contacts_search first. " +
            "Tap Send afterwards only if the user asked to send it.",
        risk = Risk.Act,
        parameters = schema {
            string("to", "One or more email addresses, comma separated.", required = true)
            string("subject", "The subject line.")
            string("body", "The email text.")
            string("cc", "Email addresses to copy in, comma separated.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val to = EmailAddresses.parse(args.string("to"))
        val cc = EmailAddresses.parse(args.optString("cc"))
        val names = to.notAddresses + cc.notAddresses
        if (names.isNotEmpty()) {
            return@SimpleTool ToolResult.error(
                names.joinToString { "\"$it\"" } + " is not an email address. Look the address up with contacts_search, " +
                    "then call compose_email with it. If the contact has no email, ask the user for it.",
            )
        }
        if (to.addresses.isEmpty()) return@SimpleTool ToolResult.error("Give to: one or more email addresses.")
        val subject = args.optString("subject")?.trim().orEmpty()
        val body = args.optString("body").orEmpty()
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
            .putExtra(Intent.EXTRA_EMAIL, to.addresses.toTypedArray())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (cc.addresses.isNotEmpty()) intent.putExtra(Intent.EXTRA_CC, cc.addresses.toTypedArray())
        if (subject.isNotEmpty()) intent.putExtra(Intent.EXTRA_SUBJECT, subject)
        if (body.isNotBlank()) intent.putExtra(Intent.EXTRA_TEXT, body)
        val pkg = packageFor(intent)
        start(intent, "the email app")?.let { return@SimpleTool it }
        val what = "Opened an email draft to ${to.addresses.joinToString()}" + (if (subject.isNotEmpty()) " about \"$subject\"" else "")
        checked(
            "$what. It is not sent: tap Send only if the user asked to send it. If the app asks which account or app to use, read_screen and pick",
            pkg,
            "$what; it is not sent.",
        )
    }

    private fun shareToApp() = SimpleTool(
        name = "share_to_app",
        description = "Share text or a file to an app the user named, in one step: opens that app's share screen with it " +
            "attached (Telegram, Gmail, Drive, Keep...). Pick the chat or finish on that screen. To text or send a file to " +
            "a contact on WhatsApp or SMS, use send_message or send_file instead.",
        risk = Risk.Act,
        parameters = schema {
            string("app", "The app's name as the user said it, or its package name.", required = true)
            string("text", "The text to share. Needed unless file is given; with a file it goes along as a caption.")
            string("file", "Path of a file to share, from files_search or another tool.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val query = args.string("app").trim()
        val text = args.optString("text")?.trim().orEmpty()
        val path = args.optString("file")?.trim().orEmpty()
        if (query.isEmpty()) return@SimpleTool ToolResult.error("Give app: which app to share to.")
        if (text.isEmpty() && path.isEmpty()) return@SimpleTool ToolResult.error("Give text or file: what to share.")
        val target = try {
            AppResolver.resolve(app, query)
        } catch (e: ControlError) {
            return@SimpleTool ToolResult.error(e.message ?: "No installed app matches \"$query\".")
        } catch (e: Exception) {
            return@SimpleTool ToolResult.error("ATOM could not find the app \"$query\": ${e.message}")
        }
        val intent = Intent(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val what: String
        if (path.isNotEmpty()) {
            val file = java.io.File(path)
            withContext(Dispatchers.IO) { SendFile.problem(file, tool = "share_to_app") }?.let { return@SimpleTool ToolResult.error("$it Nothing was shared.") }
            val uri = try {
                withContext(Dispatchers.IO) { SendFile.share(app, file) }
            } catch (e: Exception) {
                return@SimpleTool ToolResult.error("ATOM could not prepare ${file.name} to share: ${e.message}. Nothing was shared.")
            }
            val mime = SendFile.mime(file.name)
            intent.setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = ClipData.newUri(app.contentResolver, file.name, uri)
            if (text.isNotEmpty()) intent.putExtra(Intent.EXTRA_TEXT, text)
            // As in send_file: the app may read the file later, after the activity that took the intent has closed.
            runCatching { app.grantUriPermission(target.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            what = SendFile.kind(mime) + " " + file.name
        } else {
            intent.setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            what = "the text"
        }
        intent.setPackage(target.packageName)
        if (app.packageManager.queryIntentActivities(intent, 0).isEmpty()) {
            return@SimpleTool ToolResult.error(
                "${target.label} does not take shared ${if (path.isNotEmpty()) "files of this kind" else "text"}, so nothing was shared. " +
                    "Open ${target.label} with open_app and do it on its screen, or ask the user which other app to use.",
            )
        }
        start(intent, target.label)?.let { return@SimpleTool it }
        val opened = "Opened ${target.label}'s share screen with $what"
        checked(
            "$opened. Pick the chat or place to send it and tap Send or Save there (read_screen first)",
            target.packageName,
            "$opened; the user picks where it goes there.",
        )
    }

    /** The app that will open [intent], or null when Android will ask which one (or none can). */
    /** The app that takes [intent] when several do: the one that came with the phone, else the first. */
    private fun contactsApp(intent: Intent): String? = runCatching {
        val handlers = app.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo }.filter { it.packageName != app.packageName }
        (handlers.firstOrNull { (it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 } ?: handlers.firstOrNull())?.packageName
    }.getOrNull()

    private fun packageFor(intent: Intent): String? =
        intent.`package` ?: app.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName?.takeIf { it != "android" }

    /** Starts [intent]; an error naming [label] when it could not, null when it opened. */
    private suspend fun start(intent: Intent, label: String): ToolResult? = try {
        withContext(Dispatchers.Main) { (Accessibility.service ?: app).startActivity(intent) }
        null
    } catch (e: ActivityNotFoundException) {
        ToolResult.error(
            when (intent.action) {
                ContactsContract.Intents.Insert.ACTION -> "No contacts app on the phone takes a new contact. Ask the user to install one (Google Contacts works)."
                Intent.ACTION_SENDTO -> "No email app on the phone writes emails. Ask the user to install or set up one (Gmail works)."
                else -> "$label would not open its share screen, so nothing was shared."
            },
        )
    } catch (e: Exception) {
        ToolResult.error("Android would not open $label: ${e.message}")
    }

    /** The screen check after opening, as navigate does it; unconfirmed when the accessibility service is off. */
    private suspend fun checked(what: String, pkg: String?, unconfirmed: String): ToolResult {
        val svc = Accessibility.service
            ?: return ToolResult("Outcome: submitted, unconfirmed. $unconfirmed The screen could not be checked.", outcome = ActionOutcome.Unconfirmed)
        return UiController.outcome(svc, what, pkg)
    }
}
