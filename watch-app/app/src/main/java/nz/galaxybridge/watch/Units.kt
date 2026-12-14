package nz.galaxybridge.watch

import java.util.Locale

/**
 * Kilometres or miles, for display only. Everything is recorded and sent in metres; the
 * iPhone app sets the unit ([WatchSettings.UNITS]) and both devices convert the same way.
 * Mirrors DistanceUnit in WearLink.
 */
object Units {
    const val METRES_PER_MILE = 1609.344

    fun label(miles: Boolean) = if (miles) "mi" else "km"

    /** Metres per display unit. */
    fun unitMetres(miles: Boolean) = if (miles) METRES_PER_MILE else 1000.0

    fun distance(metres: Double, miles: Boolean): Double = metres / unitMetres(miles)

    /** "5.23 km" or "3.25 mi". */
    fun formatDistance(metres: Double, miles: Boolean, places: Int = 2): String =
        String.format(Locale.US, "%.${places}f %s", distance(metres.coerceAtLeast(0.0), miles), label(miles))

    /** Seconds per km or per mile, or null when there's no distance yet. */
    fun paceSeconds(activeSec: Double, metres: Double, miles: Boolean): Double? {
        if (activeSec <= 0 || metres < 10) return null
        return activeSec / distance(metres, miles)
    }

    /** "5:07 /km", or "--" when the pace isn't meaningful. */
    fun formatPace(activeSec: Double, metres: Double, miles: Boolean): String {
        val p = paceSeconds(activeSec, metres, miles) ?: return "-- /${label(miles)}"
        if (!p.isFinite() || p > 99 * 60) return "-- /${label(miles)}"
        val s = Math.round(p)
        return String.format(Locale.US, "%d:%02d /%s", s / 60, s % 60, label(miles))
    }

    fun miles(c: android.content.Context) = WatchSettings.miles(c)
}
