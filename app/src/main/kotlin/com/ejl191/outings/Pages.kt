package com.ejl191.outings

import com.ejl191.outings.core.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

/** Screens that open over the tabs. */
@Serializable
sealed interface Page {
    /** Choose where and when. */
    @Serializable data object Where : Page

    /** Everything known about one place. */
    @Serializable data class Place(val spot: Spot) : Page

    /** What the app thinks the person enjoys, and how to change it. */
    @Serializable data object Tastes : Page

    /** Google history and learning from where the phone goes. */
    @Serializable data object History : Page

    /** Google Maps lists and reviews. */
    @Serializable data object SavedPlaces : Page

    /** Calendars of towns and venues. */
    @Serializable data object Calendars : Page

    /** The person's own keys. */
    @Serializable data object KeyPage : Page
}

/** Suggestions for the trip on screen. */
data class Discover(
    val trip: Trip? = null,
    val cards: List<Card> = emptyList(),
    /** Sources still being asked. */
    val waiting: Set<Source> = emptySet(),
    val problems: Map<Source, String> = emptyMap(),
    /** Whether those will be asked again without being told to. */
    val trying: Boolean = false,
    val groups: Set<Group> = Group.entries.toSet(),
    val weather: List<DayWeather> = emptyList(),
    /** The phone is being found. */
    val locating: Boolean = false,
    /** Why there is no trip or nothing to show. */
    val message: String? = null,
    /** True once there are answers, visits or stated tastes to go on. */
    val informed: Boolean = false,
    /** Places found before any were answered or left out. */
    val total: Int = 0,
)

data class SearchState(val query: String = "", val busy: Boolean = false, val areas: List<Area> = emptyList(), val message: String? = null)

/** Liked places, split by whether they are near the trip on screen, and the ones put aside with "not now" for that trip. */
data class Likes(val here: List<Answer> = emptyList(), val elsewhere: List<Answer> = emptyList(), val later: List<Answer> = emptyList())

/** What has been learned and what was ruled out. */
data class Learned(val ruledOut: List<Answer> = emptyList(), val visits: List<Past> = emptyList(), val liked: Int = 0)

/** A history file being read. [done] of [total] places have been looked up. */
data class Import(val busy: Boolean = false, val done: Int = 0, val total: Int = 0, val message: String? = null)

/** A calendar link being checked, and how that went. */
data class Adding(val busy: Boolean = false, val message: String? = null, /** Goes up with each one added, which clears the field. */ val count: Int = 0)

data class PlanState(val plan: Itinerary? = null, val busy: Boolean = false, /** Something changed since it was built. */ val stale: Boolean = false)

/** A short note at the bottom of the screen. */
data class Notice(val text: String, val undo: (() -> Unit)? = null)

/** What screens can ask for. Tests replace the parts they check. */
interface Actions {
    fun open(page: Page) {}
    fun back() {}
    fun notice(text: String) {}

    fun here() {}
    fun go(area: Area, from: LocalDate, to: LocalDate, reach: Double) {}
    fun go(trip: Trip) {}
    fun removeTrip(trip: Trip) {}
    fun find(query: String) {}
    fun refresh() {}
    /** Asks again only those that did not answer. */
    fun retry() {}
    fun show(groups: Set<Group>) {}

    fun answer(spot: Spot, verdict: Verdict) {}
    fun withdraw(answer: Answer) {}
    fun narrow(answer: Answer, on: Boolean) {}
    fun done(answer: Answer, on: Boolean) {}

    fun plan() {}
    fun clearPlan() {}
    fun leaveOut(spot: Spot) {}
    fun share(text: String) {}

    fun update(change: (Settings) -> Settings) {}
    fun putKeys(keys: Keys) {}
    fun chooseHistory() {}
    fun forgetHistory() {}
    fun forgetSaved() {}
    fun addCalendar(link: String, area: Area) {}
    fun removeCalendar(calendar: LocalCalendar) {}
    fun track(on: Boolean) {}

    fun browse(url: String) {}
    fun map(spot: Spot) {}
    fun copy(label: String, text: String) {}
}
