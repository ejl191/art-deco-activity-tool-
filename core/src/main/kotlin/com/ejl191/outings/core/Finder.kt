package com.ejl191.outings.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.floor

/** Keys the person has added. Everything works without them. */
data class Keys(val google: String? = null, val ticketmaster: String? = null, val parks: String? = null, val recreation: String? = null)

/** What has been found so far. [waiting] shrinks as each source answers. */
@Serializable
data class Found(val spots: List<Spot> = emptyList(), val waiting: Set<Source> = emptySet(), val problems: Map<Source, String> = emptyMap(), val time: Long = 0, /** Sources that have answered. */ val asked: Set<Source> = emptySet())

/** Asks every source about an area and puts the answers together. One that fails is named, and the rest still count. */
class Finder(
    http: Http, at: Endpoints = Endpoints(), app: AppIdentity? = null, rest: Long = 10_000, shelf: Shelf = Shelf.Memory(),
    /** Finds an address near a town. Phones have a service for this built in. */
    private val locate: suspend (address: String, near: Area) -> Point? = { _, _ -> null },
) {
    val osm = Osm(http, at, rest)
    val wikipedia = Wikipedia(http, at)
    val wikivoyage = Wikivoyage(http, at)
    val atlas = Atlas(http, at)
    val google = GooglePlaces(http, at, app)
    val ticketmaster = Ticketmaster(http, at)
    val meteo = OpenMeteo(http, at)
    val parks = Parks(http, at, shelf)
    val recreation = Recreation(http, at)
    val register = Register(http, at)
    val calendars = Calendars(http)

    /**
     * [spend] is asked before Google searches are used, with how many, and may refuse to stay inside the free allowance.
     * [known] is what was found before, when only some sources are asked again.
     */
    fun find(trip: Trip, keys: Keys, today: LocalDate, zone: ZoneId, only: Set<Source>? = null, known: List<Spot> = emptyList(), local: List<LocalCalendar> = emptyList(), spend: suspend (Int) -> Boolean = { true }): Flow<Found> = channelFlow {
        val center = trip.area.at
        val km = trip.reach
        val days = trip.days(today)
        // Each may pass on part of its answer before the whole.
        val jobs = buildMap<Source, suspend (suspend (List<Spot>) -> Unit) -> List<Spot>> {
            put(Source.OSM) { so -> osm.around(center, minOf(km, EVERYTHING), so) }
            put(Source.WIKIPEDIA) { so -> wikipedia.around(center, km, so) }
            put(Source.WIKIVOYAGE) { so -> wikivoyage.around(center, km, so) }
            put(Source.ATLAS) { atlas.around(center, km) }
            keys.google?.let { key -> put(Source.GOOGLE) { google(key, center, minOf(km, GooglePlaces.FARTHEST), spend) } }
            keys.ticketmaster?.takeIf { days.isNotEmpty() }?.let { key -> put(Source.TICKETMASTER) { ticketmaster.around(key, center, km, days.first(), days.last(), zone) } }
            // These three cover the United States.
            if (american(center)) {
                put(Source.REGISTER) { register.around(center, km) }
                keys.parks?.let { key -> put(Source.PARKS) { so -> val first = days.firstOrNull() ?: today; parks.around(key, center, km, first, days.lastOrNull() ?: first, so) } }
                keys.recreation?.let { key -> put(Source.RECREATION) { recreation.around(key, center, km) } }
            }
            local.filter { center.to(it.area.at) <= km + 10 }.takeIf { it.isNotEmpty() && days.isNotEmpty() }?.let { near -> put(Source.CALENDAR) { so -> events(near, days, zone, so) } }
        }.filterKeys { only == null || it in only }
        val lock = Mutex()
        val answers = mutableMapOf<Source, List<Spot>>()
        val problems = mutableMapOf<Source, String>()
        // Far places come from the guides first. The map is then asked about just those, for their hours.
        val far = km > EVERYTHING && jobs.keys.any { it == Source.OSM || it in GUIDES }
        val waiting = (if (far) jobs.keys + Source.OSM else jobs.keys).toMutableSet()
        fun now() = Found(Merge.settle(Merge.all(Source.entries.mapNotNull { answers[it] })), waiting.toSet(), problems.toMap(), System.currentTimeMillis() / 1000, answers.keys - problems.keys - waiting)
        send(Found(waiting = waiting.toSet()))
        coroutineScope {
            for ((source, job) in jobs) launch {
                val result = try {
                    Result.success(job { part -> lock.withLock { answers[source] = part; send(now()) } })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Result.failure(e)
                }
                lock.withLock {
                    result.onSuccess { answers[source] = it }.onFailure { problems[source] = explain(source, it) }
                    if (!far || source != Source.OSM) waiting -= source
                    send(now())
                }
            }
        }
        if (!far) return@channelFlow
        val (mapped, guides) = (answers.values.flatten() + known).partition { Source.OSM in it.sources }
        val done = mapped.mapNotNull { it.item }.toSet()
        val ask = guides.filter { center.to(it.at) > EVERYTHING && it.item != null && it.item !in done }.sortedByDescending { it.fame }.distinctBy { it.item }.take(MOST_FAR)
        try {
            answers[Source.OSM] = answers[Source.OSM].orEmpty() + osm.known(ask).filter { center.to(it.at) <= km }
        } catch (e: IOException) {
            problems.getOrPut(Source.OSM) { explain(Source.OSM, e) }
        }
        waiting -= Source.OSM
        send(now())
    }

    /** What the person's calendars list. One that fails is named, and the rest still count. */
    private suspend fun events(from: List<LocalCalendar>, days: List<LocalDate>, zone: ZoneId, so: suspend (List<Spot>) -> Unit): List<Spot> {
        val found = mutableListOf<Spot>()
        var problem: IOException? = null
        for (c in from) try {
            val new = calendars.events(c, days.first(), days.last(), zone)
            so(found + new)
            found += new.mapIndexed { i, s -> if (i < MOST_PINS) pin(s, c.area) else s }
            so(found.toList())
        } catch (e: IOException) {
            problem = Said("missed ${c.name}, which ${explain(Source.CALENDAR, e)}")
        }
        problem?.let { throw it }
        return found
    }

    /** Puts an event at its address, when the phone can find it. */
    private suspend fun pin(s: Spot, area: Area): Spot {
        val address = s.address?.takeIf { s.rough } ?: return s
        val at = pins.getOrPut("${area.name} $address") {
            if (pins.size > 300) pins.clear()
            java.util.Optional.ofNullable(locate(address, area)?.takeIf { it.to(area.at) < 60 })
        }.orElse(null) ?: return s
        return s.copy(at = at, rough = false)
    }
    private val pins = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Point>>()

    /** The last full answer from Google. Every reach beyond what it can cover gets the same one, so it is not paid for again. */
    @Volatile private var paid: Pair<List<Any>, List<Spot>>? = null

    private suspend fun google(key: String, center: Point, km: Double, spend: suspend (Int) -> Boolean): List<Spot> {
        val ask = listOf(key, center, km)
        paid?.takeIf { km >= GooglePlaces.FARTHEST && it.first == ask }?.let { return it.second }
        if (!spend(google.cost)) throw IOException("this month's free searches are used up")
        var problem: IOException? = null
        val spots = google.groups.flatMap { g ->
            try { google.around(key, center, km, g) } catch (e: IOException) { if (e is HttpException && e.code in setOf(401, 403)) throw e; problem = e; emptyList() }
        }
        if (spots.isEmpty()) problem?.let { throw it }
        if (problem == null) paid = ask to spots
        return spots
    }

    /** Adds opening sentences and pictures from Wikipedia to places that have an article. */
    suspend fun describe(spots: List<Spot>): Map<String, Pair<String?, String?>> {
        val titles = spots.mapNotNull { it.article }.distinct()
        val found = titles.chunked(20).map { wikipedia.describe(it) }.fold(emptyMap<String, Pair<String?, String?>>()) { a, b -> a + b }
        return spots.mapNotNull { s -> found[s.article]?.let { s.id to it } }.toMap()
    }

    /** Works out what visited places were. Returns each with its [Been.key]. */
    suspend fun identify(been: List<Been>, googleKey: String?, lookUp: suspend (Int) -> Boolean, name: suspend () -> Boolean = { true }, progress: (Int) -> Unit = {}): Map<String, Spot> {
        val out = mutableMapOf<String, Spot>()
        var left = been
        if (googleKey != null) {
            for (b in been.filter { it.placeId != null || it.kept != null && it.name != null }) {
                if (!lookUp(1)) break
                try {
                    val id = b.placeId ?: if (name()) google.find(googleKey, b.name!!, b.at) else null
                    // A search by name can turn up a namesake far away.
                    id?.let { google.identify(googleKey, it) }?.takeIf { b.kept == null || it.at.to(b.at) < Saved.OUT }?.let { out[b.key] = it }
                } catch (e: HttpException) { if (e.code != 404) break }
                progress(out.size)
            }
            left = been.filter { it.key !in out }
        }
        for (batch in left.chunked(20)) {
            val near = osm.identify(batch.filter { it.kept?.near != true }.map { it.at }, batch.filter { it.kept != null }.mapNotNull { b -> b.name?.let { it to b.at } })
            for (b in batch) (match(b, near) ?: guess(b))?.let { out[b.key] = it }
            progress(been.size - left.size + left.indexOf(batch.last()) + 1)
        }
        return out.mapValues { Sorting.storied(it.value) }
    }

    companion object {
        const val BUSY = "is busy"
        private const val UNREACHED = "could not be reached"
        /** Problems that are likely to be gone in a minute. */
        val PASSING = setOf(BUSY, UNREACHED)
        private val GUIDES = setOf(Source.WIKIPEDIA, Source.WIKIVOYAGE, Source.ATLAS)
        private const val MOST_FAR = 60
        private const val MOST_PINS = 40

        /** Large places are mapped by their middle, which can be a walk from where someone stood. */
        private val roomy = mapOf(Kind.PARK to 0.8, Kind.GARDEN to 0.8, Kind.ZOO to 1.2, Kind.THEME_PARK to 1.5, Kind.NATURE to 5.0, Kind.BEACH to 1.5, Kind.HISTORIC to 0.3, Kind.MUSEUM to 0.12)

        /** Hawaii, Alaska and Puerto Rico included. Borders are rough, which costs nothing but a search with no results. */
        internal fun american(p: Point) = p.latitude in 24.0..49.6 && p.longitude in -125.0..-66.5 || p.latitude in 51.0..71.6 && p.longitude in -180.0..-129.0 || p.latitude in 18.5..22.5 && p.longitude in -160.6..-154.5 || p.latitude in 17.6..18.6 && p.longitude in -67.4..-64.4

        /** A saved place that is not on the map can still say what it is by its name. */
        private fun guess(b: Been): Spot? {
            val name = b.name?.takeIf { b.kept != null } ?: return null
            val found = Sorting.of(name) ?: return null
            return Spot(b.key, name, found.kind, b.at, found.details, rough = b.kept!!.near, sources = setOf(Source.SAVED))
        }

        internal fun match(b: Been, near: List<Spot>): Spot? {
            b.name?.let { name -> near.filter { Merge.alike(it.name, name) && it.at.to(b.at) < maxOf(0.5, roomy[it.kind] ?: 0.0) }.minByOrNull { it.at.to(b.at) }?.let { return it } }
            // A saved place has a name, so its neighbor is no substitute, but the place itself may be some way off.
            if (b.kept != null) return near.filter { Merge.alike(it.name, b.name.orEmpty()) && it.at.to(b.at) < Saved.OUT }.minByOrNull { it.at.to(b.at) }
            fun gap(s: Spot): Double {
                val km = s.at.to(b.at)
                val room = roomy[s.kind]
                return if (room != null && km <= room) minOf(km, 0.05 + km * 0.04) else km
            }
            // Between a museum and the cafe inside it, the museum is the likelier reason to go.
            return near.filter { gap(it) <= 0.08 }.minByOrNull { gap(it) - 0.12 * it.fame }
        }

        internal fun explain(source: Source, e: Throwable): String {
            val said = (e as? HttpException)?.body?.let { b -> runCatching { Json.parseToJsonElement(b)["error"]["message"].text() ?: Json.parseToJsonElement(b)["fault"]["faultstring"].text() }.getOrNull() }
            return when {
                e is Said -> e.message!!
                e is HttpException && e.code in setOf(400, 401, 403) && source.keyed -> "did not accept the key" + (said?.let { ": ${it.take(200)}" } ?: "")
                e is HttpException && e.code == 429 && source.keyed -> "has reached a limit set for your key"
                e is OutOfTime || e is HttpException && e.code in setOf(429, 502, 503, 504) -> BUSY
                e is HttpException -> "answered with an error (${e.code})"
                source == Source.GOOGLE && e.message?.contains("free searches") == true -> "was skipped, because ${e.message}"
                else -> UNREACHED
            }
        }
    }
}

/** Recognizes the same place in several sources and keeps the best of each. */
object Merge {
    fun all(lists: List<List<Spot>>): List<Spot> {
        val out = mutableListOf<Spot>()
        val byItem = HashMap<String, Int>()
        val byArticle = HashMap<String, Int>()
        val cells = HashMap<Pair<Int, Int>, MutableList<Int>>()
        fun cell(p: Point) = floor(p.latitude * 100).toInt() to floor(p.longitude * 100).toInt()
        fun near(p: Point) = cell(p).let { (a, b) -> (a - 1..a + 1).flatMap { x -> (b - 1..b + 1).flatMap { y -> cells[x to y].orEmpty() } } }
        val byName = HashMap<String, Int>()
        val events = HashMap<String, Int>()
        for (s in lists.flatten()) {
            // Two services can put the middle of a large park miles apart.
            val wide = (Source.PARKS in s.sources || Source.RECREATION in s.sources)
            if (wide && byName.isEmpty()) out.forEachIndexed { i, o -> if (o.showing == null) byName.putIfAbsent(plain(o.name), i) }
            if (s.showing != null) {
                // Asking again brings the same events back, and two calendars can list one concert.
                val keys = listOf(s.id, "${plain(s.name)} ${s.showing.date} ${plain(s.showing.venue.orEmpty())}")
                val i = keys.firstNotNullOfOrNull(events::get)
                if (i == null) out += s else if (out[i].id == s.id) out[i] = s else out[i] = out[i].copy(sources = out[i].sources + s.sources, also = out[i].also + s.ids - out[i].id)
                for (k in keys) events[k] = i ?: out.lastIndex
                continue
            }
            val at = s.item?.let(byItem::get) ?: s.article?.let(byArticle::get) ?: near(s.at).firstOrNull { i -> same(out[i], s) }
                ?: if (wide) byName[plain(s.name)]?.takeIf { out[it].at.to(s.at) < 40 } else null
            val i = if (at != null) { out[at] = join(out[at], s); at } else { out += s; cells.getOrPut(cell(s.at)) { mutableListOf() } += out.lastIndex; out.lastIndex }
            out[i].item?.let { byItem[it] = i }
            out[i].article?.let { byArticle[it] = i }
            if (wide) byName.putIfAbsent(plain(s.name), i)
        }
        // Articles about restaurants outlive the restaurants, so another source has to know of one too.
        return out.filterNot { it.kind.group == Group.EAT && it.sources == setOf(Source.WIKIPEDIA) }.map(Sorting::storied)
    }

    /** Moves events of which only the town is known to their venue, when that is a place found here. */
    fun settle(spots: List<Spot>): List<Spot> {
        if (spots.none { it.rough && it.showing?.venue != null }) return spots
        val venues = spots.filter { it.showing == null }.associateBy { plain(it.name) }
        return spots.map { s -> if (!s.rough) s else s.showing?.venue?.let { venues[plain(it)] }?.takeIf { it.at.to(s.at) < 40 }?.let { s.copy(at = it.at, rough = false) } ?: s }
    }

    private fun same(a: Spot, b: Spot): Boolean {
        if (a.showing != null || b.showing != null) return false
        val km = a.at.to(b.at)
        // Two different items are two different places, however alike their names, unless one is the other's building.
        if (a.item != null && b.item != null) return km < 0.2 && plain(a.name).removeSuffix("building") == plain(b.name).removeSuffix("building")
        val akin = a.kind.group == b.kind.group || setOf(a.kind.group, b.kind.group) == setOf(Group.SEE, Group.DO)
        return akin && (km < 0.5 && plain(a.name) == plain(b.name) || km < 0.2 && alike(a.name, b.name))
    }

    private fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("""\p{M}"""), "").removePrefix("the ").replace("&", "and").filter(Char::isLetterOrDigit)
    private val filler = setOf("the", "of", "and", "at", "in", "de", "la", "le", "el", "a")
    private fun words(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("""\p{M}"""), "").split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() && it !in filler }.toSet()

    /** "Art Institute" and "The Art Institute of Chicago", but not "Lincoln Park" and "Lincoln Park Zoo". */
    fun alike(a: String, b: String): Boolean {
        if (plain(a) == plain(b)) return true
        val (x, y) = words(a) to words(b)
        val shared = x.intersect(y).size
        if (shared == 0) return false
        val odd = (x union y) - (x intersect y)
        // A word that names a kind of place makes it a different place.
        if (odd.any { it in telling }) return false
        return shared >= 2 && shared.toDouble() / minOf(x.size, y.size) == 1.0 || shared.toDouble() / (x union y).size >= 0.75
    }

    private val telling = setOf("zoo", "park", "garden", "gardens", "museum", "cafe", "store", "shop", "church", "chapel", "library", "theater", "theatre", "conservatory", "beach", "bridge", "tower", "fountain", "aquarium", "gallery", "hall", "north", "south", "east", "west", "restaurant", "bar", "station")
    private val vague = setOf(Kind.LANDMARK, Kind.CURIOSITY, Kind.HISTORIC)

    /** "Lincoln Park" for "Lincoln (Abraham) Park". What stands at the "site of" something is not the thing itself. */
    private fun shortens(short: String, long: String): Boolean {
        val (x, y) = words(short) to words(long)
        return x.size >= 2 && y.size > x.size && y.containsAll(x) && "site" !in y
    }

    private fun join(a: Spot, b: Spot): Spot {
        val kind = if (a.kind in vague && b.kind !in vague) b.kind else a.kind
        val hours = when { b.googleHours -> b.hours; a.googleHours -> a.hours; else -> a.hours?.takeIf { Hours.parse(it) != null } ?: b.hours ?: a.hours }
        return a.copy(
            name = if (Source.WIKIPEDIA in b.sources && shortens(b.name, a.name)) b.name else a.name,
            kind = kind,
            // Only details that suit the kind that was kept.
            details = if (a.kind == b.kind) a.details + b.details else (if (kind == a.kind) a.details else b.details) + (a.details + b.details).filter { it == "offbeat" || it == "art deco" || it == "free" },
            about = listOfNotNull(a.about, b.about).maxByOrNull { it.length }, hours = hours, googleHours = hours != null && (b.googleHours || a.googleHours),
            fame = (maxOf(a.fame, b.fame) + 0.05).coerceAtMost(1.0), address = a.address ?: b.address, website = a.website ?: b.website, article = a.article ?: b.article, item = a.item ?: b.item,
            atlas = a.atlas ?: b.atlas, photo = a.photo ?: b.photo, rating = a.rating ?: b.rating, ratings = a.ratings ?: b.ratings, price = a.price ?: b.price, googleId = a.googleId ?: b.googleId,
            list = a.list ?: b.list, sources = a.sources + b.sources, also = a.also + b.ids - a.id,
        )
    }
}
