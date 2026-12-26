package com.ejl191.outings.core

import org.junit.Assert.*
import org.junit.Test

class SavedTest {
    private fun near(lat: Double, lon: Double, p: Point?) = assertTrue("$p", p != null && Point(lat, lon).to(p) < 0.5)

    @Test fun `a place link says where it is`() {
        near(40.7484, -73.9857, Saved.Links.near("https://www.google.com/maps/place/Empire+State+Building/data=!4m2!3m1!1s0x89c259a9b3117469:0xd134e199a405a163"))
        near(41.8902, 12.4922, Saved.Links.near("https://www.google.com/maps/place/Colosseum/data=!4m2!3m1!1s0x132f61b6532013ad:0x28f1c82e908503c4"))
        near(42.8781, -73.1968, Saved.Links.exact("https://www.google.com/maps/search/42.8781,-73.1968"))
        near(42.8781, -73.1968, Saved.Links.exact("https://www.google.com/maps/place/X/@42.9,-73.2,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x1!8m2!3d42.8781!4d-73.1968"))
        assertNull(Saved.Links.exact("https://maps.google.com/?cid=123"))
        assertNull(Saved.Links.near("https://maps.google.com/?cid=123"))
        assertNull(Saved.Links.near("https://www.google.com/maps/place//data=!4m2!3m1!1s0x00000000:0x1"))
    }

    @Test fun `starred places and reviews are read in both of Google's spellings`() {
        val now = """{"type":"FeatureCollection","features":[
            {"geometry":{"coordinates":[-73.2,42.88],"type":"Point"},"properties":{"date":"2024-05-01T10:00:00Z","google_maps_url":"http://maps.google.com/?cid=1","location":{"address":"1 A St","country_code":"US","name":"Bennington Museum"}},"type":"Feature"},
            {"geometry":{"coordinates":[0,0],"type":"Point"},"properties":{"google_maps_url":"https://www.google.com/maps/place//data=!4m2!3m1!1s0x89c259a9b3117469:0xd134e199a405a163","five_star_rating_published":5,"location":{"name":"Empire State Building"}},"type":"Feature"},
            {"geometry":{"coordinates":[-73.2,42.88],"type":"Point"},"properties":{"address":"Home St","name":"Home"},"type":"Feature"},
            {"geometry":{"coordinates":[-73.2,42.88],"type":"Point"},"properties":{"google_maps_url":"http://maps.google.com/?cid=2","review_text_published":"Hm","location":{"name":"No stars"}},"type":"Feature"}]}"""
        val read = Saved.json(now.reader())
        assertEquals(listOf("Bennington Museum", "Empire State Building"), read.map { it.name })
        assertEquals(Kept("Starred places"), read[0].kept)
        assertEquals(Kept(stars = 5, near = true), read[1].kept)
        near(40.7484, -73.9857, read[1].at)
        val old = """{"type":"FeatureCollection","features":[{"geometry":{"coordinates":[-73.2,42.88],"type":"Point"},"properties":{"Google Maps URL":"http://maps.google.com/?cid=1","Location":{"Business Name":"Pangaea"},"Published":"2019-05-01T10:00:00Z","Star Rating":2,"Title":"Pangaea"}}]}"""
        assertEquals(Kept(stars = 2), Saved.json(old.reader()).single().kept)
    }

    @Test fun `a list is a spreadsheet, whatever its language or description`() {
        val url = "https://www.google.com/maps/place/X/data=!4m2!3m1!1s0x89c259a9b3117469:0xd134e199a405a163"
        val text = "\uFEFFPlaces, for \"later\"\n\nTitel,Notiz,URL,Kommentar\r\n,,,\r\n\"Joe's, \"\"the\"\" diner\",\"two\nlines\",$url,\r\nA picture,,https://example.com/x.jpg,\r\nDropped pin,,\"https://www.google.com/maps/search/42.88,-73.2\",\r\n"
        val read = Saved.csv("Want to go", text)
        assertEquals(listOf("Joe's, \"the\" diner", "Dropped pin"), read.map { it.name })
        assertEquals(listOf(Kept("Want to go", near = true), Kept("Want to go")), read.map { it.kept })
        assertTrue(read.all { it.kept!!.wanted })
        assertEquals(emptyList<Been>(), Saved.csv("x", "Title,Note\na,b"))
    }

    @Test fun `lists and stars say different things about taste`() {
        fun been(k: Kept) = Been(Point(42.0, -73.0), 1, 0, name = "Joe's", kept = k)
        val thai = Spot("a", "Joe's", Kind.RESTAURANT, Point(42.0, -73.0), setOf("thai"))
        val other = Spot("b", "Siam", Kind.RESTAURANT, Point(42.0, -73.0), setOf("thai"))
        val good = Taste(listOf(Opinion.of(thai, been(Kept(stars = 5)))))
        assertTrue(good.fit(other) > 0)
        assertEquals("Because you gave good stars to Joe's", good.reason(other))
        assertEquals("Because you saved Joe's", Taste(listOf(Opinion.of(thai, been(Kept("Favorites"))))).reason(other))
        val bad = Taste(listOf(Opinion.of(thai, been(Kept(stars = 1)))))
        assertTrue(bad.ruledOut(thai))
        assertFalse(bad.ruledOut(other))
        assertFalse(Kept("Favourite places").wanted)
        assertFalse(Kept(stars = 5).wanted)
    }

    @Test fun `a saved place comes up first and survives a no to places like it`() {
        val at = Point(42.88, -73.2)
        val trip = Trip("t", Area("Bennington", at = at), "2026-12-28", "2026-12-30")
        val taste = Taste(listOf(Opinion.of(Spot("no", "Army Museum", Kind.MUSEUM, at, setOf("military")), Verdict.NO)))
        val cards = Deck.order(
            listOf(Spot("f", "Famous", Kind.PARK, at, fame = 0.9), Spot("w", "War Museum", Kind.MUSEUM, at, setOf("military"), list = "Want to go"), Spot("x", "Navy Museum", Kind.MUSEUM, at, setOf("military"))),
            taste, trip, java.time.LocalDateTime.parse("2026-12-26T09:00"),
        )
        assertEquals(listOf("War Museum", "Famous"), cards.map { it.spot.name })
        assertEquals("On your list \"Want to go\"", cards.first().reason)
    }
}
