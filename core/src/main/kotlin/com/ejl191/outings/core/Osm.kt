package com.ejl191.outings.core

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import kotlin.math.cos

/** Decides what a place is from its tags, or from a few words about it. */
internal object Sorting {
    class Found(val kind: Kind, vararg details: String?) { val details: Set<String> = details.filterNotNull().toSet() }

    private val subjects = listOf(
        "natural history" to "natural history|dinosaur|fossil", "military" to "military|war|army|naval|navy|battle|submarine", "aviation" to "aviation|air and space|aerospace|aircraft|air museum|flight",
        "railway" to "rail|railway|railroad|train|tram|streetcar", "maritime" to "maritime|shipwreck|seaport", "children's" to "children|kids", "science" to "science|industry|technology|computer|planetarium",
        "car" to "automobile|motor|car museum|classic cars", "music" to "music|jazz|blues|guitar", "sports" to "sport|sports|baseball|football|hockey|olympic",
        "art" to "art|arts|sculpture|photography|paintings", "design" to "design|architecture|fashion|textile", "history" to "history|historical|heritage|local|folk|immigration|ethnographic",
    ).map { (word, pattern) -> word to Regex("""\b(?:$pattern)\b""", RegexOption.IGNORE_CASE) }

    /** What a museum is about, from its name or description. */
    fun subject(text: String): String? = subjects.firstOrNull { it.second.containsMatchIn(text) }?.first

    private val cuisines = mapOf(
        "coffee_shop" to "coffee", "burger" to "burgers", "steak_house" to "steakhouse", "bbq" to "barbecue", "ice_cream" to "ice cream", "middle_eastern" to "middle eastern",
        "fish_and_chips" to "seafood", "fish" to "seafood", "ramen" to "japanese", "tacos" to "mexican", "tex-mex" to "mexican",
    )

    fun cuisine(tag: String?): String? = tag?.split(';', ',')?.firstOrNull()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it !in setOf("regional", "local", "international", "yes") }
        ?.let { cuisines[it] ?: it.replace('_', ' ') }

    fun ofTags(t: Map<String, String>): Found? {
        val name = t["name"].orEmpty()
        val tourism = t["tourism"]
        val historic = t["historic"]?.takeIf { it != "no" }
        val leisure = t["leisure"]
        val natural = t["natural"]
        val amenity = t["amenity"]
        val known = "wikidata" in t || "wikipedia" in t
        val deco = "art deco".takeIf { t["building:architecture"].orEmpty().contains("deco") || t["architect:style"].orEmpty().contains("deco") }
        // Something shut for good can stay on the map for years.
        if (t.keys.any { it.startsWith("disused:") || it.startsWith("abandoned:") || it == "demolished" } && tourism == null) return null
        if (t["access"] in setOf("private", "no")) return null
        // Zoos are mapped down to each animal, and big cities down to each branch library.
        if (t["attraction"] == "animal" || amenity == "library" && "branch" in name.lowercase()) return null
        return when {
            tourism == "museum" && historic == "ship" || historic == "ship" -> Found(Kind.HISTORIC, "ship")
            tourism == "museum" -> Found(Kind.MUSEUM, t["museum"]?.replace('_', ' ')?.takeIf { it in subjects.map { s -> s.first } } ?: subject(name + " " + t["subject"].orEmpty()), deco)
            tourism == "gallery" -> if ("museum" in name.lowercase()) Found(Kind.MUSEUM, "art") else Found(Kind.GALLERY)
            tourism == "aquarium" -> Found(Kind.ZOO, "aquarium")
            tourism == "zoo" -> Found(Kind.ZOO, "zoo")
            tourism == "theme_park" -> Found(Kind.THEME_PARK)
            leisure == "water_park" -> Found(Kind.THEME_PARK, "water park")
            t["man_made"] == "lighthouse" -> Found(Kind.LANDMARK, "lighthouse")
            t["man_made"] == "observatory" || t["man_made"] == "telescope" && known -> Found(Kind.CURIOSITY, "observatory")
            amenity == "planetarium" -> Found(Kind.MUSEUM, "planetarium")
            historic == "castle" || historic == "palace" -> Found(Kind.HISTORIC, "castle")
            historic == "fort" -> Found(Kind.HISTORIC, "fort")
            historic == "city_gate" || historic == "citywalls" -> Found(Kind.HISTORIC, "city gate")
            historic == "ruins" -> Found(Kind.HISTORIC, "ruins")
            historic == "archaeological_site" -> Found(Kind.HISTORIC, "archaeology")
            historic == "manor" || historic == "house" -> Found(Kind.HISTORIC, "house", deco)
            historic == "monument" || historic == "memorial" && (known || tourism == "attraction") -> Found(Kind.MONUMENT)
            waterfall(t) -> Found(Kind.NATURE, "waterfall")
            natural == "cave_entrance" -> Found(Kind.NATURE, "cave")
            natural == "hot_spring" -> Found(Kind.SPA, "hot spring")
            natural == "peak" || natural == "volcano" -> Found(Kind.NATURE, "peak")
            natural == "arch" || natural == "geyser" || natural == "glacier" -> Found(Kind.NATURE)
            natural == "beach" || leisure == "beach_resort" -> Found(Kind.BEACH)
            t["boundary"] == "national_park" -> Found(Kind.NATURE, "national park")
            leisure == "nature_reserve" -> Found(Kind.NATURE, "nature reserve")
            leisure == "garden" -> Found(Kind.GARDEN)
            leisure == "park" -> if (Regex("""\bgardens?\b""", RegexOption.IGNORE_CASE).containsMatchIn(name)) Found(Kind.GARDEN) else Found(Kind.PARK)
            leisure == "bowling_alley" -> Found(Kind.PLAY, "bowling")
            leisure == "miniature_golf" -> Found(Kind.PLAY, "mini golf")
            leisure == "escape_game" -> Found(Kind.PLAY, "escape room")
            leisure == "amusement_arcade" -> Found(Kind.PLAY, "arcade")
            leisure == "ice_rink" -> Found(Kind.PLAY, "ice skating")
            t["sport"] == "climbing" && leisure == "sports_centre" -> Found(Kind.PLAY, "climbing")
            leisure == "sauna" || amenity == "public_bath" || leisure == "spa" || t["shop"] == "spa" -> Found(Kind.SPA, "sauna".takeIf { leisure == "sauna" })
            amenity == "theatre" -> Found(Kind.THEATER, deco)
            amenity == "arts_centre" -> Found(Kind.GALLERY, "arts center")
            amenity == "cinema" -> Found(Kind.CINEMA, deco)
            amenity == "marketplace" -> Found(Kind.MARKET)
            amenity == "library" -> Found(Kind.LIBRARY)
            amenity == "place_of_worship" -> Found(Kind.WORSHIP, when (t["religion"]) { "christian" -> "church"; "muslim" -> "mosque"; "jewish" -> "synagogue"; "buddhist", "hindu", "sikh", "taoist", "shinto" -> "temple"; else -> null })
            tourism == "viewpoint" -> Found(Kind.VIEWPOINT)
            tourism == "artwork" -> Found(Kind.ART, when (t["artwork_type"]) { "mural", "graffiti" -> "mural"; "statue", "sculpture", "bust" -> "statue"; else -> null })
            t["craft"] == "winery" || t["shop"] == "wine" && "winery" in name.lowercase() -> Found(Kind.BREWERY, "winery")
            t["craft"] == "brewery" || t["microbrewery"] == "yes" -> Found(Kind.BREWERY, "brewery")
            t["craft"] == "distillery" -> Found(Kind.BREWERY, "distillery")
            amenity == "restaurant" -> Found(Kind.RESTAURANT, cuisine(t["cuisine"]))
            amenity == "cafe" -> Found(Kind.CAFE, cuisine(t["cuisine"]))
            amenity == "ice_cream" -> Found(Kind.SWEETS, "ice cream")
            amenity == "nightclub" -> Found(Kind.BAR, "nightclub")
            amenity == "bar" || amenity == "biergarten" -> Found(Kind.BAR)
            amenity == "pub" -> Found(Kind.BAR, "pub")
            t["shop"] == "bakery" || t["shop"] == "pastry" || t["shop"] == "confectionery" -> Found(Kind.SWEETS)
            t["shop"] == "chocolate" -> Found(Kind.SWEETS, "chocolate")
            t["shop"] == "books" -> Found(Kind.SHOP, "bookshop")
            t["shop"] == "antiques" -> Found(Kind.SHOP, "antiques")
            t["shop"] == "music" -> Found(Kind.SHOP, "records")
            tourism == "attraction" && amenity == "ferry_terminal" -> Found(Kind.LANDMARK, "boat tour")
            tourism == "attraction" -> of(name) ?: Found(Kind.LANDMARK, deco)
            historic != null && known -> Found(Kind.HISTORIC, deco)
            deco != null -> Found(Kind.LANDMARK, deco)
            else -> null
        }
    }

    private fun waterfall(t: Map<String, String>) = t["waterway"] == "waterfall" || t["natural"] == "waterfall"

    private val phrases: List<Pair<Regex, (String) -> Found>> = listOf<Pair<String, (String) -> Found>>(
        // Gone, or never a place at all.
        "demolished|defunct|destroyed|proposed|unbuilt|cancel+ed|planned|murder|attack|shooting|fictional|fire|riots?|battle|bombing|disaster|crash|massacre|robbery|assassination|exhibition of|insurrection|storming|organi[sz]ation of|council of|diocese|archdiocese|predecessor|objects|(?:fashion|upper|lower|guest|publishing|auction) house|music conservatory" to { _ -> throw NoSuchElementException() },
        "museum" to { s -> Found(Kind.MUSEUM, subject(s)) },
        "battlefields?|battleground" to { _ -> Found(Kind.HISTORIC, "battlefield") }, "(?:state|national|provincial) historic(?:al)? park|historic(?:al)? sites?" to { _ -> Found(Kind.HISTORIC) },
        // Real, but not somewhere to visit, whatever else the words suggest.
        "school|university|college|company|hospital|railway station|metro station|train station|bus|airport|neighbou?rhood|district|suburb|census|community area|street in|road in|highway|constituency|hotel|embassy|newspaper|radio|television|team|club|organi[sz]ation|building project|shopping (?:mall|center|centre)" to { _ -> throw NoSuchElementException() },
        "movie palace|cinema" to { _ -> Found(Kind.CINEMA) }, "baseball park|ballpark|stadium|arena|velodrome" to { _ -> Found(Kind.LANDMARK, "stadium") },
        "art gallery|gallery" to { _ -> Found(Kind.GALLERY) }, "arts? (?:center|centre)|cultural (?:center|centre)" to { _ -> Found(Kind.GALLERY, "arts center") },
        "aquarium" to { _ -> Found(Kind.ZOO, "aquarium") }, "zoo|safari park|wildlife park" to { _ -> Found(Kind.ZOO, "zoo") },
        "amusement park|theme park" to { _ -> Found(Kind.THEME_PARK) }, "water park" to { _ -> Found(Kind.THEME_PARK, "water park") },
        "botanical|arboretum|gardens?|conservatory" to { _ -> Found(Kind.GARDEN) },
        "national park" to { _ -> Found(Kind.NATURE, "national park") }, "waterfalls?" to { _ -> Found(Kind.NATURE, "waterfall") }, "caves?|cavern" to { _ -> Found(Kind.NATURE, "cave") },
        "nature reserve|nature preserve|protected area|wildlife refuge|state park|canyon|gorge" to { _ -> Found(Kind.NATURE, "nature reserve") },
        "mountain|hill|peak|volcano" to { _ -> Found(Kind.NATURE, "peak") }, "beach" to { _ -> Found(Kind.BEACH) },
        "park" to { _ -> Found(Kind.PARK) }, "castle|palace|château" to { _ -> Found(Kind.HISTORIC, "castle") }, "fort|fortress|city walls?" to { _ -> Found(Kind.HISTORIC, "fort") },
        "ruins?|ruined" to { _ -> Found(Kind.HISTORIC, "ruins") }, "archaeological|roman(?! catholic)|prehistoric" to { _ -> Found(Kind.HISTORIC, "archaeology") },
        "lighthouse" to { _ -> Found(Kind.LANDMARK, "lighthouse") }, "ship|submarine" to { _ -> Found(Kind.HISTORIC, "ship") },
        "cemetery|graveyard|catacombs?|mausoleum" to { _ -> Found(Kind.HISTORIC, "cemetery") },
        "church|cathedral|basilica|chapel|abbey|monastery" to { _ -> Found(Kind.WORSHIP, "church") }, "mosque" to { _ -> Found(Kind.WORSHIP, "mosque") }, "synagogue" to { _ -> Found(Kind.WORSHIP, "synagogue") },
        "temple|shrine|pagoda" to { _ -> Found(Kind.WORSHIP, "temple") },
        "sculpture|statue" to { _ -> Found(Kind.ART, "statue") }, "mural" to { _ -> Found(Kind.ART, "mural") }, "artwork|public art|installation" to { _ -> Found(Kind.ART) },
        "monument|memorial|obelisk|triumphal arch" to { _ -> Found(Kind.MONUMENT) },
        "theat(?:er|re)|opera house|concert hall|performing arts" to { _ -> Found(Kind.THEATER) },
        "market" to { _ -> Found(Kind.MARKET) }, "library" to { _ -> Found(Kind.LIBRARY) }, "observatory" to { _ -> Found(Kind.CURIOSITY, "observatory") }, "bookstore|bookshop" to { _ -> Found(Kind.SHOP, "bookshop") },
        "restaurant|diner|steakhouse" to { _ -> Found(Kind.RESTAURANT) }, "bar|pub|tavern|saloon" to { _ -> Found(Kind.BAR) }, "brewery" to { _ -> Found(Kind.BREWERY, "brewery") },
        "historic house|mansion|manor|house" to { _ -> Found(Kind.HISTORIC, "house") }, "bridge" to { _ -> Found(Kind.LANDMARK, "bridge") }, "square|plaza" to { _ -> Found(Kind.LANDMARK, "square") },
        "skyscraper|tower" to { _ -> Found(Kind.LANDMARK, "tower") }, "landmark|historic|tourist attraction|building|fountain|pier" to { _ -> Found(Kind.LANDMARK) },
    ).map { Regex("""\b(?:${it.first})\b""", RegexOption.IGNORE_CASE) to it.second }

    /** "(1857–1984)", "from 1821 to 1873", "destroyed in 1871" or "former theater". A former bank building may still stand, but a former theater has no shows. */
    private val closed = Regex("""\(\s*\d{4}\s*[–-]\s*\d{4}\s*\)|\bfrom \d{4} to \d{4}\b|\bformer (?:\w+ ){0,2}(?:theat(?:er|re)|cinema|stadium|arena|museum|restaurant|nightclub|zoo|park|market)\b|\b(?:demolished|defunct|destroyed|unbuilt|(?:awaiting|under) construction)\b""", RegexOption.IGNORE_CASE)
    private val place = Regex(""" (?:in|at|within|near|on|included in|inside|located) """, RegexOption.IGNORE_CASE)
    private fun read(text: String): Found? = phrases.firstOrNull { it.first.containsMatchIn(text) }?.second?.invoke(text)

    /** Whether the words say that it has ended or was never built. */
    fun over(text: String) = closed.containsMatchIn(text) || phrases.first().first.containsMatchIn(text)

    /** Offices and flats, which can have long articles without being much to look at. */
    fun ordinary(text: String): Boolean = Regex("""\b(?:skyscraper|office|commercial|residential|apartment|condominium|high-rise|tower block|building|stadium|arena|ballpark|baseball park)s?\b""", RegexOption.IGNORE_CASE).containsMatchIn(text.split(place, 2).first())

    /** "Bennington Battlefield State Historic Site" is there for its history, even where it is run or mapped as a park. */
    fun storied(s: Spot): Spot {
        if (s.kind !in setOf(Kind.PARK, Kind.NATURE, Kind.LANDMARK, Kind.CURIOSITY) || !history.containsMatchIn(s.name)) return s
        return s.copy(kind = Kind.HISTORIC, details = listOfNotNull("battlefield".takeIf { "battle" in s.name.lowercase() }).toSet() + s.details.filter { it == "offbeat" || it == "free" })
    }
    private val history = Regex("""\b(?:battlefields?|battleground|(?:state|national|provincial) historic(?:al)? park|historic(?:al)? site)\b""", RegexOption.IGNORE_CASE)

    /** Reads a short description such as "Art museum in Chicago, Illinois". Null when it is not somewhere to go. */
    fun of(text: String): Found? = try {
        if (closed.containsMatchIn(text) && !Regex("""\b(?:now|today|rebuilt|restored|reconstructed)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) throw NoSuchElementException()
        // "Theater in Millennium Park" is a theater, so what comes before the "in" is read first.
        val head = text.split(place, 2).first()
        read(head) ?: read(text)
    } catch (_: NoSuchElementException) {
        null
    }?.let { f -> if ("deco" in text.lowercase()) Found(f.kind, *(f.details + "art deco").toTypedArray()) else f }
}

/** Up to this many kilometers everything is searched for. Farther out there is too much of it, so only places somebody has written about are. */
const val EVERYTHING = 25.0

/** A map server gave up partway through a search. */
internal class OutOfTime(message: String) : IOException(message)

/** OpenStreetMap, through its Overpass search service. Volunteers run it, so a busy server is passed over for the next, and asked again later. */
class Osm(private val http: Http, private val at: Endpoints, /** Busy servers say to come back in ten seconds. */ private val rest: Long = 10_000) {
    private val answered: MutableMap<String, List<Spot>> = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, List<Spot>>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<Spot>>) = size > 8
    })

    /** Asks in three light parts, because one large search is often turned away. [so] is given what has been found after each. */
    suspend fun around(center: Point, km: Double, so: suspend (List<Spot>) -> Unit = {}): List<Spot> {
        val found = mutableListOf<Spot>()
        var problem: IOException? = null
        var reach = km
        for ((i, query) in queries(center, km).withIndex()) {
            try {
                val part = try {
                    ask(if (reach < km) queries(center, reach)[i] else query)
                } catch (e: OutOfTime) {
                    if (reach <= SURE) throw e
                    // Around a big city a slow server cannot get through it all, so settle for what is closer.
                    reach = SURE
                    ask(queries(center, reach)[i])
                }
                answered[query] = part
                found += part.filter { center.to(it.at) <= km }
                so(found.distinctBy { it.id })
            } catch (e: IOException) {
                problem = e
            }
        }
        // What was found has been passed on already, so it still counts.
        problem?.let { throw it }
        return found.distinctBy { it.id }
    }

    /** Hours and addresses for places known from elsewhere. Looking near each one is quick, unlike searching a wide area or the whole map for them. */
    suspend fun known(spots: List<Spot>): List<Spot> {
        val parts = spots.mapNotNull { s -> s.item?.let { "nwr(around:500,${coord(s.at.latitude)},${coord(s.at.longitude)})[\"wikidata\"=\"$it\"][\"name\"];" } }
        if (parts.isEmpty()) return emptyList()
        val query = "[out:json][timeout:25][maxsize:67108864];(${parts.joinToString("")});out center ${parts.size * 4};"
        return ask(query)
    }

    /** Parts that were answered are not asked for again when the whole is tried once more. */
    private suspend fun ask(query: String): List<Spot> = answered[query] ?: search(query).also { answered[query] = it }

    /** The mapped place at each of these points, for telling what somebody visited, and any place with one of these [names] near its point. */
    suspend fun identify(points: List<Point>, names: List<Pair<String, Point>> = emptyList()): List<Spot> {
        if (points.isEmpty() && names.isEmpty()) return emptyList()
        // Whole names are looked up at once. Anything looser means reading every name in a city.
        val named = names.joinToString("") { (name, p) ->
            val c = "${coord(p.latitude)},${coord(p.longitude)}"
            setOf(name, name.removePrefix("The ")).map { it.replace("\\", "\\\\").replace("\"", "\\\"") }.joinToString("") { n -> """nwr(around:${(Saved.OUT * 1000).toInt()},$c)["name"="$n"];nwr(around:${(Saved.OUT * 1000).toInt()},$c)["name:en"="$n"];""" }
        }
        val parts = points.joinToString("") { p ->
            val c = "${coord(p.latitude)},${coord(p.longitude)}"
            """nwr(around:80,$c)["name"][~"^(tourism|historic|leisure|natural|amenity|craft|man_made)$"~"."];is_in($c)->.a;wr(pivot.a)["name"][~"^(tourism|leisure|natural|boundary)$"~"."];"""
        }
        return search("[out:json][timeout:40];($parts$named);out center 3000;")
    }

    /** Whichever server answered last goes first, so that one that is down is not waited for each time. */
    @Volatile private var good: HttpUrl? = null

    private suspend fun search(query: String): List<Spot> {
        var problem: IOException? = null
        for (turn in 0..1) {
            for (server in at.overpass.sortedBy { it != good }) {
                try {
                    val answer = http.form(server, "data" to query)
                    // Running out of time comes back as a success with a remark and too few results.
                    val remark = answer["remark"].text()
                    if (remark != null && answer["elements"].list().isEmpty()) throw OutOfTime("${server.host}: $remark")
                    good = server
                    return parse(answer)
                } catch (cause: IOException) {
                    // No answer at all after a long wait is the same thing said less politely. Not getting through to a server is not.
                    val e = if (cause is InterruptedIOException && cause.message?.contains("connect", ignoreCase = true) != true) OutOfTime("${server.host}: ${cause.message}") else cause
                    // Being busy is worth waiting out. Being offline is not.
                    if (problem == null || e is OutOfTime || e is HttpException && problem !is OutOfTime) problem = e
                }
            }
            if ((problem as? HttpException)?.code !in setOf(429, 504)) break
            if (turn == 0) delay(rest)
        }
        throw problem ?: IOException("No OpenStreetMap server is set")
    }

    companion object {
        /** Even slow servers get through this many kilometers of a big city. */
        private const val SURE = 10.0

        internal fun coord(v: Double) = String.format(Locale.US, "%.5f", v)

        /** Searches for sights, then food, then outdoors and the rest. */
        internal fun queries(p: Point, km: Double): List<String> {
            // A box is far less work for these servers than a circle, and the corners are easily dropped afterwards.
            fun box(reach: Double): String {
                val up = reach / 111.2
                val across = up / cos(Math.toRadians(p.latitude)).coerceAtLeast(0.05)
                return listOf(p.latitude - up, p.longitude - across, p.latitude + up, p.longitude + across).joinToString(",", transform = ::coord)
            }
            // Over a wide area, keep only smaller things that someone has written about.
            val known = if (km > 6) """["wikidata"]""" else ""
            // Naming each kind is far less work for them than a pattern.
            fun each(key: String, vararg kinds: String, also: String = "") = kinds.map { """["$key"="$it"]$also""" }.toTypedArray()
            // Busy servers first admit searches that ask for little time and memory.
            fun ask(reach: Double, limit: Int, vararg tags: String) = "[out:json][timeout:25][maxsize:67108864][bbox:${box(reach)}];(" + tags.joinToString("") { "nwr$it[\"name\"];" } + ");out center $limit;"
            return listOf(
                ask(
                    km, 2500, *each("tourism", "museum", "gallery", "zoo", "aquarium", "theme_park", "attraction", "viewpoint"), """["tourism"="artwork"]["wikidata"]""",
                    *each("historic", "castle", "palace", "fort", "ruins", "archaeological_site", "monument", "ship", "city_gate", "manor", also = known), """["historic"="memorial"]["wikidata"]""",
                    """["building:architecture"="art_deco"]""", *each("amenity", "theatre", "cinema", "arts_centre", "marketplace", "planetarium", "public_bath"),
                ),
                // Food is everywhere, so it is searched close by, and only where hours are listed.
                ask(minOf(km, 4.0), 900, """["amenity"~"^(restaurant|cafe|bar|pub|ice_cream|biergarten)$"]["opening_hours"]""", """["shop"~"^(bakery|pastry|books|antiques|music|chocolate)$"]["opening_hours"]"""),
                ask(
                    km, 3000, *each("leisure", "park", "garden", "nature_reserve", also = known), *each("leisure", "water_park", "bowling_alley", "miniature_golf", "escape_game", "amusement_arcade", "ice_rink", "sauna"),
                    *each("natural", "beach", "cave_entrance", "hot_spring", "arch", "geyser"), """["natural"="peak"]["wikidata"]""", """["waterway"="waterfall"]""", *each("man_made", "lighthouse", "observatory"),
                    *each("amenity", "place_of_worship", "library", also = """["wikidata"]"""), *each("craft", "brewery", "winery", "distillery"),
                ),
            )
        }

        internal fun parse(answer: JsonElement): List<Spot> = answer["elements"].list().mapNotNull { e ->
            val tags = (e["tags"] as? JsonObject)?.mapNotNull { (k, v) -> v.text()?.let { k to it } }?.toMap() ?: return@mapNotNull null
            val name = (tags["name:en"] ?: tags["name"])?.trim()?.takeIf { it.length > 1 } ?: return@mapNotNull null
            val found = Sorting.ofTags(tags) ?: return@mapNotNull null
            val point = e["center"] ?: e
            Spot(
                id = "osm:${e["type"].text()}/${e["id"].text()}", name = name, kind = found.kind, details = found.details + listOfNotNull("free".takeIf { tags["fee"] == "no" && found.kind == Kind.MUSEUM }),
                at = Point(point["lat"].num() ?: return@mapNotNull null, point["lon"].num() ?: return@mapNotNull null),
                about = tags["description"]?.takeIf { it.length in 20..400 }, hours = tags["opening_hours"],
                fame = (if ("wikidata" in tags) 0.3 else 0.1) + (if ("wikipedia" in tags) 0.05 else 0.0),
                address = listOfNotNull(tags["addr:housenumber"], tags["addr:street"]).joinToString(" ").ifEmpty { null },
                website = (tags["website"] ?: tags["contact:website"])?.takeIf { it.startsWith("http") },
                article = tags["wikipedia"]?.takeIf { it.startsWith("en:") }?.removePrefix("en:")?.substringBefore('#')?.replace('_', ' '),
                item = tags["wikidata"]?.takeIf { Regex("""Q\d+""").matches(it) }, sources = setOf(Source.OSM),
            )
        }.distinctBy { it.id }
    }
}

/** Where each service lives. Tests point these at a local server. */
class Endpoints(
    val overpass: List<HttpUrl> = listOf("https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter").map(::url),
    val wikipedia: HttpUrl = url("https://en.wikipedia.org/w/api.php"),
    val wikivoyage: HttpUrl = url("https://en.wikivoyage.org/w/api.php"),
    val wikidata: HttpUrl = url("https://query.wikidata.org/sparql"),
    val google: HttpUrl = url("https://places.googleapis.com/v1/"),
    val ticketmaster: HttpUrl = url("https://app.ticketmaster.com/discovery/v2/events.json"),
    val geocoding: HttpUrl = url("https://geocoding-api.open-meteo.com/v1/search"),
    val forecast: HttpUrl = url("https://api.open-meteo.com/v1/forecast"),
    val parks: HttpUrl = url("https://developer.nps.gov/api/v1/"),
    val recreation: HttpUrl = url("https://ridb.recreation.gov/api/v1/"),
) {
    companion object {
        private fun url(s: String) = s.toHttpUrl()
    }
}

internal fun HttpUrl.with(vararg query: Pair<String, String>): HttpUrl = newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
