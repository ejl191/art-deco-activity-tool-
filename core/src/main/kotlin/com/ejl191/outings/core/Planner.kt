package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Rough door-to-door times. Speeds are for towns, with a fixed extra for parking, waiting or locking up. */
enum class Travel(val label: String, private val speed: Double, private val extra: Double) {
    WALK("Walk", 4.8, 0.0), CYCLE("Cycle", 14.0, 3.0), TRANSIT("Transit", 18.0, 9.0), DRIVE("Drive", 30.0, 7.0);

    /** Minutes for [km] in a straight line. Streets add about a third. Anyone walks when that is as quick. */
    fun minutes(km: Double): Int {
        val road = km * 1.3
        val onFoot = road / 4.8 * 60
        // Town streets, then main roads, then highways.
        val drive = minOf(road, 15.0) / 30 * 60 + (minOf(road, 40.0) - 15).coerceAtLeast(0.0) / 60 * 60 + (road - 40).coerceAtLeast(0.0) / 95 * 60
        val ride = when (this) { WALK -> onFoot; DRIVE -> drive + extra; else -> road / speed * 60 + extra }
        return ceil(if (onFoot <= 10) onFoot else ride).toInt()
    }
}

enum class Pace(val label: String, val stops: Int, val pause: Int) { RELAXED("Relaxed", 3, 20), STEADY("Steady", 5, 10), FULL("Full", 8, 5) }

enum class Meal(val label: String, val minutes: Int, val kinds: List<Kind>) {
    BREAKFAST("Breakfast", 40, listOf(Kind.CAFE, Kind.SWEETS)),
    LUNCH("Lunch", 60, listOf(Kind.RESTAURANT, Kind.CAFE)),
    DINNER("Dinner", 80, listOf(Kind.RESTAURANT, Kind.BREWERY)),
}

@Serializable
data class PlanChoices(
    val start: Int = 9 * 60 + 30, val end: Int = 21 * 60, val pace: Pace = Pace.STEADY, val travel: Travel = Travel.WALK,
    /** When each meal should begin. A missing meal is not planned. */
    val meals: Map<Meal, Int> = mapOf(Meal.LUNCH to 12 * 60 + 30, Meal.DINNER to 18 * 60 + 30),
    /** Fill free time with suggestions the person has not answered yet. */
    val fill: Boolean = true,
)

/** The weather for one day. Rain is a chance in percent. */
@Serializable
data class DayWeather(val date: String, val high: Double, val low: Double, val rain: Int? = null, val code: Int = 0) {
    val wet: Boolean get() = (rain ?: 0) >= 50
}

/** One line of a plan. A meal without a [spot] means eat wherever suits. */
@Serializable
data class Stop(
    val spot: Spot? = null, val meal: Meal? = null, val start: Int, val end: Int,
    /** Minutes and kilometers from the stop before. */
    val travel: Int = 0, val distance: Double = 0.0,
    /** False when nobody has listed hours, so the plan leans on what is usual. */
    val confirmed: Boolean = true,
    /** True for something the plan added by itself. */
    val suggested: Boolean = false,
)

@Serializable
data class DayPlan(val date: String, val stops: List<Stop>, val weather: DayWeather? = null)

@Serializable
data class LeftOut(val spot: Spot, val reason: String)

@Serializable
data class Itinerary(val days: List<DayPlan>, val left: List<LeftOut> = emptyList(), val travel: Travel = Travel.WALK)

/**
 * Builds day plans. Each place goes wherever it adds the least travel and waiting while still being open, then meals are
 * matched to somewhere nearby that is open at the time.
 */
class Planner(
    private val choices: PlanChoices, private val days: List<LocalDate>, private val weather: List<DayWeather> = emptyList(),
    /** Where each day starts, when known. */
    private val base: Point? = null,
    /** Earliest start on a particular day, for a plan made partway through it. */
    private val notBefore: Map<LocalDate, Int> = emptyMap(),
) {
    private class Node(val spot: Spot?, val meal: Meal?, val minutes: Int, val spans: List<Span>, val confirmed: Boolean, val suggested: Boolean)
    private class Timed(val stops: List<Stop>, val cost: Double)
    private inner class Day(val date: LocalDate) {
        val start = maxOf(choices.start, notBefore[date] ?: 0)
        val weather = this@Planner.weather.firstOrNull { it.date == "$date" }
        var nodes = listOf<Node>()
        val sights get() = nodes.count { it.meal == null }
    }

    private fun node(s: Spot, d: LocalDate, suggested: Boolean = false): Node? {
        if (s.kind == Kind.CAMP) return null
        val opening = Opening.of(s, d)
        val spans = when (opening) {
            is Opening.Open -> opening.spans
            Opening.Closed -> return null
            Opening.Unknown -> Hours.parse(s.kind.usual)?.on(d, s.at).orEmpty().ifEmpty { return null }
        }
        // An event begins when it begins. Anything else can be cut a little short to fit.
        val timed = s.showing?.minute != null && !s.showing.dropIn
        val minutes = if (timed) s.kind.minutes else minOf(s.kind.minutes, spans.maxOf { it.to - it.from })
        return Node(s, null, minutes, if (timed) spans.map { Span(it.from, it.from + minutes) } else spans, opening is Opening.Open && (s.showing == null || timed || s.showing.dropIn), suggested)
    }

    /** Walks through the day, or gives null if something would be shut or the day would run over. */
    private fun time(day: Day, nodes: List<Node>, hold: Map<Node, Int> = emptyMap()): Timed? {
        var clock = day.start
        var here = base
        var travelled = 0.0
        var waited = 0.0
        val stops = mutableListOf<Stop>()
        for ((i, n) in nodes.withIndex()) {
            val to = n.spot?.at
            val km = if (here != null && to != null) here.to(to) else 0.0
            val trip = if (here != null && to != null) choices.travel.minutes(km) else 0
            val arrive = maxOf(clock + (if (i == 0) 0 else choices.pace.pause) + trip, hold[n] ?: 0)
            val span = n.spans.firstOrNull { maxOf(arrive, it.from) + n.minutes <= it.to } ?: return null
            val begin = maxOf(arrive, span.from).let { if (n.spot?.showing != null) it else ceil(it / 5.0).toInt() * 5 }
            if (begin + n.minutes > span.to + 5) return null // Rounding may cost a few minutes.
            // Evenings out may run past the end of the day. Nothing else may.
            val late = n.spot?.showing != null || n.meal == Meal.DINNER
            if (begin + n.minutes > choices.end + if (late) 180 else 0) return null
            travelled += trip
            waited += begin - arrive
            stops += Stop(n.spot, n.meal, begin, begin + n.minutes, trip, km, n.confirmed, n.suggested)
            clock = begin + n.minutes
            if (to != null) here = to
        }
        return Timed(stops, travelled + 0.5 * waited)
    }

    private inner class Best(val day: Day, val nodes: List<Node>, val cost: Double)

    private fun place(s: Spot, among: List<Day>, suggested: Boolean = false): Best? = among.mapNotNull { day ->
        val n = node(s, day.date, suggested) ?: return@mapNotNull null
        val before = time(day, day.nodes)?.cost ?: 0.0
        (0..day.nodes.size).mapNotNull { i ->
            val nodes = day.nodes.toMutableList().apply { add(i, n) }
            time(day, nodes)?.let { t ->
                // Spread things over the days, and keep outdoor places for dry ones.
                val cost = t.cost - before + 9.0 * day.sights + (if (s.kind.outdoors && day.weather?.wet == true) 45 else 0)
                Best(day, nodes, cost)
            }
        }.minByOrNull { it.cost }
    }.minByOrNull { it.cost }

    /**
     * [wanted] are places the person said yes to. [more] are suggestions, best first, used for meals and free time.
     * [fits] scores a place from about -1 to 1.
     */
    fun plan(wanted: List<Spot>, more: List<Card>, fits: (Spot) -> Double = { 0.0 }): Itinerary {
        val all = days.map { Day(it) }
        for (d in all) {
            for ((meal, at) in choices.meals.entries.sortedBy { it.value }) {
                // Kept a little early, to leave time for getting to wherever the meal turns out to be.
                val n = Node(null, meal, meal.minutes, listOf(Span(at - 45, at + 40 + meal.minutes)), confirmed = true, suggested = false)
                (d.nodes + n).takeIf { time(d, it) != null }?.let { d.nodes = it }
            }
        }
        val left = mutableListOf<LeftOut>()
        val (food, sights) = wanted.partition { s -> choices.meals.keys.any { s.kind in it.kinds } && s.kind != Kind.CAFE || s.kind == Kind.CAFE && Meal.BREAKFAST in choices.meals }
        // Whatever has the fewest chances goes first: events, then places open on few of the days.
        val order = sights.sortedWith(compareBy({ it.showing == null }, { s -> days.count { Opening.of(s, it) != Opening.Closed } }, { -fits(it) - it.fame }))
        for (s in order) {
            val room = all.filter { it.sights < choices.pace.stops || s.showing != null }
            val best = place(s, room)
            if (best != null) best.day.nodes = best.nodes else left += LeftOut(s, why(s, room.isEmpty()))
        }
        improve(all)
        if (choices.fill) fill(all, more.filter { c -> c.spot.kind.group != Group.EAT && c.spot.showing == null && wanted.none { it.id == c.spot.id } })
        val eaten = feed(all, food, more.filter { it.spot.kind.group == Group.EAT && it.spot.id !in wanted.map(Spot::id) }, fits)
        food.filter { it.id !in eaten }.forEach { left += LeftOut(it, why(it, false)) }
        return Itinerary(all.map { d -> DayPlan("${d.date}", settle(d), d.weather) }, left, choices.travel)
    }

    private fun why(s: Spot, full: Boolean): String = when {
        s.kind == Kind.CAMP -> "Somewhere to stay, so it is not given a time"
        s.showing != null && s.showing.day !in days -> "Not on during your dates"
        days.all { Opening.of(s, it) == Opening.Closed } -> "Closed on your dates"
        full -> "No room left. Add a day or choose a fuller pace"
        choices.travel != Travel.DRIVE && base != null && choices.travel.minutes(base.to(s.at)) > TOO_FAR -> "Too far to reach without driving"
        else -> "Did not fit around the rest"
    }

    /** Takes each place out and puts it back where it now fits best, in case a later one changed the picture. */
    private fun improve(all: List<Day>) = repeat(2) {
        for (day in all) for (n in day.nodes.toList()) {
            val s = n.spot ?: continue
            val had = day.nodes
            day.nodes = had - n
            val best = place(s, all.filter { it.sights < choices.pace.stops || s.showing != null }, n.suggested)
            if (best != null) best.day.nodes = best.nodes else day.nodes = had
        }
    }

    private fun fill(all: List<Day>, more: List<Card>) {
        val pool = more.take(80).toMutableList()
        for (day in all) while (day.sights < choices.pace.stops && pool.isNotEmpty()) {
            val here = day.nodes.mapNotNull { it.spot }
            // Each way of travelling has a distance that is no longer worth it for something unasked for.
            val limit = if (choices.travel == Travel.WALK) 35.0 else 45.0
            val (card, best) = pool.mapNotNull { c ->
                val b = place(c.spot, listOf(day), suggested = true) ?: return@mapNotNull null
                val added = b.cost - 9.0 * day.sights
                if (added > limit) null else Triple(c, b, 45 * c.score - added - 25 * here.count { it.kind == c.spot.kind })
            }.maxByOrNull { it.third } ?: break
            day.nodes = best.nodes
            pool.remove(card)
        }
    }

    /** Finds somewhere to eat for each meal, close to what comes before and after it. Returns the liked places used. */
    private fun feed(all: List<Day>, liked: List<Spot>, more: List<Card>, fits: (Spot) -> Double): Set<String> {
        val used = mutableSetOf<String>()
        for (day in all) for (meal in choices.meals.keys.sorted()) {
            val i = day.nodes.indexOfFirst { it.meal == meal && it.spot == null }
            if (i < 0) continue
            val slot = day.nodes[i]
            val near = listOfNotNull(day.nodes.take(i).lastOrNull { it.spot != null }?.spot?.at ?: base, day.nodes.drop(i + 1).firstOrNull { it.spot != null }?.spot?.at)
            fun detour(s: Spot) = near.sumOf { choices.travel.minutes(it.to(s.at)) }.toDouble()
            val direct = if (near.size == 2) choices.travel.minutes(near[0].to(near[1])) else 0
            val open = (liked.map { it to 2.0 } + more.map { it.spot to it.score }).filter { (s, _) -> s.kind in meal.kinds && s.id !in used }.mapNotNull { (s, score) ->
                val n = node(s, day.date) ?: return@mapNotNull null
                // Both the meal's hours and the kitchen's have to suit.
                val spans = n.spans.map { Span(maxOf(it.from, slot.spans[0].from), minOf(it.to, slot.spans[0].to + 20)) }.filter { it.to - it.from >= meal.minutes }
                val asked = liked.any { it.id == s.id }
                // Better to eat wherever suits than to go far out of the way for somewhere nobody chose.
                if (spans.isEmpty() || !asked && near.isNotEmpty() && detour(s) - direct > FAR_TO_EAT) null
                else Node(s, meal, meal.minutes, spans, n.confirmed, suggested = !asked) to score + 0.5 * fits(s) - detour(s) / 25 - (if (n.confirmed) 0.0 else 0.4) - (if (s.kind == meal.kinds.first()) 0.0 else 0.3)
            }.sortedByDescending { it.second }
            for ((n, _) in open.take(15)) {
                // Eating a stop earlier or later is fine if that is what fits.
                val rest = day.nodes - slot
                day.nodes = (0..rest.size).map { j -> rest.toMutableList().apply { add(j, n) } }.mapNotNull { nodes -> time(day, nodes)?.let { nodes to it.cost } }
                    .minByOrNull { it.second }?.first ?: continue
                used += n.spot!!.id
                break
            }
        }
        return used
    }

    /** Meals may start early while a day is being filled. Once it is, each moves back as close to its chosen time as the rest allows. */
    private fun settle(day: Day): List<Stop> {
        var hold = emptyMap<Node, Int>()
        for (n in day.nodes) {
            val at = choices.meals[n.meal ?: continue] ?: continue
            hold = (at downTo at - 45 step 15).map { hold + (n to it) }.firstOrNull { time(day, day.nodes, it) != null } ?: hold
        }
        return time(day, day.nodes, hold)?.stops.orEmpty()
    }

    companion object {
        /** The most minutes out of the way to a suggested meal. */
        private const val FAR_TO_EAT = 45
        /** Longer than this many minutes one way is not a day out. */
        private const val TOO_FAR = 180

        /** "9:30 AM" */
        fun clock(minute: Int, twentyFour: Boolean = false): String {
            val m = Math.floorMod(minute, Hours.DAY)
            return if (twentyFour) "%d:%02d".format(m / 60, m % 60) else "%d:%02d %s".format((m / 60 + 11) % 12 + 1, m % 60, if (m < 720) "AM" else "PM")
        }

        fun length(minutes: Int): String {
            if (minutes < 60) return "$minutes min"
            val m = (minutes / 5.0).roundToInt() * 5
            return if (m % 60 == 0) "${m / 60} hr" else "${m / 60} hr ${m % 60} min"
        }
    }
}
