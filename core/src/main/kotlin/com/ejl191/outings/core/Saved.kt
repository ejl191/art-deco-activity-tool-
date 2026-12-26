package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.Reader
import java.time.OffsetDateTime
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

/** Why a place is in the person's Google Maps: a list they put it on, or the stars they gave it. */
@Serializable
data class Kept(
    val list: String? = null, val stars: Int? = null,
    /** True when the position was read from the code in a link, which can be 3 km out. */
    val near: Boolean = false,
) {
    /** Favorites are places already known and liked. The other lists are for places still to see. */
    val wanted: Boolean get() = list != null && !favorite
    private val favorite: Boolean get() = list != null && Regex("favou?rite", RegexOption.IGNORE_CASE).containsMatchIn(list)

    /** How much it says about what the person enjoys, from -1 to 1. */
    val weight: Double get() = when (stars) { 5 -> 0.9; 4 -> 0.6; 3 -> 0.0; 2 -> -0.4; 1 -> -0.6; else -> if (favorite) 0.8 else 0.5 }
}

/** Reads saved places and reviews from a Google Takeout export: GeoJSON for starred places and reviews, and a spreadsheet for each list. */
object Saved {
    const val STARRED = "Starred places"

    /** "Saved Places.json" and "Reviews.json". */
    fun json(reader: Reader): List<Been> {
        val out = mutableListOf<Been>()
        JsonParts.read(reader, setOf("features")) { text -> runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let(::feature)?.let(out::add) }
        return out.distinctBy { it.key }
    }

    private fun feature(f: JsonElement): Been? {
        val p = f["properties"]
        // Google has used two spellings for each of these.
        val place = p["location"] ?: p["Location"]
        // Home and work are in a file of the same shape, but have no link.
        val url = (p["google_maps_url"] ?: p["Google Maps URL"]).text() ?: return null
        val name = (place["name"] ?: place["Business Name"] ?: p["Title"]).text()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val spot = f["geometry"]["coordinates"].list()
        val exact = point(spot.getOrNull(1).num(), spot.getOrNull(0).num()) ?: Links.exact(url)
        val at = exact ?: Links.near(url) ?: return null
        val stars = (p["five_star_rating_published"] ?: p["Star Rating"] ?: p["starRating"]).num()?.toInt()?.takeIf { it in 1..5 }
        val reviewed = stars != null || p["review_text_published"] != null || p["Review Comment"] != null
        // A review without stars could be good or bad.
        if (reviewed && stars == null) return null
        val time = (p["date"] ?: p["Published"]).text()?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }
        return Been(at, 1, time ?: 0, name = name, kept = Kept(if (reviewed) null else STARRED, stars, near = exact == null))
    }

    /** A list such as "Want to go.csv", which has names and links but no positions. */
    fun csv(list: String, text: String): List<Been> {
        val rows = rows(text)
        // A list with a description has that above the headings, and the headings are translated, apart from this one.
        val top = rows.indexOfFirst { r -> r.any { it.trim().equals("URL", ignoreCase = true) } }
        if (top < 0) return emptyList()
        val link = rows[top].indexOfFirst { it.trim().equals("URL", ignoreCase = true) }
        return rows.drop(top + 1).mapNotNull { r ->
            val url = r.getOrNull(link)?.trim().orEmpty()
            val name = r.first().trim().ifEmpty { return@mapNotNull null }
            // Takeout keeps saved pictures and web pages in the same folder.
            if (!Links.isMap(url)) return@mapNotNull null
            val exact = Links.exact(url)
            Been(exact ?: Links.near(url) ?: return@mapNotNull null, 1, 0, name = name, kept = Kept(list, near = exact == null))
        }.distinctBy { it.key }
    }

    /** Quoted cells may hold commas, line breaks and doubled quotes. */
    internal fun rows(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        fun close() { row += "$cell"; cell.clear() }
        fun finish() { close(); if (row.any { it.isNotBlank() }) out += row; row = mutableListOf() }
        val s = text.removePrefix("\uFEFF")
        while (i < s.length) {
            val c = s[i]
            when {
                quoted && c == '"' && s.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                c == '"' && (quoted || cell.isBlank()) -> { quoted = !quoted; if (quoted) cell.clear() }
                quoted -> cell.append(c)
                c == ',' -> close()
                c == '\n' -> finish()
                c != '\r' -> cell.append(c)
            }
            i++
        }
        finish()
        return out
    }

    /** Google writes 0, 0 when it does not know. */
    private fun point(lat: Double?, lon: Double?): Point? =
        if (lat == null || lon == null || lat == 0.0 && lon == 0.0 || lat !in -90.0..90.0 || lon !in -180.0..180.0) null else Point(lat, lon)

    /** How far out a position from the code in a link can be, in kilometers. Of nine well-known places, two were over 2 km out and none over 3. */
    const val OUT = 4.0

    /** Works out where a Google Maps link leads without opening it. */
    internal object Links {
        fun isMap(url: String) = Regex("""^https?://(?:www\.|maps\.)?google\.[a-z.]+/(?:maps|\?cid|\?q)""").containsMatchIn(url)

        /** The position written out in a link, if it has one. */
        fun exact(url: String): Point? {
            Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)""").find(url)?.let { m -> return point(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) }
            // What the map was centered on is only used when nothing better is there.
            Regex("""/(?:search|place|@)/?@?(-?\d{1,2}\.\d+),\+?(-?\d{1,3}\.\d+)""").find(url)?.let { m -> return point(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) }
            return null
        }

        /** "0x89c259a9b3117469:0xd134e199a405a163" names a place by a square of the globe it was once put in, then a number of its own. */
        fun near(url: String): Point? = Regex("""0x([0-9a-fA-F]{8,16}):0x""").find(url)?.let { cell(it.groupValues[1].toULong(16).toLong()) }

        /**
         * The middle of an S2 cell, Google's numbering of squares on the globe. The first three bits pick a face of a cube, and each
         * pair after that a quarter of the square before it, in the order a Hilbert curve visits them.
         */
        internal fun cell(id: Long): Point? {
            val face = (id ushr 61).toInt()
            val low = java.lang.Long.numberOfTrailingZeros(id)
            if (id == 0L || face > 5 || low % 2 != 0 || low > 60) return null
            val level = 30 - low / 2
            var turn = face and 1
            var i = 0
            var j = 0
            for (k in 1..level) {
                val step = ((id ushr (61 - 2 * k)) and 3).toInt()
                val quarter = ORDER[turn][step]
                i = i * 2 + (quarter shr 1)
                j = j * 2 + (quarter and 1)
                turn = turn xor TURNS[step]
            }
            fun across(n: Int): Double { val s = (n + 0.5) / (1L shl level); return if (s >= 0.5) (4 * s * s - 1) / 3 else (1 - 4 * (1 - s) * (1 - s)) / 3 }
            val u = across(i)
            val v = across(j)
            val (x, y, z) = when (face) {
                0 -> Triple(1.0, u, v); 1 -> Triple(-u, 1.0, v); 2 -> Triple(-u, -v, 1.0)
                3 -> Triple(-1.0, -v, -u); 4 -> Triple(v, -1.0, -u); else -> Triple(v, u, -1.0)
            }
            return Point(atan2(z, hypot(x, y)) * 180 / PI, atan2(y, x) * 180 / PI)
        }
        private val ORDER = listOf(intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 3, 1), intArrayOf(3, 2, 0, 1), intArrayOf(3, 1, 0, 2))
        private val TURNS = intArrayOf(1, 0, 0, 3)
    }
}
