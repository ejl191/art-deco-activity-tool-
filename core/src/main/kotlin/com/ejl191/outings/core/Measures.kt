package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** How to write distances, temperatures and times. */
@Serializable
data class Measures(val miles: Boolean = true, val fahrenheit: Boolean = true, val twentyFour: Boolean = false) {
    fun distance(km: Double): String {
        val d = if (miles) km / 1.609344 else km
        val unit = if (miles) "mi" else "km"
        return if (d < 0.1) "under 0.1 $unit" else if (d < 9.95) String.format(Locale.US, "%.1f %s", d, unit) else "${d.roundToInt()} $unit"
    }

    fun temperature(c: Double): String = "${(if (fahrenheit) c * 9 / 5 + 32 else c).roundToInt()}°"
    fun clock(minute: Int): String = Planner.clock(minute, twentyFour)

    fun weather(w: DayWeather): String = "High ${temperature(w.high)}, low ${temperature(w.low)}" + (w.rain?.takeIf { it >= 10 }?.let { ", $it% chance of ${if (w.high < 3) "snow" else "rain"}" } ?: ", dry")

    /** What to say about a place's hours on [date], such as "Open until 5:00 PM". */
    fun opening(s: Spot, date: LocalDate, now: LocalDateTime?): String {
        val minute = now?.takeIf { it.toLocalDate() == date }?.let { it.hour * 60 + it.minute }
        val open = when (val o = Opening.of(s, date)) {
            Opening.Unknown -> return "Hours not listed"
            Opening.Closed -> return if (minute != null) "Closed today" else "Closed"
            is Opening.Open -> o.spans
        }
        if (open.any { it.from <= 0 && it.to >= Hours.DAY }) return "Open all day"
        if (minute == null) return open.joinToString(", ") { "${clock(it.from)} to ${clock(it.to)}" }
        open.firstOrNull { minute >= it.from && minute < it.to }?.let { return "Open until ${clock(it.to)}" }
        return open.firstOrNull { it.from > minute }?.let { "Opens at ${clock(it.from)}" } ?: "Closed for the day"
    }

    companion object {
        fun forCountry(country: String) = Measures(country in setOf("US", "GB", "LR", "MM"), country in setOf("US", "LR", "BS", "BZ", "KY", "PW"))
        private val short = DateTimeFormatter.ofPattern("MMM d", Locale.US)

        /** "Dec 28" or "Dec 28 to Jan 2". */
        fun dates(from: LocalDate, to: LocalDate): String = if (from == to) from.format(short) else "${from.format(short)} to ${if (from.month == to.month) to.dayOfMonth else to.format(short)}"
    }
}
