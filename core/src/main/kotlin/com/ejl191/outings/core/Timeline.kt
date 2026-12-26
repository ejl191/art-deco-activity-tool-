package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.IOException
import java.io.Reader
import java.time.Instant
import java.time.OffsetDateTime

/** One stay somewhere. */
data class Visit(val at: Point, val start: Instant, val end: Instant, val placeId: String? = null, val name: String? = null)

/** Every stay at one place, added up. */
@Serializable
data class Been(
    val at: Point, val times: Int, val last: Long, val placeId: String? = null, val name: String? = null,
    /** True when it was far from home. What people do on trips says more about what they enjoy. */
    val away: Boolean = false,
    /** Set when it comes from the person's saved places or reviews, not from a visit. */
    val kept: Kept? = null,
) {
    /** The same place gets the same key each time a file is opened. */
    val key: String get() = kept?.let { "$SAVED${it.list ?: "review"} $name %.3f,%.3f".format(java.util.Locale.US, at.latitude, at.longitude) } ?: placeId ?: "%.3f,%.3f".format(java.util.Locale.US, at.latitude, at.longitude)

    companion object {
        /** What the keys of saved places begin with. */
        const val SAVED = "saved "
    }
}

/**
 * Reads the places visited from a Google Maps Timeline export. Handles the file Android makes now, the one iPhones make,
 * and the monthly files Google Takeout used to make. Home, work and short stops are left out.
 */
object Timeline {
    class Unreadable(message: String) : IOException(message)

    fun read(reader: Reader): List<Been> {
        val visits = mutableListOf<Visit>()
        val homes = mutableListOf<Point>()
        var known = false
        JsonParts.read(reader, setOf("semanticSegments", "timelineObjects", "userLocationProfile")) part@{ text ->
            known = known || "\"startTime" in text || "\"placeVisit\"" in text || "\"activitySegment\"" in text || "\"frequentPlaces\"" in text || "\"duration\"" in text
            if ("\"visit\"" !in text && "\"placeVisit\"" !in text && "\"frequentPlaces\"" !in text) return@part
            val e = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return@part
            e["frequentPlaces"].list().filter { it["label"].text() == "HOME" }.mapNotNullTo(homes) { point(it["placeLocation"]) }
            visit(e, homes)?.let(visits::add)
        }
        if (!known) throw Unreadable("This is not a Timeline export or a list of saved places.")
        return gather(visits, homes)
    }

    private fun visit(e: JsonElement, homes: MutableList<Point>): Visit? {
        val old = e["placeVisit"]
        val top = e["visit"]["topCandidate"]
        val place = if (old != null) old["location"] else top
        val at = (if (old != null) point(place) else point(top["placeLocation"])) ?: return null
        val type = place["semanticType"].text().orEmpty().uppercase().replace(' ', '_')
        if ("HOME" in type) homes += at
        if ("HOME" in type || "WORK" in type) return null
        val start = time(old?.get("duration")["startTimestamp"] ?: e["startTime"]) ?: return null
        val end = time(old?.get("duration")["endTimestamp"] ?: e["endTime"]) ?: return null
        // Anything shorter is a stop at a light or a doorstep, not a visit.
        if (end.epochSecond - start.epochSecond < 10 * 60) return null
        return Visit(at, start, end, (place["placeId"] ?: place["placeID"]).text()?.takeIf { it.isNotBlank() }, place["name"].text()?.takeIf { it.isNotBlank() })
    }

    /** Coordinates come as "41.88°, -87.62°", "geo:41.88,-87.62", or whole numbers in ten-millionths of a degree. */
    internal fun point(e: JsonElement?): Point? {
        val lat = e["latitudeE7"].num()
        val lon = e["longitudeE7"].num()
        if (lat != null && lon != null) return Point(lat / 1e7, lon / 1e7).takeIf(::valid)
        val s = e.text() ?: e["latLng"].text() ?: return null
        val n = Regex("""-?\d+(?:\.\d+)?""").findAll(s).map { it.value.toDouble() }.toList()
        return if (n.size < 2) null else Point(n[0], n[1]).takeIf(::valid)
    }

    private fun valid(p: Point) = p.latitude in -90.0..90.0 && p.longitude in -180.0..180.0
    private fun time(e: JsonElement?): Instant? = e.text()?.let { s -> runCatching { OffsetDateTime.parse(s).toInstant() }.getOrNull() }

    /** Closer than this to home, in kilometers, is left out entirely. */
    const val NEAR_HOME = 0.15
    /** Further than this from home, in kilometers, counts as a trip. */
    const val AWAY = 80.0

    /** The middle of whichever spot was called home most often. */
    fun home(points: List<Point>): Point? = points.groupBy { Point(Math.round(it.latitude * 200) / 200.0, Math.round(it.longitude * 200) / 200.0) }.values.maxByOrNull { it.size }
        ?.let { c -> Point(c.map { it.latitude }.average(), c.map { it.longitude }.average()) }

    /** Adds up stays at the same place: the same Google place, or within 60 meters where there is no place ID. */
    fun gather(visits: List<Visit>, homes: List<Point> = emptyList()): List<Been> {
        val home = home(homes)
        val byPlace = visits.filter { it.placeId != null }.groupBy { it.placeId!! }.values.toMutableList()
        val loose = mutableListOf<MutableList<Visit>>()
        for (v in visits.filter { it.placeId == null }.sortedBy { it.start }) {
            (loose.firstOrNull { it.first().at.to(v.at) < 0.06 } ?: mutableListOf<Visit>().also(loose::add)) += v
        }
        return (byPlace + loose).filter { stays -> home == null || home.to(stays.first().at) > NEAR_HOME }.map { stays ->
            val at = stays.first().at
            Been(
                at, stays.size, stays.maxOf { it.start.epochSecond }, stays.first().placeId, stays.firstNotNullOfOrNull { it.name },
                away = home != null && home.to(at) > AWAY,
            )
        }.sortedByDescending { it.last }
    }
}

/** A position fix from the phone. */
data class Fix(val at: Point, val time: Instant, val accuracy: Double)

/** Finds stays among position fixes taken every 15 minutes or so. */
object Stays {
    /** A stay is at least two fixes, 20 minutes or more, within about a city block. The last one may still be going on, so it is left out until a later fix is elsewhere. */
    fun find(fixes: List<Fix>): List<Visit> {
        val found = mutableListOf<Visit>()
        var run = mutableListOf<Fix>()
        fun close() {
            val time = if (run.size < 2) 0 else run.last().time.epochSecond - run.first().time.epochSecond
            if (time in 20 * 60..10 * 3600) {
                val best = run.sortedBy { it.accuracy }.take(3)
                found += Visit(Point(best.map { it.at.latitude }.average(), best.map { it.at.longitude }.average()), run.first().time, run.last().time)
            }
        }
        for (f in fixes.filter { it.accuracy <= 100 }.sortedBy { it.time }) {
            val gap = run.lastOrNull()?.let { f.time.epochSecond - it.time.epochSecond } ?: 0
            if (run.isNotEmpty() && (run.first().at.to(f.at) > 0.15 || gap > 2 * 3600)) { close(); run = mutableListOf() }
            run += f
        }
        return found
    }
}

/**
 * Walks a JSON file of any size without holding it in memory. Timeline files run to hundreds of megabytes, nearly all of it
 * raw signals nobody here needs.
 */
internal object JsonParts {
    /** Calls [each] with the text of every item in a top-level list, or in the lists and objects under the [wanted] names. */
    fun read(source: Reader, wanted: Set<String>, each: (String) -> Unit) {
        val r = Walker(source)
        when (r.skipSpace()) {
            '['.code -> r.items(each)
            '{'.code -> {
                r.next()
                while (true) {
                    when (r.skipSpace()) {
                        '"'.code -> {
                            val name = r.value().trim('"')
                            if (r.skipSpace() != ':'.code) throw Timeline.Unreadable("The file is damaged or incomplete.")
                            r.next()
                            val first = r.skipSpace()
                            if (name !in wanted) r.value(keep = false) else if (first == '['.code) r.items(each) else each(r.value())
                        }
                        ','.code -> r.next()
                        '}'.code -> return
                        else -> throw Timeline.Unreadable("The file is damaged or incomplete.")
                    }
                }
            }
            else -> throw Timeline.Unreadable("This is not a file the app can read. Choose Timeline.json, or the zip from Google Takeout.")
        }
    }

    private class Walker(private val r: Reader) {
        private val buffer = CharArray(1 shl 16)
        private var at = 0
        private var end = 0
        private fun peek(): Int {
            if (at == end) { at = 0; end = r.read(buffer).coerceAtLeast(0); if (end == 0) return -1 }
            return buffer[at].code
        }
        fun next(): Int = peek().also { if (it >= 0) at++ }
        fun skipSpace(): Int { while (true) { val c = peek(); if (c < 0 || !(c.toChar().isWhitespace() || c == 0xFEFF)) return c; at++ } }

        fun items(each: (String) -> Unit) {
            next()
            while (true) when (skipSpace()) {
                ','.code -> next()
                ']'.code -> { next(); return }
                -1 -> throw Timeline.Unreadable("The file is damaged or incomplete.")
                else -> each(value())
            }
        }

        /** The text of the next value, or nothing when it is only being skipped. */
        fun value(keep: Boolean = true): String {
            val out = StringBuilder()
            var depth = 0
            var quoted = false
            var escaped = false
            while (true) {
                val c = peek()
                if (c < 0) throw Timeline.Unreadable("The file is damaged or incomplete.")
                val ch = c.toChar()
                if (!quoted && depth == 0 && out.isNotEmpty() && (ch == ',' || ch == ']' || ch == '}')) return out.toString()
                at++
                if (keep || out.isEmpty()) out.append(ch)
                if (quoted) {
                    if (escaped) escaped = false else if (ch == '\\') escaped = true else if (ch == '"') quoted = false
                    if (!quoted && depth == 0) return out.toString()
                } else when (ch) {
                    '"' -> quoted = true
                    '{', '[' -> depth++
                    '}', ']' -> if (--depth == 0) return out.toString()
                }
            }
        }
    }
}
