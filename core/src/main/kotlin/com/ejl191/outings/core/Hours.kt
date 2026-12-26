package com.ejl191.outings.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.TemporalAdjusters
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Open from [from] until [to], in minutes after midnight. [to] passes 1440 when a place closes after midnight. */
data class Span(val from: Int, val to: Int)

/**
 * Opening hours in OpenStreetMap's notation, such as "Mo-Fr 09:00-17:00; Sa 10:00-14:00; PH off".
 * [parse] gives null for anything it does not fully understand, because half-read hours mislead.
 */
class Hours private constructor(private val rules: List<Rule>) {
    private class Rule(
        val dates: List<(LocalDate) -> Boolean>, val days: List<(LocalDate) -> Boolean>,
        val times: List<Time>, val closed: Boolean, val adds: Boolean,
    ) {
        fun covers(d: LocalDate) = (dates.isEmpty() || dates.any { it(d) }) && (days.isEmpty() || days.any { it(d) })
    }

    private class Edge(val minute: Int, val event: String? = null) {
        fun on(sun: Span): Int = when (event) { null -> minute; "sunrise", "dawn" -> sun.from + minute; else -> sun.to + minute }
    }

    private class Time(val from: Edge, val to: Edge)

    /** When the place is open on [date]. Empty means closed all day. */
    fun on(date: LocalDate, at: Point? = null): List<Span> {
        var open = emptyList<Span>()
        for (r in rules) {
            if (!r.covers(date)) continue
            val spans = if (r.closed) emptyList() else {
                val sun = if (at != null && r.times.any { it.from.event != null || it.to.event != null }) Sun.day(at, date) else Span(6 * 60, 20 * 60)
                r.times.map { t -> val a = t.from.on(sun); val b = t.to.on(sun); Span(a, if (b <= a) b + DAY else b) }
            }
            // A later rule replaces an earlier one for the days it names. After a comma it adds to it instead.
            open = if (r.adds) open + spans else spans
        }
        return open.sortedBy { it.from }
    }

    companion object {
        const val DAY = 1440
        private val DAYS = listOf("mo", "tu", "we", "th", "fr", "sa", "su")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        /** "apr-oct", "dec 24-28" or "apr 01-sep 30", but not the "09" of a time that follows. */
        private val SEASON = run {
            val month = MONTHS.joinToString("|", "(?:", ")") + """(?: ?\d{1,2}(?!\d|:\d))?"""
            val range = """$month(?:-(?:$month|\d{1,2}(?!\d|:\d)))?"""
            Regex("^$range(?:,$range)*:?(?= |$)")
        }

        /** Minutes after midnight for "9:30" or "24:00". */
        fun clock(s: String): Int? {
            val m = Regex("""(\d{1,2}):(\d{2})(?::\d{2})?""").matchEntire(s.trim()) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            return (h * 60 + min).takeIf { h <= 48 && min < 60 }
        }

        fun parse(text: String?): Hours? {
            // Comments such as "by appointment" change what the hours mean, so they are not ignored.
            if (text.isNullOrBlank() || '"' in text || "||" in text) return null
            val rules = mutableListOf<Rule>()
            for (part in text.split(';')) {
                if (part.isBlank()) continue
                rules += split(part.trim()).mapIndexed { i, s -> rule(s, i > 0) ?: return null }
            }
            return Hours(rules).takeIf { rules.isNotEmpty() }
        }

        /** Parts a comma-joined line into rules: a comma after a time begins a new rule when days or months follow. */
        private fun split(s: String): List<String> = s.split(Regex("""(?<=\d{2}:\d{2}|\+|off|closed)\s*,\s*(?=[A-Za-z]{2,3}[\s\-,\[])(?!sun|dusk|dawn)"""))

        private fun rule(source: String, adds: Boolean): Rule? {
            var rest = source.trim().lowercase().replace('–', '-').replace(Regex("""\s*-\s*"""), "-").replace(Regex("""\s*,\s*"""), ",").replace(Regex("""\s+"""), " ")
            if (rest == "24/7" || rest == "open") return Rule(emptyList(), emptyList(), listOf(Time(Edge(0), Edge(DAY))), false, adds)
            val dates = mutableListOf<(LocalDate) -> Boolean>()
            val days = mutableListOf<(LocalDate) -> Boolean>()
            var holidaysOnly = false
            var times = listOf<Time>()
            var closed = false
            // Months come first, then weekdays, then times.
            SEASON.find(rest)?.let { m ->
                for (piece in m.value.trimEnd(':').split(',')) dates += month(piece.trim()) ?: return null
                rest = rest.substring(m.range.last + 1).trim()
            }
            Regex("""^((?:mo|tu|we|th|fr|sa|su|ph|sh)(?![a-z])(?:[\-,](?:mo|tu|we|th|fr|sa|su|ph|sh)(?![a-z])|\[[\d,\-]+\])*):?(?= |$|\d)""").find(rest)?.let { m ->
                // A comma inside [1,3] belongs to the day it follows.
                val named = m.groupValues[1].split(Regex(""",(?![^\[]*\])""")).filterNot { it == "ph" || it == "sh" }
                holidaysOnly = named.isEmpty()
                for (piece in named) days += weekday(piece) ?: return null
                rest = rest.substring(m.range.last + 1).trim()
            }
            when {
                rest == "off" || rest == "closed" -> closed = true
                rest == "24/7" || rest == "open" || rest == "" -> times = listOf(Time(Edge(0), Edge(DAY)))
                else -> times = rest.split(',').map { time(it.trim()) ?: return null }
            }
            // Nothing here knows which days are holidays, so a rule only about them is skipped.
            if (holidaysOnly) days += { _ -> false }
            return Rule(dates, days, times, closed, adds)
        }

        private fun time(s: String): Time? {
            val open = s.endsWith("+")
            val sides = s.removeSuffix("+").split(Regex("""-(?![^(]*\))"""))
            val from = edge(sides[0]) ?: return null
            // "18:00+" has no stated end. Three hours is a cautious guess.
            if (sides.size == 1) return if (open) Time(from, Edge(from.minute + 180, from.event)) else null
            if (sides.size != 2) return null
            return Time(from, edge(sides[1]) ?: return null)
        }

        private fun edge(s: String): Edge? {
            clock(s)?.let { return Edge(it) }
            if (s in setOf("sunrise", "sunset", "dawn", "dusk")) return Edge(0, s)
            val m = Regex("""\((sunrise|sunset|dawn|dusk)([+-])(\d{2}:\d{2})\)""").matchEntire(s) ?: return null
            val by = clock(m.groupValues[3]) ?: return null
            return Edge(if (m.groupValues[2] == "+") by else -by, m.groupValues[1])
        }

        private fun weekday(s: String): ((LocalDate) -> Boolean)? {
            Regex("""([a-z]{2})\[([\d,\-]+)\]""").matchEntire(s)?.let { m ->
                val day = DAYS.indexOf(m.groupValues[1]).takeIf { it >= 0 } ?: return null
                val turns = m.groupValues[2].split(',').flatMap { t ->
                    t.toIntOrNull()?.let(::listOf) ?: t.split('-').mapNotNull(String::toIntOrNull).takeIf { it.size == 2 }?.let { (it[0]..it[1]).toList() } ?: return null
                }
                return { d ->
                    d.dayOfWeek.value - 1 == day && turns.any { n ->
                        d == if (n > 0) d.with(TemporalAdjusters.dayOfWeekInMonth(n, DayOfWeek.of(day + 1))) else d.with(TemporalAdjusters.lastInMonth(DayOfWeek.of(day + 1)))
                    }
                }
            }
            val ends = s.split('-').map { DAYS.indexOf(it) }
            if (ends.any { it < 0 } || ends.size > 2) return null
            val (a, b) = ends.first() to ends.last()
            return { d -> val x = d.dayOfWeek.value - 1; if (a <= b) x in a..b else x >= a || x <= b }
        }

        private fun month(s: String): ((LocalDate) -> Boolean)? {
            val ends = s.split('-').map { it.trim() }
            if (ends.size > 2) return null
            fun read(t: String, fallback: Int?): Pair<Int, Int?>? {
                val words = t.split(' ').filter { it.isNotEmpty() }
                val m = MONTHS.indexOf(words.firstOrNull() ?: return null) + 1
                if (m == 0) return words.singleOrNull()?.toIntOrNull()?.let { d -> fallback?.let { it to d } } // "Apr 1-15"
                if (words.size > 2) return null
                return m to words.getOrNull(1)?.let { it.toIntOrNull()?.takeIf { d -> d in 1..31 } ?: return null }
            }
            val from = read(ends[0], null) ?: return null
            val to = if (ends.size == 1) from else read(ends[1], from.first) ?: return null
            val a = from.first * 100 + (from.second ?: 1)
            val b = to.first * 100 + (to.second ?: 31)
            return { d -> val x = d.monthValue * 100 + d.dayOfMonth; if (a <= b) x in a..b else x >= a || x <= b }
        }

        /** Turns a travel guide's "M-F 9AM-5PM" or "daily 10:00-18:00" into OpenStreetMap's notation, when it can. */
        fun fromGuide(text: String?): String? {
            if (text.isNullOrBlank()) return null
            var s = text.trim().trimEnd('.').replace('–', '-').replace(Regex("""(?i)\bdaily\b:?|\bevery day\b:?"""), "").replace(Regex("""(?i)\bnoon\b"""), "12:00").replace(Regex("""(?i)\bmidnight\b"""), "24:00")
            s = s.replace(Regex("""(?i)(\d{1,2})(?:[:.](\d{2}))?\s*([ap])\.?m\.?""")) { m ->
                val h = m.groupValues[1].toInt() % 12 + if (m.groupValues[3].lowercase() == "p") 12 else 0
                "%02d:%s".format(h, m.groupValues[2].ifEmpty { "00" })
            }
            val names = linkedMapOf(
                "Monday" to "Mo", "Tuesday" to "Tu", "Wednesday" to "We", "Thursday" to "Th", "Friday" to "Fr", "Saturday" to "Sa", "Sunday" to "Su",
                "Mon" to "Mo", "Tue" to "Tu", "Tues" to "Tu", "Wed" to "We", "Thu" to "Th", "Thur" to "Th", "Fri" to "Fr", "Sat" to "Sa", "Sun" to "Su",
                "M" to "Mo", "W" to "We", "F" to "Fr",
            )
            for ((long, short) in names) s = s.replace(Regex("""\b$long\b"""), short)
            s = s.replace(Regex("""(?<=\d{2}:\d{2}),?\s+(?=(?:Mo|Tu|We|Th|Fr|Sa|Su)\b)"""), "; ").trim(' ', ',', ';')
            return s.takeIf { parse(it) != null && Regex("""\d{2}:\d{2}""").containsMatchIn(it) }
        }
    }
}

/** Sunrise and sunset by local solar time, which is close enough for deciding when a park is light. */
object Sun {
    /** Clock time is taken as solar time plus the usual half hour or so that time zones run ahead. */
    fun day(at: Point, date: LocalDate): Span {
        val n = date.dayOfYear
        val tilt = -23.44 * cos(2 * PI / 365 * (n + 10)) * PI / 180
        val x = (sin(-0.833 * PI / 180) - sin(at.latitude * PI / 180) * sin(tilt)) / (cos(at.latitude * PI / 180) * cos(tilt))
        if (x >= 1) return Span(11 * 60, 13 * 60) // Polar night. A little twilight around noon.
        if (x <= -1) return Span(0, Hours.DAY)
        val half = (acos(x) * 180 / PI * 4).roundToInt()
        val summer = date.month in Month.APRIL..Month.OCTOBER && at.latitude > 30
        val noon = 12 * 60 + 10 + if (summer) 60 else 0
        return Span((noon - half).coerceAtLeast(0), (noon + half).coerceAtMost(Hours.DAY))
    }
}
