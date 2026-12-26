package com.ejl191.outings

import com.ejl191.outings.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Storage, keys and tracking, without any screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class JournalTest {
    private val f = Fixtures
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var journal: Journal

    @Before fun start() { journal = Journal(app) }
    private fun again() = Journal(app)

    @Test fun `answers survive a restart, once per place`() {
        journal.answer(Answer(f.siam, Verdict.YES, "t", 5))
        val kept = again().answers().single()
        assertEquals("Siam House", kept.spot.name)
        assertNull("Google does not allow its ratings to be kept", kept.spot.rating)
        assertEquals("g5", kept.spot.googleId)
        // The same place, now first seen in another source.
        journal.answer(Answer(f.siam.copy(id = "google:g5", also = setOf(f.siam.id)), Verdict.NO, "t", 6))
        assertEquals(Verdict.NO, again().answers().single().verdict)
        journal.withdraw("google:g5")
        assertTrue(again().answers().isEmpty())
    }

    @Test fun `answers and visits shape taste, but not now does not`() {
        journal.answer(Answer(f.field, Verdict.LATER, "t", 1))
        assertFalse(journal.taste().informed)
        assertFalse(journal.taste().ruledOut(f.field))
        journal.answer(Answer(f.institute, Verdict.NO, "t", 2))
        assertTrue(journal.taste().ruledOut(f.institute.copy(id = "z", name = "Another Art Museum")))
        val been = Been(f.tap.at, 3, 0)
        journal.putBeen(listOf(been), tracked = false)
        journal.identified(listOf(been), mapOf(been.key to f.tap))
        assertTrue(journal.taste().fit(f.tap.copy(id = "y")) > 0.1)
        journal.forgetPast()
        assertTrue(again().past().isEmpty())
        assertFalse(journal.taste().informed)
    }

    @Test fun `thousands of places are kept, and ones kept by older versions still open`() {
        val many = List(6000) { i -> f.field.copy(id = "osm:node/$i", name = "Place $i", item = "Q$i") }
        journal.putFound(f.away, Found(many, time = 9))
        assertEquals(6000, again().found(f.away)!!.spots.size)
        // Version 1.0.5 and before stored plain text.
        val text = kotlinx.serialization.json.Json.encodeToString(Found.serializer(), Found(listOf(f.money), time = 7))
        android.database.sqlite.SQLiteDatabase.openDatabase(app.getDatabasePath("journal.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("UPDATE found SET json = ?", arrayOf(text)) }
        assertEquals("Money Museum", again().found(f.away)!!.spots.single().name)
    }

    @Test fun `reading the same file twice counts visits once`() {
        val been = Been(f.tap.at, 3, 100)
        journal.putBeen(listOf(been), tracked = false)
        journal.identified(listOf(been), mapOf(been.key to f.tap))
        journal.putBeen(listOf(been.copy(times = 4)), tracked = false)
        val p = journal.past().single()
        assertEquals(4, p.been.times)
        assertEquals("what it was found to be is kept", "Exchequer Pub", p.spot!!.name)
        journal.putBeen(listOf(been.copy(times = 1)), tracked = true)
        assertEquals(5, journal.past().single().been.times)
    }

    @Test fun `saved places are kept apart from visits, and a new copy of a list replaces the old one`() {
        fun been(name: String, k: Kept) = Been(f.tap.at, 1, 0, name = name, kept = k)
        val visit = Been(f.tap.at, 3, 100)
        val (a, b, star) = listOf(been("A", Kept("Want to go")), been("B", Kept("Want to go")), been("C", Kept(stars = 5)))
        journal.putBeen(listOf(visit), tracked = false)
        journal.putKept(listOf(a, b, star))
        journal.identified(listOf(a, b, star), mapOf(a.key to f.money, b.key to f.field, star.key to f.siam))
        assertEquals(setOf("Money Museum", "Field Museum of Natural History"), journal.wanted().map { it.name }.toSet())
        assertTrue(journal.wanted().all { it.list == "Want to go" && Source.SAVED in it.sources })
        assertTrue(journal.taste().fit(f.siam) > 0)
        journal.putKept(listOf(b))
        assertEquals("B alone is left, and reviews are untouched", setOf(visit.key, b.key, star.key), journal.past().map { it.been.key }.toSet())
        assertEquals("what it was found to be is kept", "Field Museum of Natural History", journal.wanted().single().name)
        journal.forgetPast()
        assertEquals(2, journal.past().size)
        journal.forgetKept()
        assertEquals(0, journal.past().size)
    }

    @Test fun `trips keep what was found and what was planned`() {
        journal.putTrip(f.away); journal.putTrip(f.here)
        assertEquals(listOf(f.away), journal.trips())
        journal.putFound(f.away, Found(f.all + f.band, setOf(Source.OSM), time = 9))
        val found = again().found(f.away)!!
        assertEquals("events are asked for fresh", f.all.size, found.spots.size)
        assertNull(found.spots.first { it.id == f.siam.id }.rating)
        assertTrue(found.waiting.isEmpty())
        assertNull("a different reach is a different search", journal.found(f.away.copy(reach = 25.0)))
        journal.putPlan(f.away.id, f.plan)
        assertEquals(f.plan.days.map { it.date }, again().plan(f.away.id)!!.days.map { it.date })
        journal.leaveOut(f.away.id, "a"); journal.leaveOut(f.away.id, "b")
        assertEquals(setOf("a", "b"), journal.leftOut(f.away.id))
        journal.removeTrip(f.away.id)
        assertNull(again().trip(f.away.id)); assertNull(again().plan(f.away.id)); assertNull(again().found(f.away)); assertTrue(again().leftOut(f.away.id).isEmpty())
    }

    @Test fun `settings survive a restart`() {
        val choices = PlanChoices(travel = Travel.TRANSIT, meals = mapOf(Meal.BREAKFAST to 540))
        journal.update { it.copy(loves = setOf(Kind.GARDEN), plan = choices) }
        assertEquals(choices, again().settings.value.plan)
        assertEquals(setOf(Kind.GARDEN), again().settings.value.loves)
    }

    @Test fun `Google searches stop short of the free allowance`() {
        val ring = Keyring(app)
        ring.put(Keys(" abc ", ""))
        assertEquals(Keys("abc", null), Keyring(app).keys.value)
        repeat(150) { assertTrue(ring.spend(6)) }
        assertFalse(ring.spend(6))
        assertEquals(900, Keyring(app).used())
        assertTrue("looking up visits has its own allowance", ring.spend(1, Keyring.LOOKUPS))
    }

    @Test fun `tracking notes outings but never home`() {
        val home = Point(41.90, -87.65)
        val start = ZonedDateTime.of(2026, 12, 1, 18, 0, 0, 0, ZoneOffset.UTC)
        fun at(p: Point, from: Int, to: Int) = (from until to).forEach { TrackWorker.note(journal, Fix(p, start.plusMinutes(it * 15L).toInstant(), 20.0), ZoneOffset.UTC) }
        at(home, 0, 6) // An evening in, before the app can know this is home.
        at(f.siam.at, 6, 12) // Dinner out.
        at(home, 12, 60) // Home for the night and the morning.
        at(f.field.at, 60, 70) // The museum next day.
        at(home, 70, 75)
        val seen = journal.past()
        assertEquals(listOf(f.siam.at, f.field.at).map { it.latitude }.sorted(), seen.map { it.been.at.latitude }.sorted().map { Math.round(it * 10_000) / 10_000.0 })
        assertTrue(seen.all { it.been.times == 1 && it.tracked })
        assertTrue("positions are not hoarded", journal.fixes().size < 30)
        assertTrue(journal.home()!!.to(home) < 0.05)
    }
}
