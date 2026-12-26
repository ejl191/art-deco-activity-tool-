package com.ejl191.outings.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class HoursTest {
    private val monday = LocalDate.parse("2026-12-28")
    private fun on(hours: String, day: LocalDate = monday): String? =
        Hours.parse(hours)?.on(day)?.joinToString { "%02d:%02d-%02d:%02d".format(it.from / 60, it.from % 60, it.to / 60, it.to % 60) }

    @Test fun `everyday hours`() {
        assertEquals("09:00-17:00", on("Mo-Fr 09:00-17:00; Sa 10:00-14:00"))
        assertEquals("10:00-14:00", on("Mo-Fr 09:00-17:00; Sa 10:00-14:00", monday.plusDays(5)))
        assertEquals("", on("Mo-Fr 09:00-17:00; Sa 10:00-14:00", monday.plusDays(6)))
        assertEquals("11:30-14:30, 17:30-22:00", on("11:30-14:30,17:30-22:00"))
        assertEquals("11:30-14:30, 17:30-22:00", on("Mo-Su 11:30-14:30, 17:30-22:00"))
        assertEquals("00:00-24:00", on("24/7"))
        assertEquals("09:00-17:00", on("Mo,We,Fr 9:00-17:00"))
        assertEquals("", on("Mo,We,Fr 09:00-17:00", monday.plusDays(1)))
    }

    @Test fun `later rules replace earlier ones`() {
        assertEquals("", on("Mo-Su 10:00-18:00; Mo off"))
        assertEquals("12:00-16:00", on("10:00-18:00; Mo 12:00-16:00"))
        assertEquals("10:00-18:00", on("Mo-Su 10:00-18:00; PH off"))
        assertEquals("10:00-18:00", on("Mo-Su,PH 10:00-18:00"))
        assertEquals("09:00-12:00, 13:00-15:00", on("Mo-Fr 09:00-12:00, Mo 13:00-15:00"))
        assertEquals("10:00-18:00", on("Tu-Fr 09:00-12:00, Mo 10:00-18:00"))
    }

    @Test fun `past midnight and round the week`() {
        assertEquals("18:00-26:00", on("Mo-Su 18:00-02:00"))
        assertEquals("20:00-28:00", on("Fr-Mo 20:00-04:00"))
        assertEquals("", on("Fr-Mo 20:00-04:00", monday.plusDays(1)))
        assertEquals("18:00-21:00", on("Mo 18:00+"))
    }

    @Test fun `seasons`() {
        assertEquals("10:00-16:00", on("Apr-Oct: 09:00-18:00; Nov-Mar: 10:00-16:00"))
        assertEquals("10:00-16:00", on("Apr-Oct Mo-Su 09:00-18:00; Nov-Mar Mo-Fr 10:00-16:00"))
        assertEquals("", on("Apr 01-Sep 30: Mo-Su 09:00-18:00"))
        assertEquals("09:00-18:00", on("Apr 01-Sep 30 09:00-18:00", LocalDate.parse("2026-07-01")))
        assertEquals("", on("Mo-Su 09:00-17:00; Dec 24-28 off"))
        assertEquals("", on("Mo-Su 09:00-17:00; Dec 25-Jan 1 off"))
        assertEquals("09:00-17:00", on("Mo-Su 09:00-17:00; Dec 25 off"))
    }

    @Test fun `first Monday of the month`() {
        assertEquals("", on("Mo[1] 10:00-12:00"))
        assertEquals("10:00-12:00", on("Mo[-1] 10:00-12:00"))
        assertEquals("10:00-12:00", on("Mo[1,3] 10:00-12:00", LocalDate.parse("2027-01-04")))
    }

    @Test fun `daylight depends on the season and place`() {
        val chicago = Point(41.88, -87.63)
        val h = Hours.parse("sunrise-sunset")!!
        val winter = h.on(monday, chicago).single()
        val summer = h.on(LocalDate.parse("2026-06-21"), chicago).single()
        assertTrue("$winter", winter.from in 420..460 && winter.to in 970..1010)
        assertTrue("$summer", summer.from in 300..340 && summer.to in 1210..1250)
        assertNotNull(Hours.parse("(sunrise+00:30)-(sunset-01:00)"))
    }

    @Test fun `anything uncertain is unknown, not wrong`() {
        for (s in listOf("", "by appointment", "Mo-Fr 9-5", "Mo-Fr 09:00-17:00 \"call first\"", "easter -2 days off; 10:00-12:00", "Mo-Fr 09:00", "week 1-10 Mo 10:00-12:00", "Foo 10:00-12:00", "2026 Mo 10:00-12:00"))
            assertNull(s, Hours.parse(s))
    }

    @Test fun `every kind has usable usual hours`() {
        for (k in Kind.entries) if (k.usual.isNotEmpty()) assertNotNull(k.name, Hours.parse(k.usual))
    }

    @Test fun `guidebook hours`() {
        assertEquals("Mo-Fr 09:00-17:00", Hours.fromGuide("M-F 9AM-5PM"))
        assertEquals("Tu-Su 10:00-18:00", Hours.fromGuide("Tu-Su 10:00-18:00"))
        assertEquals("10:30-20:00", Hours.fromGuide("Daily 10:30AM-8PM"))
        assertEquals("Mo-Sa 11:00-22:00; Su 12:00-21:00", Hours.fromGuide("M-Sa 11AM-10PM, Su noon-9PM"))
        assertNull(Hours.fromGuide("Varies, check the website"))
        assertNull(Hours.fromGuide("dawn to dusk"))
    }
}
