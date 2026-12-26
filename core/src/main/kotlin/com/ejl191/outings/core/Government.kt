package com.ejl191.outings.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import java.io.IOException
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** Somewhere to keep answers that rarely change. The app keeps them in files. */
interface Shelf {
    /** What was put under [name], unless it is older than [days]. */
    suspend fun get(name: String, days: Int): String?
    suspend fun put(name: String, text: String)

    class Memory : Shelf {
        private val held = java.util.concurrent.ConcurrentHashMap<String, String>()
        override suspend fun get(name: String, days: Int) = held[name]
        override suspend fun put(name: String, text: String) { held[name] = text }
    }
}

/** The National Park Service, with the person's own free key: parks, things to do in them, visitor centers and ranger events. */
class Parks(private val http: Http, private val at: Endpoints, private val shelf: Shelf = Shelf.Memory()) {
    @Serializable
    private class Park(val code: String, val name: String, val at: Point)

    /** The service cannot search by position, so the list of all its parks, about 470, is fetched once a month. */
    private suspend fun all(key: String): List<Park> {
        shelf.get(LIST, 30)?.let { kept -> runCatching { Json.decodeFromString<List<Park>>(kept) }.getOrNull()?.takeIf { it.size > 1 }?.let { return it } }
        val parks = ask(key, "parks", "limit" to "600").mapNotNull { p ->
            // A trail of a thousand miles is not at any one place.
            if ("Trail" in p["designation"].text().orEmpty()) return@mapNotNull null
            Park(p["parkCode"].text() ?: return@mapNotNull null, p["fullName"].text() ?: return@mapNotNull null, point(p) ?: return@mapNotNull null)
        }
        shelf.put(LIST, Json.encodeToString(parks))
        return parks
    }

    /** Everything within [km], and what is on between [from] and [to]. [so] is given the parks themselves first. */
    suspend fun around(key: String, center: Point, km: Double, from: LocalDate, to: LocalDate, so: suspend (List<Spot>) -> Unit = {}): List<Spot> = coroutineScope {
        // A park is listed by its middle, and the largest reach a long way from there.
        val near = all(key).filter { center.to(it.at) <= km + EDGE }.sortedBy { center.to(it.at) }.take(MOST)
        if (near.isEmpty()) return@coroutineScope emptyList()
        val codes = "parkCode" to near.joinToString(",") { it.code }
        val home = near.associateBy { it.code }
        val parks = ask(key, "parks", codes, "limit" to "$MOST").mapNotNull(::park).filter { center.to(it.at) <= km }
        so(parks)
        val more = listOf(
            async {
                // Many come without a position, and a big park lists dozens of those.
                val (rough, placed) = ask(key, "thingstodo", codes, "limit" to "200").mapNotNull { thing(it, home, from) }.partition { it.rough }
                placed + rough.groupBy { it.at }.values.flatMap { it.take(ROUGH) }
            },
            async { ask(key, "visitorcenters", codes, "limit" to "100").mapNotNull { visitorCenter(it, from) } },
            async { events(key, codes, from, to).mapNotNull { event(it, home, from, to) }.groupBy { it.name to it.showing?.venue }.values.map(::gather) },
        ).awaitAll().flatten()
        (parks + more.filter { center.to(it.at) <= km }).distinctBy { it.id }
    }

    private suspend fun answer(key: String, what: String, vararg query: Pair<String, String>): JsonElement = http.json(at.parks.newBuilder().addPathSegment(what).build().with(*query), mapOf("X-Api-Key" to key))
    private suspend fun ask(key: String, what: String, vararg query: Pair<String, String>): List<JsonElement> = answer(key, what, *query)["data"].list()

    /** Events come fifty at a time, whatever size is asked for. */
    private suspend fun events(key: String, codes: Pair<String, String>, from: LocalDate, to: LocalDate): List<JsonElement> {
        val all = mutableListOf<JsonElement>()
        for (page in 1..4) {
            val a = answer(key, "events", codes, "dateStart" to "$from", "dateEnd" to "$to", "pageNumber" to "$page")
            val more = a["data"].list()
            all += more
            if (more.isEmpty() || all.size >= (a["total"].num() ?: 0.0)) break
        }
        return all
    }

    private fun park(p: JsonElement): Spot? {
        val name = p["fullName"].text() ?: return null
        val found = sort(name, p["designation"].text().orEmpty())
        return Spot(
            "nps:${p["parkCode"].text() ?: return null}", name, found.kind, point(p) ?: return null, found.details, about = p["description"].text()?.let(Wikivoyage::shorten), hours = hours(p["operatingHours"], LocalDate.now()), fame = 0.6,
            website = p["url"].text(), photo = photo(p), sources = setOf(Source.PARKS),
        )
    }

    private fun thing(t: JsonElement, home: Map<String, Park>, from: LocalDate): Spot? {
        val name = t["title"].text()?.trim()?.takeIf { !AIMLESS.containsMatchIn(it) } ?: return null
        val seasons = t["season"].list().mapNotNull { it.text() }
        if (seasons.isNotEmpty() && season(from) !in seasons) return null
        val park = t["relatedParks"].list().firstNotNullOfOrNull { home[it["parkCode"].text()] }
        val here = point(t)
        val acts = t["activities"].list().mapNotNull { it["name"].text() }.joinToString(" ").lowercase()
        val found = DOING.firstOrNull { it.first.containsMatchIn(acts) }?.second ?: Sorting.of(name) ?: Sorting.Found(Kind.NATURE)
        return Spot(
            "npsdo:${t["id"].text() ?: return null}", name, found.kind, here ?: park?.at ?: return null, found.details, about = t["shortDescription"].text()?.let(Ical::words)?.let(Wikivoyage::shorten), fame = 0.35,
            address = listOfNotNull(t["location"].text()?.let(Ical::words)?.takeIf { it.length in 3..80 }, park?.name).distinct().joinToString(", ").ifEmpty { null },
            website = t["url"].text(), photo = photo(t), rough = here == null, sources = setOf(Source.PARKS),
        )
    }

    private fun visitorCenter(v: JsonElement, from: LocalDate): Spot? {
        val name = v["name"].text()?.trim() ?: return null
        return Spot(
            "npsvc:${v["id"].text() ?: return null}", name, if ("museum" in name.lowercase()) Kind.MUSEUM else Kind.LANDMARK, point(v) ?: return null, setOf("visitor center"), about = v["description"].text()?.let(Ical::words)?.let(Wikivoyage::shorten),
            hours = hours(v["operatingHours"], from), fame = 0.3, website = v["url"].text(), photo = photo(v), sources = setOf(Source.PARKS),
        )
    }

    private fun event(e: JsonElement, home: Map<String, Park>, from: LocalDate, to: LocalDate): Spot? {
        val name = e["title"].text()?.let(Ical::words) ?: return null
        // Work parties are for people who live nearby.
        if (e["types"].list().any { it.text().orEmpty().contains("volunteer", ignoreCase = true) }) return null
        val off = e["cancelleddatelist"].list().mapNotNull { it.text()?.take(10) }
        val on = (e["dates"].list().mapNotNull { it.text() }.ifEmpty { listOfNotNull(e["date"].text()) }.filter { it.take(10) !in off }).mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }.filter { it in from..to }.distinct().sorted()
        if (on.isEmpty()) return null
        val park = home[e["sitecode"].text()?.lowercase()]
        val here = point(e)
        val time = e["times"].list().firstOrNull()
        val start = clock(time["timestart"].text())
        val (kind, detail) = Ical.sort("$name ${e["category"].text().orEmpty()}")
        return Spot(
            "npsev:${e["id"].text() ?: e["eventid"].text() ?: return null}", name, kind, here ?: park?.at ?: return null, setOfNotNull(detail ?: "tour".takeIf { "guided" in name.lowercase() }, "free".takeIf { e["isfree"].text() == "true" }),
            about = e["description"].text()?.let(Ical::words)?.let(Wikivoyage::shorten), fame = 0.35, address = park?.name ?: e["parkfullname"].text(), website = e["infourl"].text()?.takeIf { it.startsWith("http") } ?: park?.let { "https://www.nps.gov/${it.code}/planyourvisit/calendar.htm" },
            rough = here == null, sources = setOf(Source.PARKS),
            showing = Showing(
                "${on.first()}", start, venue(e["location"].text()?.let(Ical::words)) ?: park?.name, e["feeinfo"].text()?.let(Ical::words)?.takeIf { it.length in 2..60 && e["isfree"].text() != "true" },
                end = clock(time["timeend"].text()).takeIf { start != null }, allDay = e["isallday"].text() == "true" || start == null, again = on.drop(1).map { "$it" },
            ),
        )
    }

    /** The same program is sometimes listed once for each date. */
    private fun gather(same: List<Spot>): Spot {
        val days = same.flatMap { s -> listOf(s.showing!!.date) + s.showing.again }.distinct().sorted()
        val first = same.minBy { it.showing!!.date }
        return first.copy(showing = first.showing!!.copy(again = days - first.showing.date), also = same.map { it.id }.toSet() - first.id)
    }

    internal companion object {
        private const val LIST = "national-parks"
        private const val EDGE = 60.0
        private const val MOST = 15
        private const val ROUGH = 12
        private val AIMLESS = Regex("""\b(?:junior ranger|(?:one|two|half|full|single)[- ](?:hour|day)|itinerar\w+|in a day|plan your)\b""", RegexOption.IGNORE_CASE)

        private fun rx(s: String) = Regex("""\b(?:$s)\b""")
        private val DOING = listOf(
            rx("museum exhibits|museum") to Sorting.Found(Kind.MUSEUM), rx("hiking|front-country hiking|backcountry hiking|walking") to Sorting.Found(Kind.NATURE, "hiking"), rx("swimming|beachcombing") to Sorting.Found(Kind.BEACH),
            rx("living history|guided tours|self-guided tours - walking|historic weapons demonstration|cultural demonstrations|reenactments") to Sorting.Found(Kind.HISTORIC, "tour"), rx("scenic driving|self-guided tours - auto|auto and atv") to Sorting.Found(Kind.VIEWPOINT, "scenic drive"),
            rx("biking|bicycle") to Sorting.Found(Kind.NATURE, "biking"), rx("paddling|boating|canoeing|kayaking|water sports") to Sorting.Found(Kind.NATURE, "boating"), rx("horseback riding|horse trekking") to Sorting.Found(Kind.NATURE, "horse riding"), rx("caving") to Sorting.Found(Kind.NATURE, "cave"),
            rx("skiing|snow play|snowshoeing|snowmobiling|dog sledding|ice skating") to Sorting.Found(Kind.NATURE, "winter sports"), rx("wildlife watching|birdwatching") to Sorting.Found(Kind.NATURE, "wildlife"), rx("stargazing|astronomy") to Sorting.Found(Kind.VIEWPOINT, "stargazing"),
        )

        private fun sort(name: String, designation: String): Sorting.Found {
            val d = "$designation $name".lowercase()
            return when {
                "battlefield" in d || "military park" in d -> Sorting.Found(Kind.HISTORIC, "battlefield")
                "histor" in d -> Sorting.Found(Kind.HISTORIC)
                "memorial" in d -> Sorting.Found(Kind.MONUMENT)
                "seashore" in d || "lakeshore" in d -> Sorting.Found(Kind.BEACH, "national park")
                "national monument" in d -> Sorting.of(name)?.takeIf { it.kind != Kind.MONUMENT } ?: Sorting.Found(Kind.LANDMARK, "national park")
                designation.isEmpty() -> Sorting.of(name) ?: Sorting.Found(Kind.NATURE, "national park")
                else -> Sorting.Found(Kind.NATURE, "national park")
            }
        }

        private fun season(d: LocalDate) = when (d.month) { Month.DECEMBER, Month.JANUARY, Month.FEBRUARY -> "Winter"; Month.MARCH, Month.APRIL, Month.MAY -> "Spring"; Month.JUNE, Month.JULY, Month.AUGUST -> "Summer"; else -> "Fall" }

        private fun point(e: JsonElement): Point? {
            val lat = e["latitude"].num()
            val lon = e["longitude"].num()
            return if (lat == null || lon == null || lat == 0.0 && lon == 0.0 || lat !in -90.0..90.0 || lon !in -180.0..180.0) null else Point(lat, lon)
        }

        /** "Paul H. Douglas Center for Environmental Education, 100 North Lake Street, Gary" is shown by its name alone. */
        private fun venue(s: String?): String? = s?.takeIf { it.length in 3..60 } ?: s?.split(Regex("""[,;(]|(?<=\w{3})\. """))?.first()?.trim()?.takeIf { it.length in 3..60 }

        private fun photo(e: JsonElement) = e["images"].list().firstNotNullOfOrNull { it["url"].text()?.trim()?.takeIf { u -> u.isNotEmpty() } }?.let { if (it.startsWith("/")) "https://www.nps.gov$it" else it.replaceFirst("http://", "https://") }
            // Many are several megabytes, and the park service makes smaller ones when asked.
            ?.let { if (it.startsWith("https://www.nps.gov/common/uploads/") && '?' !in it) "$it?maxwidth=1200" else it }

        /** "09:30 AM" as "09:30". */
        internal fun clock(s: String?): String? = s?.let { Regex("""(\d{1,2})(?::(\d{2}))?\s*([AaPp])\.?[Mm]\.?""").find(it) }?.let { m -> "%02d:%s".format(Locale.US, m.groupValues[1].toInt() % 12 + if (m.groupValues[3].lowercase() == "p") 12 else 0, m.groupValues[2].ifEmpty { "00" }) }

        private val WEEK = listOf("monday" to "Mo", "tuesday" to "Tu", "wednesday" to "We", "thursday" to "Th", "friday" to "Fr", "saturday" to "Sa", "sunday" to "Su")
        private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)

        /** The park service's weekly table and its exceptions in OpenStreetMap's notation. Null when any of it is unclear. */
        internal fun hours(list: JsonElement?, from: LocalDate): String? {
            val h = list.list().firstOrNull() ?: return null
            fun edge(s: String) = s.takeIf { it == "sunrise" || it == "sunset" } ?: clock(s)
            fun span(s: String?): String? = when (val t = s?.trim()?.lowercase()) {
                null, "", "unknown" -> null
                "closed" -> "off"
                "all day" -> "00:00-24:00"
                "sunrise to sunset" -> "sunrise-sunset"
                else -> t.split(Regex("""\s*(?:-|–|to)\s*""")).takeIf { it.size == 2 }?.let { (a, b) -> "${edge(a) ?: return null}-${edge(b) ?: return null}" }
            }
            fun week(e: JsonElement?, before: String = ""): List<String>? = WEEK.map { (long, short) -> "$before$short " + (span(e[long].text()) ?: return null) }
            val usual = week(h["standardHours"]) ?: return null
            val except = h["exceptions"].list().flatMap { x ->
                val a = runCatching { LocalDate.parse(x["startDate"].text()!!) }.getOrNull() ?: return@flatMap emptyList()
                val b = runCatching { LocalDate.parse(x["endDate"].text()!!) }.getOrNull() ?: a
                if (b < from || a > from.plusDays(60)) return@flatMap emptyList()
                val days = if (a == b) a.format(DAY) else "${a.format(DAY)}-${b.format(DAY)}"
                // An exception that lists no hours means closed.
                if (WEEK.all { (long, _) -> x["exceptionHours"][long].text().let { it.isNullOrBlank() || it.equals("closed", ignoreCase = true) } }) listOf("$days off")
                else WEEK.mapNotNull { (long, short) -> span(x["exceptionHours"][long].text())?.let { "$days $short $it" } }
            }
            return (usual + except).joinToString("; ").takeIf { Hours.parse(it) != null }
        }
    }
}

/** Recreation.gov, with the person's own free key: federal campgrounds, tours and recreation areas. */
class Recreation(private val http: Http, private val at: Endpoints) {
    suspend fun around(key: String, center: Point, km: Double): List<Spot> = coroutineScope {
        val reach = minOf(km, REACH)
        circles(center, km).flatMap { c -> listOf(async { ask(key, "recareas", c, reach).mapNotNull(::area) }, async { ask(key, "facilities", c, reach).mapNotNull(::facility) }) }
            .awaitAll().flatten().filter { center.to(it.at) <= km }.distinctBy { it.id }
    }

    /** Fifty come at a time. */
    private suspend fun ask(key: String, what: String, center: Point, km: Double): List<JsonElement> {
        val all = mutableListOf<JsonElement>()
        do {
            val page = http.json(
                at.recreation.newBuilder().addPathSegment(what).build().with(
                    "latitude" to Osm.coord(center.latitude), "longitude" to Osm.coord(center.longitude), "radius" to "%.1f".format(Locale.US, km / 1.609344), "limit" to "$PAGE", "offset" to "${all.size}", "full" to "true",
                ),
                mapOf("apikey" to key),
            )["RECDATA"].list()
            all += page
        } while (page.size == PAGE && all.size < 4 * PAGE)
        return all
    }

    private fun area(a: JsonElement): Spot? {
        val name = a["RecAreaName"].text()?.let(::tidy) ?: return null
        val found = Sorting.Found(Kind.NATURE, "lake").takeIf { LAKE.containsMatchIn(name) } ?: Sorting.of(name) ?: Sorting.Found(Kind.NATURE, "nature reserve".takeIf { Regex("forest|wilderness|wildlife|refuge", RegexOption.IGNORE_CASE).containsMatchIn(name) })
        val id = a["RecAreaID"].text() ?: return null
        return spot("rec:area/$id", name, found, a, "RecArea", "https://www.recreation.gov/gateways/$id", 0.35)
    }

    private fun facility(f: JsonElement): Spot? {
        if (f["Enabled"].text() == "false") return null
        val name = f["FacilityName"].text()?.let(::tidy)?.takeIf { !SERVICE.containsMatchIn(it) } ?: return null
        val id = f["FacilityID"].text() ?: return null
        val type = f["FacilityTypeDescription"].text().orEmpty().lowercase()
        val (found, page) = when {
            "campground" in type -> Sorting.Found(Kind.CAMP) to "camping/campgrounds"
            "ticket" in type || "timed entry" in type -> Sorting.Found(Sorting.of(name)?.kind ?: Kind.HISTORIC, "tour") to if ("timed" in type) "timed-entry" else "ticket/facility"
            "museum" in type || "archives" in type -> Sorting.Found(Kind.MUSEUM, Sorting.subject(name)) to null
            "library" in type -> (Sorting.of(name)?.takeIf { it.kind == Kind.MUSEUM } ?: Sorting.Found(Kind.HISTORIC, "library")) to null
            "hatchery" in type -> Sorting.Found(Kind.NATURE, "wildlife") to null
            "permit" in type || "pass" in type || "venue" in type -> return null
            "visitor center" in type -> Sorting.Found(Kind.LANDMARK, "visitor center") to null
            // The rest is anything from a trail to a parking lot.
            f["FacilityDescription"].text().isNullOrBlank() -> return null
            LAKE.containsMatchIn(name) -> Sorting.Found(Kind.NATURE, "lake") to null
            else -> (Sorting.of(name)?.takeIf { it.kind.group != Group.EAT && it.kind != Kind.LANDMARK } ?: return null) to null
        }
        return spot("rec:$id", name, found, f, "Facility", page?.let { "https://www.recreation.gov/$it/$id" }, if (found.kind == Kind.CAMP) 0.15 else 0.3)
    }

    private fun spot(id: String, name: String, found: Sorting.Found, e: JsonElement, what: String, page: String?, fame: Double): Spot? {
        val lat = e["${what}Latitude"].num() ?: return null
        val lon = e["${what}Longitude"].num() ?: return null
        if (lat == 0.0 && lon == 0.0) return null
        return Spot(
            id, name, found.kind, Point(lat, lon), found.details, about = e["${what}Description"].text()?.let(Ical::words)?.removePrefix("Overview")?.trimStart { !it.isLetterOrDigit() && it != '"' }?.takeIf { it.length > 30 }?.let(Wikivoyage::shorten), fame = fame,
            website = page ?: e["LINK"].list().firstNotNullOfOrNull { it["URL"].text()?.takeIf { u -> u.startsWith("http") } },
            photo = e["MEDIA"].list().firstNotNullOfOrNull { m -> m["URL"].text()?.takeIf { m["MediaType"].text().equals("Image", ignoreCase = true) && it.startsWith("https://") } }, sources = setOf(Source.RECREATION),
        )
    }

    internal companion object {
        private const val PAGE = 50
        private val LAKE = Regex("""\b(?:lake|reservoir|pond)(?:\s*\([^)]*\))?$""", RegexOption.IGNORE_CASE)

        /** Parts of a place that are not somewhere to go for their own sake. */
        private val SERVICE = Regex("""\b(?:junior ranger|parking|shuttle|road|roads|ohv|atv|picnic|day[- ]use|pavilions?|shelters?|boat (?:ramp|launch)|launch|group (?:site|area)|offices?|ranger (?:station|district)|work center|permits?|pass(?:es)?|firewood|rentals?|sno-?park|closed)\b|^(?:FR|FS|NF) ?\d""", RegexOption.IGNORE_CASE)

        /** The service looks no further than 25 miles at a time. */
        private const val REACH = 25 * 1.609344

        /** The middles of circles of [REACH] that together cover everything within [km]. */
        internal fun circles(center: Point, km: Double): List<Point> {
            if (km <= REACH) return listOf(center)
            val step = REACH * sqrt(3.0)
            return (-6..6).flatMap { i -> (-6..6).map { j -> step * (i + j / 2.0) to step * j * sqrt(3.0) / 2 } }.filter { (x, y) -> hypot(x, y) < km + 0.6 * REACH }.sortedBy { (x, y) -> hypot(x, y) }
                .map { (x, y) -> (center.latitude + y / 111.2).let { lat -> Point(lat, center.longitude + x / (111.2 * cos(Math.toRadians(lat)))) } }
        }
    }

    /** Many names are in capitals. */
    private fun tidy(s: String): String = s.trim().replace(Regex("""\s+"""), " ")
        // "Notch Mountain #2000", and "Thomas Jefferson Memorial Memorial" where the kind of place was put after the name.
        .replace(Regex("""\s*(?:\(#[^)]*\)|#\d+\w*|\b\d{5})$"""), "").replace(Regex("""\b(\w{5,}) (?:National )?\1$"""), "$1").let { n -> if (n.any { it.isLowerCase() }) n else Regex("""[\p{L}']+""").replace(n.lowercase()) { m -> if (m.range.first > 0 && m.value in setOf("of", "the", "and", "at", "in", "on")) m.value else m.value.replaceFirstChar(Char::uppercase) } }
}

/**
 * The National Register of Historic Places. Needs no key. Read from Wikidata, which has the register's numbers along with clearer names and links to articles.
 * Most of what the register lists is private, so only the kinds of place people can go and see are kept.
 */
class Register(private val http: Http, private val at: Endpoints) {
    suspend fun around(center: Point, km: Double): List<Spot> {
        // Far out, only National Historic Landmarks, which are the few thousand that matter to the whole country.
        val which = if (km > EVERYTHING) Item.within(center, km, "wdt:P1435 wd:$LANDMARK") else "${Item.near(center, km)} ?item wdt:P649 ?ref . OPTIONAL { ?item wdt:P1435 ?mark . FILTER(?mark = wd:$LANDMARK) }"
        return Item.ask(http, at, "?mark", which, 3000).mapNotNull { spot(it, km > EVERYTHING || it.value("mark") != null) }.distinctBy { it.id }
    }

    private fun spot(i: Item, landmark: Boolean): Spot? {
        val words = "${i.name} ${i.about.orEmpty()}"
        if (SHUT.containsMatchIn(words) || !landmark && PRIVATE.containsMatchIn(words)) return null
        val found = (i.about?.let(Sorting::of) ?: Sorting.of(i.name))?.takeIf { it.kind.group != Group.EAT } ?: if (landmark) Sorting.Found(Kind.HISTORIC) else return null
        if ("museum" !in words.lowercase() && ("house" in found.details || HOME.containsMatchIn(words))) return null
        if (!landmark && found.kind == Kind.LANDMARK && found.details.none { it in setOf("bridge", "lighthouse", "tower") }) return null
        val listed = if (landmark) "A National Historic Landmark." else "On the National Register of Historic Places."
        // "Building" says nothing, and "listed on the NRHP in New York" says it twice.
        val about = i.about?.takeIf { ' ' in it && !LISTED.containsMatchIn(it) }?.replaceFirstChar(Char::uppercase)?.let { "${it.trimEnd('.')}." }
        return Spot(
            "nrhp:${i.id}", i.name, found.kind, i.at, found.details, about = listOfNotNull(about, listed).joinToString(" "),
            fame = if (landmark) 0.3 else 0.12, article = i.article, item = i.id, sources = setOf(Source.REGISTER),
        )
    }

    private companion object {
        const val LANDMARK = "Q624232"
        val LISTED = Regex("""\b(?:NRHP|National Register|National Historic Landmark|national historic place)\b""", RegexOption.IGNORE_CASE)

        /** Gone, or in use for something else. */
        val SHUT = Regex("""\b(?:spanned|was an?|hospital|laborator(?:y|ies)|research facility|installation|arsenal|offices?|mills)\b""", RegexOption.IGNORE_CASE)
        val HOME = Regex("""\b(?:(?<!opera |court |meeting |custom |custom's |light |state |play )house|home|mansion|residence|homestead|farmhouse|apartments?|flats)\b""", RegexOption.IGNORE_CASE)
        val PRIVATE = Regex("""\b(?:farm|apartments?|block|schools?|hotel|bank|store|garage|warehouse|cottage|office|factory|mill complex|commercial|industrial|residential|human settlement|historic district|dormitory|clubhouse)\b""", RegexOption.IGNORE_CASE)
    }
}
