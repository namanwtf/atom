package atom.device.messaging

import java.net.URLEncoder

/**
 * The links that start directions to a place, as plain strings so they are unit-tested; the navigate tool turns them
 * into intents. Google Maps starts turn-by-turn straight away from its `google.navigation:` link (driving, walking,
 * two-wheeler, cycling); public transport has no such link, so it opens Maps' directions with transit chosen. Any
 * other maps app gets the standard `geo:` search for the place.
 */
internal object MapLinks {
    const val GOOGLE_MAPS = "com.google.android.apps.maps"

    enum class Mode(val id: String, val label: String, val navigation: String?, val travel: String) {
        Drive("drive", "driving", "d", "driving"),
        Walk("walk", "walking", "w", "walking"),
        Bike("bike", "cycling", "b", "bicycling"),
        TwoWheeler("two_wheeler", "by two-wheeler", "l", "two-wheeler"),
        Transit("transit", "by public transport", null, "transit"),
    }

    /** [name] as a [Mode], accepting common words ("car", "walking", "bus", "scooter"); driving when empty; null if unknown. */
    fun mode(name: String?): Mode? = when (name?.lowercase()?.filter { it.isLetter() }.orEmpty()) {
        "", "drive", "driving", "car", "d" -> Mode.Drive
        "walk", "walking", "foot", "onfoot", "w" -> Mode.Walk
        "bike", "bicycle", "bicycling", "cycle", "cycling", "b" -> Mode.Bike
        "twowheeler", "scooter", "motorbike", "motorcycle", "bikeride", "l" -> Mode.TwoWheeler
        "transit", "publictransport", "public", "bus", "train", "metro", "subway", "tram" -> Mode.Transit
        else -> null
    }

    /** Google Maps: turn-by-turn to [place] now, or for transit its directions with transit chosen. */
    fun googleMaps(place: String, mode: Mode): String =
        if (mode.navigation != null) {
            "google.navigation:q=" + encode(place) + "&mode=" + mode.navigation
        } else {
            "https://www.google.com/maps/dir/?api=1&destination=" + encode(place) + "&travelmode=" + mode.travel
        }

    /** Any maps app: [place] searched on the map (the user or the model taps Directions there). */
    fun geo(place: String): String = "geo:0,0?q=" + encode(place)

    private fun encode(s: String): String = URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20")
}
