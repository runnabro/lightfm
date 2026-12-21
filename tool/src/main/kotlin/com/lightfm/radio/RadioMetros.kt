package com.lightfm.radio

/** City centers used to turn a transmitter lat/lon into a human location label. */
internal data class RadioMetro(
    val countryCode: String,
    val label: String,
    val lat: Double,
    val lon: Double,
    val state: String? = null,
)

private const val METRO_RADIUS_KM = 80.0

private val RADIO_METROS = listOf(
    RadioMetro("US", "Atlanta, GA", 33.7490, -84.3880, "Georgia"),
    RadioMetro("US", "Austin, TX", 30.2672, -97.7431, "Texas"),
    RadioMetro("GB", "Birmingham, England, United Kingdom", 52.4862, -1.8904, "England"),
    RadioMetro("US", "Boston, MA", 42.3601, -71.0589, "Massachusetts"),
    RadioMetro("US", "Chicago, IL", 41.8781, -87.6298, "Illinois"),
    RadioMetro("IE", "Cork, Munster, Ireland", 51.8985, -8.4756, "Munster"),
    RadioMetro("US", "Dallas, TX", 32.7767, -96.7970, "Texas"),
    RadioMetro("US", "Denver, CO", 39.7392, -104.9903, "Colorado"),
    RadioMetro("US", "Detroit, MI", 42.3314, -83.0458, "Michigan"),
    RadioMetro("IE", "Dublin, Leinster, Ireland", 53.3498, -6.2603, "Leinster"),
    RadioMetro("GB", "Edinburgh, Scotland, United Kingdom", 55.9533, -3.1883, "Scotland"),
    RadioMetro("GB", "Glasgow, Scotland, United Kingdom", 55.8642, -4.2518, "Scotland"),
    RadioMetro("US", "Houston, TX", 29.7604, -95.3698, "Texas"),
    RadioMetro("GB", "London, England, United Kingdom", 51.5074, -0.1278, "England"),
    RadioMetro("US", "Los Angeles, CA", 34.0522, -118.2437, "California"),
    RadioMetro("GB", "Manchester, England, United Kingdom", 53.4808, -2.2426, "England"),
    RadioMetro("US", "Miami, FL", 25.7617, -80.1918, "Florida"),
    RadioMetro("US", "Minneapolis, MN", 44.9778, -93.2650, "Minnesota"),
    RadioMetro("US", "Nashville, TN", 36.1627, -86.7816, "Tennessee"),
    RadioMetro("US", "New York, NY", 40.7128, -74.0060, "New York"),
    RadioMetro("US", "Philadelphia, PA", 39.9526, -75.1652, "Pennsylvania"),
    RadioMetro("US", "Phoenix, AZ", 33.4484, -112.0740, "Arizona"),
    RadioMetro("US", "Portland, OR", 45.5152, -122.6784, "Oregon"),
    RadioMetro("US", "San Diego, CA", 32.7157, -117.1611, "California"),
    RadioMetro("US", "San Francisco, CA", 37.7749, -122.4194, "California"),
    RadioMetro("US", "Seattle, WA", 47.6062, -122.3321, "Washington"),
    RadioMetro("US", "Washington, DC", 38.9072, -77.0369, "District of Columbia"),
)

fun nearestMetro(lat: Double, lon: Double, maxKm: Double = METRO_RADIUS_KM): StationQuery? {
    var best: RadioMetro? = null
    var bestKm = Double.POSITIVE_INFINITY
    for (metro in RADIO_METROS) {
        val d = haversineKm(lat, lon, metro.lat, metro.lon)
        if (d < bestKm) {
            bestKm = d
            best = metro
        }
    }
    val metro = best ?: return null
    if (bestKm > maxKm) return null
    return StationQuery(
        countryCode = metro.countryCode,
        label = metro.label,
        lat = metro.lat,
        lon = metro.lon,
        state = metro.state,
    )
}
