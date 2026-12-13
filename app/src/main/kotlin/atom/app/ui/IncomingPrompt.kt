package atom.app.ui

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Prompts ATOM itself hands to [MainActivity] (voice commands, the Today brief), each behind a one-time token kept in
 * memory. MainActivity is open to every app (launcher, assistant), so a prompt in an intent proves nothing about who
 * sent it; only a token this process issued does. A token is good once.
 */
object TrustedPrompts {
    private val pending = ConcurrentHashMap<String, String>()

    fun issue(prompt: String): String = UUID.randomUUID().toString().also { pending[it] = prompt }

    /** The prompt behind [token], once; null for an unknown or used token. */
    fun take(token: String?): String? = token?.let { pending.remove(it) }
}

/** What [MainActivity] does with a prompt that came with an intent. */
sealed interface PromptAction {
    /** Starts a run right away, as if the user had typed and sent [prompt]. */
    data class Run(val prompt: String) : PromptAction

    /** Puts [prompt] in a new chat's composer; the user reads it and presses send. [unlock] asks to unlock first. */
    data class Fill(val prompt: String, val unlock: Boolean) : PromptAction
}

object IncomingPrompt {
    /**
     * [outside] is a prompt any app may have sent; [trusted] one ATOM issued itself ([TrustedPrompts]). Only a trusted
     * prompt runs, and only with the phone unlocked; behind the lock screen it waits in the composer. A prompt from
     * outside never runs by itself: it only fills the composer.
     */
    fun decide(outside: String?, trusted: String?, locked: Boolean): PromptAction? {
        trusted?.takeIf { it.isNotBlank() }?.let { return if (locked) PromptAction.Fill(it, unlock = true) else PromptAction.Run(it) }
        outside?.takeIf { it.isNotBlank() }?.let { return PromptAction.Fill(it, unlock = false) }
        return null
    }
}
