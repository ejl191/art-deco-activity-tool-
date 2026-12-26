package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import kotlin.math.ln

/** What a person said about one suggestion. */
enum class Verdict { YES, NO, LATER }

/** Something known about what the person enjoys, or does not. [weight] runs from about -1 to 1. */
@Serializable
data class Opinion(
    val id: String, val name: String, val kind: Kind, val details: Set<String> = emptySet(), val famous: Boolean = false,
    val weight: Double, val source: From, val narrow: Boolean = false, val also: Set<String> = emptySet(),
) {
    val ids: Set<String> get() = also + id

    enum class From { ANSWER, VISIT, SAVED, REVIEW }

    companion object {
        fun of(s: Spot, verdict: Verdict, narrow: Boolean = false) =
            Opinion(s.id, s.name, s.kind, s.details, s.famous, if (verdict == Verdict.YES) 1.0 else -1.0, From.ANSWER, narrow, s.also)

        /** Going somewhere says less than liking it, but going back says more each time. */
        fun of(s: Spot, been: Been) = been.kept?.let { k ->
            // A poor meal says little about other restaurants, so a bad review hides only the place itself.
            Opinion(s.id, s.name, s.kind, s.details, s.famous, k.weight, if (k.stars != null) From.REVIEW else From.SAVED, narrow = k.weight < 0, also = s.also)
        } ?: Opinion(
            s.id, s.name, s.kind, s.details, s.famous,
            ((0.35 + 0.15 * ln(been.times.toDouble())) * if (been.away) 1.5 else 1.0).coerceAtMost(0.9), From.VISIT, also = s.also,
        )
    }
}

val Spot.famous: Boolean get() = fame >= 0.6

/**
 * Learns from answers, past visits and stated likes. Everything it knows can be read back in words, so the person can see
 * why something was suggested or left out, and change it.
 */
class Taste(opinions: List<Opinion>, private val loves: Set<Kind> = emptySet(), private val never: Set<Kind> = emptySet()) {
    private val liked = opinions.filter { it.weight > 0 }
    private val disliked = opinions.filter { it.weight < 0 && !it.narrow }
    private val refused = opinions.filter { it.weight < 0 }.flatMap { it.ids }.toSet()
    private val refusedNames = opinions.filter { it.weight < 0 }.map { chain(it.name, it.kind) }.toSet()
    private val leaning = HashMap<String, Double>()

    /** True once there is enough to go on for suggestions to feel personal. */
    val informed = liked.isNotEmpty() || loves.isNotEmpty()

    init {
        val sums = HashMap<String, DoubleArray>()
        fun note(key: String, w: Double) = sums.getOrPut(key) { DoubleArray(2) }.let { it[0] += w; it[1] += kotlin.math.abs(w) }
        for (o in opinions) {
            note("kind ${o.kind}", o.weight)
            note("group ${o.kind.group}", o.weight)
            if (o.kind.outdoors) note("outdoors", o.weight)
            o.details.forEach { note("detail $it", o.weight) }
        }
        for (k in loves) { note("kind $k", 2.0); note("group ${k.group}", 0.5) }
        // Two imaginary neutral answers keep one early answer from deciding everything.
        for ((k, v) in sums) leaning[k] = v[0] / (v[1] + if (k.startsWith("group") || k == "outdoors") 6 else 2)
    }

    /** -1 to 1: how well [s] fits. Zero when nothing is known. */
    fun fit(s: Spot): Double {
        val details = s.details.mapNotNull { leaning["detail $it"] }
        return 0.5 * (leaning["kind ${s.kind}"] ?: 0.0) + 0.2 * (leaning["group ${s.kind.group}"] ?: 0.0) +
            (if (s.kind.outdoors) 0.1 * (leaning["outdoors"] ?: 0.0) else 0.0) +
            0.4 * (details.maxByOrNull { kotlin.math.abs(it) } ?: 0.0)
    }

    /** Why [s] must not be suggested, if there is a reason. */
    fun ruledOut(s: Spot): Boolean = s.kind in never || s.ids.any { it in refused } || chain(s.name, s.kind) in refusedNames ||
        // Somewhere they saved by name is wanted, whatever they think of places like it.
        s.list == null && ruledOutBy(s) != null

    /** The earlier no that covers [s] as well. A like for something at least as similar overrides it. */
    fun ruledOutBy(s: Spot): Opinion? {
        val (no, how) = disliked.map { it to similarity(it, s) }.filter { it.second >= ALIKE }.maxByOrNull { it.second } ?: return null
        if (s.kind in loves || liked.any { similarity(it, s) >= how }) return null
        return no
    }

    /** A short reason to show with a suggestion, or null if nothing personal points to it. */
    fun reason(s: Spot): String? {
        val best = liked.map { it to similarity(it, s) * (0.6 + 0.4 * it.weight) }.filter { it.second >= 0.4 }.maxByOrNull { it.second }?.first
        return when {
            best != null && best.ids.none { it in s.ids } && best.name != s.name ->
                "Because you " + when (best.source) { Opinion.From.VISIT -> "have been to"; Opinion.From.SAVED -> "saved"; Opinion.From.REVIEW -> "gave good stars to"; Opinion.From.ANSWER -> "liked" } + " ${best.name}"
            s.kind in loves -> "Because you enjoy ${s.kind.plural}"
            else -> null
        }
    }

    companion object {
        const val ALIKE = 0.6

        /** 0 to 1. Different kinds share only what their details have in common. */
        fun similarity(o: Opinion, s: Spot): Double {
            val shared = o.details.intersect(s.details).size.toDouble()
            val all = o.details.union(s.details).size
            if (o.kind != s.kind) return if (shared > 0) 0.4 * shared / all else 0.0
            if (o.details.isEmpty() && s.details.isEmpty()) return if (o.famous == s.famous) 1.0 else 0.5
            return if (shared == 0.0) 0.4 else 0.5 + 0.5 * shared / all - if (o.famous == s.famous) 0.0 else 0.1
        }

        /** Branches of one chain count as the same place. Common names such as "City Park" belong to a kind, so it is part of the key. */
        private fun chain(name: String, kind: Kind) = "$kind " + name.lowercase().filter { it.isLetterOrDigit() }

        /** What a no to [o] rules out, in words. */
        fun describe(o: Opinion): String {
            val detail = Details.main(o.details)
            return if (detail == null) (if (o.famous) "famous ${o.kind.plural}" else "lesser-known ${o.kind.plural}") else Details.phrase(detail, o.kind)
        }
    }
}

/** The vocabulary of details. Nouns stand alone, and everything else goes before the kind. */
object Details {
    private val nouns = mapOf(
        "castle" to "castles", "ruins" to "ruins", "fort" to "forts", "lighthouse" to "lighthouses", "waterfall" to "waterfalls", "cave" to "caves",
        "peak" to "peaks", "aquarium" to "aquariums", "zoo" to "zoos", "church" to "churches", "temple" to "temples", "mosque" to "mosques",
        "synagogue" to "synagogues", "bookshop" to "bookshops", "antiques" to "antique shops", "records" to "record shops", "ship" to "historic ships",
        "statue" to "statues", "mural" to "murals", "bowling" to "bowling", "mini golf" to "mini golf", "climbing" to "climbing", "escape room" to "escape rooms",
        "arcade" to "arcades", "ice skating" to "ice skating", "hot spring" to "hot springs", "sauna" to "saunas", "planetarium" to "planetariums",
        "observatory" to "observatories", "archaeology" to "archaeological sites", "bridge" to "bridges", "tower" to "towers", "house" to "historic houses",
        "nightclub" to "nightclubs", "winery" to "wineries", "brewery" to "breweries", "distillery" to "distilleries", "ice cream" to "ice cream",
        "cemetery" to "cemeteries", "stadium" to "stadiums", "city gate" to "city gates and walls", "boat tour" to "boat tours", "tour" to "tours", "hiking" to "hikes", "scenic drive" to "scenic drives", "visitor center" to "visitor centers", "battlefield" to "battlefields", "film" to "film showings",
        "talk" to "talks", "class" to "classes and workshops", "festival" to "festivals and fairs", "market" to "markets", "exhibition" to "exhibitions", "biking" to "bike rides", "wildlife" to "wildlife watching", "stargazing" to "stargazing",
        "arts center" to "arts centers", "square" to "squares", "chocolate" to "chocolate shops", "water park" to "water parks", "pub" to "pubs",
        "national park" to "national parks", "nature reserve" to "nature reserves", "steakhouse" to "steakhouses", "barbecue" to "barbecue", "sushi" to "sushi",
        "pizza" to "pizza", "burgers" to "burgers", "coffee" to "coffee shops", "opera" to "opera", "musical" to "musicals", "comedy" to "comedy", "ballet" to "ballet",
    )
    /** These describe a place without making it similar to others. */
    private val weak = setOf("offbeat", "free")

    fun main(details: Set<String>): String? = details.filter { it !in weak }.let { d -> d.firstOrNull { it in nouns } ?: d.firstOrNull() } ?: details.firstOrNull()

    fun phrase(detail: String, kind: Kind): String = nouns[detail] ?: (word(detail) + " " + kind.plural)

    /** "Thai", but "military". */
    fun word(detail: String): String = if (detail in capitals) detail.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } else detail

    private val capitals = setOf(
        "thai", "italian", "french", "japanese", "chinese", "indian", "mexican", "greek", "spanish", "korean", "vietnamese", "turkish", "american", "german",
        "lebanese", "ethiopian", "moroccan", "peruvian", "brazilian", "portuguese", "polish", "russian", "british", "irish", "caribbean", "african",
        "mediterranean", "middle eastern", "asian", "cajun", "cuban", "argentinian", "persian", "georgian", "nepalese", "indonesian", "malaysian", "filipino",
    )
}
