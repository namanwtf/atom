package atom.voice.ui

import android.content.Context
import androidx.compose.runtime.Composable
import atom.ui.feature.AtomFeature
import atom.ui.feature.FeatureEntry
import atom.ui.feature.FeatureNav
import atom.ui.feature.FeatureSection
import atom.ui.theme.AtomIcons
import atom.voice.R
import atom.voice.speech.Speech

/** Routes owned by the voice feature. */
object VoiceRoutes {
    const val SETTINGS = "voice/settings"
    const val LIVE = "voice/live"

    /** Opens Live and starts a session right away (the Quick Settings tile). */
    const val LIVE_START = "$LIVE?start=1"

    /** The old audio chat's address: audio chat is now Live, so it opens Live and starts talking. */
    const val OLD_AUDIO_CHAT = "voice/chat"
}

/**
 * Speech: recognition (on-device + cloud), spoken answers, read-aloud, Hey Atom settings and Live, the one voice
 * mode (talk hands-free; ATOM sees the screen and works the phone). Idle cost is zero: nothing listens or plays unless the user starts it (Hey Atom is its own opt-in
 * service with its own policy).
 */
object VoiceFeature : AtomFeature {
    override val id = "voice"

    override fun onAppCreate(context: Context) {
        Speech.init(context)
        // Creates "Assistant voice" and removes the old "Reading aloud" channel at start, not at first use.
        runCatching { atom.voice.notify.AssistantVoiceNotice.ensureChannel(context.applicationContext) }
    }

    override val entries: List<FeatureEntry> = listOf(
        FeatureEntry(FeatureSection.General, R.string.speech_title, R.string.speech_subtitle, AtomIcons.Mic, VoiceRoutes.SETTINGS),
        FeatureEntry(FeatureSection.General, R.string.live_title, R.string.live_subtitle, AtomIcons.Mic, VoiceRoutes.LIVE),
    )

    @Composable
    override fun Screen(route: String, nav: FeatureNav) {
        when {
            route == VoiceRoutes.SETTINGS -> SpeechSettingsScreen(nav)
            route.startsWith(VoiceRoutes.LIVE) -> LiveScreen(nav, autostart = route.contains("start=1"))
            route.startsWith(VoiceRoutes.OLD_AUDIO_CHAT) -> LiveScreen(nav, autostart = true)
            else -> SpeechSettingsScreen(nav)
        }
    }
}
