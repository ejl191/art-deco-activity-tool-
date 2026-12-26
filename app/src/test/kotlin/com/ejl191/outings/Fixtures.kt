package com.ejl191.outings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import com.ejl191.outings.core.*
import java.time.LocalDate
import java.time.LocalDateTime

/** Real Chicago places with made-up answers. Hours are typical, for layout and arithmetic only. */
object Fixtures {
    val now: LocalDateTime = LocalDateTime.of(2026, 12, 28, 11, 40) // A Monday.
    private val osm = setOf(Source.OSM)

    val field = Spot(
        "osm:way/1", "Field Museum of Natural History", Kind.MUSEUM, Point(41.8662, -87.6169), setOf("natural history"),
        "Learn everything that dead things can teach us about the past. Home to Sue, one of the largest and most complete T. rex skeletons ever found, with halls on ancient Egypt, meteorites and the peoples of the Americas.",
        "Mo-Su 09:00-17:00", fame = 0.95, address = "1400 S Lake Shore Dr", website = "https://www.fieldmuseum.org", article = "Field Museum of Natural History", photo = "https://photos.example/field.jpg",
        sources = setOf(Source.OSM, Source.WIKIPEDIA, Source.WIKIVOYAGE),
    )
    val money = Spot("osm:node/2", "Money Museum", Kind.CURIOSITY, Point(41.8783, -87.6315), setOf("offbeat"), "A cube holding one million dollars in one-dollar bills, inside the Federal Reserve Bank.", "Mo-Fr 08:30-17:00", fame = 0.4, atlas = "money-museum", sources = setOf(Source.OSM, Source.ATLAS))
    val lookingglass = Spot("osm:node/3", "Garfield Park Conservatory", Kind.GARDEN, Point(41.8866, -87.7172), setOf("botanical"), "One of the largest greenhouse conservatories in the United States.", "We-Su 10:00-17:00", fame = 0.6, article = "Garfield Park Conservatory", sources = setOf(Source.OSM, Source.WIKIPEDIA))
    val fountain = Spot("wiki:11", "Buckingham Fountain", Kind.MONUMENT, Point(41.8757, -87.6189), about = "Fountain in Chicago", fame = 0.7, article = "Buckingham Fountain", sources = setOf(Source.WIKIPEDIA))
    val institute = Spot("osm:way/4", "Art Institute of Chicago", Kind.MUSEUM, Point(41.8796, -87.6237), setOf("art"), "One of the oldest and largest art museums in the world.", "Mo,Fr-Su 11:00-17:00; Th 11:00-20:00", fame = 0.98, article = "Art Institute of Chicago", sources = setOf(Source.OSM, Source.WIKIPEDIA))
    val siam = Spot("osm:node/5", "Siam House", Kind.RESTAURANT, Point(41.8790, -87.6260), setOf("thai"), hours = "Mo-Su 11:00-22:00", rating = 4.5, ratings = 1240, price = 2, googleId = "g5", address = "45 E Adams St", sources = setOf(Source.OSM, Source.GOOGLE))
    val chop = Spot("osm:node/6", "The Berghoff", Kind.RESTAURANT, Point(41.8793, -87.6283), setOf("german"), hours = "Mo-Sa 11:00-21:00", fame = 0.5, sources = osm)
    val tap = Spot("osm:node/7", "Exchequer Pub", Kind.BAR, Point(41.8795, -87.6257), setOf("pub"), sources = osm)
    val band = Spot(
        "tm:1", "Big Band Night at the Green Mill", Kind.CONCERT, Point(41.9691, -87.6599), setOf("jazz"), website = "https://tickets.example/1",
        showing = Showing("2026-12-29", "20:00", "Green Mill Cocktail Lounge", "From $15"), sources = setOf(Source.TICKETMASTER),
    )
    val all = listOf(field, money, lookingglass, fountain, institute, siam, chop, tap)

    val chicago = Area("Chicago", "Illinois, United States", Point(41.8781, -87.6298), "America/Chicago")
    val here = Trip("here 2026-12-28", chicago.copy(name = "South Loop", region = "Chicago, Illinois"), "2026-12-28", "2026-12-28", 5.0, here = true)
    val away = Trip("chicago", chicago, "2026-12-28", "2026-12-30", 10.0)
    val trips = listOf(away, Trip("lisbon", Area("Lisbon", "Lisbon, Portugal", Point(38.72, -9.14), "Europe/Lisbon"), "2026-05-02", "2026-05-09", 5.0))

    fun card(s: Spot, reason: String? = null, trip: Trip = away) = Card(s, reason, 1.0, trip.area.at.to(s.at))
    fun yes(s: Spot, done: Boolean = false) = Answer(s, Verdict.YES, "chicago", 1, done = done)

    val weather = listOf(DayWeather("2026-12-28", 3.0, -4.0, 5), DayWeather("2026-12-29", 1.0, -6.0, 70, 71), DayWeather("2026-12-30", -2.0, -9.0))
    val plan = Planner(PlanChoices(), listOf(0L, 1L, 2L).map { LocalDate.of(2026, 12, 28).plusDays(it) }, weather)
        .plan(listOf(field, institute, fountain, lookingglass.copy(hours = "Sa 10:00-12:00")), listOf(money, siam, chop, tap).map { card(it) }) { 0.0 }

    val past = listOf(
        Past(Been(field.at, 2, 0, away = true), field, true, false), Past(Been(tap.at, 9, 0), tap, true, false), Past(Been(siam.at, 1, 0), siam, true, true), Past(Been(money.at, 1, 0), null, true, false),
    )

    private fun kept(name: String, k: Kept, spot: Spot?) = Past(Been(field.at, 1, 0, name = name, kept = k), spot, true, false)
    val saved = listOf(
        kept("Garfield Park Conservatory", Kept("Want to go"), lookingglass), kept("Money Museum", Kept("Want to go"), money), kept("My cousin's barn", Kept("Want to go"), null),
        kept("Siam House", Kept(stars = 5), siam), kept("The Berghoff", Kept(stars = 4), chop), kept("Art Institute of Chicago", Kept(Saved.STARRED), institute),
    )
    val calendars = listOf(LocalCalendar("Chicago Public Library", "https://library.example/events.ics", chicago), LocalCalendar("Old Town School of Folk Music", "https://music.example/?ical=1", chicago))
    val fair = Spot(
        "cal:1", "Winter Farmers Market", Kind.EVENT, chicago.at, setOf("market"), "Local vegetables, bread, cheese and crafts, indoors all winter.", website = "https://town.example/market", address = "Shed 4, 200 N Green St, Chicago", rough = true,
        showing = Showing("2026-12-28", "09:00", "Shed 4", end = "13:00", again = listOf("2026-12-29", "2026-12-30")), sources = setOf(Source.CALENDAR),
    )
    val dunes = Spot(
        "npsvc:1", "Indiana Dunes Visitor Center", Kind.LANDMARK, Point(41.633, -87.054), setOf("visitor center"), "Maps, exhibits and rangers, at the edge of the dunes.", "Mo-Su 09:00-16:00", fame = 0.3, photo = "https://www.nps.gov/a.jpg", website = "https://www.nps.gov/indu", sources = setOf(Source.PARKS),
    )

    /** Stands in for a downloaded photo. */
    val photo: Bitmap by lazy {
        Bitmap.createBitmap(800, 520, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, 520f, Color.rgb(96, 128, 160), Color.rgb(222, 196, 160), Shader.TileMode.CLAMP) })
            val stone = Paint().apply { color = Color.rgb(201, 184, 158) }
            c.drawRect(60f, 260f, 740f, 520f, stone)
            c.drawPath(Path().apply { moveTo(280f, 260f); lineTo(400f, 180f); lineTo(520f, 260f); close() }, stone)
            for (i in 0..9) c.drawRect(90f + i * 66, 290f, 104f + i * 66, 500f, Paint().apply { color = Color.rgb(150, 132, 108) })
        }
    }
}
