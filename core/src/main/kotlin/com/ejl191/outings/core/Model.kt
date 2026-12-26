package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class Group(val label: String) { SEE("See"), DO("Do"), EAT("Eat"), EVENTS("Events") }

/**
 * What a place is. [minutes] is a typical stay, and [usual] stands in for opening hours nobody has listed, in
 * OpenStreetMap's notation. Plans always mark those as unconfirmed.
 */
enum class Kind(val label: String, val plural: String, val group: Group, val minutes: Int, val usual: String, val outdoors: Boolean = false) {
    MUSEUM("Museum", "museums", Group.SEE, 90, "Tu-Su 10:00-17:00"),
    GALLERY("Gallery", "galleries", Group.SEE, 45, "Tu-Sa 11:00-18:00"),
    LANDMARK("Landmark", "landmarks", Group.SEE, 30, "08:00-22:00", true),
    HISTORIC("Historic site", "historic sites", Group.SEE, 45, "10:00-17:00", true),
    MONUMENT("Monument", "monuments", Group.SEE, 20, "08:00-22:00", true),
    ART("Public art", "public art", Group.SEE, 15, "08:00-22:00", true),
    CURIOSITY("Curiosity", "curiosities", Group.SEE, 30, "10:00-17:00"),
    VIEWPOINT("Viewpoint", "viewpoints", Group.SEE, 30, "sunrise-sunset", true),
    WORSHIP("Place of worship", "places of worship", Group.SEE, 30, "09:00-17:00"),
    LIBRARY("Library", "libraries", Group.SEE, 30, "Mo-Sa 10:00-18:00"),
    PARK("Park", "parks", Group.DO, 60, "sunrise-sunset", true),
    GARDEN("Garden", "gardens", Group.DO, 60, "09:00-17:00", true),
    NATURE("Natural sight", "natural sights", Group.DO, 75, "sunrise-sunset", true),
    BEACH("Beach", "beaches", Group.DO, 120, "sunrise-sunset", true),
    ZOO("Zoo or aquarium", "zoos and aquariums", Group.DO, 150, "10:00-17:00", true),
    THEME_PARK("Theme park", "theme parks", Group.DO, 240, "10:00-18:00", true),
    PLAY("Games and sport", "games and sport", Group.DO, 90, "11:00-22:00"),
    SPA("Spa or baths", "spas and baths", Group.DO, 120, "10:00-19:00"),
    THEATER("Theater", "theaters", Group.DO, 150, "19:00-22:30"),
    CINEMA("Cinema", "cinemas", Group.DO, 130, "12:00-23:00"),
    CAMP("Campground", "campgrounds", Group.DO, 60, "08:00-20:00", true),
    MARKET("Market", "markets", Group.DO, 60, "Mo-Sa 09:00-16:00"),
    SHOP("Shop", "shops", Group.DO, 30, "Mo-Sa 10:00-18:00"),
    RESTAURANT("Restaurant", "restaurants", Group.EAT, 75, "11:30-14:30,17:30-22:00"),
    CAFE("Cafe", "cafes", Group.EAT, 40, "08:00-17:00"),
    SWEETS("Bakery or sweets", "bakeries and sweets", Group.EAT, 20, "Mo-Sa 08:00-18:00"),
    BAR("Bar or pub", "bars and pubs", Group.EAT, 75, "16:00-24:00"),
    BREWERY("Brewery or winery", "breweries and wineries", Group.EAT, 75, "We-Su 13:00-21:00"),
    CONCERT("Concert", "concerts", Group.EVENTS, 150, ""),
    GAME("Sports event", "sports events", Group.EVENTS, 180, ""),
    SHOW("Show", "shows", Group.EVENTS, 150, ""),
    EVENT("Event", "events", Group.EVENTS, 120, ""),
}

enum class Source(val label: String) {
    OSM("OpenStreetMap"), WIKIPEDIA("Wikipedia"), WIKIVOYAGE("Wikivoyage"), ATLAS("Atlas Obscura"),
    GOOGLE("Google"), TICKETMASTER("Ticketmaster"), PARKS("National Park Service"), RECREATION("Recreation.gov"),
    REGISTER("National Register of Historic Places"), CALENDAR("Local calendars"), SAVED("your Google Maps lists");

    /** Asked with a key of the person's own. */
    val keyed: Boolean get() = this in setOf(GOOGLE, TICKETMASTER, PARKS, RECREATION)
    /** Lists things on certain dates, which change too often to keep. */
    val dated: Boolean get() = this in setOf(TICKETMASTER, PARKS, CALENDAR)
}

@Serializable
data class Point(val latitude: Double, val longitude: Double) {
    /** Kilometers in a straight line. */
    fun to(o: Point): Double {
        fun rad(d: Double) = d * PI / 180
        val h = sin(rad(o.latitude - latitude) / 2).pow(2) +
            cos(rad(latitude)) * cos(rad(o.latitude)) * sin(rad(o.longitude - longitude) / 2).pow(2)
        return 2 * 6371.0088 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}

/** When an event is on. [time] is missing while it is to be announced. */
@Serializable
data class Showing(
    val date: String, val time: String? = null, val venue: String? = null, val price: String? = null,
    val end: String? = null, val allDay: Boolean = false,
    /** Later dates it is on again during the trip. */
    val again: List<String> = emptyList(),
) {
    val day: LocalDate? get() = runCatching { LocalDate.parse(date) }.getOrNull()
    val minute: Int? get() = time?.let { Hours.clock(it) }
    val finish: Int? get() = end?.let { Hours.clock(it) }?.takeIf { it > (minute ?: 0) }
    /** A fair or a market, where any time will do, unlike a concert. */
    val dropIn: Boolean get() = allDay || minute != null && (finish ?: 0) - minute!! >= 180
}

/** Somewhere to go. */
@Serializable
data class Spot(
    val id: String,
    val name: String,
    val kind: Kind,
    val at: Point,
    /** What sets it apart from others of its kind, such as "military" or "thai". Used to judge what is similar. */
    val details: Set<String> = emptySet(),
    val about: String? = null,
    /** OpenStreetMap notation. Missing when nobody has listed them. */
    val hours: String? = null,
    /** True when [hours] came from Google. */
    val googleHours: Boolean = false,
    /** 0 to 1. How widely known it is. */
    val fame: Double = 0.0,
    val address: String? = null,
    val website: String? = null,
    /** English Wikipedia article title. */
    val article: String? = null,
    /** Wikidata item, such as Q243. */
    val item: String? = null,
    /** Atlas Obscura page, by its short name. */
    val atlas: String? = null,
    val photo: String? = null,
    val rating: Double? = null,
    val ratings: Int? = null,
    /** 1 to 4. */
    val price: Int? = null,
    val googleId: String? = null,
    val showing: Showing? = null,
    /** The person's own Google Maps list it is on. */
    val list: String? = null,
    /** True when only the town is known, and [at] is its center. */
    val rough: Boolean = false,
    val sources: Set<Source> = emptySet(),
    /** IDs the same place has in other sources. An answer to any one of them counts for all. */
    val also: Set<String> = emptySet(),
) {
    val ids: Set<String> get() = also + id
    val atlasUrl: String? get() = atlas?.let { "https://www.atlasobscura.com/places/$it" }
    val articleUrl: String? get() = article?.let { "https://en.wikipedia.org/wiki/" + it.replace(' ', '_') }

    /** Google does not allow its ratings and hours to be kept, so they last only until the app closes. */
    fun forKeeping(): Spot = if (Source.GOOGLE !in sources) this else copy(
        rating = null, ratings = null, price = null,
        hours = hours.takeUnless { googleHours }, googleHours = false,
        address = address.takeIf { sources.size > 1 }, website = website.takeIf { sources.size > 1 },
    )
}
