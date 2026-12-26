package com.ejl191.outings.core

import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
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

/** Every source against a local server. */
class FinderTest {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, () -> MockResponse>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val bodies = ConcurrentHashMap<String, String>()
    private lateinit var finder: Finder
    private lateinit var endpoints: Endpoints
    private val chicago = Point(41.88, -87.63)
    private val trip = Trip("t", Area("Chicago", at = chicago), "2026-12-28", "2026-12-30")
    private val zone = ZoneId.of("America/Chicago")
    private val today = LocalDate.parse("2026-12-26")

    private fun ok(body: String) = { MockResponse().setBody(body) }
    private fun code(n: Int, body: String = "{}") = { MockResponse().setResponseCode(n).setBody(body) }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val path = request.requestUrl!!.encodedPath
                bodies[path] = request.body.readUtf8()
                return (answers[path] ?: answers.entries.firstOrNull { path.startsWith(it.key) }?.value)?.invoke() ?: MockResponse().setResponseCode(500)
            }
        }
        server.start()
        fun url(p: String): HttpUrl = server.url(p)
        endpoints = Endpoints(listOf(url("/osm1"), url("/osm2")), url("/wikipedia"), url("/voyage"), url("/wikidata"), url("/google/"), url("/tm"), url("/geo"), url("/weather"), url("/nps/"), url("/rec/"))
        answers["/nrhp"] = ok("""{"features":[]}""")
        finder = Finder(Http(retryDelays = emptyList()), endpoints, AppIdentity("com.example", "AB12"), rest = 0)
        answers["/osm1"] = ok("""{"elements":[
            {"type":"way","id":1,"center":{"lat":41.8662,"lon":-87.6169},"tags":{"name":"Field Museum","tourism":"museum","wikidata":"Q1122595","wikipedia":"en:Field Museum of Natural History","opening_hours":"Mo-Su 09:00-17:00","website":"https://www.fieldmuseum.org"}},
            {"type":"node","id":2,"lat":41.8827,"lon":-87.6233,"tags":{"name":"Cloud Gate","tourism":"artwork","artwork_type":"sculpture","wikidata":"Q1103024"}},
            {"type":"node","id":3,"lat":41.88,"lon":-87.63,"tags":{"name":"Siam","amenity":"restaurant","cuisine":"thai;noodle","opening_hours":"Mo-Su 11:00-22:00"}},
            {"type":"node","id":4,"lat":41.88,"lon":-87.63,"tags":{"amenity":"restaurant"}},
            {"type":"node","id":5,"lat":41.88,"lon":-87.63,"tags":{"name":"Private Park","leisure":"park","access":"private"}},
            {"type":"way","id":6,"center":{"lat":41.8794,"lon":-87.6290},"tags":{"name":"Field Building","building:architecture":"art_deco","wikidata":"Q5447050"}}]}""")
        answers["/wikipedia"] = ok("""{"query":{"pages":[
            {"pageid":10,"title":"Field Museum of Natural History","coordinates":[{"lat":41.8663,"lon":-87.617}],"description":"Natural history museum in Chicago, Illinois","length":60000,"pageprops":{"wikibase_item":"Q1122595"}},
            {"pageid":11,"title":"Buckingham Fountain","coordinates":[{"lat":41.8757,"lon":-87.6189}],"description":"Fountain in Chicago","length":15000},
            {"pageid":12,"title":"Jones College Prep High School","coordinates":[{"lat":41.8737,"lon":-87.6275}],"description":"School in Chicago"},
            {"pageid":13,"title":"Untold","coordinates":[{"lat":41.87,"lon":-87.62}]}]}}""")
        answers["/voyage"] = ok("""{"query":{"pages":[{"pageid":9,"title":"Chicago/Near South","revisions":[{"slots":{"main":{"content":${kotlinx.serialization.json.JsonPrimitive(javaClass.getResource("/voyage.txt")!!.readText())}}}}]}]}}""")
        answers["/wikidata"] = ok("""{"results":{"bindings":[
            {"item":{"value":"http://www.wikidata.org/entity/Q1103024"},"itemLabel":{"value":"Cloud Gate"},"itemDescription":{"value":"public sculpture by Anish Kapoor"},"atlas":{"value":"cloud-gate"},"where":{"value":"Point(-87.6233 41.8827)"}},
            {"item":{"value":"http://www.wikidata.org/entity/Q777"},"itemLabel":{"value":"Money Museum"},"itemDescription":{"value":"museum"},"atlas":{"value":"money-museum"},"where":{"value":"Point(-87.6315 41.8783)"},"article":{"value":"https://en.wikipedia.org/wiki/Money_Museum_%28Chicago%29"}},
            {"item":{"value":"http://www.wikidata.org/entity/Q778"},"itemLabel":{"value":"Q778"},"atlas":{"value":"nameless"},"where":{"value":"Point(-87.6315 41.8783)"}}]}}""")
    }

    @After fun stop() = server.shutdown()

    private fun find(keys: Keys = Keys(), spend: suspend (Int) -> Boolean = { true }) = runBlocking { finder.find(trip, keys, today, zone, spend = spend).last() }

    @Test fun `four free sources become one list`() {
        val found = find()
        assertEquals(emptyMap<Source, String>(), found.problems)
        assertEquals(emptySet<Source>(), found.waiting)
        assertEquals(setOf("Field Museum", "Cloud Gate", "Siam", "Field Building", "Buckingham Fountain", "Second City", "Lou Mitchell's", "Money Museum"), found.spots.map { it.name }.toSet())
        val field = found.spots.first { it.name == "Field Museum" }
        assertEquals(setOf(Source.OSM, Source.WIKIPEDIA, Source.WIKIVOYAGE), field.sources)
        assertEquals("osm:way/1", field.id)
        assertEquals(setOf("wiki:10", "voy:9/fieldmuseum"), field.also)
        assertEquals("natural history", field.details.single())
        assertEquals("Learn everything that dead things can teach us about the past. Home to Sue, the T-Rex, and more.", field.about)
        assertTrue(field.famous)
        val gate = found.spots.first { it.name == "Cloud Gate" }
        assertEquals("https://www.atlasobscura.com/places/cloud-gate", gate.atlasUrl)
        assertEquals(setOf("statue", "offbeat"), gate.details)
        assertEquals("Money Museum (Chicago)", found.spots.first { it.name == "Money Museum" }.article)
        assertEquals(setOf("art deco"), found.spots.first { it.name == "Field Building" }.details)
        assertEquals("Mo-Fr 05:30-15:00; Sa 07:00-15:00; Su 07:00-15:00", found.spots.first { it.name.startsWith("Lou") }.hours)
        assertEquals("thai", found.spots.first { it.name == "Siam" }.details.single())
    }

    @Test fun `an answer survives the same place arriving from another source`() {
        val early = Spot("wiki:10", "Field Museum of Natural History", Kind.MUSEUM, chicago)
        assertTrue(Taste(listOf(Opinion.of(early, Verdict.NO, narrow = true))).ruledOut(find().spots.first { it.name == "Field Museum" }))
    }

    @Test fun `results arrive as they come and failures are named`() {
        answers["/osm1"] = code(504); answers["/osm2"] = code(429); answers["/wikidata"] = code(500)
        val steps = runBlocking { finder.find(trip, Keys(), today, zone).toList() }
        assertEquals(6, steps.size)
        assertEquals(5, steps.first().waiting.size)
        assertEquals(mapOf(Source.OSM to "is busy", Source.ATLAS to "answered with an error (500)", Source.REGISTER to "answered with an error (500)"), steps.last().problems)
        assertTrue(steps.last().spots.any { it.name == "Field Museum of Natural History" })
    }

    @Test fun `an error inside a normal reply is not an empty answer`() {
        answers["/wikipedia"] = ok("""{"error":{"code":"cirrussearch-too-busy-error","info":"Search is currently too busy."}}""")
        assertEquals(mapOf(Source.WIKIPEDIA to "is busy"), find().problems)
    }

    @Test fun `a hundred miles brings in well-known places, with their hours`() {
        val near = answers["/osm1"]!!
        var busy = true
        answers["/osm1"] = {
            val q = java.net.URLDecoder.decode(bodies["/osm1"]!!, "UTF-8")
            if ("""nwr(around:500,41.31890,-88.99370)["wikidata"="Q760"]""" !in q) near()
            else if (busy) MockResponse().setResponseCode(504)
            else MockResponse().setBody("""{"elements":[{"type":"way","id":76,"center":{"lat":41.3189,"lon":-88.9937},"tags":{"name":"Starved Rock State Park","leisure":"nature_reserve","wikidata":"Q760","opening_hours":"Mo-Su 07:00-22:00"}}]}""")
        }
        answers["/osm2"] = code(504)
        answers["/wikipedia"] = ok("""{"query":{"pages":[
            {"pageid":20,"title":"Starved Rock State Park","coordinates":[{"lat":41.3189,"lon":-88.9937}],"description":"State park in Illinois","length":40000,"pageprops":{"wikibase_item":"Q760"}},
            {"pageid":21,"title":"Gateway Arch","coordinates":[{"lat":38.6247,"lon":-90.1848}],"description":"Monument in St. Louis","length":60000,"pageprops":{"wikibase_item":"Q761"}}]}}""")
        val wide = trip.copy(reach = 161.0)
        val steps = runBlocking { finder.find(wide, Keys(ticketmaster = "k"), today, zone).toList() }
        val first = steps.last()
        val rock = first.spots.single { it.name == "Starved Rock State Park" }
        assertNull(rock.hours)
        assertEquals("the map has not finished until it was asked about far places", Finder.BUSY, first.problems[Source.OSM])
        assertTrue(first.waiting.isEmpty() && steps.dropLast(1).all { Source.OSM in it.waiting })
        assertFalse("beyond reach", first.spots.any { it.name == "Gateway Arch" })

        val searches = asked.filter { it.requestUrl!!.encodedPath == "/wikipedia" }.map { it.requestUrl!!.queryParameter("gsrsearch")!! }
        assertEquals(listOf("nearcoord:25km", "nearcoord:161km"), searches.map { it.substringBefore(',') })
        assertTrue("a big city would use up all the room", "-nearcoord:25km," in searches[1])
        assertEquals("other towns have guides too", 2, asked.count { it.requestUrl!!.encodedPath == "/voyage" })
        assertTrue("towns would crowd out the rest", "-hastemplate:\"Infobox settlement\"" in searches[1] && "hastemplate" !in searches[0])
        assertTrue("geof:distance" in asked.first { it.requestUrl!!.encodedPath == "/wikidata" }.requestUrl!!.queryParameter("query")!!)
        assertEquals("161", asked.first { it.requestUrl!!.encodedPath == "/tm" }.requestUrl!!.queryParameter("radius"))

        busy = false
        asked.clear()
        val again = runBlocking { finder.find(wide, Keys(), today, zone, only = setOf(Source.OSM), known = first.spots).last() }
        assertEquals(emptyMap<Source, String>(), again.problems)
        assertEquals("only what was missing is asked for", 1, asked.size)
        assertEquals("Mo-Su 07:00-22:00", Merge.all(listOf(first.spots, again.spots)).single { it.name == "Starved Rock State Park" }.hours)
    }

    @Test fun `a map search that is too much is made closer in, once`() {
        val good = answers["/osm1"]!!
        val wide = "[bbox:41.65518,"
        answers["/osm1"] = { if (wide in java.net.URLDecoder.decode(bodies["/osm1"]!!, "UTF-8")) MockResponse().setBody("""{"elements":[],"remark":"runtime error: Query timed out"}""") else good() }
        answers["/osm2"] = code(504)
        val found = runBlocking { finder.find(trip.copy(reach = 25.0), Keys(), today, zone, only = setOf(Source.OSM)).last() }
        assertEquals(emptyMap<Source, String>(), found.problems)
        assertTrue(found.spots.any { "Field Museum" in it.name })
        assertEquals("one try at the full width on each server, then three parts closer in", 5, asked.size)
        asked.clear()
        runBlocking { finder.find(trip.copy(reach = 25.0), Keys(), today, zone, only = setOf(Source.OSM)).last() }
        assertEquals("already answered", 0, asked.size)
    }

    @Test fun `a map server that never answers counts as busy, and the one that does goes first`() {
        val good = answers["/osm1"]!!
        fun silent() = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE) }
        val quick = Http(okhttp3.OkHttpClient.Builder().readTimeout(java.time.Duration.ofMillis(300)).build(), retryDelays = emptyList())
        fun paths() = asked.map { it.requestUrl!!.encodedPath }
        answers["/osm1"] = silent(); answers["/osm2"] = good
        val patient = Finder(quick, endpoints, rest = 0)
        fun map(f: Finder) = runBlocking { f.find(trip, Keys(), today, zone, only = setOf(Source.OSM)).last() }
        assertEquals(emptyMap<Source, String>(), map(patient).problems)
        assertEquals("the silent one is waited for once", listOf("/osm1", "/osm2", "/osm2", "/osm2"), paths())
        answers["/osm2"] = silent()
        assertEquals(mapOf(Source.OSM to Finder.BUSY), map(Finder(quick, endpoints, rest = 0)).problems)
        // Dropped straight away is not the same as slow, but may well pass too.
        val dropped = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START) }
        answers["/osm1"] = dropped; answers["/osm2"] = dropped
        val problem = map(Finder(quick, endpoints, rest = 0)).problems[Source.OSM]
        assertTrue("$problem", problem in Finder.PASSING)
    }

    @Test fun `a battlefield is history, not a natural sight`() {
        assertEquals(Kind.HISTORIC, Sorting.of("State historic site in New York")!!.kind)
        assertEquals(Kind.HISTORIC, Sorting.of("Battlefield in New York, United States")!!.kind)
        val at = Point(42.93, -73.30)
        val google = Spot("g:1", "Bennington Battlefield State Historic Site", Kind.NATURE, at, setOf("nature reserve"), rating = 4.7, sources = setOf(Source.GOOGLE))
        val wiki = Spot("wiki:1", "Bennington Battlefield", Kind.LANDMARK, at, about = "United States historic place", sources = setOf(Source.WIKIPEDIA))
        val field = Merge.all(listOf(listOf(wiki), listOf(google))).single()
        assertEquals(Kind.HISTORIC, field.kind)
        assertEquals(setOf("battlefield"), field.details)
        assertEquals(4.7, field.rating!!, 0.0)
        fun kind(name: String, kind: Kind) = Merge.all(listOf(listOf(Spot("x", name, kind, at)))).single().kind
        assertEquals(Kind.HISTORIC, kind("Saratoga National Historical Park", Kind.PARK))
        assertEquals(Kind.MUSEUM, kind("Clermont State Historic Site", Kind.MUSEUM))
        assertEquals(Kind.NATURE, kind("Starved Rock State Park", Kind.NATURE))
    }

    @Test fun `a busy map server is passed over for the next`() {
        val good = answers["/osm1"]!!
        answers["/osm1"] = ok("""{"elements":[],"remark":"runtime error: Query timed out"}"""); answers["/osm2"] = good
        assertEquals(emptyMap<Source, String>(), find().problems)
        assertTrue(java.net.URLDecoder.decode(bodies["/osm2"]!!, "UTF-8").contains("[bbox:41.79007,-87.75078,41.96993,-87.50922]"))
    }

    @Test fun `part of the map is better than none, and a busy server is asked again`() {
        val good = answers["/osm1"]!!
        val turns = java.util.concurrent.atomic.AtomicInteger()
        answers["/osm1"] = { if (turns.getAndIncrement() in setOf(0, 2, 3)) MockResponse().setResponseCode(504) else good() }
        answers["/osm2"] = code(504)
        val steps = runBlocking { finder.find(trip, Keys(), today, zone, only = setOf(Source.OSM)).toList() }
        assertEquals("each part shows as it comes", listOf(setOf(Source.OSM), setOf(Source.OSM), setOf(Source.OSM), emptySet()), steps.map { it.waiting })
        assertTrue(steps[1].spots.any { it.name == "Field Museum" })
        assertEquals("one part never came, so the whole is not finished", mapOf(Source.OSM to Finder.BUSY), steps.last().problems)
        assertTrue(steps.last().spots.any { it.name == "Field Museum" })
        asked.clear()
        assertEquals(emptyMap<Source, String>(), runBlocking { finder.find(trip, Keys(), today, zone, only = setOf(Source.OSM)).last() }.problems)
        assertEquals("only the missing part is asked for again", 1, asked.size)
        assertEquals("nothing twice", steps.last().spots.size, steps.last().spots.map { it.id }.toSet().size)
    }

    @Test fun `a server that names its wait is given it, within reason`() = runBlocking {
        val http = Http(retryDelays = listOf(1))
        val turns = java.util.concurrent.atomic.AtomicInteger()
        answers["/slow"] = { if (turns.getAndIncrement() == 0) MockResponse().setResponseCode(429).setHeader("Retry-After", "1") else MockResponse().setBody("{}") }
        val start = System.nanoTime()
        http.json(server.url("/slow"))
        assertTrue(System.nanoTime() - start >= 1_000_000_000)
        answers["/later"] = { turns.incrementAndGet(); MockResponse().setResponseCode(429).setHeader("Retry-After", "3600") }
        turns.set(0)
        assertThrows(HttpException::class.java) { runBlocking { http.json(server.url("/later")) } }
        assertEquals("not worth waiting for", 1, turns.get())
    }

    @Test fun `logos are not photos`() {
        assertEquals("https://x/a/960px-Tower_%28cropped%29.jpg?utm_source=x", Wikipedia.photo("https://x/a/960px-Tower_%28cropped%29.jpg?utm_source=x"))
        assertNull(Wikipedia.photo("https://x/Field_Museum_logo.png?utm_source=x")); assertNull(Wikipedia.photo("https://x/300px-Flag.svg.png")); assertNull(Wikipedia.photo(null))
    }

    @Test fun `a Google key adds ratings and hours that are not kept`() {
        answers["/google/"] = ok("""{"places":[{"id":"ChIJ1","displayName":{"text":"Field Museum"},"location":{"latitude":41.8662,"longitude":-87.6170},"types":["museum","tourist_attraction"],"primaryType":"museum","businessStatus":"OPERATIONAL","rating":4.7,"userRatingCount":28000,
            "regularOpeningHours":{"periods":[{"open":{"day":1,"hour":9,"minute":0},"close":{"day":1,"hour":17,"minute":0}},{"open":{"day":5,"hour":18,"minute":0},"close":{"day":6,"hour":0,"minute":0}}]}},
            {"id":"ChIJ2","displayName":{"text":"Gone"},"location":{"latitude":41.8,"longitude":-87.6},"types":["museum"],"businessStatus":"CLOSED_PERMANENTLY"}]}""")
        var spent = 0
        val found = find(Keys(google = "secret")) { spent += it; true }
        val field = found.spots.single { "Field Museum" in it.name }
        assertEquals(4.7, field.rating!!, 0.0)
        assertEquals("Su off; Mo 09:00-17:00; Tu off; We off; Th off; Fr 18:00-24:00; Sa off", field.hours)
        assertNotNull(Hours.parse(field.hours))
        assertTrue(found.spots.none { it.name == "Gone" })
        assertEquals(6, spent)
        val request = asked.first { it.path!!.contains("searchNearby") }
        assertEquals("/google/places:searchNearby", request.path)
        assertEquals("secret", request.getHeader("X-Goog-Api-Key"))
        assertEquals("AB12", request.getHeader("X-Android-Cert"))
        assertFalse("costs more", request.getHeader("X-Goog-FieldMask")!!.contains("editorialSummary"))
        val kept = field.forKeeping()
        assertNull(kept.rating); assertNull(kept.hours); assertEquals("ChIJ1", kept.googleId)
        assertEquals("Google was skipped, because this month's free searches are used up", "Google " + find(Keys(google = "secret")) { false }.problems[Source.GOOGLE])
    }

    @Test fun `looking farther than Google can does not cost more`() {
        answers["/google/"] = ok("""{"places":[{"id":"ChIJ1","displayName":{"text":"Field Museum"},"location":{"latitude":41.8662,"longitude":-87.6170},"types":["museum"],"primaryType":"museum","rating":4.7}]}""")
        var spent = 0
        for (reach in listOf(50.0, 81.0, 161.0)) {
            val found = runBlocking { finder.find(trip.copy(reach = reach), Keys(google = "k"), today, zone, only = setOf(Source.GOOGLE)) { spent += it; true }.last() }
            assertEquals(4.7, found.spots.single().rating!!, 0.0)
        }
        assertEquals(6, spent)
        assertEquals("50000.0", Json.parseToJsonElement(bodies["/google/places:searchNearby"]!!)["locationRestriction"]["circle"]["radius"].text())
        // Somewhere else is a new search.
        runBlocking { finder.find(trip.copy(reach = 81.0, area = trip.area.copy(at = Point(43.04, -87.91))), Keys(google = "k"), today, zone, only = setOf(Source.GOOGLE)) { spent += it; true }.last() }
        assertEquals(12, spent)
    }

    @Test fun `a refused key says why`() {
        answers["/google/"] = code(403, """{"error":{"message":"Places API (New) has not been used in project 1 before or it is disabled."}}""")
        answers["/tm"] = code(401, """{"fault":{"faultstring":"Invalid ApiKey"}}""")
        val found = find(Keys("bad", "bad"))
        assertEquals("did not accept the key: Places API (New) has not been used in project 1 before or it is disabled.", found.problems[Source.GOOGLE])
        assertEquals("did not accept the key: Invalid ApiKey", found.problems[Source.TICKETMASTER])
        assertEquals("one refusal is enough", 1, asked.count { it.path!!.contains("searchNearby") })
        assertTrue(found.spots.isNotEmpty())
        answers["/google/"] = code(429)
        assertEquals("has reached a limit set for your key", find(Keys("k")).problems[Source.GOOGLE])
    }

    @Test fun `events within the dates`() {
        fun event(id: String, name: String, extra: String = "", status: String = "onsale") = """{"id":"$id","name":"$name","url":"https://t/$id","dates":{"start":{"localDate":"2026-12-29","localTime":"20:00:00","timeTBA":false},"status":{"code":"$status"}},
            "classifications":[{"segment":{"name":"Music"},"genre":{"name":"Jazz"}}],"_embedded":{"venues":[{"name":"Green Mill","location":{"latitude":"41.9691","longitude":"-87.6599"}}]}$extra}"""
        answers["/tm"] = ok("""{"_embedded":{"events":[${event("1", "Big Band Night", ""","priceRanges":[{"min":15.0,"currency":"USD"}]""")},${event("2", "Off", status = "cancelled")},${event("3", "Parking: Big Band Night")}]}}""")
        val gig = find(Keys(ticketmaster = "k")).spots.single { it.kind == Kind.CONCERT }
        assertEquals("Big Band Night", gig.name)
        assertEquals(Showing("2026-12-29", "20:00", "Green Mill", "From $15"), gig.showing)
        assertEquals(setOf("jazz"), gig.details)
        val url = asked.first { it.path!!.startsWith("/tm") }.requestUrl!!
        assertEquals("2026-12-28T06:00:00Z", url.queryParameter("startDateTime"))
        assertEquals("2026-12-31T06:00:00Z", url.queryParameter("endDateTime"))
    }

    @Test fun `towns by name`() = runBlocking {
        answers["/geo"] = ok("""{"results":[{"name":"Portland","latitude":45.5,"longitude":-122.7,"admin1":"Oregon","country":"United States","country_code":"US","timezone":"America/Los_Angeles"},{"name":"Portland","latitude":43.7,"longitude":-70.3,"admin1":"Maine","country":"United States","country_code":"US","timezone":"America/New_York"}]}""")
        assertEquals("America/New_York", finder.meteo.search("Portland, Maine").single().zone)
        assertEquals(2, finder.meteo.search("Portland").size)
        assertEquals("Maine, United States", finder.meteo.search("portland, me").last().region)
    }

    @Test fun `visited places are recognized`() = runBlocking {
        val spots = listOf(
            Spot("a", "Corner Cafe", Kind.CAFE, Point(41.8800, -87.6300)), Spot("d", "Lecture Hall", Kind.THEATER, Point(41.87985, -87.6240), fame = 0.1), Spot("b", "Art Institute of Chicago", Kind.MUSEUM, Point(41.8796, -87.6237), fame = 0.35), Spot("c", "Lincoln Park", Kind.PARK, Point(41.9210, -87.6340)),
        )
        fun been(lat: Double, lon: Double, name: String? = null) = Been(Point(lat, lon), 1, 0, name = name)
        assertEquals("a", Finder.match(been(41.8801, -87.6301), spots)!!.id)
        assertEquals("b", Finder.match(been(41.8806, -87.6240, "The Art Institute of Chicago"), spots)!!.id)
        assertEquals("a hall inside a museum is part of it", "b", Finder.match(been(41.8802, -87.6238), spots)!!.id)
        assertEquals("inside a large park", "c", Finder.match(been(41.9255, -87.6340), spots)!!.id)
        assertNull(Finder.match(been(41.9500, -87.7000), spots))
    }

    @Test fun `names of the same place`() {
        assertTrue(Merge.alike("Art Institute", "The Art Institute of Chicago"))
        assertTrue(Merge.alike("Café Ba-Ba-Reeba", "Cafe Ba Ba Reeba"))
        assertFalse(Merge.alike("Lincoln Park", "Lincoln Park Zoo"))
        assertFalse(Merge.alike("Navy Pier", "Pier Park"))
    }

    @Test fun `closed restaurants with old articles are dropped, and long names are shortened`() {
        fun spot(name: String, kind: Kind, source: Source, item: String?) = Spot("$source$name", name, kind, Point(41.9, -87.6), item = item, sources = setOf(source))
        val map = listOf(spot("Lincoln (Abraham) Park", Kind.PARK, Source.OSM, "Q1"), spot("Maxim's", Kind.RESTAURANT, Source.OSM, "Q2"), spot("Site of Fort Dearborn", Kind.MONUMENT, Source.OSM, "Q3"), spot("Field Museum", Kind.MUSEUM, Source.OSM, "Q4"))
        val articles = listOf(spot("Lincoln Park", Kind.PARK, Source.WIKIPEDIA, "Q1"), spot("Maxim's", Kind.RESTAURANT, Source.WIKIPEDIA, "Q2"), spot("Fort Dearborn", Kind.HISTORIC, Source.WIKIPEDIA, "Q3"), spot("Field Museum of Natural History", Kind.MUSEUM, Source.WIKIPEDIA, "Q4"), spot("Sixteen", Kind.RESTAURANT, Source.WIKIPEDIA, "Q5"))
        assertEquals(listOf("Lincoln Park", "Maxim's", "Site of Fort Dearborn", "Field Museum"), Merge.all(listOf(map, articles)).map { it.name })
    }

    @Test fun `map entries that are not outings are dropped`() {
        assertNull(Sorting.ofTags(mapOf("name" to "Klipspringer", "tourism" to "attraction", "attraction" to "animal")))
        assertNull(Sorting.ofTags(mapOf("name" to "Gage Park Branch Library", "amenity" to "library", "wikidata" to "Q1")))
        assertEquals(Kind.LIBRARY, Sorting.ofTags(mapOf("name" to "Harold Washington Library Center", "amenity" to "library"))!!.kind)
        assertEquals(setOf("boat tour"), Sorting.ofTags(mapOf("name" to "Odyssey", "tourism" to "attraction", "amenity" to "ferry_terminal"))!!.details)
    }

    @Test fun `short descriptions are sorted`() {
        fun kind(s: String) = Sorting.of(s)?.let { it.kind to it.details.firstOrNull() }
        assertEquals(Kind.MUSEUM to "art", kind("Art museum in Chicago, Illinois"))
        assertEquals(Kind.WORSHIP to "church", kind("Cathedral in Paris, France"))
        assertEquals(Kind.LANDMARK to "art deco", kind("Art Deco office building in Chicago"))
        assertEquals(Kind.MUSEUM to "history", kind("Former prison, now a history museum"))
        assertNull(kind("Private university in Chicago")); assertNull(kind("Demolished theater in Chicago")); assertNull(kind("American politician"))
        assertNull(kind("Metro station in Paris"))
        // Taken from real descriptions that were once sorted wrongly.
        assertEquals(Kind.WORSHIP to "church", kind("Roman Catholic church in Chicago, Illinois"))
        assertEquals(Kind.HISTORIC to "archaeology", kind("Roman amphitheatre in Paris, France"))
        assertEquals(Kind.THEATER to null, kind("Theater in Millennium Park, Chicago, Illinois, United States"))
        assertEquals(Kind.RESTAURANT to null, kind("Restaurant included in the Millennium Park, Chicago"))
        assertEquals(Kind.GALLERY to "arts center", kind("Arts center located across the Polish Triangle in Wicker Park, Chicago"))
        assertEquals(Kind.ART to null, kind("Interactive work of public art in Chicago, USA"))
        assertEquals(Kind.CINEMA to null, kind("Movie palace in Chicago, Illinois"))
        assertEquals(Kind.LANDMARK to "stadium", kind("Baseball park in Chicago, Illinois"))
        assertEquals(Kind.LANDMARK to null, kind("Former Carson, Pirie, Scott & Co. building in the Loop"))
        for (s in listOf("1903 building fire in Chicago, Illinois", "Canceled building in Chicago, Illinois", "Theater in Chicago, Illinois (1857–1984)", "Street in Paris, France", "Chicago White Sox baseball park (1910–1990)", "Theatre of the Paris Opera from 1821 to 1873", "Former theatre in Paris, France", "French fashion house", "Opera house in Chicago destroyed in 1871 great fire", "Mixed use supertall tower awaiting construction in Chicago", "Lower house of the French Parliament", "Private music conservatory in Paris, France", "Fortress in Paris (1370 – 1789)")) assertNull(s, kind(s))
        assertEquals(Kind.WORSHIP to "church", kind("Cathedral in Paris, France, built 1163–1345"))
        assertEquals(Kind.WORSHIP to "church", kind("Church in Dresden, Germany, destroyed in 1945 and rebuilt"))
        assertEquals(Kind.MUSEUM to null, kind("French museum and former home of several artists, including Renoir and Valadon"))
        assertTrue(Sorting.ordinary("Office building in Chicago, Illinois")); assertFalse(Sorting.ordinary("Tower in Paris, France"))
    }
}
