package atom.voice

import atom.voice.policy.DeviceConditions
import atom.voice.policy.ListenDecision
import atom.voice.policy.ListeningPolicy
import kotlin.test.Test
import kotlin.test.assertEquals

class ListeningPolicyTest {
    private val ok = DeviceConditions(
        screenOn = true, charging = false, powerSave = false, thermalStatus = 0,
        batteryPercent = 80, inCall = false, micBusy = false,
    )
    private val default = WakePolicy()

    private fun decide(c: DeviceConditions, p: WakePolicy = default) = ListeningPolicy.decide(c, p)
    private fun pause(reason: String) = ListenDecision.Pause(reason)

    @Test
    fun screenOnListens() = assertEquals(ListenDecision.Listen, decide(ok))

    @Test
    fun screenOffOnBatteryPausesByDefault() =
        assertEquals(pause(ListeningPolicy.REASON_SCREEN_OFF), decide(ok.copy(screenOn = false)))

    @Test
    fun screenOffWhileChargingListensOnlyWhenChosen() {
        // A phone charging overnight kept the microphone open all night: off unless the user switches it on.
        val c = ok.copy(screenOn = false, charging = true)
        assertEquals(pause(ListeningPolicy.REASON_SCREEN_OFF), decide(c))
        assertEquals(ListenDecision.Listen, decide(c, WakePolicy(listenWhileCharging = true)))
    }

    @Test
    fun theUsersPauseWinsOverEverything() {
        assertEquals(pause(ListeningPolicy.REASON_USER_PAUSE), decide(ok.copy(pausedByUser = true)))
        assertEquals(pause(ListeningPolicy.REASON_USER_PAUSE), decide(ok.copy(pausedByUser = true, charging = true), WakePolicy(screenOffListening = true)))
    }

    @Test
    fun screenOffListeningOptIn() =
        assertEquals(ListenDecision.Listen, decide(ok.copy(screenOn = false), WakePolicy(screenOffListening = true)))

    @Test
    fun batterySaverPausesEvenWithTheScreenOn() {
        assertEquals(pause(ListeningPolicy.REASON_POWER_SAVE), decide(ok.copy(powerSave = true)))
        assertEquals(pause(ListeningPolicy.REASON_POWER_SAVE), decide(ok.copy(screenOn = false, powerSave = true)))
        assertEquals(
            pause(ListeningPolicy.REASON_POWER_SAVE),
            decide(ok.copy(screenOn = false, powerSave = true, charging = true)),
        )
    }

    @Test
    fun thermalSevereOrWorsePauses() {
        assertEquals(ListenDecision.Listen, decide(ok.copy(thermalStatus = 2))) // MODERATE
        for (s in 3..6) assertEquals(pause(ListeningPolicy.REASON_THERMAL), decide(ok.copy(thermalStatus = s)))
    }

    @Test
    fun lowBatteryPausesOnBatteryWithTheScreenOnOrOff() {
        assertEquals(pause(ListeningPolicy.REASON_LOW_BATTERY), decide(ok.copy(batteryPercent = 5)))
        assertEquals(ListenDecision.Listen, decide(ok.copy(batteryPercent = 5, charging = true)))
        val off = ok.copy(screenOn = false)
        assertEquals(pause(ListeningPolicy.REASON_LOW_BATTERY), decide(off.copy(batteryPercent = 19), WakePolicy(screenOffListening = true)))
        assertEquals(ListenDecision.Listen, decide(off.copy(batteryPercent = 20), WakePolicy(screenOffListening = true)))
        assertEquals(ListenDecision.Listen, decide(off.copy(batteryPercent = 5, charging = true), WakePolicy(listenWhileCharging = true)))
        assertEquals(ListenDecision.Listen, decide(off.copy(batteryPercent = -1), WakePolicy(screenOffListening = true))) // unknown
    }

    @Test
    fun callAndBusyMicPause() {
        assertEquals(pause(ListeningPolicy.REASON_CALL), decide(ok.copy(inCall = true)))
        assertEquals(pause(ListeningPolicy.REASON_MIC_BUSY), decide(ok.copy(micBusy = true)))
    }

    @Test
    fun mostImportantReasonWins() {
        val everything = DeviceConditions(
            screenOn = false, charging = false, powerSave = true, thermalStatus = 4,
            batteryPercent = 3, inCall = true, micBusy = true,
        )
        assertEquals(pause(ListeningPolicy.REASON_CALL), decide(everything))
        assertEquals(pause(ListeningPolicy.REASON_MIC_BUSY), decide(everything.copy(inCall = false)))
        assertEquals(pause(ListeningPolicy.REASON_THERMAL), decide(everything.copy(inCall = false, micBusy = false)))
        assertEquals(
            pause(ListeningPolicy.REASON_POWER_SAVE),
            decide(everything.copy(inCall = false, micBusy = false, thermalStatus = 0)),
        )
        assertEquals(
            pause(ListeningPolicy.REASON_LOW_BATTERY),
            decide(everything.copy(inCall = false, micBusy = false, thermalStatus = 0, powerSave = false)),
        )
        assertEquals(
            ListenDecision.Listen,
            decide(everything.copy(inCall = false, micBusy = false, thermalStatus = 0, powerSave = false, batteryPercent = 50, screenOn = true)),
        )
    }

    @Test
    fun atomListeningAlreadyPausesTheWakeWord() {
        assertEquals(pause(ListeningPolicy.REASON_OWN_VOICE), decide(ok.copy(ownVoice = true)))
        assertEquals(pause(ListeningPolicy.REASON_CALL), decide(ok.copy(ownVoice = true, inCall = true)))
    }
}
