package atom.voice.policy

import atom.voice.WakePolicy

/** Snapshot of everything that decides whether the microphone may be open. Pure data, no Android types. */
data class DeviceConditions(
    val screenOn: Boolean,
    val charging: Boolean,
    val powerSave: Boolean,
    /** PowerManager.THERMAL_STATUS_* value. */
    val thermalStatus: Int,
    /** 0..100, or -1 when unknown. */
    val batteryPercent: Int,
    val inCall: Boolean,
    /** Another app is really recording (not itself silenced), or the system silenced us in favour of another app. */
    val micBusy: Boolean,
    /** ATOM itself is listening already (Live, a voice chat, dictation): one open microphone is enough. */
    val ownVoice: Boolean = false,
    /** The user chose "Pause for 1 hour" in the listening notification, and the hour is not over. */
    val pausedByUser: Boolean = false,
)

sealed interface ListenDecision {
    data object Listen : ListenDecision
    data class Pause(val reason: String) : ListenDecision
}

object ListeningPolicy {
    /** PowerManager.THERMAL_STATUS_SEVERE. */
    const val THERMAL_STATUS_SEVERE = 3
    const val LOW_BATTERY_PERCENT = 20

    const val REASON_CALL = "Phone call in progress"
    const val REASON_MIC_BUSY = "Another app is using the microphone"
    const val REASON_POWER_SAVE = "Battery saver is on"
    const val REASON_THERMAL = "Phone is too warm"
    const val REASON_LOW_BATTERY = "Battery below 20%"
    const val REASON_SCREEN_OFF = "Screen is off"
    const val REASON_OWN_VOICE = "ATOM is already listening"
    const val REASON_USER_PAUSE = "For an hour, as you asked"

    /**
     * Ordered from most to least important reason so the user sees the one that matters. Battery saver and a low
     * battery pause it with the screen on too: an open microphone all day is not worth it on a phone that is
     * saving power. With the screen off it listens only while charging, or when the user chose to.
     */
    fun decide(c: DeviceConditions, policy: WakePolicy): ListenDecision = when {
        c.pausedByUser -> ListenDecision.Pause(REASON_USER_PAUSE)
        c.inCall -> ListenDecision.Pause(REASON_CALL)
        c.ownVoice -> ListenDecision.Pause(REASON_OWN_VOICE)
        c.micBusy -> ListenDecision.Pause(REASON_MIC_BUSY)
        c.thermalStatus >= THERMAL_STATUS_SEVERE -> ListenDecision.Pause(REASON_THERMAL)
        c.powerSave -> ListenDecision.Pause(REASON_POWER_SAVE)
        !c.charging && c.batteryPercent in 0 until LOW_BATTERY_PERCENT -> ListenDecision.Pause(REASON_LOW_BATTERY)
        c.screenOn -> ListenDecision.Listen
        c.charging && policy.listenWhileCharging -> ListenDecision.Listen
        policy.screenOffListening -> ListenDecision.Listen
        else -> ListenDecision.Pause(REASON_SCREEN_OFF)
    }
}
