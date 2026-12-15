package atom.context

import atom.context.sources.Otp
import atom.core.tool.OneTimeCodes
import atom.core.tool.ToolArgumentException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A one-time code read from a text or notification reaches the model only as a stand-in, and is typed as digits. */
class HiddenCodeTest {
    private var now = 1_000_000L

    @BeforeTest
    fun start() {
        OneTimeCodes.clear()
        OneTimeCodes.clock = { now }
    }

    @AfterTest
    fun end() {
        OneTimeCodes.clear()
        OneTimeCodes.clock = System::currentTimeMillis
    }

    @Test
    fun aTextShowsTheStandInNotTheDigits() {
        val shown = Otp.mask("Your verification code is 482913. Do not share it.")
        assertFalse(shown.contains("482913"))
        assertTrue(shown.contains("{code:1}"))
        assertEquals("482913", OneTimeCodes.fill("{code:1}"))
    }

    @Test
    fun aCodeWrittenWithADashIsHiddenToo() {
        val shown = Otp.mask("Use code 123-456 to sign in")
        assertEquals("Use code {code:1} to sign in", shown)
        assertEquals("123456", OneTimeCodes.fill("{code:1}"))
    }

    @Test
    fun aNotificationWithTheWordInTheTitleAndDigitsInTheText() {
        val (title, body) = Otp.maskAll("Verification code", "839201")
        assertEquals("Verification code", title)
        assertEquals("{code:1}", body)
    }

    @Test
    fun aMessageWithoutACodeIsUnchanged() {
        val text = "Running late, see you at 7"
        assertEquals(text, Otp.mask(text))
        assertEquals(text, OneTimeCodes.fill(text))
    }

    @Test
    fun theSameCodeSeenTwiceKeepsOneStandIn() {
        assertEquals("{code:1}", OneTimeCodes.hold("482913"))
        assertEquals("{code:1}", OneTimeCodes.hold("482913"))
        assertEquals("{code:2}", OneTimeCodes.hold("771100"))
    }

    @Test
    fun anOldCodeIsNeverTyped() {
        OneTimeCodes.hold("482913")
        now += OneTimeCodes.KEEP_MS + 1
        assertFailsWith<ToolArgumentException> { OneTimeCodes.fill("{code:1}") }
    }

    @Test
    fun anUnknownStandInIsRefused() {
        assertFailsWith<ToolArgumentException> { OneTimeCodes.fill("{code:9}") }
    }

    @Test
    fun theFieldReadBackShowsTheStandIn() {
        OneTimeCodes.hold("482913")
        assertEquals("Code field: {code:1}", OneTimeCodes.hide("Code field: 482913"))
        // A longer number that only contains the digits is left alone.
        assertEquals("Call +91 9848291355", OneTimeCodes.hide("Call +91 9848291355"))
    }

    @Test
    fun theDaySummaryNamesACodeWithoutItsDigits() {
        val (title, body) = Otp.redactAll("Bank", "Your OTP is 482913")
        assertEquals("Bank", title)
        assertEquals("Your OTP is ${Otp.REDACTED}", body)
    }
}
