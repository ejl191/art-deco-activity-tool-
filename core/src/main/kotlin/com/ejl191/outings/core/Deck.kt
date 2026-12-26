package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/** A named place to look around, such as a town. */
@Serializable
data class Area(val name: String, val region: String = "", val at: Point, val zone: String? = null)

/** Where and when. [here] means around the phone, today. */
@Serializable
data class Trip(val id: String, val area: Area, val from: String, val to: String, val reach: Double = 10.0, val here: Boolean = false) {
    val first: LocalDate get() = LocalDate.parse(from)
    val last: LocalDate get() = LocalDate.parse(to)
    fun days(today: LocalDate): List<LocalDate> = generateSequence(maxOf(first, today)) { it.plusDays(1) }.takeWhile { it <= last }.take(MAX_DAYS).toList()

    companion object {
        const val MAX_DAYS = 21
    }
}

/** A suggestion, with the reason for it. */
data class Card(val spot: Spot, val reason: String?, val score: Double, val distance: Double)

/** Whether a place is open on a day, as far as anyone has said. */
sealed interface Opening {
    data object Unknown : Opening
    data object Closed : Opening
    data class Open(val spans: List<Span>) : Opening

    companion object {
        fun of(s: Spot, date: LocalDate): Opening {
            s.showing?.let { w ->
                if (w.day != date) return Closed
                val from = w.minute ?: if (w.allDay) 9 * 60 else 0
                return Open(listOf(Span(from, if (w.allDay) 17 * 60 else w.finish?.takeIf { w.dropIn } ?: (from + s.kind.minutes))))
            }
            val spans = Hours.parse(s.hours)?.on(date, s.at) ?: return Unknown
            return if (spans.isEmpty()) Closed else Open(spans)
        }
    }
}

/** Puts suggestions in order: what fits the person, is worth seeing, is near and is open. */
object Deck {
    fun order(
        spots: List<Spot>, taste: Taste, trip: Trip, now: LocalDateTime, skip: Set<String> = emptySet(), groups: Set<Group> = Group.entries.toSet(), limit: Int = 60,
    ): List<Card> {
        val days = trip.days(now.toLocalDate())
        val minute = now.hour * 60 + now.minute
        val cards = spots.mapNotNull { s ->
            if (s.kind.group !in groups || s.ids.any { it in skip } || taste.ruledOut(s)) return@mapNotNull null
            if (s.showing != null && s.showing.day !in days) return@mapNotNull null
            val opening = days.map { Opening.of(s, it) }
            // Never suggest what is known to be shut the whole time.
            if (days.isNotEmpty() && opening.all { it == Opening.Closed }) return@mapNotNull null
            val today = days.firstOrNull() == now.toLocalDate()
            if (days.size == 1 && today && (opening.first() as? Opening.Open)?.spans?.none { (if (s.showing?.dropIn == false) it.from else it.to - 30) > minute } == true) return@mapNotNull null
            val away = trip.area.at.to(s.at)
            Card(s, s.list?.let { "On your list \"$it\"" } ?: taste.reason(s), score(s, taste, away, trip.reach), away)
        }.sortedByDescending { it.score }
        return vary(cards, limit)
    }

    fun score(s: Spot, taste: Taste, away: Double, reach: Double): Double =
        1.3 * taste.fit(s).let { if (s.list != null) maxOf(it, 0.0) else it } + 0.9 * s.fame + 0.25 * ((s.rating ?: 4.0) - 4.0) +
            (if (Source.ATLAS in s.sources) 0.12 else 0.0) + (if (Source.WIKIVOYAGE in s.sources) 0.12 else 0.0) +
            // They have said they want to go, which beats any guess.
            (if (s.list != null) 1.5 else 0.0) + (if (s.photo != null || s.about != null) 0.05 else 0.0) - 0.3 * (away / reach.coerceAtLeast(1.0)).coerceAtMost(1.5)

    /** Keeps the same kind of place from coming up over and over, and on a wide search the places close by from hiding those farther out. */
    private fun vary(cards: List<Card>, limit: Int): List<Card> {
        val left = cards.take(400).toMutableList()
        val out = mutableListOf<Card>()
        while (left.isNotEmpty() && out.size < limit) {
            val recent = out.takeLast(4)
            val next = left.maxBy { c -> c.score - 0.22 * recent.count { it.spot.kind == c.spot.kind } - 0.08 * recent.count { it.spot.kind.group == c.spot.kind.group } - 0.08 * recent.count { it.distance > EVERYTHING == c.distance > EVERYTHING } }
            left.remove(next)
            out += next
        }
        return out
    }
}
