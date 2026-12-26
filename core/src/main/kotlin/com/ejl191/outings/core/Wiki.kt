package com.ejl191.outings.core

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import kotlin.math.ceil
import kotlin.math.ln

/** Wikimedia reports an overloaded search inside a reply that otherwise looks like a success, so that is checked for and tried again. */
private suspend fun Http.wiki(url: HttpUrl): JsonElement {
    var problem: String? = null
    for (wait in listOf(0L) + retryDelays) {
        delay(wait)
        val answer = json(url)
        problem = answer["error"]["code"].text() ?: return answer
    }
    throw HttpException(503, url.host, problem.orEmpty())
}

private fun within(center: Point, km: Double) = "nearcoord:${ceil(km).toInt()}km,${Osm.coord(center.latitude)},${Osm.coord(center.longitude)}"
private fun beyond(center: Point, km: Double) = " -" + within(center, km)

/** Wikipedia: what is written about, how much, and a picture. */
class Wikipedia(private val http: Http, private val at: Endpoints) {
    /** Articles about places to go within [km], starting with those that most others link to, which is a fair measure of fame. */
    suspend fun around(center: Point, km: Double, so: suspend (List<Spot>) -> Unit = {}): List<Spot> {
        val near = search(center, minOf(km, EVERYTHING), "")
        if (km <= EVERYTHING) return near
        so(near)
        // Farther out is a second search, so that a big city does not use up all the room. Most of what others link to out there is towns, roads and schools.
        return (near + search(center, km, beyond(center, EVERYTHING) + CROWD.joinToString("") { " -hastemplate:\"$it\"" })).distinctBy { it.id }
    }

    private suspend fun search(center: Point, km: Double, without: String): List<Spot> {
        val answer = http.wiki(
            at.wikipedia.with(
                "action" to "query", "format" to "json", "formatversion" to "2", "generator" to "search",
                "gsrsearch" to within(center, km) + without, "gsrsort" to "incoming_links_desc", "gsrlimit" to "500",
                // Pictures come later, for the few that are shown. Asking for them here takes many more requests.
                "prop" to "coordinates|description|info|pageprops", "colimit" to "max", "ppprop" to "wikibase_item",
            ),
        )
        return answer["query"]["pages"].list().mapNotNull(::spot).filter { center.to(it.at) <= km }
    }

    private fun spot(p: JsonElement): Spot? {
        val title = p["title"].text() ?: return null
        val spot = p["coordinates"].list().firstOrNull() ?: return null
        val words = p["description"].text() ?: return null
        val found = Sorting.of(words) ?: return null
        return Spot(
            id = "wiki:${p["pageid"].text()}", name = title.replace(Regex(""" \([^)]*\)$"""), "").substringBefore(", "), kind = found.kind, details = found.details,
            at = Point(spot["lat"].num() ?: return null, spot["lon"].num() ?: return null), about = words,
            fame = fame(p["length"].num() ?: 0.0) * if (found.kind == Kind.LANDMARK && Sorting.ordinary(words)) 0.6 else 1.0, article = title, item = p["pageprops"]["wikibase_item"].text(), sources = setOf(Source.WIKIPEDIA),
        )
    }

    /** Opening sentences and pictures for up to 20 articles. */
    suspend fun describe(titles: List<String>): Map<String, Pair<String?, String?>> {
        if (titles.isEmpty()) return emptyMap()
        val answer = http.wiki(
            at.wikipedia.with(
                "action" to "query", "format" to "json", "formatversion" to "2", "redirects" to "1", "prop" to "extracts|pageimages", "exintro" to "1", "explaintext" to "1", "exsentences" to "3", "exlimit" to "20",
                "piprop" to "thumbnail", "pithumbsize" to "800", "pilimit" to "20", "titles" to titles.take(20).joinToString("|"),
            ),
        )
        // Follow renames back to the title that was asked for.
        val renamed = (answer["query"]["normalized"].list() + answer["query"]["redirects"].list()).associate { it["from"].text() to it["to"].text() }
        val found = answer["query"]["pages"].list().associate { p -> p["title"].text() to (tidy(p["extract"].text()) to photo(p["thumbnail"]["source"].text())) }
        return titles.take(20).mapNotNull { t -> (found[t] ?: found[renamed[t]] ?: found[renamed[renamed[t]]])?.let { t to it } }.toMap()
    }

    companion object {
        /** What nobody would drive an hour for, but is much written about. */
        private val CROWD = listOf(
            "Infobox settlement", "Infobox UK place", "Infobox road", "Infobox station", "Infobox airport", "Infobox school", "Infobox university", "Infobox company", "Infobox radio station", "Infobox television station",
            "Infobox U.S. congressional district", "Infobox golf tournament", "Infobox individual golf tournament", "Infobox shopping mall", "Infobox artwork",
        )

        /** Longer articles are, roughly, about better-known places. */
        internal fun fame(length: Double): Double = (0.3 + 0.7 * (ln(length.coerceAtLeast(1500.0)) - ln(1500.0)) / (ln(90_000.0) - ln(1500.0))).coerceIn(0.3, 1.0)

        /** Logos, maps and coats of arms are drawings. Photos are nearly always JPEG. */
        internal fun photo(url: String?): String? = url?.takeIf { Regex("""\.(jpe?g|webp)$""", RegexOption.IGNORE_CASE).containsMatchIn(it.substringBefore('?')) }

        /** Drops the empty brackets left where pronunciations and translations were. */
        internal fun tidy(s: String?): String? = s?.replace(Regex("""\s*\((?:[\s,;:]|or|pronounced)*\)"""), "")?.replace(Regex("""\s+"""), " ")?.trim()?.ifEmpty { null }
    }
}

/** Wikivoyage: a free travel guide whose listings say why a place is worth seeing, with hours. */
class Wikivoyage(private val http: Http, private val at: Endpoints) {
    suspend fun around(center: Point, km: Double, so: suspend (List<Spot>) -> Unit = {}): List<Spot> {
        val near = read(center, km, "generator" to "geosearch", "ggscoord" to "${Osm.coord(center.latitude)}|${Osm.coord(center.longitude)}", "ggsradius" to "10000", "ggslimit" to "12")
        if (km <= EVERYTHING) return near
        so(near)
        // The best-known towns and parks farther out.
        return (near + read(center, km, "generator" to "search", "gsrsearch" to within(center, km) + beyond(center, 10.0), "gsrsort" to "incoming_links_desc", "gsrlimit" to "12")).distinctBy { it.id }
    }

    private suspend fun read(center: Point, km: Double, vararg which: Pair<String, String>): List<Spot> {
        val answer = http.wiki(at.wikivoyage.with("action" to "query", "format" to "json", "formatversion" to "2", *which, "prop" to "revisions", "rvprop" to "content", "rvslots" to "main"))
        return answer["query"]["pages"].list().flatMap { p -> listings(p["revisions"].list().firstOrNull()["slots"]["main"]["content"].text().orEmpty(), p["pageid"].text().orEmpty()) }
            .filter { center.to(it.at) <= km }
    }

    companion object {
        /** Reads the {{see}}, {{do}}, {{eat}}, {{drink}} and {{buy}} entries of a guide page. Those without a position cannot be used. */
        internal fun listings(page: String, id: String): List<Spot> {
            val out = mutableListOf<Spot>()
            for (m in Regex("""\{\{\s*(see|do|eat|drink|buy|listing)\s*\|""", RegexOption.IGNORE_CASE).findAll(page)) {
                val fields = fields(page, m.range.last + 1)
                val type = (fields["type"] ?: m.groupValues[1]).lowercase()
                val name = plain(fields["name"]).takeIf { it.length > 1 } ?: continue
                val point = Point(fields["lat"]?.toDoubleOrNull() ?: continue, fields["long"]?.toDoubleOrNull() ?: continue)
                val about = plain(fields["content"] ?: fields["description"]).takeIf { it.length > 15 }
                val named = Sorting.of(name)
                val found = when (type) {
                    "see", "do" -> named ?: about?.let { Sorting.of(it.substringBefore('.')) } ?: Sorting.Found(if (type == "see") Kind.LANDMARK else continue)
                    "eat" -> if (named?.kind?.group == Group.EAT) named else if (Regex("""caf[eé]|coffee|tea""", RegexOption.IGNORE_CASE).containsMatchIn(name)) Sorting.Found(Kind.CAFE) else Sorting.Found(Kind.RESTAURANT)
                    "drink" -> if (named?.kind?.group == Group.EAT) named else if (Regex("""caf[eé]|coffee|tea""", RegexOption.IGNORE_CASE).containsMatchIn(name)) Sorting.Found(Kind.CAFE) else Sorting.Found(Kind.BAR)
                    "buy" -> named?.takeIf { it.kind == Kind.MARKET || it.kind == Kind.SHOP } ?: continue
                    else -> continue
                }
                out += Spot(
                    id = "voy:$id/${name.lowercase().filter(Char::isLetterOrDigit)}", name = name, kind = found.kind, details = found.details, at = point, about = about?.let(::shorten),
                    hours = Hours.fromGuide(fields["hours"]), fame = 0.45, address = plain(fields["address"]).ifEmpty { null }, website = fields["url"]?.takeIf { it.startsWith("http") },
                    article = fields["wikipedia"]?.ifEmpty { null }, item = fields["wikidata"]?.takeIf { Regex("""Q\d+""").matches(it) }, sources = setOf(Source.WIKIVOYAGE),
                )
            }
            return out.distinctBy { it.id }
        }

        /** Splits a template into its named parts, minding links and templates nested inside. */
        private fun fields(page: String, start: Int): Map<String, String> {
            val parts = mutableListOf(StringBuilder())
            var depth = 0
            var i = start
            while (i < page.length) {
                val two = page.substring(i, minOf(i + 2, page.length))
                if (two == "{{" || two == "[[") { depth++; parts.last().append(two); i += 2; continue }
                if (two == "}}" && depth == 0) break
                if (two == "}}" || two == "]]") { depth--; parts.last().append(two); i += 2; continue }
                if (page[i] == '|' && depth == 0) parts += StringBuilder() else parts.last().append(page[i])
                i++
            }
            return parts.mapNotNull { p -> p.indexOf("=").takeIf { it > 0 }?.let { p.substring(0, it).trim().lowercase() to p.substring(it + 1).trim() } }.toMap()
        }

        internal fun plain(s: String?): String = s.orEmpty().replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""<ref.*?(?:/>|</ref>)""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""\{\{(?:[^{}|]*\|)?([^{}|]*)[^{}]*\}\}"""), "$1").replace(Regex("""\[\[(?:[^\]|]*\|)?([^\]]*)\]\]"""), "$1").replace(Regex("""\[https?://\S+\s+([^\]]*)\]"""), "$1").replace(Regex("""\[https?://\S+\]"""), "")
            .replace(Regex("""'{2,}"""), "").replace(Regex("""<[^>]+>"""), "").replace("&nbsp;", " ").replace("&mdash;", ", ").replace("&ndash;", "-").replace("&amp;", "&").replace(Regex("""\s+"""), " ").trim()

        /** At most about 300 characters, ending with a sentence. */
        internal fun shorten(s: String): String {
            if (s.length <= 300) return s
            val cut = s.take(300)
            val end = Regex("""[.!?](?=\s)""").findAll(cut).lastOrNull()?.range?.last
            return if (end != null && end > 80) cut.take(end + 1) else cut.substringBeforeLast(' ') + "…"
        }
    }
}

/** One thing Wikidata knows about, with where it is. */
internal class Item(private val row: JsonElement, val id: String, val name: String, val at: Point) {
    val about = value("itemDescription")
    val article = value("article")?.substringAfter("/wiki/")?.let { java.net.URLDecoder.decode(it, "UTF-8").replace('_', ' ') }
    fun value(key: String) = row[key]["value"].text()

    companion object {
        private fun middle(center: Point) = "\"Point(${Osm.coord(center.longitude)} ${Osm.coord(center.latitude)})\"^^geo:wktLiteral"
        fun near(center: Point, km: Double) = "SERVICE wikibase:around { ?item wdt:P625 ?where . bd:serviceParam wikibase:center ${middle(center)} ; wikibase:radius \"$km\" . }"

        /** Quicker than [near] when few things in the world are [what] and the area is wide. */
        fun within(center: Point, km: Double, what: String) = "?item $what ; wdt:P625 ?where . FILTER(geof:distance(?where, ${middle(center)}) <= $km)"

        /** Everything that fits [which] and is still there, with any [more] variables that it sets. */
        suspend fun ask(http: Http, at: Endpoints, more: String, which: String, most: Int): List<Item> {
            val query = """
                SELECT ?item ?itemLabel ?itemDescription ?where ?article $more WHERE {
                  $which
                  FILTER NOT EXISTS { ?item wdt:P576 ?gone }
                  FILTER NOT EXISTS { ?item wdt:P3999 ?shut }
                  OPTIONAL { ?article schema:about ?item ; schema:isPartOf <https://en.wikipedia.org/> }
                  SERVICE wikibase:label { bd:serviceParam wikibase:language "en,mul" }
                } LIMIT $most
            """.trimIndent()
            return http.json(at.wikidata.with("query" to query, "format" to "json"))["results"]["bindings"].list().mapNotNull { r ->
                val id = r["item"]["value"].text()?.substringAfterLast('/') ?: return@mapNotNull null
                val where = Regex("""Point\((\S+) (\S+)\)""").find(r["where"]["value"].text().orEmpty()) ?: return@mapNotNull null
                Item(r, id, r["itemLabel"]["value"].text()?.takeIf { it != id } ?: return@mapNotNull null, Point(where.groupValues[2].toDouble(), where.groupValues[1].toDouble()))
            }
        }
    }
}

/** Finds which places near a point have an Atlas Obscura page, from Wikidata, which keeps the page name for about 12,000 of them. */
class Atlas(private val http: Http, private val at: Endpoints) {
    suspend fun around(center: Point, km: Double): List<Spot> {
        // Close by, it is quicker to start from what is near. Over a wide area, it is quicker to start from the list of pages.
        val which = if (km <= EVERYTHING) "${Item.near(center, km)} ?item wdt:P7772 ?atlas ."
        else Item.within(center, km, "wdt:P7772 ?atlas")
        return Item.ask(http, at, "?atlas", which, 1000).map { i ->
            // Atlas Obscura chose these, so ones that fit no other kind are curiosities rather than dropped.
            val found = i.about?.let(Sorting::of) ?: Sorting.of(i.name).takeUnless { i.about != null && Sorting.over(i.about) } ?: Sorting.Found(Kind.CURIOSITY)
            Spot(
                id = "wd:${i.id}", name = i.name, kind = found.kind, details = found.details + "offbeat", at = i.at, about = i.about?.replaceFirstChar(Char::uppercase),
                fame = 0.4, article = i.article, item = i.id, atlas = i.value("atlas"), sources = setOf(Source.ATLAS),
            )
        }.distinctBy { it.id }
    }
}
