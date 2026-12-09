package atom.device.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MapLinksTest {
    @Test
    fun googleMapsStartsNavigationForEachMode() {
        assertEquals("google.navigation:q=Heathrow%20Airport&mode=d", MapLinks.googleMaps("Heathrow Airport", MapLinks.Mode.Drive))
        assertEquals("google.navigation:q=home&mode=w", MapLinks.googleMaps(" home ", MapLinks.Mode.Walk))
        assertEquals("google.navigation:q=Caf%C3%A9%20%26%20Co&mode=l", MapLinks.googleMaps("Café & Co", MapLinks.Mode.TwoWheeler))
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=MG%20Road&travelmode=transit",
            MapLinks.googleMaps("MG Road", MapLinks.Mode.Transit),
        )
    }

    @Test
    fun otherMapsAppsSearchThePlace() {
        assertEquals("geo:0,0?q=10%20Downing%20St%2C%20London", MapLinks.geo("10 Downing St, London"))
    }

    @Test
    fun modesFromCommonWords() {
        assertEquals(MapLinks.Mode.Drive, MapLinks.mode(null))
        assertEquals(MapLinks.Mode.Drive, MapLinks.mode("Car"))
        assertEquals(MapLinks.Mode.Walk, MapLinks.mode("on foot"))
        assertEquals(MapLinks.Mode.Transit, MapLinks.mode("bus"))
        assertEquals(MapLinks.Mode.TwoWheeler, MapLinks.mode("two_wheeler"))
        assertNull(MapLinks.mode("teleport"))
    }
}
