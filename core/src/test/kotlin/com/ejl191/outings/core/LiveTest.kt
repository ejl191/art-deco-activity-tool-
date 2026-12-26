package com.ejl191.outings.core

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Calls the real services. Runs only with LIVE=1, because they are shared and sometimes busy. */
class LiveTest {
    private val finder = Finder(Http())
    private val today = LocalDate.now()

    @Before fun check() = assumeTrue(System.getenv("LIVE") == "1")

    private fun look(name: String, at: Point, km: Double): Found = runBlocking {
        val start = System.nanoTime()
        val steps = finder.find(Trip(name, Area(name, at = at), "$today", "${today.plusDays(2)}", km), Keys(), today, ZoneId.of("UTC")).toList()
        val found = steps.last()
        println("== $name, $km km: ${found.spots.size} places in ${(System.nanoTime() - start) / 1_000_000} ms. Problems: ${found.problems}")
        println("   By source: ${Source.entries.associateWith { s -> found.spots.count { s in it.sources } }.filterValues { it > 0 }}")
        println("   By kind: ${found.spots.groupingBy { it.kind }.eachCount().toList().sortedByDescending { it.second }}")
        println("   With hours: ${found.spots.count { it.hours != null }}, understood: ${found.spots.count { Hours.parse(it.hours) != null }}")
        println("   Not understood: ${found.spots.mapNotNull { it.hours }.filter { Hours.parse(it) == null }.take(12)}")
        val trip = Trip(name, Area(name, at = at), "$today", "${today.plusDays(2)}", km)
        Deck.order(found.spots, Taste(emptyList()), trip, today.atTime(9, 0)).take(25).forEach { c -> println("   ${"%.2f".format(c.score)}  ${c.spot.name} | ${c.spot.kind.label} ${c.spot.details} | ${c.spot.sources.map { it.name }} | ${c.spot.hours ?: "-"} | ${c.spot.about?.take(70)}") }
        found
    }

    @Test fun chicago() {
        val found = look("Chicago", Point(41.8781, -87.6298), 10.0)
        assertEquals(emptyMap<Source, String>(), found.problems)
        assertTrue(found.spots.size > 300)
        assertTrue(found.spots.any { "Field Museum" in it.name })
        assertTrue(found.spots.count { it.atlas != null } > 5)
        assertTrue(found.spots.count { Source.WIKIVOYAGE in it.sources } > 5)
    }

    /** Everything but the map, which has its own busy spells. */
    private fun guides(name: String, at: Point, km: Double) = runBlocking {
        val found = finder.find(Trip("c", Area(name, at = at), "$today", "${today.plusDays(2)}", km), Keys(), today, ZoneId.of("UTC"), only = setOf(Source.WIKIPEDIA, Source.WIKIVOYAGE, Source.ATLAS)).toList().last()
        println("== Guides, $name: ${found.spots.size}, problems ${found.problems}, by source ${Source.entries.associateWith { s -> found.spots.count { s in it.sources } }.filterValues { it > 0 }}")
        val wiki = found.spots.filter { Source.WIKIPEDIA in it.sources }
        for (k in wiki.map { it.kind }.distinct()) println("   $k: ${wiki.filter { it.kind == k }.sortedByDescending { it.fame }.take(14).map { "${it.name} (${it.about?.take(50)}) ${"%.2f".format(it.fame)}" }}")
        println("   Famous: ${found.spots.filter { it.famous }.sortedByDescending { it.fame }.take(60).map { it.name }}")
        assertEquals(emptyMap<Source, String>(), found.problems)
    }

    @Test fun guidesToChicago() = guides("Chicago", Point(41.8781, -87.6298), 10.0)
    @Test fun guidesToParis() = guides("Paris", Point(48.8566, 2.3522), 5.0)
    @Test fun guidesToMarfa() = guides("Marfa", Point(30.3095, -104.0207), 50.0)

    @Test fun smallTown() { assertTrue(look("Marfa", Point(30.3095, -104.0207), 10.0).spots.size > 5) }
    @Test fun paris() { assertTrue(look("Paris", Point(48.8566, 2.3522), 5.0).spots.size > 300) }

    /** Uses the demonstration key that United States government services share. It allows very few requests, so this fails if run twice in an hour. */
    @Test fun parksAndHistoricPlaces() = runBlocking {
        val today = java.time.LocalDate.now()
        val trip = Trip("t", Area("Bennington", at = Point(42.8781, -73.1968)), "${today.plusDays(1)}", "${today.plusDays(4)}", 80.5)
        val started = System.nanoTime()
        val found = Finder(Http(), Endpoints()).find(trip, Keys(parks = "DEMO_KEY"), today, java.time.ZoneId.of("America/New_York"), only = setOf(Source.PARKS, Source.REGISTER)).last()
        println("Bennington: ${found.spots.size} in ${(System.nanoTime() - started) / 1_000_000} ms, problems ${found.problems}")
        found.spots.sortedByDescending { it.fame }.take(30).forEach { println("  ${it.name} | ${it.kind.label} ${it.details} | ${it.sources} | ${it.hours} | ${it.showing} | ${it.photo}") }
        assertTrue(found.spots.any { "Saratoga" in it.name && Source.PARKS in it.sources })
        assertTrue(found.spots.any { Source.REGISTER in it.sources })
    }

    @Test fun words() = runBlocking {
        val spots = listOf("Field Museum of Natural History", "Eiffel Tower").map { Spot(it, it, Kind.MUSEUM, Point(0.0, 0.0), article = it) }
        val more = finder.describe(spots)
        println(more)
        assertEquals(2, more.size)
        assertTrue(more.values.all { it.first!!.length > 40 && it.second!!.startsWith("https://") })
    }

    @Test fun visits() = runBlocking {
        val been = listOf(Been(Point(41.8663, -87.6168), 1, 0), Been(Point(41.9217, -87.6340), 1, 0), Been(Point(41.8796, -87.6237), 1, 0))
        val known = finder.identify(been, null, { true }) { }
        println(been.map { known[it.key]?.name })
        assertEquals("Field Museum", known[been[0].key]?.name?.take(12))
    }

    @Test fun townsAndWeather() = runBlocking {
        val town = finder.meteo.search("Lisbon").first()
        assertEquals("Europe/Lisbon", town.zone)
        assertTrue(finder.meteo.weather(town.at).size >= 7)
    }
}
