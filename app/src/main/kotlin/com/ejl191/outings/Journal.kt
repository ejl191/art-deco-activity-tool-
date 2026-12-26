package com.ejl191.outings

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ejl191.outings.core.*
import com.ejl191.outings.ui.Look
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.Locale

@Serializable
data class Settings(
    val measures: Measures = Measures.forCountry(Locale.getDefault().country),
    val look: Look = Look.CLOCK,
    val loves: Set<Kind> = emptySet(),
    val never: Set<Kind> = emptySet(),
    val plan: PlanChoices = PlanChoices(),
    /** Learn from where the phone goes. Off until the person turns it on. */
    val tracking: Boolean = false,
    /** The trip on screen. Missing until one is chosen. */
    val trip: String? = null,
    /** The offer to set tastes has been taken up or put away. */
    val tasteOffered: Boolean = false,
    /** Calendars of towns and venues to look for events in. */
    val calendars: List<LocalCalendar> = emptyList(),
)

/** An answer to a suggestion. */
data class Answer(val spot: Spot, val verdict: Verdict, val trip: String, val time: Long, val narrow: Boolean = false, val done: Boolean = false)

/** A place visited, and what it turned out to be, once that has been looked up. */
data class Past(val been: Been, val spot: Spot?, val checked: Boolean, val tracked: Boolean)

/** Everything the app has learned and planned. Stays on the phone. Call from a background thread. */
class Journal(context: Context) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true; allowStructuredMapKeys = true }
    private val db: SQLiteDatabase by lazy { Tables(context.applicationContext).writableDatabase }
    private val state by lazy { MutableStateFlow(first("SELECT json FROM setting WHERE name = 'settings'") { decode<Settings>(it.getString(0)) } ?: Settings()) }
    private val revision = MutableStateFlow(0L)

    /** Changes whenever anything is saved. */
    val changes: StateFlow<Long> = revision
    val settings: StateFlow<Settings> get() = state

    fun update(change: (Settings) -> Settings) = save {
        val next = change(state.value)
        put("setting", "name" to "settings", "json" to json.encodeToString(next))
        state.value = next
    }

    // Answers

    fun answer(a: Answer) = save {
        // One place has one answer, even if it was first seen under another source's ID.
        a.spot.ids.forEach { db.delete("answer", "id = ?", arrayOf(it)) }
        put(
            "answer", "id" to a.spot.id, "trip" to a.trip, "verdict" to a.verdict.name, "time" to a.time, "narrow" to if (a.narrow) 1 else 0, "done" to if (a.done) 1 else 0,
            "json" to json.encodeToString(a.spot.forKeeping()),
        )
    }

    fun withdraw(id: String) = save { db.delete("answer", "id = ?", arrayOf(id)) }

    fun answers(): List<Answer> = all("SELECT json, verdict, trip, time, narrow, done FROM answer ORDER BY time DESC") { c ->
        decode<Spot>(c.getString(0))?.let { Answer(it, Verdict.valueOf(c.getString(1)), c.getString(2), c.getLong(3), c.getInt(4) == 1, c.getInt(5) == 1) }
    }.filterNotNull()

    // Trips

    fun putTrip(trip: Trip, now: Long = System.currentTimeMillis()) = save { put("trip", "id" to trip.id, "used" to now, "json" to json.encodeToString(trip)) }
    fun trip(id: String): Trip? = first("SELECT json FROM trip WHERE id = ?", id) { decode<Trip>(it.getString(0)) }
    /** Trips to named places, latest first. */
    fun trips(): List<Trip> = all("SELECT json FROM trip ORDER BY used DESC LIMIT 40") { decode<Trip>(it.getString(0)) }.filterNotNull().filter { !it.here }
    fun removeTrip(id: String) = save { for ((table, key) in listOf("trip" to "id", "found" to "trip", "plan" to "trip")) db.delete(table, "$key = ?", arrayOf(id)); db.delete("setting", "name = ?", arrayOf("out $id")) }

    /** What was found for a trip, kept so that it opens at once and works offline. */
    fun putFound(trip: Trip, found: Found) = quietly {
        put("found", "trip" to trip.id, "at" to json.encodeToString(trip.area.at), "reach" to trip.reach, "json" to pack(json.encodeToString(found.copy(waiting = emptySet(), spots = found.spots.filter { it.showing == null && it.sources != setOf(Source.GOOGLE) }.map { it.forKeeping() }))))
        db.delete("found", "trip NOT IN (SELECT trip FROM found ORDER BY rowid DESC LIMIT 12)", null)
    }

    fun found(trip: Trip): Found? = first("SELECT json, at, reach FROM found WHERE trip = ?", trip.id) { c ->
        val near = decode<Point>(c.getString(1))?.let { it.to(trip.area.at) < 0.8 } == true
        if (near && c.getDouble(2) == trip.reach) decode<Found>(if (c.getType(0) == Cursor.FIELD_TYPE_BLOB) unpack(c.getBlob(0)) else c.getString(0)) else null
    }

    fun putPlan(trip: String, plan: Itinerary) = save { put("plan", "trip" to trip, "json" to json.encodeToString(plan.keep())) }
    fun plan(trip: String): Itinerary? = first("SELECT json FROM plan WHERE trip = ?", trip) { decode<Itinerary>(it.getString(0)) }
    /** Clearing a plan also forgets what was left out of it. */
    fun removePlan(trip: String) = save { db.delete("plan", "trip = ?", arrayOf(trip)); db.delete("setting", "name = ?", arrayOf("out $trip")) }
    fun leftOut(trip: String): Set<String> = first("SELECT json FROM setting WHERE name = ?", "out $trip") { decode<Set<String>>(it.getString(0)) }.orEmpty()
    fun leaveOut(trip: String, id: String) = quietly { put("setting", "name" to "out $trip", "json" to json.encodeToString(leftOut(trip) + id)) }
    private fun Itinerary.keep() = copy(days = days.map { d -> d.copy(stops = d.stops.map { it.copy(spot = it.spot?.forKeeping()) }) }, left = left.map { it.copy(spot = it.spot.forKeeping()) })

    // Where the person has been

    /** Adds places from a file or from tracking. One already known keeps what it was found to be. */
    fun putBeen(list: List<Been>, tracked: Boolean) = save {
        for (b in list) {
            val old = first("SELECT json FROM been WHERE id = ?", b.key) { decode<Been>(it.getString(0)) }
            // A file replaces its own earlier count. Tracking adds to it.
            val next = if (tracked && old != null) b.copy(at = old.at, times = old.times + b.times, name = old.name ?: b.name, away = old.away || b.away) else b
            db.execSQL("INSERT OR IGNORE INTO been (id, tracked, json) VALUES (?, ?, ?)", arrayOf<Any>(b.key, if (tracked) 1 else 0, json.encodeToString(next)))
            db.execSQL("UPDATE been SET json = ? WHERE id = ?", arrayOf(json.encodeToString(next), b.key))
        }
    }

    fun identified(checked: List<Been>, spots: Map<String, Spot>) = save {
        for (b in checked) db.execSQL("UPDATE been SET checked = 1, spot = ? WHERE id = ?", arrayOf<Any?>(spots[b.key]?.let { json.encodeToString(it.forKeeping()) }, b.key))
    }

    fun past(): List<Past> = all("SELECT json, spot, checked, tracked FROM been") { c ->
        decode<Been>(c.getString(0))?.let { Past(it, c.getString(1)?.let { s -> decode<Spot>(s) }, c.getInt(2) == 1, c.getInt(3) == 1) }
    }.filterNotNull()

    /** Adds saved places and reviews. A newer copy of a list replaces the older one. */
    fun putKept(list: List<Been>) {
        save {
            val keys = list.map { it.key }.toSet()
            val lists = list.map { it.kept?.list }.toSet()
            all("SELECT id, json FROM been WHERE id LIKE '${Been.SAVED}%'") { it.getString(0) to decode<Been>(it.getString(1)) }
                .filter { (id, b) -> id !in keys && b?.kept?.list in lists }.forEach { (id, _) -> db.delete("been", "id = ?", arrayOf(id)) }
        }
        putBeen(list, tracked = false)
    }

    /** Saved places the person still wants to see. */
    fun wanted(): List<Spot> = past().mapNotNull { p -> p.spot?.takeIf { p.been.kept?.wanted == true }?.let { it.copy(list = p.been.kept!!.list, sources = it.sources + Source.SAVED) } }

    fun forgetKept() = save { db.delete("been", "id LIKE '${Been.SAVED}%'", null) }

    fun forgetPast() = save { db.delete("been", "id NOT LIKE '${Been.SAVED}%'", null); db.delete("fix", null, null); db.delete("setting", "name = 'home'", null) }

    fun putFix(f: Fix) = quietly { put("fix", "time" to f.time.epochSecond, "latitude" to f.at.latitude, "longitude" to f.at.longitude, "accuracy" to f.accuracy) }
    fun fixes(): List<Fix> = all("SELECT time, latitude, longitude, accuracy FROM fix ORDER BY time") { Fix(Point(it.getDouble(1), it.getDouble(2)), Instant.ofEpochSecond(it.getLong(0)), it.getDouble(3)) }
    fun removeFixes(before: Long) = quietly { db.delete("fix", "time < ?", arrayOf("$before")) }

    /** Where the phone spends its nights, worked out while tracking. Used only to leave it out. */
    fun home(): Point? = first("SELECT json FROM setting WHERE name = 'home'") { decode<Point>(it.getString(0)) }

    /** Remembers home, and drops any stay there that was noted before it was known. */
    fun putHome(home: Point) = quietly {
        put("setting", "name" to "home", "json" to json.encodeToString(home))
        past().filter { it.tracked && it.been.at.to(home) <= Timeline.NEAR_HOME }.forEach { db.delete("been", "id = ?", arrayOf(it.been.key)) }
    }

    /** What all of this says about the person. */
    fun taste(): Taste {
        val answers = answers().filter { it.verdict != Verdict.LATER }.map { Opinion.of(it.spot, it.verdict, it.narrow) }
        val visits = past().mapNotNull { p -> p.spot?.let { Opinion.of(it, p.been) } }
        return Taste(answers + visits, state.value.loves, state.value.never)
    }

    // Plumbing

    private fun save(work: () -> Unit) { quietly(work); revision.value++ }

    /** Saves something no screen is waiting for. */
    @Synchronized
    private fun quietly(work: () -> Unit) {
        db.beginTransaction()
        try {
            work()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Android cannot read a row of more than about 2 MB, which thousands of places would pass. */
    private fun pack(s: String): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(s.toByteArray()) } }.toByteArray()
    private fun unpack(b: ByteArray): String = GZIPInputStream(b.inputStream()).use { it.readBytes().decodeToString() }

    private inline fun <reified T> decode(s: String): T? = runCatching { json.decodeFromString<T>(s) }.getOrNull()

    private fun put(table: String, vararg values: Pair<String, Any?>) {
        val row = ContentValues().apply {
            for ((k, v) in values) when (v) {
                is String -> put(k, v); is Double -> put(k, v); is Int -> put(k, v); is Long -> put(k, v); is ByteArray -> put(k, v)
                else -> error("Unsupported value for $k")
            }
        }
        db.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) { "Could not save to $table" } }
    }

    private fun <T> all(sql: String, vararg args: String, read: (Cursor) -> T): List<T> = db.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(read(c)) } }
    private fun <T> first(sql: String, vararg args: String, read: (Cursor) -> T): T? = db.rawQuery(sql, args).use { c -> if (c.moveToNext()) read(c) else null }

    private class Tables(context: Context) : SQLiteOpenHelper(context, "journal.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) = listOf(
            "CREATE TABLE setting (name TEXT PRIMARY KEY, json TEXT NOT NULL)",
            "CREATE TABLE answer (id TEXT PRIMARY KEY, trip TEXT NOT NULL, verdict TEXT NOT NULL, time INTEGER NOT NULL, narrow INTEGER NOT NULL DEFAULT 0, done INTEGER NOT NULL DEFAULT 0, json TEXT NOT NULL)",
            "CREATE TABLE trip (id TEXT PRIMARY KEY, used INTEGER NOT NULL, json TEXT NOT NULL)",
            "CREATE TABLE found (trip TEXT PRIMARY KEY, at TEXT NOT NULL, reach REAL NOT NULL, json TEXT NOT NULL)",
            "CREATE TABLE plan (trip TEXT PRIMARY KEY, json TEXT NOT NULL)",
            "CREATE TABLE been (id TEXT PRIMARY KEY, tracked INTEGER NOT NULL, checked INTEGER NOT NULL DEFAULT 0, spot TEXT, json TEXT NOT NULL)",
            "CREATE TABLE fix (time INTEGER PRIMARY KEY, latitude REAL NOT NULL, longitude REAL NOT NULL, accuracy REAL NOT NULL)",
        ).forEach(db::execSQL)

        override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit
    }
}
