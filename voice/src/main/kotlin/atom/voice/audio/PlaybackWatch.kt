package atom.voice.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Whether another app plays sound out of the phone's own speaker now (a video, music, a game): the microphone then
 * hears it as well as the user, and speech in it can sound like "Hey ATOM". Sound in headphones does not count.
 * Checked at most once a second, and only while the speech gate is open, so it costs nothing while it is quiet.
 */
internal class PlaybackWatch(context: Context) {
    private companion object {
        const val CHECK_MS = 1_000L

        /** Outputs the microphone does not hear. */
        val PRIVATE = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            26, // TYPE_BLE_HEADSET (Android 12)
        )
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private var checkedAt = Long.MIN_VALUE / 2
    private var loud = false

    /** True while another app plays sound out loud; [nowMs] is elapsedRealtime. */
    fun loud(nowMs: Long): Boolean {
        if (nowMs - checkedAt < CHECK_MS) return loud
        checkedAt = nowMs
        val a = audio ?: return false.also { loud = it }
        loud = runCatching {
            a.isMusicActive && a.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in PRIVATE }
        }.getOrDefault(false)
        return loud
    }
}
