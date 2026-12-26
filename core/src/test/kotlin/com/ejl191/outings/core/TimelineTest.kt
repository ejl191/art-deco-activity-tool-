package com.ejl191.outings.core

import org.junit.Assert.*
import org.junit.Test
import java.io.Reader
import java.time.Instant

class TimelineTest {
    private fun read(name: String) = Timeline.read(javaClass.getResourceAsStream("/$name")!!.reader())

    @Test fun `an Android export, without home, work or brief stops`() {
        val been = read("timeline-android.json")
        assertEquals(listOf("ChIJlouvre", "ChIJart"), been.map { it.placeId })
        val art = been[1]
        assertEquals(2, art.times)
        assertEquals(41.8795845, art.at.latitude, 1e-7)
        assertEquals(-87.6237133, art.at.longitude, 1e-7)
        assertFalse(art.away)
        assertTrue("Paris is far from home", been[0].away)
    }

    @Test fun `an iPhone export and an old Takeout file agree`() {
        val phone = read("timeline-iphone.json")
        val takeout = read("timeline-takeout.json")
        assertEquals(listOf("Washington Square Park", "Macy's", "Times Square"), phone.map { it.name })
        assertEquals(phone.map { it.name to it.placeId }, takeout.map { it.name to it.placeId })
        assertEquals(40.758895, phone.last().at.latitude, 1e-6)
        assertEquals(-73.985131, takeout.last().at.longitude, 1e-6)
    }

    @Test fun `other files are refused in plain words`() {
        for (s in listOf("", "hello", "{\"a\": 1}", "[1, 2]", "{\"semanticSegments\": [{\"startTime\": \"2025", "<html>")) {
            try { Timeline.read(s.reader()); fail("Read $s") } catch (_: Timeline.Unreadable) { }
        }
        assertEquals(emptyList<Been>(), Timeline.read("""{"semanticSegments": [{"startTime": "x", "activity": {}}]}""".reader()))
    }

    @Test fun `a very large file is read a piece at a time`() {
        val segment = """{"startTime":"2025-05-03T11:00:00Z","endTime":"2025-05-03T13:30:00Z","visit":{"topCandidate":{"placeId":"P%d","placeLocation":{"latLng":"41.8°, -87.6°"}}}},"""
        val signal = """{"position":{"LatLng":"41.0°, -87.0°","accuracyMeters":13}},"""
        // About 150 MB of characters, made on the fly.
        val parts = sequence {
            yield("""{"rawSignals":["""); repeat(2_300_000) { yield(signal) }; yield("""{}],"semanticSegments":[""")
            repeat(2000) { yield(segment.format(it % 500)) }; yield("""{"startTime":"x"}]}""")
        }.iterator()
        val reader = object : Reader() {
            private var now = ""; private var at = 0
            override fun read(b: CharArray, off: Int, len: Int): Int {
                var n = 0
                while (n < len) {
                    if (at == now.length) { if (!parts.hasNext()) break; now = parts.next(); at = 0 }
                    val k = minOf(len - n, now.length - at); now.toCharArray(b, off + n, at, at + k); at += k; n += k
                }
                return if (n == 0) -1 else n
            }
            override fun close() = Unit
        }
        val been = Timeline.read(reader)
        assertEquals(500, been.size)
        assertEquals(4, been.first().times)
    }

    @Test fun `stays are found among position fixes`() {
        val start = Instant.parse("2026-12-20T18:00:00Z")
        fun fix(minute: Long, lat: Double, lon: Double, accuracy: Double = 20.0) = Fix(Point(lat, lon), start.plusSeconds(minute * 60), accuracy)
        val fixes = listOf(
            fix(0, 41.90, -87.65), // On the way.
            fix(15, 41.8796, -87.6237), fix(30, 41.8797, -87.6236), fix(45, 41.8795, -87.6238), fix(50, 41.95, -87.70, 900.0), // One wild fix is ignored.
            fix(60, 41.8796, -87.6237), fix(75, 41.8700, -87.6200), // Moved on.
            fix(90, 41.8600, -87.6100), fix(105, 41.8601, -87.6101), // Still there, perhaps.
        )
        val stays = Stays.find(fixes)
        assertEquals(1, stays.size)
        assertEquals(41.8796, stays[0].at.latitude, 0.0002)
        assertEquals(45 * 60, stays[0].end.epochSecond - stays[0].start.epochSecond)
        // A gap, such as the phone being off, ends a stay.
        assertEquals(0, Stays.find(listOf(fix(0, 41.0, -87.0), fix(300, 41.0, -87.0), fix(301, 42.0, -87.0))).size)
    }
}
