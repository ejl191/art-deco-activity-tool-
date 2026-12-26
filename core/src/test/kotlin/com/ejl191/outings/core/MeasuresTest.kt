package com.ejl191.outings.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class MeasuresTest {
    private val monday = LocalDate.parse("2026-12-28")
    private fun spot(hours: String?) = Spot("a", "A", Kind.MUSEUM, Point(41.88, -87.63), hours = hours)

    @Test fun `distances and temperatures`() {
        assertEquals(listOf("under 0.1 mi", "0.5 mi", "12 mi"), listOf(0.1, 0.8, 19.0).map(Measures()::distance))
        assertEquals("0.8 km", Measures.forCountry("FR").distance(0.8))
        assertEquals("50°", Measures().temperature(10.0))
        assertEquals("10°", Measures.forCountry("GB").temperature(10.0))
        assertEquals("High 50°, low 32°, 60% chance of rain", Measures().weather(DayWeather("$monday", 10.0, 0.0, 60)))
    }

    @Test fun `opening now and later`() {
        fun say(hours: String?, time: String?) = Measures().opening(spot(hours), monday, time?.let { LocalDateTime.parse("2026-12-28T$it") })
        assertEquals("Open until 5:00 PM", say("10:00-17:00", "12:00"))
        assertEquals("Opens at 10:00 AM", say("10:00-17:00", "08:00"))
        assertEquals("Closed for the day", say("10:00-17:00", "18:00"))
        assertEquals("Closed today", say("Tu-Su 10:00-17:00", "12:00"))
        assertEquals("10:00 AM to 5:00 PM", say("10:00-17:00", null))
        assertEquals("Hours not listed", say(null, "12:00"))
        assertEquals("Open all day", say("24/7", "12:00"))
    }

    @Test fun `date ranges`() {
        assertEquals("Dec 28", Measures.dates(monday, monday))
        assertEquals("Dec 28 to 30", Measures.dates(monday, monday.plusDays(2)))
        assertEquals("Dec 28 to Jan 2", Measures.dates(monday, monday.plusDays(5)))
    }
}
