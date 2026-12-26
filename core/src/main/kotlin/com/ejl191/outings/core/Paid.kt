package com.ejl191.outings.core

import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.ln

/** What an Android app sends to use a key that is locked to it. */
data class AppIdentity(val packageName: String, val certificate: String)

/** The person's own Google Places key: ratings, and hours that are nearly always listed. */
class GooglePlaces(private val http: Http, private val at: Endpoints, private val app: AppIdentity? = null) {
    /** One search per group, because each returns at most 20 places. */
    internal val groups = listOf(
        listOf("museum", "art_gallery", "historical_landmark", "historical_place", "monument", "cultural_landmark"),
        listOf("park", "national_park", "state_park", "botanical_garden", "garden", "hiking_area", "beach"),
        listOf("zoo", "aquarium", "amusement_park", "water_park", "bowling_alley", "observation_deck", "tourist_attraction", "planetarium"),
        listOf("restaurant"), listOf("cafe", "coffee_shop", "bakery", "ice_cream_shop"), listOf("bar", "pub", "wine_bar", "night_club", "comedy_club", "performing_arts_theater"),
    )
    /** How many searches one refresh uses. */
    val cost: Int get() = groups.size

    /** Popular places in [group]. Asks only for fields in the tier that has 1,000 free searches a month. */
    suspend fun around(key: String, center: Point, km: Double, group: List<String>): List<Spot> {
        val body = buildJsonObject {
            putJsonArray("includedTypes") { group.forEach { add(it) } }
            put("maxResultCount", 20)
            put("rankPreference", "POPULARITY")
            put("languageCode", "en")
            putJsonObject("locationRestriction") { putJsonObject("circle") { putJsonObject("center") { put("latitude", center.latitude); put("longitude", center.longitude) }; put("radius", minOf(km, FARTHEST) * 1000) } }
        }
        return http.post(at.google.newBuilder().addPathSegment("places:searchNearby").build(), body, headers(key, FIELDS.joinToString(",") { "places.$it" }))["places"].list().mapNotNull(::spot)
    }

    /** What the place with this ID is. Uses the cheaper tier, with 5,000 free lookups a month. */
    suspend fun identify(key: String, id: String): Spot? =
        spot(http.json(at.google.newBuilder().addPathSegment("places").addPathSegment(id).build(), headers(key, "id,displayName,location,types,primaryType")))

    /** The ID of the place called [name] near [near]. Asks for nothing else, which is the cheapest search Google has. */
    suspend fun find(key: String, name: String, near: Point): String? {
        val body = buildJsonObject {
            put("textQuery", name)
            put("pageSize", 1)
            putJsonObject("locationBias") { putJsonObject("circle") { putJsonObject("center") { put("latitude", near.latitude); put("longitude", near.longitude) }; put("radius", Saved.OUT * 1000) } }
        }
        return http.post(at.google.newBuilder().addPathSegment("places:searchText").build(), body, headers(key, "places.id"))["places"].list().firstOrNull()["id"].text()
    }

    private fun headers(key: String, fields: String) = buildMap {
        put("X-Goog-Api-Key", key)
        put("X-Goog-FieldMask", fields)
        if (app != null) { put("X-Android-Package", app.packageName); put("X-Android-Cert", app.certificate) }
    }

    private fun spot(p: JsonElement): Spot? {
        if (p["businessStatus"].text().let { it != null && it != "OPERATIONAL" }) return null
        val id = p["id"].text() ?: return null
        val name = p["displayName"]["text"].text() ?: return null
        val found = sort(listOfNotNull(p["primaryType"].text()) + p["types"].list().mapNotNull { it.text() }, name) ?: return null
        val count = p["userRatingCount"].num() ?: 0.0
        val hours = hours(p["regularOpeningHours"])
        return Spot(
            id = "g:$id", name = name, kind = found.kind, details = found.details, at = Point(p["location"]["latitude"].num() ?: return null, p["location"]["longitude"].num() ?: return null),
            hours = hours, googleHours = hours != null, fame = (ln(count.coerceAtLeast(1.0)) / ln(60_000.0) * if (found.kind.group == Group.EAT) 0.6 else 1.0).coerceIn(0.1, 1.0), address = p["shortFormattedAddress"].text(), website = p["websiteUri"].text(),
            rating = p["rating"].num(), ratings = count.toInt().takeIf { it > 0 },
            price = when (p["priceLevel"].text()) { "PRICE_LEVEL_INEXPENSIVE" -> 1; "PRICE_LEVEL_MODERATE" -> 2; "PRICE_LEVEL_EXPENSIVE" -> 3; "PRICE_LEVEL_VERY_EXPENSIVE" -> 4; else -> null },
            googleId = id, sources = setOf(Source.GOOGLE),
        )
    }

    companion object {
        /** Google searches no farther out than this many kilometers. */
        const val FARTHEST = 50.0

        private val FIELDS = listOf("id", "displayName", "location", "types", "primaryType", "businessStatus", "rating", "userRatingCount", "regularOpeningHours", "priceLevel", "websiteUri", "shortFormattedAddress")
        private val DAYS = listOf("Su", "Mo", "Tu", "We", "Th", "Fr", "Sa")

        internal fun sort(types: List<String>, name: String): Sorting.Found? = types.firstNotNullOfOrNull { t ->
            when (t) {
                "museum" -> Sorting.Found(Kind.MUSEUM, Sorting.subject(name)); "art_gallery" -> Sorting.Found(Kind.GALLERY)
                "historical_landmark", "historical_place" -> Sorting.Found(Kind.HISTORIC); "monument" -> Sorting.Found(Kind.MONUMENT); "cultural_landmark" -> Sorting.Found(Kind.LANDMARK)
                "sculpture" -> Sorting.Found(Kind.ART, "statue"); "national_park" -> Sorting.Found(Kind.NATURE, "national park"); "state_park", "wildlife_refuge" -> Sorting.Found(Kind.NATURE, "nature reserve"); "hiking_area" -> Sorting.Found(Kind.NATURE)
                "botanical_garden", "garden" -> Sorting.Found(Kind.GARDEN); "beach" -> Sorting.Found(Kind.BEACH); "zoo" -> Sorting.Found(Kind.ZOO, "zoo"); "aquarium" -> Sorting.Found(Kind.ZOO, "aquarium")
                "amusement_park" -> Sorting.Found(Kind.THEME_PARK); "water_park" -> Sorting.Found(Kind.THEME_PARK, "water park"); "bowling_alley" -> Sorting.Found(Kind.PLAY, "bowling"); "video_arcade", "amusement_center" -> Sorting.Found(Kind.PLAY, "arcade")
                "observation_deck" -> Sorting.Found(Kind.VIEWPOINT); "planetarium" -> Sorting.Found(Kind.MUSEUM, "planetarium"); "performing_arts_theater", "concert_hall", "opera_house" -> Sorting.Found(Kind.THEATER); "movie_theater" -> Sorting.Found(Kind.CINEMA)
                "comedy_club" -> Sorting.Found(Kind.THEATER, "comedy"); "library" -> Sorting.Found(Kind.LIBRARY); "book_store" -> Sorting.Found(Kind.SHOP, "bookshop"); "market" -> Sorting.Found(Kind.MARKET); "spa", "sauna" -> Sorting.Found(Kind.SPA)
                "church" -> Sorting.Found(Kind.WORSHIP, "church"); "mosque" -> Sorting.Found(Kind.WORSHIP, "mosque"); "synagogue" -> Sorting.Found(Kind.WORSHIP, "synagogue"); "hindu_temple" -> Sorting.Found(Kind.WORSHIP, "temple")
                "coffee_shop" -> Sorting.Found(Kind.CAFE, "coffee"); "cafe" -> Sorting.Found(Kind.CAFE); "bakery", "dessert_shop" -> Sorting.Found(Kind.SWEETS); "ice_cream_shop" -> Sorting.Found(Kind.SWEETS, "ice cream")
                "night_club" -> Sorting.Found(Kind.BAR, "nightclub"); "pub" -> Sorting.Found(Kind.BAR, "pub"); "bar", "wine_bar" -> Sorting.Found(Kind.BAR); "brewery" -> Sorting.Found(Kind.BREWERY, "brewery"); "winery" -> Sorting.Found(Kind.BREWERY, "winery")
                "hamburger_restaurant" -> Sorting.Found(Kind.RESTAURANT, "burgers"); "steak_house" -> Sorting.Found(Kind.RESTAURANT, "steakhouse"); "restaurant" -> Sorting.Found(Kind.RESTAURANT)
                "park" -> Sorting.Found(Kind.PARK); "plaza" -> Sorting.Found(Kind.LANDMARK, "square"); "tourist_attraction" -> Sorting.of(name) ?: Sorting.Found(Kind.LANDMARK)
                else -> if (t.endsWith("_restaurant") && t != "fast_food_restaurant") Sorting.Found(Kind.RESTAURANT, t.removeSuffix("_restaurant").replace('_', ' ')) else null
            }
        }

        /** Google's weekly periods in OpenStreetMap's notation, so the rest of the app deals with one kind of hours. */
        internal fun hours(h: JsonElement?): String? {
            val periods = h["periods"].list().ifEmpty { return null }
            if (periods.size == 1 && periods[0]["close"] == null) return "24/7"
            val open = sortedMapOf<Int, MutableList<String>>()
            fun clock(e: JsonElement?) = "%02d:%02d".format(e["hour"].num()?.toInt() ?: 0, e["minute"].num()?.toInt() ?: 0)
            for (p in periods) open.getOrPut(p["open"]["day"].num()?.toInt() ?: return null) { mutableListOf() } += clock(p["open"]) + "-" + clock(p["close"]).let { if (it == "00:00") "24:00" else it }
            return (0..6).joinToString("; ") { d -> DAYS[d] + " " + (open[d]?.joinToString(",") ?: "off") }
        }
    }
}

/** Dated events, with the person's own free Ticketmaster key. */
class Ticketmaster(private val http: Http, private val at: Endpoints) {
    suspend fun around(key: String, center: Point, km: Double, from: LocalDate, to: LocalDate, zone: ZoneId): List<Spot> {
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
        val answer = http.json(
            at.ticketmaster.with(
                "apikey" to key, "latlong" to "${Osm.coord(center.latitude)},${Osm.coord(center.longitude)}", "radius" to "${km.toInt().coerceIn(5, 200)}", "unit" to "km", "size" to "150", "sort" to "relevance,desc", "locale" to "*",
                "startDateTime" to from.atStartOfDay(zone).withZoneSameInstant(ZoneOffset.UTC).format(stamp), "endDateTime" to to.plusDays(1).atStartOfDay(zone).withZoneSameInstant(ZoneOffset.UTC).format(stamp),
            ),
        )
        return answer["_embedded"]["events"].list().mapNotNull(::spot).distinctBy { listOf(it.name, it.showing?.venue, it.showing?.date) }
    }

    private fun spot(e: JsonElement): Spot? {
        if (e["dates"]["status"]["code"].text() in setOf("cancelled", "canceled", "postponed")) return null
        val start = e["dates"]["start"]
        val date = start["localDate"].text() ?: return null
        val venue = e["_embedded"]["venues"].list().firstOrNull()
        val sort = e["classifications"].list().firstOrNull()
        fun word(key: String) = sort[key]["name"].text()?.takeIf { it !in setOf("Undefined", "Other", "Miscellaneous") }
        val segment = word("segment")
        val genre = word("genre")?.lowercase()
        val price = e["priceRanges"].list().firstOrNull()?.let { p -> p["min"].num()?.let { min -> "From ${if (p["currency"].text() == "USD") "$" else (p["currency"].text().orEmpty() + " ")}${Math.round(min)}" } }
        val name = e["name"].text() ?: return null
        return Spot(
            id = "tm:${e["id"].text() ?: return null}", name = name, details = setOfNotNull(genre),
            // Parking and other extras are sold as if they were events.
            kind = if (Regex("""\bparking\b|\bshuttle\b|vip upgrade""", RegexOption.IGNORE_CASE).containsMatchIn(name)) return null else when (segment) { "Music" -> Kind.CONCERT; "Sports" -> Kind.GAME; "Arts & Theatre" -> Kind.SHOW; else -> Kind.EVENT },
            at = Point(venue["location"]["latitude"].num() ?: return null, venue["location"]["longitude"].num() ?: return null), about = e["info"].text()?.let(Wikivoyage::shorten), fame = 0.4,
            address = venue["address"]["line1"].text(), website = e["url"].text(), sources = setOf(Source.TICKETMASTER),
            showing = Showing(date, start["localTime"].text()?.take(5)?.takeIf { start["timeTBA"].text() != "true" && start["noSpecificTime"].text() != "true" }, venue["name"].text(), price),
        )
    }
}

/** Towns by name, and the weather. */
class OpenMeteo(private val http: Http, private val at: Endpoints) {
    suspend fun search(query: String): List<Area> {
        if (query.isBlank()) return emptyList()
        // "Portland, Maine" finds nothing as one phrase, so the part after the comma sorts the answers instead.
        val name = query.substringBefore(',').trim()
        val within = query.substringAfter(',', "").trim().lowercase()
        val found = http.json(at.geocoding.with("name" to name, "count" to if (within.isEmpty()) "10" else "50", "format" to "json", "language" to "en"))["results"].list().mapNotNull { r ->
            val area = Area(
                r["name"].text() ?: return@mapNotNull null, listOfNotNull(r["admin1"].text(), r["country"].text()).distinct().joinToString(", "),
                Point(r["latitude"].num() ?: return@mapNotNull null, r["longitude"].num() ?: return@mapNotNull null), r["timezone"].text(),
            )
            area to (area.region + ", " + r["country_code"].text().orEmpty()).lowercase()
        }
        return (if (within.isEmpty()) found else found.filter { within in it.second }.ifEmpty { found }).map { it.first }.take(10)
    }

    /** Up to 16 days ahead. Days beyond that are missing. */
    suspend fun weather(at: Point): List<DayWeather> {
        val d = http.json(
            this.at.forecast.with(
                "latitude" to Osm.coord(at.latitude), "longitude" to Osm.coord(at.longitude), "daily" to "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max", "timezone" to "auto", "forecast_days" to "16",
            ),
        )["daily"]
        return d["time"].list().mapIndexedNotNull { i, t ->
            DayWeather(t.text() ?: return@mapIndexedNotNull null, d["temperature_2m_max"].list().getOrNull(i).num() ?: return@mapIndexedNotNull null, d["temperature_2m_min"].list().getOrNull(i).num() ?: return@mapIndexedNotNull null,
                d["precipitation_probability_max"].list().getOrNull(i).num()?.toInt(), d["weather_code"].list().getOrNull(i).num()?.toInt() ?: 0)
        }
    }
}
