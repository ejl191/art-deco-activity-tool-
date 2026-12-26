package com.ejl191.outings

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.ejl191.outings.core.*
import com.ejl191.outings.ui.*
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xhdpi", application = android.app.Application::class)
class ScreensTest {
    @get:Rule val rule = createComposeRule()

    private val f = Fixtures
    private var screen by mutableStateOf(
        Screen(
            Settings(Measures(), Look.MIDNIGHT, tasteOffered = true), f.now,
            discover = Discover(f.away, listOf(f.card(f.field, "Because you liked the Art Institute"), f.card(f.money)), weather = f.weather, informed = true, total = 40),
            likes = Likes(listOf(f.yes(f.institute), f.yes(f.siam), f.yes(f.fountain, done = true)), listOf(f.yes(f.lookingglass.copy(id = "x", name = "Museu do Azulejo", kind = Kind.MUSEUM)))),
            trips = f.trips, identity = AppIdentity("com.ejl191.outings", "AB".repeat(20)),
        ),
    )
    private val asked = mutableListOf<String>()
    private var answered: Pair<String, Verdict>? = null
    private var gone: Trip? = null
    private var retried = false

    private val actions = object : Actions {
        override fun open(page: Page) { screen = screen.copy(pages = screen.pages + page) }
        override fun back() { screen = screen.copy(pages = screen.pages.dropLast(1)) }
        override fun here() { asked += "here" }
        override fun retry() { retried = true }
        override fun go(area: Area, from: LocalDate, to: LocalDate, reach: Double) { gone = Trip("new", area, "$from", "$to", reach) }
        override fun go(trip: Trip) { gone = trip }
        override fun find(query: String) { screen = screen.copy(search = SearchState(query, areas = if (query == "chi") listOf(f.chicago) else emptyList())) }
        override fun show(groups: Set<Group>) { screen = screen.copy(discover = screen.discover.copy(groups = groups)) }
        override fun answer(spot: Spot, verdict: Verdict) { answered = spot.name to verdict; screen = screen.copy(discover = screen.discover.copy(cards = screen.discover.cards.drop(1))) }
        override fun withdraw(answer: Answer) { asked += "withdraw ${answer.spot.name}" }
        override fun narrow(answer: Answer, on: Boolean) { asked += "narrow ${answer.spot.name} $on" }
        override fun done(answer: Answer, on: Boolean) { asked += "done ${answer.spot.name} $on" }
        override fun plan() { asked += "plan" }
        override fun leaveOut(spot: Spot) { asked += "swap ${spot.name}" }
        override fun share(text: String) { asked += text }
        override fun update(change: (Settings) -> Settings) { screen = screen.copy(settings = change(screen.settings)) }
        override fun putKeys(keys: Keys) { screen = screen.copy(keys = keys) }
        override fun track(on: Boolean) { asked += "track $on" }
        override fun browse(url: String) { asked += url }
        override fun copy(label: String, text: String) { asked += "$label $text" }
        override fun chooseHistory() { asked += "choose" }
        override fun forgetSaved() { asked += "forget saved" }
        override fun addCalendar(link: String, area: Area) { asked += "add $link ${area.name}" }
        override fun removeCalendar(calendar: LocalCalendar) { asked += "remove ${calendar.name}" }
    }

    private fun show(palette: Palette = Palette.MIDNIGHT) = rule.setContent {
        CompositionLocalProvider(LocalPhotos provides { f.photo }) { DecoTheme(palette) { HomeScreen(screen, {}, actions) } }
    }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/$name.png")
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun reach(text: String) = rule.onNodeWithText(text).performScrollTo()

    @Test fun `one suggestion at a time`() {
        show()
        rule.waitForIdle()
        rule.onNodeWithText("Because you liked the Art Institute").assertExists()
        rule.onNodeWithText("Open every day of your trip").assertExists()
        shot("discover")
        tap("Yes")
        assertEquals("Field Museum of Natural History" to Verdict.YES, answered)
        rule.onNodeWithText("Featured in Atlas Obscura").assertExists()
        shot("discover-emblem")
        tap("Not now")
        assertEquals("Money Museum" to Verdict.LATER, answered)
        rule.onNodeWithText("That is everything").assertExists()
        shot("discover-done")
        tap("Look further out")
        assertEquals(25.0, gone!!.reach, 0.0)
    }

    @Test fun `near me, in ivory`() {
        screen = screen.copy(discover = screen.discover.copy(trip = f.here, cards = listOf(f.card(f.siam, trip = f.here)), waiting = setOf(Source.WIKIVOYAGE), problems = mapOf(Source.OSM to "is busy")))
        show(Palette.IVORY)
        rule.onNodeWithText("Open until 10:00 PM").assertExists()
        rule.onNodeWithText("Rated 4.5 by 1,240 on Google Maps, $$").assertExists()
        shot("discover-here-ivory")
        // While it keeps trying by itself there is nothing to press.
        screen = screen.copy(discover = screen.discover.copy(waiting = emptySet(), trying = true))
        rule.waitForIdle()
        rule.onNodeWithText("OpenStreetMap is busy. Trying again shortly.").performScrollTo()
        rule.onNodeWithText("Try again").assertDoesNotExist()
        shot("discover-trying-ivory")
        screen = screen.copy(discover = screen.discover.copy(trying = false))
        rule.waitForIdle()
        rule.onNodeWithText("Try again").performScrollTo().performClick()
        assertTrue(retried)
        shot("discover-retry-ivory")
    }

    @Test fun `an event, and the offer to set tastes`() {
        screen = screen.copy(settings = screen.settings.copy(tasteOffered = false), keys = Keys(ticketmaster = "k"), discover = screen.discover.copy(cards = listOf(f.card(f.band)), informed = false))
        show(Palette.COPPER)
        rule.onNodeWithText("Tuesday, December 29 at 8:00 PM. From $15").assertExists()
        shot("discover-event-copper")
        rule.onNodeWithText("Set my tastes").performScrollTo().performClick()
        assertEquals(listOf<Page>(Page.Tastes), screen.pages)
        assertTrue(screen.settings.tasteOffered)
    }

    @Test fun `first start`() {
        screen = Screen(screen.settings, f.now)
        show()
        shot("welcome")
        tap("Near me, today")
        assertEquals("here", asked.single())
        tap("Plan a trip")
        assertEquals(Page.Where, screen.pages.single())
    }

    @Test fun `choosing a town and dates`() {
        screen = screen.copy(pages = listOf(Page.Where), discover = Discover())
        show()
        rule.onNodeWithText("Find things to do").assertIsNotEnabled()
        rule.onNodeWithText("Town or city").performTextInput("chi")
        rule.waitForIdle()
        shot("where-search")
        rule.onAllNodesWithText("Chicago").onFirst().performClick()
        shot("where")
        rule.onNodeWithContentDescription("Choose dates").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onAllNodes(isDialog()).onLast().captureRoboImage("build/shots/where-dates.png")
        rule.onNodeWithText("Use these dates").performClick()
        rule.onNodeWithText("Beyond 15 mi", substring = true).assertDoesNotExist()
        reach("100 mi").performClick()
        rule.onNodeWithText("Beyond 15 mi, only better-known places are shown. Places to eat are mostly near the center.").performScrollTo()
        shot("where-wide")
        reach("Find things to do").performClick()
        assertEquals(161.0, gone!!.reach, 0.0)
        reach("15 mi").performClick()
        reach("Find things to do").performClick()
        assertEquals("Chicago", gone!!.area.name)
        assertEquals(25.0, gone!!.reach, 0.0)
        assertEquals(LocalDate.now(), gone!!.first)
        reach("Lisbon").performClick()
        assertEquals("lisbon", gone!!.id)
    }

    @Test fun `everything about a place`() {
        screen = screen.copy(pages = listOf(Page.Place(f.money.copy(details = f.money.details + "history"))))
        show()
        shot("place")
        reach("Atlas Obscura").performClick()
        assertEquals("https://www.atlasobscura.com/places/money-museum", asked.last())
        // All three answers are on screen without scrolling, and each goes back to the cards.
        for ((label, verdict) in listOf("No" to Verdict.NO, "Not now" to Verdict.LATER, "Yes" to Verdict.YES)) {
            screen = screen.copy(pages = listOf(Page.Place(f.money)))
            rule.onNodeWithText(label).assertIsDisplayed()
            tap(label)
            assertEquals("Money Museum" to verdict, answered)
            assertTrue(screen.pages.isEmpty())
        }
    }

    @Test fun `a liked place`() {
        screen = screen.copy(pages = listOf(Page.Place(f.institute)))
        show(Palette.IVORY)
        for (label in listOf("No", "Not now", "Yes")) rule.onNodeWithText(label).assertDoesNotExist()
        reach("I have been here").performClick()
        assertEquals("done Art Institute of Chicago true", asked.last())
        shot("place-liked-ivory")
    }

    @Test fun liked() {
        show()
        tap("Liked")
        shot("liked")
        rule.onNodeWithContentDescription("Remove Siam House").performClick()
        assertEquals("withdraw Siam House", asked.last())
        tap("Art Institute of Chicago")
        assertEquals(Page.Place(f.institute), screen.pages.single())
    }

    @Test fun `places set aside can be removed from the list`() {
        val later = listOf(f.money, f.chop).map { Answer(it, Verdict.LATER, "chicago", 1) }
        screen = screen.copy(likes = screen.likes.copy(later = later))
        show()
        tap("Liked")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Not Now"))
        rule.onNodeWithText("Hidden for this trip. Remove one to see it in Discover again.").assertExists()
        rule.onNodeWithContentDescription("Remove The Berghoff from Not Now").performScrollTo()
        shot("liked-later")
        rule.onNodeWithContentDescription("Remove Money Museum from Not Now").performClick()
        assertEquals("withdraw Money Museum", asked.last())
        // The list is there even when nothing has been liked, and opens a place with all three answers.
        screen = screen.copy(likes = Likes(later = later))
        rule.onNodeWithText("Nothing liked yet").assertDoesNotExist()
        shot("liked-only-later")
        tap("Money Museum")
        for (label in listOf("No", "Not now", "Yes")) rule.onNodeWithText(label).assertIsDisplayed()
    }

    @Test fun `an itinerary`() {
        show()
        tap("Plan")
        shot("plan-choices")
        rule.onNodeWithContentDescription("Later lunch").performScrollTo().performClick()
        assertEquals(13 * 60, screen.settings.plan.meals[Meal.LUNCH])
        screen = screen.copy(plan = PlanState(f.plan))
        rule.waitForIdle()
        shot("plan")
        rule.onAllNodesWithText("Swap").onFirst().performClick()
        assertTrue(asked.last(), asked.last().startsWith("swap "))
        tap("Share")
        assertTrue(asked.last(), asked.last().startsWith("Chicago\n\nMonday, December 28\n"))
        println(asked.last())
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Left Out"))
        shot("plan-end")
    }

    @Test fun `tastes can be read and changed`() {
        val fort = Spot("n1", "Fort Dearborn Museum", Kind.MUSEUM, f.field.at, setOf("military"))
        screen = screen.copy(pages = listOf(Page.Tastes), settings = screen.settings.copy(loves = setOf(Kind.GARDEN), never = setOf(Kind.THEME_PARK)), learned = Learned(listOf(Answer(fort, Verdict.NO, "", 1)), f.past, 3))
        show()
        shot("tastes")
        rule.onNodeWithText("Also hides military museums").performScrollTo()
        shot("tastes-lower")
        rule.onNodeWithContentDescription("Hide only Fort Dearborn Museum").performScrollTo().performClick()
        assertEquals("narrow Fort Dearborn Museum true", asked.last())
        rule.onAllNodesWithText("Gardens").onLast().performScrollTo().performClick()
        assertEquals(setOf(Kind.THEME_PARK, Kind.GARDEN), screen.settings.never)
        assertEquals("a kind is never both", emptySet<Kind>(), screen.settings.loves)
    }

    @Test fun `history and tracking`() {
        screen = screen.copy(pages = listOf(Page.History), learned = Learned(visits = f.past), import = Import(message = "Looked up 4 places and recognized 3 as somewhere you might go for fun."), settings = screen.settings.copy(tracking = true), trackingBlocked = true)
        show()
        shot("history")
        reach("Fix this").performClick()
        assertEquals("track true", asked.last())
        reach("Forget all of this")
        shot("history-lower")
    }

    @Test fun `saved places and reviews`() {
        screen = screen.copy(pages = listOf(Page.SavedPlaces), learned = Learned(visits = f.past + f.saved), import = Import(message = "Looked up 6 places and recognized 5 as somewhere you might go for fun."))
        show()
        shot("saved")
        reach("Choose the file").performClick()
        reach("Open Google Takeout").performClick()
        rule.onNodeWithText("Recognized 2 of 3: Garfield Park Conservatory, Money Museum").performScrollTo()
        shot("saved-lower")
        reach("Forget all of this").performClick()
        assertEquals(listOf("choose", "https://takeout.google.com/", "forget saved"), asked)
        // Visits and saved places are kept apart.
        screen = screen.copy(pages = listOf(Page.History))
        rule.onNodeWithText("Exchequer Pub").assertExists()
        rule.onNodeWithText("The Berghoff").assertDoesNotExist()
    }

    @Test fun `adding a calendar`() {
        screen = screen.copy(pages = listOf(Page.Calendars), settings = screen.settings.copy(calendars = f.calendars))
        show()
        rule.onNodeWithText("Calendar link").performTextInput("town.example/events")
        shot("calendars")
        reach("Add").performClick()
        assertEquals("add town.example/events Chicago", asked.last())
        // Another town can be chosen, and the link is kept meanwhile.
        rule.onNodeWithContentDescription("Change the town").performScrollTo().performClick()
        rule.onNodeWithText("Town its events are in").performScrollTo().performTextInput("chi")
        reach("Illinois, United States").performClick()
        reach("Add").performClick()
        assertEquals(2, asked.count { it == "add town.example/events Chicago" })
        screen = screen.copy(adding = Adding(message = "Added Town of Bennington. It lists 12 events in the next 60 days.", count = 1))
        rule.onNodeWithText("town.example/events").assertDoesNotExist()
        rule.onNodeWithContentDescription("Remove Chicago Public Library").performScrollTo().performClick()
        assertEquals("remove Chicago Public Library", asked.last())
        shot("calendars-lower")
    }

    @Test fun `a local event, and a place on a saved list`() {
        screen = screen.copy(settings = screen.settings.copy(calendars = f.calendars), discover = screen.discover.copy(cards = listOf(f.card(f.fair), f.card(f.lookingglass, "On your list \"Want to go\""))))
        show()
        rule.onNodeWithText("Events").assertExists()
        rule.onNodeWithText("Event at Shed 4").assertExists()
        rule.onNodeWithText("Today from 9:00 AM to 1:00 PM. Also on 2 more days, until Dec 30").assertExists()
        shot("discover-local")
        tap("Yes")
        rule.onNodeWithText("On your list \"Want to go\"").assertExists()
        screen = screen.copy(pages = listOf(Page.Place(f.fair)))
        rule.onNodeWithText("Website").assertExists()
        rule.onNodeWithText("Distance").assertDoesNotExist()
        shot("place-local")
    }

    @Test fun `a national park visitor center`() {
        screen = screen.copy(pages = listOf(Page.Place(f.dunes)))
        show()
        rule.onNodeWithText("Photo from the National Park Service.").assertExists()
        rule.onNodeWithText("Hours from the National Park Service.").assertExists()
        shot("place-park")
    }

    @Test fun keys() {
        screen = screen.copy(pages = listOf(Page.KeyPage), searchesUsed = 24)
        show()
        rule.onNodeWithText("Google key").performTextInput("not-a-real-key-1234")
        shot("keys")
        rule.onAllNodesWithText("Save").onFirst().performClick()
        assertEquals("not-a-real-key-1234", screen.keys.google)
        rule.onNodeWithText("Ends in 1234").assertExists()
        rule.onNodeWithText("24 of 900 searches used this month").assertExists()
        rule.onNodeWithContentDescription("Copy SHA-1 fingerprint").performScrollTo().performClick()
        assertTrue(asked.last().endsWith("AB:AB"))
        shot("keys-saved")
        rule.onNodeWithText("National Park Service key").performScrollTo().performTextInput("park-key-12345678")
        rule.onAllNodesWithText("Save").onFirst().performScrollTo()
        rule.onAllNodesWithText("Save")[1].performScrollTo().performClick()
        assertEquals("park-key-12345678", screen.keys.parks)
        rule.onNodeWithText("Recreation.gov key").performScrollTo()
        shot("keys-lower")
    }

    @Test fun settings() {
        show(Palette.IVORY)
        tap("Settings")
        shot("settings-ivory")
        reach("Kilometers").performClick()
        assertFalse(screen.settings.measures.miles)
        reach("Copper").performClick()
        assertEquals(Look.COPPER, screen.settings.look)
        rule.onNodeWithText("Towns and weather: Open-Meteo.com.").performScrollTo()
        shot("settings-lower-ivory")
    }

    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 1.3f)
    @Test fun `a small phone with large text`() {
        show()
        shot("small-discover")
        tap("Plan")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Build my itinerary"))
        shot("small-plan")
        screen = screen.copy(pages = listOf(Page.Place(f.money)))
        for (label in listOf("No", "Not now", "Yes")) rule.onNodeWithText(label).assertIsDisplayed()
        shot("small-place")
    }
}
