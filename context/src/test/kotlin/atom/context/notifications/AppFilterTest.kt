package atom.context.notifications

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppFilterTest {
    @Test
    fun blankOrMissingMeansAllApps() {
        assertTrue(isAllAppsFilter(null))
        assertTrue(isAllAppsFilter(""))
        assertTrue(isAllAppsFilter("   "))
    }

    @Test
    fun placeholdersMeanAllApps() {
        // The on-device model fills the optional "app" field with these when it means "all".
        for (p in listOf("unknown", "Unknown", "  ANY  ", "all", "none", "current", "all apps", "everything", "null", "n/a")) {
            assertTrue(isAllAppsFilter(p), "expected \"$p\" to mean all apps")
        }
    }

    @Test
    fun realAppNamesAreKeptAsFilters() {
        for (name in listOf("Gmail", "com.whatsapp", "Messages", "Telegram")) {
            assertFalse(isAllAppsFilter(name), "expected \"$name\" to be treated as an app filter")
        }
    }
}
