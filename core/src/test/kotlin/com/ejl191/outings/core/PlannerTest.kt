package com.ejl191.outings.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PlannerTest {
    private val center = Point(41.88, -87.63)
    private val monday = LocalDate.parse("2026-12-28")
    private val tuesday = monday.plusDays(1)
    private var n = 0
    /** [x] and [y] are kilometers east and north of the center. */
    private fun spot(name: String, kind: Kind, x: Double, y: Double, hours: String? = "Mo-Su 09:00-18:00", fame: Double = 0.5) =
        Spot("p:${n++}", name, kind, Point(center.latitude + y / 111.2, center.longitude + x / 82.8), hours = hours, fame = fame)
    private fun card(s: Spot, score: Double = 1.0) = Card(s, null, score, 0.0)
    private val dinner = "Mo-Su 11:30-23:00"

    /** Every plan must hold together: in order, open, with time to travel. */
    private fun check(p: Itinerary, choices: PlanChoices) {
        for (d in p.days) {
            var clock = choices.start
            for ((i, s) in d.stops.withIndex()) {
                assertTrue("${s.spot?.name} starts ${s.start} before $clock", s.start >= clock + s.travel + if (i > 0) choices.pace.pause else 0)
                assertTrue(s.end > s.start)
                val open = s.spot?.let { Opening.of(it, LocalDate.parse(d.date)) }
                assertNotEquals("${s.spot?.name} is shut", Opening.Closed, open)
                if (open is Opening.Open) assertTrue("${s.spot?.name} ${s.start}-${s.end} in ${open.spans}", open.spans.any { s.start >= it.from && s.end <= it.to + 5 })
                clock = s.end
            }
        }
        val ids = p.days.flatMap { it.stops }.mapNotNull { it.spot?.id }
        assertEquals("nothing twice", ids.size, ids.toSet().size)
    }

    @Test fun `places are grouped by where they are and meals fall in between`() {
        val north = listOf(spot("N1", Kind.MUSEUM, 0.0, 6.0), spot("N2", Kind.GALLERY, 0.3, 6.2), spot("N3", Kind.PARK, 0.1, 6.4))
        val south = listOf(spot("S1", Kind.MUSEUM, 0.0, -6.0), spot("S2", Kind.GALLERY, 0.3, -6.2), spot("S3", Kind.PARK, 0.1, -6.4))
        val eats = listOf(spot("North Lunch", Kind.RESTAURANT, 0.2, 6.1, dinner), spot("South Lunch", Kind.RESTAURANT, 0.2, -6.1, dinner), spot("North Dinner", Kind.RESTAURANT, 0.2, 6.3, dinner), spot("South Dinner", Kind.RESTAURANT, 0.2, -6.3, dinner))
        val choices = PlanChoices(fill = false)
        val plan = Planner(choices, listOf(monday, tuesday)).plan(listOf(north[0], south[0], north[1], south[1], north[2], south[2]), eats.map { card(it) })
        check(plan, choices)
        assertEquals(emptyList<LeftOut>(), plan.left)
        for (d in plan.days) {
            val names = d.stops.mapNotNull { it.spot?.name }
            assertEquals("$names", 1, names.map { it.first() }.toSet().size)
            assertEquals(listOf(Meal.LUNCH, Meal.DINNER), d.stops.mapNotNull { it.meal })
            assertTrue(d.stops.first { it.meal == Meal.LUNCH }.start in 705..810)
            assertTrue(d.stops.first { it.meal == Meal.DINNER }.start in 1065..1170)
            assertTrue(d.stops.filter { it.meal != null }.all { it.suggested })
        }
    }

    @Test fun `meals keep to their time unless something needs them earlier`() {
        val morning = spot("Museum", Kind.MUSEUM, 0.2, 0.0, "Mo-Su 09:30-17:00")
        val choices = PlanChoices(fill = false)
        fun lunch(more: List<Spot>) = Planner(choices, listOf(monday)).plan(listOf(morning) + more, emptyList()).also { check(it, choices) }.days[0].stops.first { it.meal == Meal.LUNCH }.start
        assertEquals(12 * 60 + 30, lunch(emptyList()))
        assertTrue(lunch(listOf(spot("Matinee", Kind.THEATER, 0.3, 0.0).copy(showing = Showing("$monday", "13:15")))) < 12 * 60 + 15)
    }

    @Test fun `opening days decide which day`() {
        val shutMonday = spot("Museum", Kind.MUSEUM, 0.5, 0.0, "Tu-Su 10:00-17:00")
        val onlyMonday = spot("Market", Kind.MARKET, 0.5, 0.5, "Mo 09:00-12:00")
        val shut = spot("Weekend garden", Kind.GARDEN, 0.0, 0.5, "Sa,Su 10:00-16:00")
        val choices = PlanChoices(fill = false)
        val plan = Planner(choices, listOf(monday, tuesday)).plan(listOf(shutMonday, onlyMonday, shut), emptyList())
        check(plan, choices)
        assertEquals(listOf("Market"), plan.days[0].stops.mapNotNull { it.spot?.name })
        assertEquals(listOf("Museum"), plan.days[1].stops.mapNotNull { it.spot?.name })
        assertEquals("Closed on your dates", plan.left.single().reason)
        // With nobody to suggest, meals still get a time.
        assertEquals(2, plan.days[0].stops.count { it.meal != null && it.spot == null })
    }

    @Test fun `events keep their time and everything else moves around them`() {
        val gig = spot("Jazz night", Kind.CONCERT, 1.0, 0.0, null).copy(showing = Showing("2026-12-29", "20:00"))
        val gone = spot("Old gig", Kind.CONCERT, 1.0, 0.0, null).copy(showing = Showing("2026-12-20", "20:00"))
        val museum = spot("Museum", Kind.MUSEUM, 0.5, 0.0)
        val choices = PlanChoices(fill = false)
        val plan = Planner(choices, listOf(monday, tuesday)).plan(listOf(museum, gig, gone), listOf(card(spot("Bistro", Kind.RESTAURANT, 0.8, 0.0, dinner))))
        check(plan, choices)
        val last = plan.days[1].stops.last()
        assertEquals("Jazz night", last.spot!!.name)
        assertEquals(20 * 60, last.start)
        assertEquals("Not on during your dates", plan.left.single().reason)
    }

    @Test fun `free time is filled with nearby suggestions, not distant ones`() {
        val liked = spot("Museum", Kind.MUSEUM, 0.2, 0.0)
        val more = listOf(spot("Near park", Kind.PARK, 0.4, 0.1), spot("Near gallery", Kind.GALLERY, 0.1, 0.3), spot("Far garden", Kind.GARDEN, 15.0, 0.0, fame = 1.0)).map { card(it) }
        val choices = PlanChoices()
        val plan = Planner(choices, listOf(monday), base = center).plan(listOf(liked), more)
        check(plan, choices)
        val stops = plan.days[0].stops
        assertEquals(setOf("Museum", "Near park", "Near gallery"), stops.mapNotNull { it.spot?.name }.toSet())
        assertEquals(setOf("Near park", "Near gallery"), stops.filter { it.suggested }.mapNotNull { it.spot?.name }.toSet())
        assertFalse(Planner(choices.copy(fill = false), listOf(monday)).plan(listOf(liked), more).days[0].stops.any { it.suggested })
    }

    @Test fun `outdoor places go on the dry day`() {
        val weather = listOf(DayWeather("$monday", 8.0, 2.0, 90, 63), DayWeather("$tuesday", 9.0, 1.0, 5, 0))
        val plan = Planner(PlanChoices(fill = false), listOf(monday, tuesday), weather).plan(listOf(spot("Garden", Kind.GARDEN, 0.1, 0.1), spot("Beach", Kind.BEACH, 0.2, 0.1), spot("Museum", Kind.MUSEUM, 0.1, 0.2)), emptyList())
        assertEquals(listOf("Museum"), plan.days[0].stops.mapNotNull { it.spot?.name })
        assertEquals(setOf("Garden", "Beach"), plan.days[1].stops.mapNotNull { it.spot?.name }.toSet())
    }

    @Test fun `unlisted hours are assumed and marked`() {
        val plan = Planner(PlanChoices(fill = false), listOf(monday, tuesday)).plan(listOf(spot("Museum", Kind.MUSEUM, 0.1, 0.1, hours = null)), emptyList())
        assertEquals("museums usually shut on Mondays", 0, plan.days[0].stops.count { it.spot != null })
        assertFalse(plan.days[1].stops.single { it.spot != null }.confirmed)
    }

    @Test fun `a plan made in the afternoon starts from then`() {
        val plan = Planner(PlanChoices(fill = false), listOf(monday), notBefore = mapOf(monday to 15 * 60)).plan(listOf(spot("Museum", Kind.MUSEUM, 0.1, 0.1)), emptyList())
        assertEquals(listOf(null, Meal.DINNER), plan.days[0].stops.map { it.meal })
        assertTrue(plan.days[0].stops[0].start >= 15 * 60)
    }

    @Test fun `too many places are left out with a reason`() {
        val many = (1..9).map { spot("Museum $it", Kind.MUSEUM, it * 0.1, 0.0) }
        val choices = PlanChoices(pace = Pace.RELAXED, fill = false)
        val plan = Planner(choices, listOf(monday)).plan(many, emptyList())
        check(plan, choices)
        assertEquals(3, plan.days[0].stops.count { it.spot != null })
        assertEquals(6, plan.left.size)
    }

    @Test fun `liked restaurants are used for meals first`() {
        val liked = spot("Favorite", Kind.RESTAURANT, 0.5, 0.0, dinner)
        val plan = Planner(PlanChoices(fill = false), listOf(monday)).plan(listOf(liked, spot("Museum", Kind.MUSEUM, 0.1, 0.0)), listOf(card(spot("Other", Kind.RESTAURANT, 0.1, 0.0, dinner))))
        val meals = plan.days[0].stops.filter { it.meal != null }
        assertEquals(setOf("Favorite", "Other"), meals.map { it.spot!!.name }.toSet())
        assertFalse(meals.first { it.spot!!.name == "Favorite" }.suggested)
        assertEquals(emptyList<LeftOut>(), plan.left)
    }

    @Test fun `nobody is sent back a hundred miles for a meal`() {
        val far = spot("Dunes", Kind.PARK, 0.0, 140.0)
        val eats = (1..3).map { card(spot("Diner $it", Kind.RESTAURANT, 0.1 * it, 0.0, dinner)) }
        val away = Planner(PlanChoices(travel = Travel.DRIVE, fill = false), listOf(monday)).plan(listOf(far), eats).days[0].stops
        assertEquals("Dunes", away.single { it.meal == null }.spot!!.name)
        val i = away.indexOfFirst { it.spot?.name == "Dunes" }
        assertTrue("dinner is wherever suits out there", away.drop(i + 1).filter { it.meal != null }.all { it.spot == null })
        // Close by, meals still get somewhere to eat.
        val near = Planner(PlanChoices(travel = Travel.DRIVE, fill = false), listOf(monday)).plan(listOf(spot("Museum", Kind.MUSEUM, 0.5, 0.0)), eats).days[0].stops
        assertTrue(near.filter { it.meal != null }.all { it.spot != null })
    }

    @Test fun `somewhere too far to walk to says so`() {
        val far = spot("Dunes", Kind.PARK, 0.0, 80.0)
        fun plan(how: Travel) = Planner(PlanChoices(travel = how, fill = false), listOf(monday), base = center).plan(listOf(far), emptyList())
        assertEquals("Too far to reach without driving", plan(Travel.WALK).left.single().reason)
        assertEquals(emptyList<LeftOut>(), plan(Travel.DRIVE).left)
    }

    @Test fun `a long busy trip is planned quickly`() {
        val liked = (1..40).map { spot("L$it", Kind.entries[it % 9], (it * 7 % 13) * 0.4, (it * 5 % 11) * 0.4) }
        val more = (1..200).map { card(spot("M$it", if (it % 2 == 0) Kind.RESTAURANT else Kind.PARK, (it * 7 % 17) * 0.4, (it * 5 % 19) * 0.4, dinner.takeIf { _ -> it % 2 == 0 })) }
        val began = System.nanoTime()
        val choices = PlanChoices(pace = Pace.FULL, travel = Travel.TRANSIT)
        val plan = Planner(choices, (0L..9L).map(monday::plusDays)).plan(liked, more)
        check(plan, choices)
        val took = (System.nanoTime() - began) / 1_000_000
        println("Planned ten days in $took ms, leaving out ${plan.left.size}")
        assertTrue("$took ms", took < 5000)
    }

    @Test fun `times read well`() {
        assertEquals(listOf("12:00 AM", "9:05 AM", "12:30 PM", "1:15 AM"), listOf(0, 545, 750, 1515).map { Planner.clock(it) })
        assertEquals("21:00", Planner.clock(1260, true))
        assertEquals(listOf("45 min", "1 hr", "1 hr 30 min", "2 hr"), listOf(45, 60, 90, 118).map(Planner::length))
        assertEquals(8, Travel.DRIVE.minutes(0.45)) // Walks instead.
        assertTrue(Travel.DRIVE.minutes(50.0) in 65..85)
        assertTrue("a hundred miles is mostly highway", Travel.DRIVE.minutes(161.0) in 150..180)
    }
}
