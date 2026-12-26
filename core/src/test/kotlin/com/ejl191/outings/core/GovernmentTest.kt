package com.ejl191.outings.core

import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The National Park Service, Recreation.gov, the National Register and local calendars, against a local server. */
class GovernmentTest {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, String>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private lateinit var finder: Finder
    private val dunes = Point(41.65, -87.05)
    private val trip = Trip("t", Area("Porter", "Indiana, United States", dunes), "2026-12-28", "2026-12-30", 25.0)
    private val today = LocalDate.parse("2026-12-26")
    private val zone = ZoneId.of("America/Chicago")

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val url = request.requestUrl!!
                val body = answers[url.encodedPath + if (url.queryParameter("parkCode") != null) "?" else ""] ?: return MockResponse().setResponseCode(500)
                return if (body.startsWith("4")) MockResponse().setResponseCode(body.toInt()).setBody("{}") else MockResponse().setBody(body)
            }
        }
        server.start()
        val e = Endpoints(listOf(server.url("/osm")), server.url("/w"), server.url("/v"), server.url("/d"), server.url("/g/"), server.url("/tm"), server.url("/geo"), server.url("/weather"), server.url("/nps/"), server.url("/rec/"))
        finder = Finder(Http(retryDelays = emptyList()), e, rest = 0, locate = { a, _ -> if ("12 Main" in a) Point(41.6, -87.0) else null })
        val hours = """[{"standardHours":{"monday":"9:00AM - 5:00PM","tuesday":"9:00AM - 5:00PM","wednesday":"Closed","thursday":"7:00AM - Sunset","friday":"Sunrise to Sunset","saturday":"9:00AM - 5:00PM","sunday":"9:00AM - 5:00PM"},
            "exceptions":[{"startDate":"2026-12-29","endDate":"2026-12-29","exceptionHours":{}},{"startDate":"2020-01-01","endDate":"2020-02-01","exceptionHours":{}}]}]"""
        val park = """{"parkCode":"indu","fullName":"Indiana Dunes National Park","designation":"National Park","description":"Sand and lake.","latitude":"41.6373","longitude":"-87.0902","url":"https://www.nps.gov/indu/index.htm","operatingHours":$hours,"images":[{"url":"https://www.nps.gov/a.jpg"}]}"""
        answers["/nps/parks"] = """{"total":"2","data":[$park,{"parkCode":"yell","fullName":"Yellowstone National Park","latitude":"44.6","longitude":"-110.5"}]}"""
        answers["/nps/parks?"] = """{"data":[$park]}"""
        answers["/nps/thingstodo?"] = """{"data":[
            {"id":"A","title":"Hike Mount Baldy","shortDescription":"Climb the <b>moving</b> dune.","latitude":"41.71","longitude":"-86.93","season":["Winter","Summer"],"activities":[{"name":"Hiking"}],"relatedParks":[{"parkCode":"indu"}],"url":"https://www.nps.gov/a"},
            {"id":"B","title":"Swim at West Beach","latitude":"41.62","longitude":"-87.2","season":["Summer"],"activities":[{"name":"Swimming"}],"relatedParks":[{"parkCode":"indu"}]},
            {"id":"C","title":"Watch the birds","latitude":"","longitude":"","season":[],"activities":[{"name":"Birdwatching"}],"relatedParks":[{"parkCode":"indu"}]}]}"""
        answers["/nps/visitorcenters?"] = """{"data":[{"id":"V","name":"Dunes Visitor Center","latitude":"41.633","longitude":"-87.054","operatingHours":$hours}]}"""
        answers["/nps/events?"] = """{"total":"52","data":[{"id":"8","title":"Beach Clean-Up","types":["Volunteer Event"],"dates":["2026-12-29"],"times":[]},{"id":"9","title":"Winter Owl Hike","cancelleddatelist":["2026-12-28"],"dates":["2026-12-20","2026-12-28","2026-12-29","2026-12-30","2027-02-01"],"times":[{"timestart":"06:30 PM","timeend":"08:00 PM"}],"location":"Paul H. Douglas Center","latitude":"","longitude":"","isfree":"true","category":"Regular Event","sitecode":"indu","description":"<p>Listen.</p>"}]}"""
    }

    @After fun stop() = server.shutdown()

    private fun find(only: Source, keys: Keys = Keys(parks = "K", recreation = "R"), local: List<LocalCalendar> = emptyList()) = runBlocking { finder.find(trip, keys, today, zone, only = setOf(only), local = local).last() }

    @Test fun `national parks with things to do, hours and ranger events`() {
        val found = find(Source.PARKS)
        assertEquals(emptyMap<Source, String>(), found.problems)
        assertEquals(setOf("Indiana Dunes National Park", "Hike Mount Baldy", "Watch the birds", "Dunes Visitor Center", "Winter Owl Hike"), found.spots.map { it.name }.toSet())
        assertTrue(asked.all { it.getHeader("X-Api-Key") == "K" })
        assertEquals("indu", asked.last().requestUrl!!.queryParameter("parkCode"))
        fun spot(name: String) = found.spots.first { it.name == name }
        val hike = spot("Hike Mount Baldy")
        assertEquals(Kind.NATURE to setOf("hiking"), hike.kind to hike.details)
        assertEquals("Climb the moving dune.", hike.about)
        assertTrue(spot("Watch the birds").rough)
        val center = spot("Dunes Visitor Center")
        fun on(day: String) = Opening.of(center, LocalDate.parse(day))
        assertEquals(Opening.Open(listOf(Span(540, 1020))), on("2026-12-28"))
        assertEquals("shut that one day", Opening.Closed, on("2026-12-29"))
        assertEquals(Opening.Closed, on("2026-12-30"))
        assertEquals(Opening.Open(listOf(Span(540, 1020))), on("2027-01-05"))
        assertEquals(Showing("2026-12-29", "18:30", "Paul H. Douglas Center", end = "20:00", again = listOf("2026-12-30")), spot("Winter Owl Hike").showing)
        // The list of all parks is asked for once.
        val before = asked.size
        find(Source.PARKS)
        // Parks, things to do, visitor centers, and events until no page has any more.
        assertEquals(3 + 4, asked.size - before)
    }

    @Test fun `a park known to another service is one place, however far apart they put it`() {
        val osm = Spot("osm:1", "Indiana Dunes National Park", Kind.NATURE, Point(41.66, -87.0), sources = setOf(Source.OSM))
        assertEquals(1, Merge.all(listOf(listOf(osm), listOf(Spot("nps:indu", "Indiana Dunes National Park", Kind.NATURE, Point(41.6373, -87.0902), sources = setOf(Source.PARKS))))).size)
    }

    @Test fun `Recreation gov lists campgrounds and tours, not permits`() {
        answers["/rec/recareas"] = """{"RECDATA":[{"RecAreaID":"1","RecAreaName":"Hoosier National Forest","RecAreaDescription":"<h2>Overview</h2>Rolling hills, back-country trails and rural crossroads communities.","RecAreaLatitude":41.6,"RecAreaLongitude":-87.1}]}"""
        answers["/rec/facilities"] = """{"RECDATA":[
            {"FacilityID":"2","FacilityName":"DUNEWOOD CAMPGROUND OF THE DUNES","FacilityTypeDescription":"Campground","FacilityLatitude":41.69,"FacilityLongitude":-86.99,"Enabled":true,"MEDIA":[{"MediaType":"Image","URL":"https://cdn.recreation.gov/a.jpg"}]},
            {"FacilityID":"3","FacilityName":"Dune Cave Tours","FacilityTypeDescription":"Ticket Facility","FacilityLatitude":41.69,"FacilityLongitude":-86.99,"Enabled":true},
            {"FacilityID":"4","FacilityName":"Firewood Permit","FacilityTypeDescription":"Tree Permit","FacilityLatitude":41.69,"FacilityLongitude":-86.99,"Enabled":true},
            {"FacilityID":"5","FacilityName":"Closed Camp","FacilityTypeDescription":"Campground","FacilityLatitude":41.69,"FacilityLongitude":-86.99,"Enabled":false}]}"""
        val found = find(Source.RECREATION).spots
        assertEquals(listOf("Hoosier National Forest", "Dunewood Campground of the Dunes", "Dune Cave Tours"), found.map { it.name })
        assertEquals(listOf(Kind.NATURE, Kind.CAMP, Kind.NATURE), found.map { it.kind })
        assertEquals("https://www.recreation.gov/camping/campgrounds/2", found[1].website)
        assertEquals("R", asked.last().getHeader("apikey"))
        assertEquals("15.5", asked.last().requestUrl!!.queryParameter("radius"))
        answers["/rec/facilities"] = "401"
        assertEquals("did not accept the key", find(Source.RECREATION).problems[Source.RECREATION])
        val plan = Planner(PlanChoices(), listOf(LocalDate.parse("2026-12-28")), emptyList()).plan(listOf(found[1]), emptyList()) { 0.0 }
        assertEquals("Somewhere to stay, so it is not given a time", plan.left.single().reason)
    }

    @Test fun `a wide search is split into circles that leave nothing out`() {
        assertEquals(listOf(dunes), Recreation.circles(dunes, 40.0))
        for (km in listOf(50.0, 80.5, 120.7, 161.0)) {
            val circles = Recreation.circles(dunes, km)
            for (turn in 0 until 360 step 5) for (part in listOf(0.3, 0.6, 0.9, 1.0)) {
                val p = Point(dunes.latitude + km * part * Math.sin(Math.toRadians(turn * 1.0)) / 111.2, dunes.longitude + km * part * Math.cos(Math.toRadians(turn * 1.0)) / (111.2 * Math.cos(Math.toRadians(dunes.latitude))))
                assertTrue("$km km at $turn", circles.any { it.to(p) < 25 * 1.609344 * 1.06 })
            }
        }
        assertTrue(Recreation.circles(dunes, 161.0).size <= 31)
    }

    @Test fun `the National Register without private homes`() {
        fun row(id: Int, name: String, about: String?, nhl: Boolean = false) = """{"item":{"value":"http://www.wikidata.org/entity/Q$id"},"itemLabel":{"value":"$name"},${about?.let { """"itemDescription":{"value":"$it"},""" }.orEmpty()}
            ${if (nhl) """"mark":{"value":"http://www.wikidata.org/entity/Q624232"},""" else ""}"article":{"value":"https://en.wikipedia.org/wiki/N_$id"},"where":{"value":"Point(-87.0 41.6)"}}"""
        val rows = listOf(
            row(1, "Chicago Pile-1", "world's first nuclear reactor", true), row(1, "Chicago Pile-1", "world's first nuclear reactor", true), row(2, "Arthur H. Compton House", "historic house in Illinois, United States", true),
            row(3, "Bailly House", "historic house museum in Indiana", true), row(4, "Memorial Opera House", "theater in Valparaiso, Indiana"), row(5, "Smith House", "historic house in Indiana"),
            row(6, "Main Street Historic District", "historic district in Indiana"), row(7, "St. John's Lutheran Church", null), row(8, "Q8", null), row(9, "Porter Post Office", "post office in Porter, Indiana"),
        )
        answers["/d"] = """{"results":{"bindings":[${rows.joinToString()}]}}"""
        val found = find(Source.REGISTER)
        assertEquals(emptyMap<Source, String>(), found.problems)
        assertEquals(listOf("Chicago Pile-1", "Bailly House", "Memorial Opera House", "St. John's Lutheran Church"), found.spots.map { it.name })
        assertEquals("World's first nuclear reactor. A National Historic Landmark.", found.spots.first().about)
        assertEquals("N 7", found.spots.last().article)
        assertEquals("On the National Register of Historic Places.", found.spots.last().about)
    }

    @Test fun `calendar events find their venue, their address or the town`() {
        fun event(name: String, place: String) = "BEGIN:VEVENT\nUID:$name\nSUMMARY:$name\nDTSTART:20261229T190000\nLOCATION:$place\nEND:VEVENT\n"
        answers["/town.ics"] = "BEGIN:VCALENDAR\n${event("Jazz night", "Dunes Museum")}${event("Trivia", "12 Main St")}${event("Bingo", "Somewhere")}END:VCALENDAR"
        val c = LocalCalendar("Porter", "${server.url("/town.ics")}", trip.area)
        val far = LocalCalendar("Paris", "${server.url("/paris.ics")}", Area("Paris", at = Point(48.8, 2.3)))
        val found = find(Source.CALENDAR, local = listOf(c, far))
        assertEquals(emptyMap<Source, String>(), found.problems)
        val at = found.spots.associate { it.name to (it.at to it.rough) }
        assertEquals(Point(41.6, -87.0) to false, at["Trivia"])
        assertEquals(dunes to true, at["Bingo"])
        val museum = Spot("m", "The Dunes Museum", Kind.MUSEUM, Point(41.7, -87.1), sources = setOf(Source.OSM))
        assertEquals(museum.at to false, Merge.settle(found.spots + museum).first { it.name == "Jazz night" }.let { it.at to it.rough })
        assertEquals("asking again does not double them", 3, Merge.all(listOf(found.spots, find(Source.CALENDAR, local = listOf(c)).spots)).size)
        val broken = find(Source.CALENDAR, local = listOf(LocalCalendar("Library", "${server.url("/none.ics")}", trip.area), c))
        assertEquals(3, broken.spots.size)
        assertEquals("missed Library, which answered with an error (500)", broken.problems[Source.CALENDAR])
    }

    @Test fun `none of the American services are asked about elsewhere`() {
        assertTrue(Finder.american(Point(21.3, -157.8)) && Finder.american(Point(64.8, -147.7)) && Finder.american(Point(42.9, -73.2)))
        assertFalse(Finder.american(Point(48.8, 2.3)) || Finder.american(Point(35.7, 139.7)) || Finder.american(Point(19.4, -99.1)))
    }

    @Test fun `saved places are recognized by name, even some way from where the link puts them`() {
        answers["/osm"] = """{"elements":[{"type":"way","id":1,"center":{"lat":41.67,"lon":-87.05},"tags":{"name":"Dunes Museum","tourism":"museum"}},{"type":"node","id":2,"lat":41.65,"lon":-87.05,"tags":{"name":"Other Museum","tourism":"museum"}}]}"""
        fun been(name: String, near: Boolean) = Been(dunes, 1, 0, name = name, kept = Kept("Want to go", near = near))
        val list = listOf(been("Dunes Museum", true), been("Lakeside Brewery", true), been("Pat's Place", false))
        val found = runBlocking { finder.identify(list, null, { true }) }
        assertEquals("osm:way/1", found[list[0].key]!!.id)
        assertEquals("known by its name alone", Kind.BREWERY to true, found[list[1].key]!!.let { it.kind to it.rough })
        assertNull(found[list[2].key])
    }
}
