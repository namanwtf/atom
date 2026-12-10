package atom.device.caps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OemBackgroundTest {
    @Test
    fun eachPopularSkinHasItsBackgroundPage() {
        assertEquals("HyperOS", OemBackground.makerFor("Xiaomi", "Redmi")?.skin)
        assertEquals("HyperOS", OemBackground.makerFor("Xiaomi", "POCO")?.skin)
        assertEquals("ColorOS", OemBackground.makerFor("OPPO", "OPPO")?.skin)
        assertEquals("ColorOS", OemBackground.makerFor("OnePlus", "OnePlus")?.skin)
        assertEquals("ColorOS", OemBackground.makerFor("realme", "realme")?.skin)
        assertEquals("MagicOS", OemBackground.makerFor("HONOR", "HONOR")?.skin)
        assertEquals("EMUI / HarmonyOS", OemBackground.makerFor("HUAWEI", "HUAWEI")?.skin)
        assertEquals("OriginOS / Funtouch OS", OemBackground.makerFor("vivo", "iQOO")?.skin)
        assertEquals("HiOS / XOS / itel OS", OemBackground.makerFor("TECNO MOBILE LIMITED", "TECNO")?.skin)
        assertEquals("HiOS / XOS / itel OS", OemBackground.makerFor("INFINIX MOBILITY LIMITED", "Infinix")?.skin)
        assertEquals("One UI", OemBackground.makerFor("samsung", "samsung")?.skin)
    }

    @Test
    fun plainAndroidHasNone() {
        assertNull(OemBackground.makerFor("Google", "google"))
        assertTrue(OemBackground.pagesFor("Google", "google").isEmpty())
    }

    @Test
    fun magicOsTriesHonorsManagerFirst() {
        val first = OemBackground.pagesFor("HONOR", "HONOR").first()
        assertEquals("com.hihonor.systemmanager", first.pkg)
    }
}
