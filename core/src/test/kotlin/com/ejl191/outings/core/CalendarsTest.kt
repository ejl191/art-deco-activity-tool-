package com.ejl191.outings.core

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class CalendarsTest {
    private val zone = ZoneId.of("America/New_York")
    private val town = Area("Bennington", "Vermont, United States", Point(42.878, -73.197))
    private val from = LocalDate.parse("2026-12-28") // A Monday.
    private val to = LocalDate.parse("2027-01-10")

    private fun ics(vararg events: String) = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nX-WR-CALNAME:Town\\, of Bennington\r\n" + events.joinToString("") { "BEGIN:VEVENT\r\n${it.trimIndent().replace("\n", "\r\n")}\r\nEND:VEVENT\r\n" } + "END:VCALENDAR\r\n"
    private fun read(vararg events: String) = Ical.read(ics(*events), from, to, zone)
    private fun days(vararg events: String) = read(*events).map { "${it.date}".drop(5) }
    private fun rule(start: String, rule: String) = days("UID:1\nSUMMARY:X\nDTSTART;TZID=America/New_York:$start\nRRULE:$rule")

    @Test fun `a day that ends when it begins is still a day`() {
        val text = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:Winter Fair\nDTSTART:20261229\nDTEND:20261229\nEND:VEVENT\nBEGIN:VEVENT\nSUMMARY:Backwards\nDTSTART:20261229T100000\nDTEND:20261229T090000\nEND:VEVENT\nEND:VCALENDAR"
        val read = Ical.read(text, LocalDate.parse("2026-12-28"), LocalDate.parse("2026-12-30"), ZoneId.of("America/New_York"))
        assertEquals(listOf("Winter Fair", "Backwards"), read.map { it.name })
        assertEquals(listOf(LocalDate.parse("2026-12-29")), read.map { it.date }.distinct())
        assertEquals(null, read[1].end)
    }

    @Test fun `one event with everything`() {
        val e = read("""
            UID:1
            SUMMARY:Winter Jazz\, with friends
            DTSTART;TZID="America/New_York":20261230T190000
            DTEND;TZID="America/New_York":20261230T210000
            LOCATION:Old First Church\, 1 Monument Circle\, Bennington
            DESCRIPTION:<p>A long evening of jazz &amp; more.</p>\nTickets: https://exam
             ple.com/jazz
            BEGIN:VALARM
            DESCRIPTION:Reminder
            END:VALARM""").single()
        assertEquals("Winter Jazz, with friends", e.name)
        assertEquals(LocalDate.parse("2026-12-30") to LocalTime.of(19, 0), e.date to e.start)
        assertEquals("A long evening of jazz & more. Tickets:", e.about)
        assertEquals("https://example.com/jazz", e.url)
        val s = Ical.spots(listOf(e), LocalCalendar("Town", "u", town)).single()
        assertEquals(Kind.CONCERT to setOf("jazz"), s.kind to s.details)
        assertEquals(Showing("2026-12-30", "19:00", "Old First Church", end = "21:00"), s.showing)
        assertEquals("Old First Church, 1 Monument Circle, Bennington", s.address)
        assertTrue(s.rough)
        assertEquals("Town, of Bennington", Ical.name(ics()))
    }

    @Test fun `times come out in the zone of the trip`() {
        assertEquals("2026-12-29T19:30", read("SUMMARY:X\nDTSTART:20261230T003000Z").single().let { "${it.date}T${it.start}" })
        assertEquals("2026-12-30T22:00", read("SUMMARY:X\nDTSTART;TZID=Pacific Standard Time:20261230T190000").single().let { "${it.date}T${it.start}" })
        assertEquals("2026-12-30T19:00", read("SUMMARY:X\nDTSTART:20261230T190000").single().let { "${it.date}T${it.start}" })
    }

    @Test fun `repeats land on the right days`() {
        assertEquals(listOf("12-28", "12-29", "12-30"), rule("20261227T100000", "FREQ=DAILY;UNTIL=20261230T235959Z"))
        assertEquals(listOf("01-02", "01-09"), rule("20260103T090000", "FREQ=WEEKLY;BYDAY=SA"))
        assertEquals(listOf("12-29", "12-31"), rule("20261201T090000", "FREQ=WEEKLY;INTERVAL=2;BYDAY=TU,TH"))
        assertEquals(listOf("01-05"), rule("20260106T090000", "FREQ=MONTHLY;BYDAY=1TU"))
        assertEquals(listOf("12-31"), rule("20260129T090000", "FREQ=MONTHLY;BYDAY=-1TH"))
        assertEquals(listOf("01-08"), rule("20260109T090000", "FREQ=MONTHLY;BYDAY=FR;BYSETPOS=2"))
        assertEquals(listOf("12-31"), rule("20260131T090000", "FREQ=MONTHLY;BYMONTHDAY=-1"))
        assertEquals(listOf("01-01"), rule("20200101T090000", "FREQ=YEARLY"))
        // The third of three.
        assertEquals(listOf("12-28"), rule("20261214T090000", "FREQ=WEEKLY;COUNT=3"))
        assertEquals(emptyList<String>(), rule("20261214T090000", "FREQ=WEEKLY;COUNT=2"))
    }

    @Test fun `cancelled and moved dates are respected`() {
        assertEquals(listOf("01-05", "01-10"), days(
            "UID:1\nSUMMARY:X\nDTSTART:20261222T090000\nRRULE:FREQ=WEEKLY\nEXDATE:20261229T090000",
            "UID:2\nSUMMARY:Y\nDTSTART:20261227T090000\nRRULE:FREQ=WEEKLY;UNTIL=20270103T090000",
            "UID:2\nSUMMARY:Y\nRECURRENCE-ID:20270103T090000\nDTSTART:20270110T090000",
            "UID:3\nSUMMARY:Z\nDTSTART:20261230T090000\nSTATUS:CANCELLED",
        ))
    }

    @Test fun `long events are on every day, and all-day ones have no time`() {
        val on = read("SUMMARY:Exhibit\nDTSTART;VALUE=DATE:20261101\nDTEND;VALUE=DATE:20261231")
        assertEquals(listOf("2026-12-28", "2026-12-29", "2026-12-30"), on.map { "${it.date}" })
        val s = Ical.spots(on, LocalCalendar("Museum", "u", town)).single()
        assertEquals(Showing("2026-12-28", null, "Museum", allDay = true, again = listOf("2026-12-29", "2026-12-30")), s.showing)
        assertEquals(Opening.Open(listOf(Span(9 * 60, 17 * 60))), Opening.of(s, from))
        assertEquals(1, read("SUMMARY:Late\nDTSTART:20261231T220000\nDTEND:20270101T010000").size)
    }

    @Test fun `town business is left out and one card stands for a series`() {
        val c = LocalCalendar("Town", "u", town)
        val all = read(
            "UID:1\nSUMMARY:Select Board Meeting\nDTSTART:20261228T180000", "UID:2\nSUMMARY:Library closed\nDTSTART;VALUE=DATE:20270101", "UID:3\nSUMMARY:Virtual book club\nDTSTART:20261229T180000",
            "UID:4\nSUMMARY:Yoga\nLOCATION:https://zoom.us/j/1\nDTSTART:20261229T180000",
            "UID:5\nSUMMARY:Farmers Market\nDTSTART:20260103T090000\nDTEND:20260103T130000\nRRULE:FREQ=WEEKLY", "UID:6\nSUMMARY:Family Story Time\nDTSTART:20261229T100000",
        )
        val spots = Ical.spots(all, c)
        assertEquals(listOf("Family Story Time", "Farmers Market"), spots.map { it.name })
        val market = spots.last()
        assertEquals(Showing("2027-01-02", "09:00", null, end = "13:00", again = listOf("2027-01-09")).copy(venue = "Town"), market.showing)
        // Later the same morning it is still worth going.
        val trip = Trip("t", town, "2027-01-02", "2027-01-02")
        assertEquals(1, Deck.order(listOf(market), Taste(emptyList()), trip, LocalDateTime.parse("2027-01-02T11:00")).size)
        assertEquals(0, Deck.order(listOf(market), Taste(emptyList()), trip, LocalDateTime.parse("2027-01-02T12:45")).size)
    }

    @Test fun `links people copy become calendar links`() {
        fun tidy(s: String) = Calendars.Links.tidy(s)?.toString()
        assertEquals("https://example.org/events.ics", tidy(" webcal://example.org/events.ics "))
        assertEquals("https://example.org/events.ics", tidy("http://example.org/events.ics"))
        assertEquals("https://example.org/events", tidy("example.org/events"))
        val google = "https://calendar.google.com/calendar/ical/town%40group.calendar.google.com/public/basic.ics"
        assertEquals(google, tidy("https://calendar.google.com/calendar/embed?src=town%40group.calendar.google.com&ctz=America%2FNew_York"))
        assertEquals(google, tidy("https://calendar.google.com/calendar/u/0?cid=dG93bkBncm91cC5jYWxlbmRhci5nb29nbGUuY29t"))
        assertNull(tidy("not a link"))
    }

    @Test fun `a page that mentions its calendar is followed to it`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest) = when (r.path) {
                "/events/" -> MockResponse().setBody("""<html><link rel="alternate" type="text/calendar" href="/events/?ical=1&#038;x=2"><a href="/about">About</a></html>""")
                "/events/?ical=1&x=2" -> MockResponse().setBody(ics("SUMMARY:Concert\nDTSTART:${LocalDate.now().plusDays(3).toString().replace("-", "")}T190000"))
                "/plain" -> MockResponse().setBody("<html>Nothing</html>")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val calendars = Calendars(Http(retryDelays = emptyList()))
        val (c, on) = calendars.open("${server.url("/events/")}", town, LocalDate.now())
        assertEquals("Town, of Bennington" to 1, c.name to on)
        assertEquals("${server.url("/events/?ical=1&x=2")}", c.url)
        assertTrue(runCatching { calendars.open("${server.url("/plain")}", town, LocalDate.now()) }.exceptionOrNull() is Said)
        server.shutdown()
    }
}
