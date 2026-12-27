package atom.device.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import atom.core.tool.optBoolean
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.device.Accessibility
import atom.device.AtomAccessibilityService
import atom.device.messaging.CallScreen
import atom.device.messaging.ContactMatch
import atom.device.messaging.MessageLinks
import atom.device.messaging.MessageLinks.App
import atom.device.messaging.PhoneNumbers
import atom.device.messaging.SendButton
import atom.device.messaging.SendFile
import atom.device.messaging.WhatsAppCall
import atom.device.screen.UiController
import atom.device.screen.VisibleNode
import atom.ui.permission.PermissionAsk
import atom.ui.permission.PermissionAsks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * send_message and phone_call: a text, or a call, to a contact or number in one step. phone_call starts the call
 * (or, without the call permission, opens the dial pad with the number and taps Call) and waits for the call screen.
 *
 * send_message: a text to a contact or number in one step. The recipient is found in the contacts, the app (SMS,
 * WhatsApp, Telegram) is opened on the chat with the text typed through its own link, and the app's Send button is
 * tapped through the accessibility service, then the chat is read again to see the message leave the box. Only a
 * recipient that fits more than one number stops to ask.
 */
internal class MessageTools(context: Context) {
    private val app = context.applicationContext

    fun all(): List<Tool> = listOf(UiTools.ScreenTool(sendMessage()), UiTools.ScreenTool(sendFile()), UiTools.ScreenTool(phoneCall()))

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
        val recipient = when (val found = recipient(to, country, "sent", "send_message")) {
            is Found.Error -> return@SimpleTool found.result
            is Found.Person -> found.pick
        }
        val who = recipient.name?.let { "$it (${recipient.number})" } ?: recipient.number
        val opened = open(which, recipient.number, text, country)
        if (opened.error != null) return@SimpleTool ToolResult.error(opened.error)
        val where = opened.label
        if (Accessibility.service == null) {
            return@SimpleTool result(
                ActionOutcome.Unconfirmed,
                "Opened $where on the chat with $who with the message typed; ATOM's accessibility service is off, so " +
                    "Send could not be tapped. Ask the user to tap Send.",
                viaContacts,
            )
        }
        UiController.tool { svc -> tapSend(svc, opened, who, text, viaContacts) }
    }

    private fun sendFile() = SimpleTool(
        name = "send_file",
        description = "Send a photo, video or file the user asked to send to a contact or number, in one step: opens " +
            "WhatsApp or the SMS app on that chat with the file attached (and a caption, if any), taps Send and checks it " +
            "went. Find the file first with files_search (the newest photo: kind photos, limit 1; a screenshot: kind screenshots).",
        risk = Risk.Act,
        parameters = schema {
            string("to", "Contact name as the user said it, or a phone number.", required = true)
            string("path", "The file's path, from files_search or another tool.", required = true)
            string("app", "whatsapp (default when installed) or sms. Use the app the user named.", enum = listOf("whatsapp", "sms"))
            string("caption", "Text to send with the file, if the user gave any.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val to = args.string("to").trim()
        val file = java.io.File(args.string("path").trim())
        val caption = args.optString("caption")?.trim().orEmpty()
        if (to.isEmpty()) return@SimpleTool ToolResult.error("Give to: who gets the file.")
        val whatsAppPkg = App.WhatsApp.packages.firstOrNull { installed(it) }
        val which = when (val named = args.optString("app")?.takeIf { it.isNotBlank() }) {
            null -> if (whatsAppPkg != null) App.WhatsApp else App.Sms
            else -> MessageLinks.app(named)?.takeIf { it != App.Telegram }
                ?: return@SimpleTool ToolResult.error("app must be whatsapp or sms. For another app, open it and use the screen tools.")
        }
        withContext(Dispatchers.IO) { SendFile.problem(file) }?.let { return@SimpleTool ToolResult.error("$it Nothing was sent.") }
        val country = countryIso()
        val viaContacts = !PhoneNumbers.looksLikeNumber(to)
        val recipient = when (val found = recipient(to, country, "sent", "send_file")) {
            is Found.Error -> return@SimpleTool found.result
            is Found.Person -> found.pick
        }
        val who = recipient.name?.let { "$it (${recipient.number})" } ?: recipient.number
        val mime = SendFile.mime(file.name)
        val what = SendFile.kind(mime) + " " + file.name
        val uri = try {
            withContext(Dispatchers.IO) { SendFile.share(app, file) }
        } catch (e: Exception) {
            return@SimpleTool ToolResult.error("ATOM could not prepare ${file.name} to send: ${e.message}. Nothing was sent.")
        }
        val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.clipData = android.content.ClipData.newUri(app.contentResolver, file.name, uri)
        val pkg = when (which) {
            App.WhatsApp -> {
                val p = whatsAppPkg ?: return@SimpleTool ToolResult.error("WhatsApp is not installed, so nothing was sent. If the user did not ask for WhatsApp by name, send it by SMS now (app sms); if they did, tell them it is not installed.")
                // WhatsApp opens the chat of this id straight away, with the file ready to send.
                intent.putExtra("jid", SendFile.jid(PhoneNumbers.whatsAppDigits(recipient.number, country)))
                if (caption.isNotEmpty()) intent.putExtra(Intent.EXTRA_TEXT, caption)
                p
            }
            else -> {
                intent.putExtra("address", PhoneNumbers.clean(recipient.number))
                if (caption.isNotEmpty()) intent.putExtra(MessageLinks.SMS_BODY, caption)
                Telephony.Sms.getDefaultSmsPackage(app)?.takeIf { app.packageManager.resolveActivity(Intent(intent).setPackage(it), 0) != null }
                    ?: return@SimpleTool ToolResult.error("The SMS app on this phone does not take files from other apps, so nothing was sent. Offer WhatsApp instead.")
            }
        }
        intent.setPackage(pkg)
        // The intent's grant ends with the activity that took it; Google Messages reads the file later, from another
        // part of the app, and crashed without access. A grant to the app itself lasts until the copy is deleted.
        runCatching { app.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val label = runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull() ?: which.label
        try {
            withContext(Dispatchers.Main) { (Accessibility.service ?: app).startActivity(intent) }
        } catch (e: ActivityNotFoundException) {
            return@SimpleTool ToolResult.error("$label would not take ${file.name}, so nothing was sent.")
        } catch (e: Exception) {
            return@SimpleTool ToolResult.error("Android would not open $label: ${e.message}. Nothing was sent.")
        }
        if (Accessibility.service == null) {
            return@SimpleTool result(
                ActionOutcome.Unconfirmed,
                "Opened $label for $who with $what attached; ATOM's accessibility service is off, so Send could not be tapped. Ask the user to tap Send.",
                viaContacts,
            )
        }
        UiController.tool { svc -> tapSendFile(svc, pkg, label, who, what, viaContacts) }
    }

    /** Waits for the app's Send button with the file attached, taps it and waits for the preview to close. */
    private suspend fun tapSendFile(svc: AtomAccessibilityService, pkg: String, label: String, who: String, what: String, sensitive: Boolean): ToolResult {
        val screen = UiController.screenBox(svc)
        val start = now()
        while (true) {
            delay(POLL_MS)
            val fg = UiController.foreground(svc)
            if (fg == pkg && SendButton.pick(UiController.visibleNodes(svc), screen) != null) break
            if (now() - start > FILE_WAIT_MS) {
                return result(
                    ActionOutcome.Unconfirmed,
                    "Opened $label for $who with $what, but no Send button showed after ${FILE_WAIT_MS / 1000} s " +
                        (if (fg != pkg) "($label is not in front; foreground: $fg)" else "(it may be asking which chat)") +
                        ", so nothing was sent yet. Call read_screen, then pick the chat or tap Send.",
                    sensitive,
                )
            }
        }
        var pressed = UiController.clickPicked(svc, { SendButton.pick(it, screen) })
            ?: return result(ActionOutcome.Unconfirmed, "The Send button in $label went away before it could be tapped. Call read_screen.", sensitive)
        var gone = sendClosed(svc, pkg, screen)
        if (!gone && pressed.second == "click") {
            // Nothing happened: a touch on the button instead (some apps ignore the click action).
            UiController.clickPicked(svc, { SendButton.pick(it, screen) }, touch = true)?.let {
                pressed = it
                gone = sendClosed(svc, pkg, screen)
            }
        }
        val button = (pressed.first.description ?: pressed.first.text)?.takeIf { it.isNotBlank() && it.length <= 30 }?.let { "\"$it\"" } ?: "Send"
        return if (gone) {
            result(ActionOutcome.Confirmed, "Sent $what to $who in $label: tapped $button and the preview closed.", sensitive)
        } else {
            result(
                ActionOutcome.Unconfirmed,
                "Tapped $button for $what to $who in $label, but the Send button is still showing. Call read_screen to " +
                    "check; do not send it again unless it shows unsent.",
                sensitive,
            )
        }
    }

    /** True once the Send button is gone (or the app left the front) within [CHECK_MS]: the file went out. */
    private suspend fun sendClosed(svc: AtomAccessibilityService, pkg: String, screen: atom.device.screen.Box): Boolean {
        val start = now()
        while (now() - start < CHECK_MS) {
            delay(POLL_MS)
            if (UiController.foreground(svc) != pkg || SendButton.pick(UiController.visibleNodes(svc), screen) == null) return true
        }
        return false
    }

    private fun phoneCall() = SimpleTool(
        name = "phone_call",
        description = "Call a contact or number the user asked to call, in one step: finds the contact (or takes a " +
            "number), starts the call and checks the call screen came up. Phone calls by default; WhatsApp voice or " +
            "video calls with app whatsapp. Use it instead of tapping through the phone app or WhatsApp.",
        risk = Risk.Act,
        parameters = schema {
            string("to", "Contact name as the user said it, or a phone number.", required = true)
            string("app", "phone (default) or whatsapp. Use whatsapp when the user says WhatsApp, or for a video call.", enum = listOf("phone", "whatsapp"))
            boolean("video", "true for a video call (WhatsApp). Default false.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val to = args.string("to").trim()
        if (to.isEmpty()) return@SimpleTool ToolResult.error("Give to: who to call.")
        val video = args.optBoolean("video") == true
        val whatsApp = when (args.optString("app")?.lowercase()?.filter { it.isLetter() }) {
            null, "" -> video
            "phone", "dialer", "sim", "mobile", "cellular" -> false
            "whatsapp", "wa", "whatsappbusiness" -> true
            else -> return@SimpleTool ToolResult.error("app must be phone or whatsapp. For another app, open it and use the screen tools.")
        }
        if (video && !whatsApp) return@SimpleTool ToolResult.error("Video calls go through WhatsApp: call phone_call again with app whatsapp.")
        val viaContacts = !PhoneNumbers.looksLikeNumber(to)
        val country = countryIso()
        val recipient = when (val found = recipient(to, country, "called", "phone_call")) {
            is Found.Error -> return@SimpleTool found.result
            is Found.Person -> found.pick
        }
        val who = recipient.name?.let { "$it (${recipient.number})" } ?: recipient.number
        if (whatsApp) return@SimpleTool whatsAppCall(who, PhoneNumbers.whatsAppDigits(recipient.number, country), video, viaContacts)
        val tel = Uri.fromParts("tel", recipient.number, null)
        val direct = app.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val intent = Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, tel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val telecom = app.getSystemService(TelecomManager::class.java)
        if (!direct) {
            // The default phone app's dial pad, so a second app that takes dial links does not ask which one first.
            telecom?.defaultDialerPackage
                ?.takeIf { app.packageManager.resolveActivity(Intent(intent).setPackage(it), 0) != null }
                ?.let(intent::setPackage)
        }
        try {
            if (!(direct && placeCall(telecom, tel))) {
                withContext(Dispatchers.Main) { (Accessibility.service ?: app).startActivity(intent) }
            }
        } catch (e: ActivityNotFoundException) {
            return@SimpleTool ToolResult.error("No phone app on this device can make calls, so $who was not called.")
        } catch (e: Exception) {
            return@SimpleTool ToolResult.error("Android would not start the call to $who: ${e.message}")
        }
        if (!direct) {
            // Next time the call can start straight away: the one-time prompt, shown when the user is back in Atom.
            PermissionAsks.request(app, callAsk())
        }
        if (Accessibility.service == null) {
            return@SimpleTool result(
                ActionOutcome.Unconfirmed,
                if (direct) {
                    "Started a call to $who; ATOM's accessibility service is off, so the call screen could not be checked."
                } else {
                    "Opened the phone app with $who's number; ATOM's accessibility service is off, so Call could not be " +
                        "tapped. Ask the user to tap Call."
                },
                viaContacts,
            )
        }
        UiController.tool { svc -> followCall(svc, who, direct, viaContacts) }
    }

    /**
     * Starts the call through Android's call service, the way the default phone app does. A call link (ACTION_CALL)
     * instead asks "Complete action using" whenever a second app takes call links, such as another dialer, and the
     * call then waits on that question. False when the service is missing or refuses, so the caller falls back to
     * the link. Only called with CALL_PHONE granted.
     */
    @SuppressLint("MissingPermission")
    private fun placeCall(telecom: TelecomManager?, tel: Uri): Boolean {
        if (telecom == null) return false
        return try {
            telecom.placeCall(tel, Bundle())
            true
        } catch (e: SecurityException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        } catch (e: UnsupportedOperationException) {
            false
        }
    }

    /**
     * A WhatsApp call to [digits]: through the contact's WhatsApp call row when WhatsApp synced it, else through the
     * chat, whose call button is tapped; then the call screen is awaited.
     */
    private suspend fun whatsAppCall(who: String, digits: String, video: Boolean, sensitive: Boolean): ToolResult {
        val kind = if (video) "video call" else "WhatsApp call"
        val pkg = App.WhatsApp.packages.firstOrNull { installed(it) }
            ?: return ToolResult.error("WhatsApp is not installed, so $who was not called. Offer a phone call instead.")
        val row = if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            runCatching { withContext(Dispatchers.IO) { whatsAppRow(digits, WhatsAppCall.mimes(video, business = pkg != App.WhatsApp.packages.first())) } }.getOrNull()
        } else {
            null
        }
        val intent = if (row != null) {
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.withAppendedPath(ContactsContract.Data.CONTENT_URI, row.first.toString()), row.second)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(WhatsAppCall.chatLink(digits)))
        }.setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            withContext(Dispatchers.Main) { (Accessibility.service ?: app).startActivity(intent) }
        } catch (e: ActivityNotFoundException) {
            return ToolResult.error("WhatsApp would not open for $who, so nothing was called.")
        } catch (e: Exception) {
            return ToolResult.error("Android would not open WhatsApp: ${e.message}. Nothing was called.")
        }
        if (Accessibility.service == null) {
            return result(
                ActionOutcome.Unconfirmed,
                (if (row != null) "Started a WhatsApp $kind to $who" else "Opened the WhatsApp chat with $who") +
                    "; ATOM's accessibility service is off, so the call could not be checked. Ask the user to look.",
                sensitive,
            )
        }
        return UiController.tool { svc -> followWhatsApp(svc, pkg, who, kind, video, sensitive) }
    }

    /** Taps WhatsApp's call button (the chat's, then the "Start call?" question's) until the call screen shows. */
    private suspend fun followWhatsApp(svc: AtomAccessibilityService, pkg: String, who: String, kind: String, video: Boolean, sensitive: Boolean): ToolResult {
        val start = now()
        var taps = 0
        var lastTap = 0L
        while (now() - start < WHATSAPP_WAIT_MS) {
            delay(POLL_MS)
            val nodes = UiController.visibleNodes(svc)
            if (CallScreen.inCall(nodes)) {
                return result(
                    ActionOutcome.Confirmed,
                    "Calling $who on WhatsApp ($kind): the call screen is showing. Tell the user it is ringing; do not call again.",
                    sensitive,
                )
            }
            if (taps < MAX_WHATSAPP_TAPS && now() - lastTap > TAP_GAP_MS && UiController.foreground(svc) == pkg &&
                UiController.clickPicked(svc, { WhatsAppCall.button(it, video, again = taps > 0) }) != null
            ) {
                taps++
                lastTap = now()
            }
        }
        return result(
            ActionOutcome.Unconfirmed,
            "Opened WhatsApp for a $kind to $who, but the call screen was not seen" +
                (if (taps == 0) " and no call button was found" else "") +
                ". Call read_screen to check; if the chat is open, tap its ${if (video) "Video call" else "Voice call"} button. " +
                "Do not call again unless no call started.",
            sensitive,
        )
    }

    /** The contact data row (its id and MIME type) that starts a WhatsApp call of [mime] to [digits], or null. */
    private fun whatsAppRow(digits: String, mime: String): Pair<Long, String>? {
        val columns = arrayOf(ContactsContract.Data._ID, ContactsContract.Data.DATA1)
        return app.contentResolver.query(
            ContactsContract.Data.CONTENT_URI, columns, "${ContactsContract.Data.MIMETYPE} = ?", arrayOf(mime), null,
        )?.use { c ->
            while (c.moveToNext()) if (WhatsAppCall.sameNumber(c.getString(1), digits)) return@use c.getLong(0) to mime
            null
        }
    }

    /** After the call was started (or the dial pad opened with the number): taps Call when needed and waits for the call screen. */
    private suspend fun followCall(svc: AtomAccessibilityService, who: String, direct: Boolean, sensitive: Boolean): ToolResult {
        val screen = UiController.screenBox(svc)
        val start = now()
        var tapped = direct
        var simAsked = false
        while (now() - start < CALL_WAIT_MS) {
            delay(POLL_MS)
            val nodes = UiController.visibleNodes(svc)
            if (CallScreen.inCall(nodes)) {
                return result(
                    ActionOutcome.Confirmed,
                    "Calling $who: the call screen is showing. Tell the user the call is ringing; do not call again.",
                    sensitive,
                )
            }
            if (CallScreen.asksForSim(nodes)) {
                simAsked = true
                continue
            }
            // Only in the phone app, never on Atom's own screen while the dial pad is still opening.
            if (!tapped && UiController.foreground(svc).let { it != app.packageName && it != "unknown" } &&
                UiController.clickPicked(svc, { CallScreen.callButton(it, screen) }) != null
            ) {
                tapped = true
            }
        }
        val state = when {
            simAsked -> "the phone is asking which SIM to call with. Call read_screen and tap the SIM the user uses (ask if unsure)"
            !tapped -> "the dial pad opened with the number but no Call button was found. Call read_screen and tap Call"
            else -> "the call screen was not seen yet. Call read_screen to check; do not call again unless no call started"
        }
        return result(
            ActionOutcome.Unconfirmed,
            (if (direct) "Started a call to $who, but " else "Opened the phone app with $who's number, but ") + state + ".",
            sensitive,
        )
    }

    private sealed interface Found {
        class Person(val pick: ContactMatch.Pick.One) : Found
        class Error(val result: ToolResult) : Found
    }

    /** The one number [to] names (a number, or a contact); or the result that stops: nobody or several fit. */
    private suspend fun recipient(to: String, country: String?, done: String, tool: String): Found {
        val pick = if (!PhoneNumbers.looksLikeNumber(to)) {
            if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return Found.Error(ToolResult.error(PermissionAsks.toolMessage(app, contactsAsk(), "Finding $to in the contacts")))
            }
            val candidates = try {
                withContext(Dispatchers.IO) { contactNumbers(to) }
            } catch (e: SecurityException) {
                return Found.Error(ToolResult.error("Android refused access to the contacts: ${e.message}. Check ATOM's Permissions page."))
            }
            ContactMatch.pick(to, candidates, country)
        } else {
            ContactMatch.pick(to, emptyList(), country)
        }
        return when (pick) {
            ContactMatch.Pick.None -> Found.Error(
                ToolResult.error(
                    "No contact matches \"$to\", so nothing was $done. Ask the user for the number or the name as saved in their contacts.",
                ),
            )
            is ContactMatch.Pick.Many -> Found.Error(
                ToolResult.sensitive(
                    "Nothing was $done: \"$to\" fits more than one number:\n" +
                        pick.options.joinToString("\n") { "- ${it.name}: ${it.number}" } +
                        "\nAsk the user which one, then call $tool again with that number as to.",
                ),
            )
            is ContactMatch.Pick.One -> Found.Person(pick)
        }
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
                ?: return Opened(null, which.label, "${which.label} is not installed, so nothing was sent. If the user did not ask for ${which.label} by name, send it by SMS now (app sms); if they did, tell them it is not installed.")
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
        /**
         * How long the chat may take to open with a Send button. On a slow phone Messages took longer than 8 s to come
         * to the front and to show its message box (phone test zo, runs 51801627098 and 51821533135); the wait ends as
         * soon as Send shows, so a quick phone does not wait longer.
         */
        const val WAIT_MS = 15_000L

        /** After this, a chat whose box is still empty gets the text typed. */
        const val TYPE_AFTER_MS = 2_500L

        /** How long after the tap the message may take to leave the box and show in the chat. */
        const val CHECK_MS = 8_000L
        const val POLL_MS = 400L

        /**
         * How long the call screen may take to show after the call starts (or Call is tapped). A slow phone took
         * longer than 8 s (phone test zq, run 51183227397: the call was on, the screen came after the wait); the wait
         * ends as soon as the screen shows, so a quick phone does not wait longer.
         */
        const val CALL_WAIT_MS = 15_000L

        /**
         * How long the Send button may take to show with a file attached. Messages draws it only once the photo is
         * loaded, which took longer than 8 s on a slow phone (phone test zr, run 51227214324); the wait ends as soon as
         * Send shows, so a quick phone does not wait longer.
         */
        const val FILE_WAIT_MS = 15_000L

        /** WhatsApp may open the chat first, then ask "Start call?": more time and at most two taps, a second apart. */
        const val WHATSAPP_WAIT_MS = 12_000L
        const val MAX_WHATSAPP_TAPS = 2
        const val TAP_GAP_MS = 1_200L
        const val MAX_ROWS = 50
    }

    /** Lets phone_call start calls itself; until then it opens the dial pad and taps Call. */
    private fun callAsk() = PermissionAsk(
        "phone_calls", "Phone calls", "ATOM starts the calls you ask for, without opening the dial pad first.",
        listOf(Manifest.permission.CALL_PHONE),
    )

    /** The same one-time prompt the contact tools raise (same key, so it is asked once). */
    private fun contactsAsk() = PermissionAsk(
        "contacts", "Contacts", "ATOM looks up the people you name, only when you ask.", listOf(Manifest.permission.READ_CONTACTS),
    )
}
