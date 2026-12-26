package com.ejl191.outings

import android.Manifest
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.ejl191.outings.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** Runs the real application class, activity, storage and searches against a local server. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xhdpi")
class LaunchTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as OutingsApp
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var mapWorks = true
    @Volatile private var articlesBusy = false
    @Volatile private var articles = """{"query":{"pages":[]}}"""

    @Volatile private var calendar = ""
    private val places = """{"elements":[
        {"type":"way","id":1,"center":{"lat":41.8662,"lon":-87.6169},"tags":{"name":"Field Museum","tourism":"museum","museum":"natural_history","wikidata":"Q1122595","wikipedia":"en:Field Museum","opening_hours":"24/7"}},
        {"type":"node","id":2,"lat":41.8827,"lon":-87.6233,"tags":{"name":"Armory Museum","tourism":"museum","museum":"military","opening_hours":"24/7"}},
        {"type":"node","id":3,"lat":41.8837,"lon":-87.6243,"tags":{"name":"Regiment Museum","tourism":"museum","museum":"military","opening_hours":"24/7"}},
        {"type":"node","id":4,"lat":41.8790,"lon":-87.6260,"tags":{"name":"Siam House","amenity":"restaurant","cuisine":"thai","opening_hours":"24/7"}},
        {"type":"node","id":5,"lat":41.8757,"lon":-87.6189,"tags":{"name":"Rose Garden","leisure":"garden","opening_hours":"24/7"}}]}"""

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                asked += path
                return when (path) {
                    "/osm" -> if (mapWorks) MockResponse().setBody(places) else MockResponse().setResponseCode(500)
                    "/geo" -> MockResponse().setBody("""{"results":[{"name":"Chicago","latitude":41.8781,"longitude":-87.6298,"admin1":"Illinois","country":"United States","country_code":"US","timezone":"America/Chicago"}]}""")
                    "/wikidata" -> MockResponse().setBody("""{"results":{"bindings":[]}}""")
                    "/wikipedia" -> if (articlesBusy) MockResponse().setResponseCode(503) else MockResponse().setBody(articles)
                    "/town.ics" -> MockResponse().setBody(calendar)
                    "/voyage" -> MockResponse().setBody("""{"query":{"pages":[]}}""")
                    else -> MockResponse().setResponseCode(500) // Weather is down, which must not matter.
                }
            }
        }
        server.start()
        app.endpoints = Endpoints(listOf(server.url("/osm")), server.url("/wikipedia"), server.url("/voyage"), server.url("/wikidata"), server.url("/google/"), server.url("/tm"), server.url("/geo"), server.url("/weather"), server.url("/nps/"), server.url("/rec/"))
    }

    @After fun stop() = server.shutdown()

    private fun await(text: String) = rule.waitUntilAtLeastOneExists(hasText(text, substring = true), 15_000)
    private fun gone(text: String) = rule.waitUntilDoesNotExist(hasText(text, substring = true), 15_000)
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Answers the card on screen, then waits until that card has gone, so that the next answer is for the next card. */
    private fun answer(with: String) {
        val before = app.journal.answers().flatMap { it.spot.ids }.toSet()
        tap(with)
        rule.waitUntil(15_000) { app.journal.answers().any { it.spot.id !in before } }
        val name = app.journal.answers().first { it.spot.id !in before }.spot.name
        rule.waitUntil(15_000) { !shows(name) }
        Thread.sleep(400) // Quicker taps count as a double tap.
    }

    private fun allow(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)
    private fun stand(at: Point) {
        val manager = app.getSystemService(LocationManager::class.java)
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowOf(manager).simulateLocation(Location(LocationManager.NETWORK_PROVIDER).apply { latitude = at.latitude; longitude = at.longitude; accuracy = 20f; time = System.currentTimeMillis(); elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos() })
    }

    @Test fun `a trip from town to itinerary`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Where to?")
            tap("Plan a trip")
            await("Town or city")
            rule.onNodeWithText("Town or city").performTextInput("Chicago")
            await("Illinois, United States")
            tap("Illinois, United States")
            rule.onNodeWithText("Find things to do").performScrollTo().performClick()

            await("from the center")
            // Say no to one military museum, and the other goes with it.
            repeat(5) { if (!shows("Armory Museum") && !shows("Regiment Museum")) answer("Yes") }
            answer("No")
            await("No more military museums")
            scenario.recreate() // As when the phone is turned.
            await("Chicago")
            repeat(3 - app.journal.answers().count { it.verdict == Verdict.YES }) { rule.waitUntil(15_000) { shows("Yes") }; answer("Yes") }
            await("That is everything")

            tap("Plan")
            await("This will use the 3 places you liked")
            tap("Build my itinerary")
            await("Swap")
            rule.onAllNodesWithText("Swap", substring = true).onFirst().assertExists()
        }
        val answers = app.journal.answers()
        assertEquals(setOf("Field Museum", "Siam House", "Rose Garden"), answers.filter { it.verdict == Verdict.YES }.map { it.spot.name }.toSet())
        assertEquals("one no covers both", 1, answers.count { it.verdict == Verdict.NO })
        val plan = app.journal.plan(app.journal.trips().single().id)!!
        assertEquals(setOf("Field Museum", "Siam House", "Rose Garden"), plan.days.flatMap { it.stops }.mapNotNull { it.spot?.name }.toSet())
        assertEquals(3, plan.days.size)

        // Opened again with no connection, it still shows the trip and the plan.
        mapWorks = false
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Chicago")
            tap("Plan")
            await("Swap")
        }
    }

    @Test fun `not now lasts for one trip, and undo takes an answer back`() {
        allow(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        stand(Point(41.8781, -87.6298))
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Near me, today")
            tap("Near me, today")
            await("away")
            tap("Not now")
            await("Not today")
            assertEquals(Verdict.LATER, app.journal.answers().single().verdict)
            assertFalse("not now teaches nothing", app.journal.taste().informed)
            rule.waitUntil(5_000) { rule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }
            tap("Undo")
            rule.waitUntil(5_000) { app.journal.answers().isEmpty() }

            // After the message has gone, the list on Liked still brings a place back.
            Thread.sleep(400)
            await("Not now")
            tap("Not now")
            rule.waitUntil(5_000) { app.journal.answers().isNotEmpty() }
            val name = app.journal.answers().single().spot.name
            rule.waitUntil(5_000) { !shows(name) }
            tap("Liked")
            await("Hidden for today")
            rule.onNodeWithContentDescription("Remove $name from Not Now").performClick()
            rule.waitUntil(5_000) { app.journal.answers().isEmpty() }
            tap("Discover")
            rule.waitUntil(5_000) { shows(name) }
        }
        assertEquals("$today", app.journal.trip(app.journal.settings.value.trip!!)!!.from)
    }

    @Test fun `a busy service is asked again without a tap`() {
        articles = """{"query":{"pages":[{"pageid":9,"title":"Cloud Gate","length":60000,"coordinates":[{"lat":41.8826,"lon":-87.6233}],"description":"Sculpture in Chicago","pageprops":{"wikibase_item":"Q9"}}]}}"""
        articlesBusy = true
        allow(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        stand(Point(41.8781, -87.6298))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Near me, today")
            tap("Near me, today")
            lateinit var model: OutingsViewModel
            scenario.onActivity { model = ViewModelProvider(it)[OutingsViewModel::class.java] }
            fun until(ready: (Discover) -> Boolean) = rule.waitUntil(20_000) { rule.waitForIdle(); ready(model.discover.value) }
            until { it.problems.isNotEmpty() && it.waiting.isEmpty() }
            assertEquals(mapOf(Source.WIKIPEDIA to Finder.BUSY), model.discover.value.problems)
            assertEquals(5, model.discover.value.total)
            val before = asked.count { it == "/osm" }
            articlesBusy = false
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(21))
            until { it.total == 6 && it.waiting.isEmpty() }
            assertEquals(emptyMap<Source, String>(), model.discover.value.problems)
            assertEquals("only the busy one is asked again", before, asked.count { it == "/osm" })
        }
    }

    @Test fun `once it stops trying by itself, Try again asks only what failed`() {
        articles = """{"query":{"pages":[{"pageid":9,"title":"Cloud Gate","length":60000,"coordinates":[{"lat":41.8826,"lon":-87.6233}],"description":"Sculpture in Chicago","pageprops":{"wikibase_item":"Q9"}}]}}"""
        articlesBusy = true
        allow(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        stand(Point(41.8781, -87.6298))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Near me, today")
            tap("Near me, today")
            lateinit var model: OutingsViewModel
            scenario.onActivity { model = ViewModelProvider(it)[OutingsViewModel::class.java] }
            fun until(ready: (Discover) -> Boolean) = rule.waitUntil(20_000) { rule.waitForIdle(); ready(model.discover.value) }
            for (wait in OutingsViewModel.ASK_AGAIN) {
                until { it.trying && it.problems.isNotEmpty() && it.waiting.isEmpty() }
                val tries = asked.count { it == "/wikipedia" }
                shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(wait + 500))
                rule.waitUntil(20_000) { rule.waitForIdle(); asked.count { it == "/wikipedia" } > tries }
            }
            until { !it.trying && it.waiting.isEmpty() && it.problems.isNotEmpty() }
            val before = asked.count { it == "/osm" }
            articlesBusy = false
            await("Try again")
            rule.onNodeWithText("Try again").performScrollTo().performClick()
            until { it.total == 6 && it.waiting.isEmpty() && it.problems.isEmpty() }
            assertEquals(before, asked.count { it == "/osm" })
        }
    }

    @Test fun `a history file teaches taste`() {
        val file = File(app.cacheDir, "Timeline.json").apply {
            fun visit(day: Int, lat: Double, lon: Double, type: String) = """{"startTime":"2026-06-0${day}T10:00:00.000-05:00","endTime":"2026-06-0${day}T12:00:00.000-05:00","visit":{"hierarchyLevel":0,"probability":0.9,"topCandidate":{"placeId":"x$lat","semanticType":"$type","probability":0.8,"placeLocation":{"latLng":"$lat°, $lon°"}}}}"""
            writeText("""{"semanticSegments":[${visit(1, 41.8662, -87.6169, "UNKNOWN")},${visit(2, 41.8662, -87.6169, "UNKNOWN")},${visit(3, 41.95, -87.70, "INFERRED_HOME")}]}""")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Where to?")
            scenario.onActivity { ViewModelProvider(it)[OutingsViewModel::class.java].apply { open(Page.History); readHistory(Uri.fromFile(file)) } }
            await("Looked up 1 place and recognized 1")
        }
        val past = app.journal.past().single()
        assertEquals("Field Museum", past.spot!!.name)
        assertEquals(2, past.been.times)
        assertTrue(app.journal.taste().informed)
    }

    @Test fun `a Takeout zip brings in lists, and they come up first`() {
        val file = File(app.cacheDir, "takeout.zip")
        java.util.zip.ZipOutputStream(file.outputStream()).use { z ->
            fun add(name: String, text: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            add("Takeout/Maps/My labeled places/Labeled places.json", """{"type":"FeatureCollection","features":[{"geometry":{"coordinates":[-87.6,41.8],"type":"Point"},"properties":{"address":"1 Secret St","name":"Home"}}]}""")
            add("Takeout/Maps (your places)/Reviews.json", """{"type":"FeatureCollection","features":[{"geometry":{"coordinates":[-87.6260,41.8790],"type":"Point"},"properties":{"google_maps_url":"http://maps.google.com/?cid=1","five_star_rating_published":1,"location":{"name":"Siam House"}}}]}""")
            add("Takeout/Saved/Want to go.csv", "Title,Note,URL,Comment\nRose Garden,,\"https://www.google.com/maps/search/41.8757,-87.6189\",\nA web page,,https://example.com/,\n")
            add("Takeout/archive_browser.html", "<html>")
        }
        allow(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        stand(Point(41.8781, -87.6298))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Near me, today")
            scenario.onActivity { ViewModelProvider(it)[OutingsViewModel::class.java].apply { open(Page.SavedPlaces); readHistory(Uri.fromFile(file)) } }
            await("Looked up 2 places and recognized 2")
            tap("Back")
            await("Near me, today")
            tap("Near me, today")
            await("On your list \"Want to go\"")
            assertTrue(shows("Rose Garden"))
            lateinit var model: OutingsViewModel
            scenario.onActivity { model = ViewModelProvider(it)[OutingsViewModel::class.java] }
            rule.waitUntil(15_000) { rule.waitForIdle(); model.discover.value.waiting.isEmpty() }
            assertTrue("one star hides it", model.discover.value.cards.none { it.spot.name == "Siam House" })
        }
        assertEquals(setOf("Rose Garden", "Siam House"), app.journal.past().map { it.been.name }.toSet())
    }

    @Test fun `a calendar adds events to the trip on screen`() {
        val day = java.time.LocalDate.now()
        calendar = "BEGIN:VCALENDAR\nX-WR-CALNAME:Loop Events\nBEGIN:VEVENT\nUID:1\nSUMMARY:Indoor Flea Market\nDTSTART;VALUE=DATE:${"$day".replace("-", "")}\nEND:VEVENT\nBEGIN:VEVENT\nUID:2\nSUMMARY:Zoning Board Meeting\nDTSTART;VALUE=DATE:${"$day".replace("-", "")}\nEND:VEVENT\nEND:VCALENDAR"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Where to?")
            lateinit var model: OutingsViewModel
            scenario.onActivity { model = ViewModelProvider(it)[OutingsViewModel::class.java] }
            val area = Area("Chicago", "Illinois, United States", Point(41.8781, -87.6298), "America/Chicago")
            scenario.onActivity { model.go(area, day, day.plusDays(1), 10.0) }
            rule.waitUntil(15_000) { rule.waitForIdle(); model.discover.value.let { it.total == 5 && it.waiting.isEmpty() } }
            scenario.onActivity { model.open(Page.Calendars); model.addCalendar("${server.url("/town.ics")}", area) }
            await("Added Loop Events. It lists 1 event in the next 60 days.")
            rule.waitUntil(15_000) { rule.waitForIdle(); model.discover.value.let { it.total == 6 && it.waiting.isEmpty() } }
            tap("Back")
            await("Events")
            tap("Events")
            await("Indoor Flea Market")
            scenario.onActivity { model.removeCalendar(app.journal.settings.value.calendars.single()) }
            rule.waitUntil(15_000) { rule.waitForIdle(); model.discover.value.total == 5 }
        }
    }

    @Test fun `tracking runs only while it is on and allowed`() = runBlocking {
        suspend fun run() = TestListenableWorkerBuilder<TrackWorker>(app).build().doWork()
        stand(Point(41.8781, -87.6298))
        assertEquals(ListenableWorker.Result.success(), run())
        app.journal.update { it.copy(tracking = true) }
        run()
        assertTrue("not without permission", app.journal.fixes().isEmpty())
        allow(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        run()
        assertEquals(41.8781, app.journal.fixes().single().at.latitude, 1e-6)
        assertTrue("nothing is sent", asked.isEmpty())
    }

    private val today: LocalDate get() = LocalDate.now()
}
