package atom.desktop.live

import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem

/**
 * What the computer must allow before Live can see, use and hear it, checked when a session starts, in plain words
 * with a button to the right settings page. A Mac asks for three: Screen Recording (to see), Accessibility (to click
 * and type, and to read the controls) and the microphone. Windows asks only for the microphone. Linux with Wayland
 * does not let apps see the screen at all.
 */
object LivePermissions {
    fun check(os: String = System.getProperty("os.name").orEmpty(), wantMic: Boolean = true): List<LiveProblem> {
        val o = os.lowercase()
        return when {
            o.contains("mac") -> mac(wantMic)
            o.startsWith("windows") -> if (wantMic && !microphoneOpens()) listOf(WINDOWS_MIC) else emptyList()
            else -> linux()
        }
    }

    private fun mac(wantMic: Boolean): List<LiveProblem> = buildList {
        if (MacNative.screenAllowed() == false) add(MAC_SCREEN)
        if (MacNative.accessibilityAllowed() == false) add(MAC_ACCESS)
        if (wantMic) {
            when {
                !macMicDescribed() -> add(MAC_MIC_UPDATE)
                MacNative.microphoneStatus() == 2 || MacNative.microphoneStatus() == 1 -> add(MAC_MIC)
            }
        }
    }

    private fun linux(): List<LiveProblem> {
        val wayland = System.getenv("XDG_SESSION_TYPE").equals("wayland", ignoreCase = true) || System.getenv("WAYLAND_DISPLAY") != null
        return if (wayland) listOf(LINUX_WAYLAND) else emptyList()
    }

    /**
     * A Mac app may use the microphone only when its Info.plist says why; without that line the system stops the app.
     * True when ATOM runs from a package that has it, or not from a package at all (then the terminal's own entry
     * is used).
     */
    fun macMicDescribed(): Boolean {
        val launcher = System.getProperty("jpackage.app-path") ?: return true
        val plist = File(launcher).parentFile?.parentFile?.let { File(it, "Info.plist") } ?: return true
        return runCatching { plist.readText().contains("NSMicrophoneUsageDescription") }.getOrDefault(false)
    }

    private fun microphoneOpens(): Boolean = runCatching {
        val fmt = AudioFormat(16_000f, 16, 1, true, false)
        AudioSystem.getTargetDataLine(fmt).use { it.open(fmt) }
        true
    }.getOrDefault(false)

    /** Whether the microphone may be used now: no problem about it was found. */
    fun micOk(problems: List<LiveProblem>): Boolean = problems.none { it.pane == SettingsPane.Microphone || it.pane == SettingsPane.WindowsMicrophone || it === MAC_MIC_UPDATE }

    /** Opens the system settings page for [pane]. */
    fun open(pane: SettingsPane) {
        val url = when (pane) {
            SettingsPane.ScreenRecording -> "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture"
            SettingsPane.Accessibility -> "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"
            SettingsPane.Microphone -> "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone"
            SettingsPane.WindowsMicrophone -> "ms-settings:privacy-microphone"
        }
        if (pane == SettingsPane.ScreenRecording) MacNative.askForScreen()
        val argv = if (pane == SettingsPane.WindowsMicrophone) listOf("rundll32", "url.dll,FileProtocolHandler", url) else listOf("open", url)
        runCatching { ProcessBuilder(argv).start() }
    }

    val MAC_SCREEN = LiveProblem(
        "ATOM can't see your screen yet.",
        "Turn on ATOM in Privacy & Security › Screen Recording, then open ATOM again.",
        SettingsPane.ScreenRecording,
    )
    val MAC_ACCESS = LiveProblem(
        "ATOM can't click or type for you yet.",
        "Turn on ATOM in Privacy & Security › Accessibility.",
        SettingsPane.Accessibility,
    )
    val MAC_MIC = LiveProblem(
        "ATOM can't hear you.",
        "Turn on ATOM in Privacy & Security › Microphone. You can type meanwhile.",
        SettingsPane.Microphone,
    )
    val MAC_MIC_UPDATE = LiveProblem("This copy of ATOM can't use the microphone on a Mac.", "Get the newest ATOM for Mac to talk. You can type meanwhile.", null)
    val WINDOWS_MIC = LiveProblem(
        "ATOM can't hear you.",
        "Allow apps to use the microphone in Settings › Privacy › Microphone. You can type meanwhile.",
        SettingsPane.WindowsMicrophone,
    )
    val LINUX_WAYLAND = LiveProblem(
        "This Linux session doesn't let apps see or use the screen.",
        "Sign out and pick an X11 session (for example \"Ubuntu on Xorg\") on the sign-in screen.",
        null,
    )
}
