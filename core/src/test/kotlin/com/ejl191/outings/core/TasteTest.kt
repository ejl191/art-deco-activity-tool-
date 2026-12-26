package com.ejl191.outings.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class TasteTest {
    private val chicago = Point(41.88, -87.63)
    private var n = 0
    private fun spot(name: String, kind: Kind, vararg details: String, fame: Double = 0.3, hours: String? = null, at: Point = chicago) =
        Spot("t:${n++}", name, kind, at, details.toSet(), fame = fame, hours = hours)
    private fun yes(s: Spot) = Opinion.of(s, Verdict.YES)
    private fun no(s: Spot, narrow: Boolean = false) = Opinion.of(s, Verdict.NO, narrow)

    @Test fun `a no covers the place and others like it`() {
        val war = spot("War Museum", Kind.MUSEUM, "military")
        val taste = Taste(listOf(no(war)))
        assertTrue(taste.ruledOut(war))
        assertTrue("similar", taste.ruledOut(spot("Tank Museum", Kind.MUSEUM, "military")))
        assertFalse("different subject", taste.ruledOut(spot("Art Institute", Kind.MUSEUM, "art")))
        assertFalse("different kind", taste.ruledOut(spot("Grant Park", Kind.PARK)))
        assertTrue("but scored lower", taste.fit(spot("Art Institute", Kind.MUSEUM, "art")) < 0)
        assertEquals("military museums", Taste.describe(no(war)))
    }

    @Test fun `a no can be narrowed to one place`() {
        val war = spot("War Museum", Kind.MUSEUM, "military")
        val taste = Taste(listOf(no(war, narrow = true)))
        assertTrue(taste.ruledOut(war))
        assertFalse(taste.ruledOut(spot("Tank Museum", Kind.MUSEUM, "military")))
    }

    @Test fun `a like protects similar places from a no`() {
        val thai = listOf(yes(spot("Siam", Kind.RESTAURANT, "thai")), no(spot("Bangkok House", Kind.RESTAURANT, "thai")))
        assertFalse(Taste(thai).ruledOut(spot("Thai Garden", Kind.RESTAURANT, "thai")))
        assertTrue(Taste(thai.drop(1)).ruledOut(spot("Thai Garden", Kind.RESTAURANT, "thai")))
        assertFalse(Taste(thai.drop(1), loves = setOf(Kind.RESTAURANT)).ruledOut(spot("Thai Garden", Kind.RESTAURANT, "thai")))
    }

    @Test fun `refusing a small park leaves the famous one`() {
        val taste = Taste(listOf(no(spot("Elm Street Park", Kind.PARK, fame = 0.1))))
        assertTrue(taste.ruledOut(spot("Oak Street Park", Kind.PARK, fame = 0.1)))
        assertFalse(taste.ruledOut(spot("Millennium Park", Kind.PARK, fame = 0.9)))
    }

    @Test fun `branches of a chain count as one place`() {
        val taste = Taste(listOf(no(spot("Hard Rock Cafe", Kind.RESTAURANT, "burgers"), narrow = true)))
        assertTrue(taste.ruledOut(spot("Hard Rock Café".replace('é', 'e'), Kind.RESTAURANT, "american")))
    }

    @Test fun `kinds ruled out by the person never appear`() {
        assertTrue(Taste(emptyList(), never = setOf(Kind.ZOO)).ruledOut(spot("Lincoln Park Zoo", Kind.ZOO, fame = 1.0)))
    }

    @Test fun `likes and visits raise similar places and explain themselves`() {
        val field = spot("Field Museum", Kind.MUSEUM, "natural history")
        val been = Opinion.of(spot("Louvre", Kind.MUSEUM, "art"), Been(chicago, 3, 0, away = true))
        val taste = Taste(listOf(yes(field), been))
        val art = spot("Art Institute", Kind.MUSEUM, "art")
        assertTrue(taste.fit(art) > taste.fit(spot("Tank Museum", Kind.MUSEUM, "military")))
        assertTrue(taste.fit(art) > 0.2)
        assertEquals("Because you have been to Louvre", taste.reason(art))
        assertEquals("Because you liked Field Museum", taste.reason(spot("Dinosaur Hall", Kind.MUSEUM, "natural history")))
        assertNull(taste.reason(spot("Grant Park", Kind.PARK)))
        assertEquals("Because you enjoy parks", Taste(emptyList(), setOf(Kind.PARK)).reason(spot("Grant Park", Kind.PARK)))
        assertTrue("trips count for more", Opinion.of(field, Been(chicago, 1, 0, away = true)).weight > Opinion.of(field, Been(chicago, 1, 0)).weight)
    }

    private val monday = LocalDate.parse("2026-12-28")
    private fun trip(from: LocalDate = monday, to: LocalDate = monday) = Trip("a", Area("Chicago", at = chicago), "$from", "$to")

    @Test fun `the deck leaves out what is shut and what was answered`() {
        val shut = spot("Shut Mondays", Kind.MUSEUM, hours = "Tu-Su 10:00-17:00")
        val open = spot("Open Mondays", Kind.GALLERY, hours = "Mo 10:00-17:00")
        val later = spot("Not now", Kind.PARK)
        val old = spot("Past show", Kind.CONCERT).copy(showing = Showing("2026-12-27", "19:00"))
        val gig = spot("Tonight", Kind.CONCERT).copy(showing = Showing("2026-12-28", "19:00"))
        val all = listOf(shut, open, later, old, gig)
        fun names(t: Trip, now: String) = Deck.order(all, Taste(emptyList()), t, LocalDateTime.parse(now), skip = setOf(later.id)).map { it.spot.name }.toSet()
        assertEquals(setOf("Open Mondays", "Tonight"), names(trip(), "2026-12-20T09:00"))
        assertEquals(setOf("Open Mondays", "Tonight", "Shut Mondays"), names(trip(to = monday.plusDays(1)), "2026-12-20T09:00"))
        assertEquals("too late in the day", setOf("Tonight"), names(trip(), "2026-12-28T16:45"))
        assertEquals(emptySet<String>(), names(trip(), "2026-12-28T19:30"))
    }

    @Test fun `the deck mixes kinds`() {
        val spots = (1..10).map { spot("Museum $it", Kind.MUSEUM, "m$it", fame = 0.8) } + (1..5).map { spot("Park $it", Kind.PARK, fame = 0.6) }
        val first = Deck.order(spots, Taste(emptyList()), trip(), LocalDateTime.parse("2026-12-20T09:00")).take(6).map { it.spot.kind }
        assertTrue("$first", first.count { it == Kind.PARK } >= 2)
    }

    @Test fun `a wide search shows day trips among all there is close by`() {
        val near = (1..80).map { spot("Near $it", Kind.entries[it % 9], fame = 0.8) }
        val far = (1..20).map { spot("Far $it", Kind.entries[it % 9], fame = 0.8, at = Point(42.9, -87.9)) }
        fun away(reach: Double) = Deck.order(near + far, Taste(emptyList()), trip().copy(reach = reach), LocalDateTime.parse("2026-12-20T09:00")).take(20).count { it.distance > EVERYTHING }
        assertTrue("${away(161.0)}", away(161.0) in 3..12)
    }

    @Test fun `every detail reads as words`() {
        assertEquals("Thai restaurants", Details.phrase("thai", Kind.RESTAURANT))
        assertEquals("castles", Details.phrase("castle", Kind.HISTORIC))
        assertEquals("lesser-known parks", Taste.describe(no(spot("Elm", Kind.PARK))))
    }
}
