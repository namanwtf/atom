package atom.desktop.live

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveWordsTest {
    @Test
    fun stopAndDoItAndGoodbyeAreHandledByLiveItself() {
        assertEquals(LiveIntent.Stop, LiveWords.intent("Stop!"))
        assertEquals(LiveIntent.Stop, LiveWords.intent("wait, wait"))
        assertEquals(LiveIntent.Stop, LiveWords.intent("  "))
        assertEquals(LiveIntent.JustDoIt, LiveWords.intent("Just do it."))
        assertEquals(LiveIntent.JustDoIt, LiveWords.intent("ok, do it"))
        assertEquals(LiveIntent.End, LiveWords.intent("Bye ATOM"))
        assertEquals(LiveIntent.End, LiveWords.intent("that's all"))
        // A longer sentence with the word in it is a request, not a command.
        assertEquals(LiveIntent.Request, LiveWords.intent("stop the music in Spotify"))
        assertEquals(LiveIntent.Request, LiveWords.intent("do it in Chrome instead"))
    }

    @Test
    fun showMeHowMeansGuide() {
        assertEquals(LiveMode.Guide, LiveWords.modeFor("Show me how to turn on dark mode"))
        assertEquals(LiveMode.Guide, LiveWords.modeFor("On my computer, how do I change the wallpaper?"))
        assertEquals(LiveMode.Guide, LiveWords.modeFor("can you guide me through sharing a folder"))
        assertEquals(LiveMode.Do, LiveWords.modeFor("Open Safari and go to apple.com"))
        assertEquals(LiveMode.Do, LiveWords.modeFor("please mute the computer"))
    }

    @Test
    fun captionsSayWhatAtomDoesInPlainWords() {
        fun cap(name: String, mac: Boolean = false, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
            Captions.forCall(name, buildJsonObject(block), mac)
        assertEquals("Opening Safari…", cap("computer_open_app") { put("name", "Safari") })
        assertEquals("Clicking “Send”…", cap("computer_click") { put("target", "Send") })
        assertEquals("Right-clicking “Desktop”…", cap("computer_click") { put("target", "Desktop"); put("right", true) })
        assertEquals("Opening “Report.pdf”…", cap("computer_click") { put("target", "Report.pdf"); put("double", true) })
        assertEquals("Clicking there…", cap("computer_click") { put("x", 10) })
        assertEquals("Typing the address…", cap("computer_type") { put("text", "apple.com") })
        assertEquals("Typing the address…", cap("computer_type") { put("text", "news"); put("target", "Address bar") })
        assertEquals("Typing the search…", cap("computer_type") { put("text", "cheap flights to Rome"); put("target", "Search box") })
        assertEquals("Typing “hello there”…", cap("computer_type") { put("text", "hello there") })
        assertEquals("Typing…", cap("computer_type") { put("text", "Dear team, the report for this week is attached below.") })
        assertEquals("Pressing ⌘T…", cap("computer_key", mac = true) { put("keys", "cmd+t") })
        assertEquals("Pressing Ctrl+Shift+T…", cap("computer_key") { put("keys", "ctrl+shift+t") })
        assertEquals("Pressing Enter…", cap("computer_key", mac = true) { put("keys", "enter") })
        assertEquals("Scrolling up…", cap("computer_scroll") { put("amount", -5) })
        assertEquals("Scrolling down…", cap("computer_scroll") { })
        assertEquals("Opening example.com…", cap("computer_open") { put("target", "https://www.example.com/a/b") })
        assertEquals("Waiting for it to load…", cap("computer_wait") { put("seconds", 2) })
        assertEquals("Showing you where to click…", cap("computer_point") { put("x", 1) })
    }

    @Test
    fun longLabelsAreCut() {
        val c = Captions.forCall("computer_click", buildJsonObject { put("target", "A very long button label that goes on and on forever") })
        assertTrue(c.length < 45, c)
        assertTrue(c.endsWith("…”…"), c)
    }

    @Test
    fun thePillSaysWhatItWaitsFor() {
        val on = LiveUi(on = true, listening = true, voice = VoiceKind.Realtime("openai"))
        assertEquals("Listening…", Captions.waiting(on))
        assertEquals("Muted. Type, or unmute to talk", Captions.waiting(on.copy(muted = true)))
        assertEquals("Type what you want ATOM to do", Captions.waiting(LiveUi(on = true, voice = VoiceKind.TypeOnly("x"))))
        assertEquals("Finding the next step…", Captions.waiting(on.copy(phase = LivePhase.Thinking, mode = LiveMode.Guide)))
        assertEquals("ATOM needs your OK", Captions.waiting(on.copy(question = LiveQuestion("Pay", ""))))
    }

    @Test
    fun theShortcutIsCommandShiftSpaceOnAMacAndCtrlAltSpaceElsewhere() {
        assertEquals("⌘⇧Space", Shortcut.label("Mac OS X"))
        assertEquals("Ctrl+Alt+Space", Shortcut.label("Windows 11"))
        assertEquals("Ctrl+Alt+Space", Shortcut.label("Linux"))
        val space = com.github.kwhat.jnativehook.keyboard.NativeKeyEvent.VC_SPACE
        val shift = com.github.kwhat.jnativehook.NativeInputEvent.SHIFT_L_MASK
        val meta = com.github.kwhat.jnativehook.NativeInputEvent.META_L_MASK
        val ctrl = com.github.kwhat.jnativehook.NativeInputEvent.CTRL_L_MASK
        val alt = com.github.kwhat.jnativehook.NativeInputEvent.ALT_L_MASK
        assertTrue(Shortcut.matches(space, meta or shift, mac = true))
        assertTrue(!Shortcut.matches(space, meta, mac = true))
        assertTrue(!Shortcut.matches(space, meta or shift or ctrl, mac = true))
        assertTrue(Shortcut.matches(space, ctrl or alt, mac = false))
        assertTrue(!Shortcut.matches(space, ctrl, mac = false))
        assertTrue(!Shortcut.matches(com.github.kwhat.jnativehook.keyboard.NativeKeyEvent.VC_A, ctrl or alt, mac = false))
    }
}
