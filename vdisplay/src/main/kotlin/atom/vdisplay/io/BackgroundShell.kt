package atom.vdisplay.io

import android.content.Context
import atom.device.ShizukuState
import atom.device.Shells
import atom.device.root.RootAccess
import atom.vdisplay.system.SystemPrefs

/**
 * The privileged shell the hidden display works through: root, or Shizuku without root. Both run `am start
 * --display`, `input -d` and the [atom.vdisplay.display.RootHelper] calls; Shizuku runs them as the shell user, which
 * holds the permissions they need (launching on any display, injecting input, the IME policy, moving tasks).
 *
 * Root counts with the setting at its default (on). Shizuku counts only once the user has switched the setting on
 * themselves: the hidden screen through Shizuku is new, and phones differ, so it is never turned on for them silently.
 */
object BackgroundShell {
    /** Whether Shizuku may serve the hidden display: the user switched it on themselves. */
    fun shizukuAllowed(context: Context): Boolean = SystemPrefs.get(context).backgroundChosen

    /** Root granted, or Shizuku ready and allowed, from what is known now: never prompts or waits. */
    fun availableNow(context: Context): Boolean =
        RootAccess.granted || (shizukuAllowed(context) && Shells.shizukuReadyNow())

    /**
     * Root granted, or Shizuku ready and allowed, checking each once: an earlier root grant, then Shizuku (no
     * prompt), then root (the root manager may ask).
     */
    suspend fun ensure(context: Context): Boolean =
        RootAccess.granted ||
            (shizukuAllowed(context) && Shells.shizukuState() == ShizukuState.Ready) ||
            RootAccess.ensure(context)
}
