package com.ejl191.outings.core

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Base64

/** A calendar that a town, venue or club publishes, and the town it is for. */
@Serializable
data class LocalCalendar(val name: String, val url: String, val area: Area)

/** A problem already put in words for the person. */
class Said(message: String) : IOException(message)

/** Events from calendars the person has added, in the iCalendar format nearly every calendar can publish. */
class Calendars(private val http: Http) {
    /** What is on. Events have no position of their own, so they are put in the middle of [LocalCalendar.area]. */
    suspend fun events(c: LocalCalendar, from: LocalDate, to: LocalDate, zone: ZoneId): List<Spot> =
        Ical.spots(Ical.read(text(c.url.toHttpUrlOrNull() ?: throw Said("has a link that does not work")), from, to, zone), c)

    /** Checks a link before it is added. A page that only mentions its calendar is followed to it. */
    suspend fun open(link: String, area: Area, today: LocalDate): Pair<LocalCalendar, Int> {
        val url = Links.tidy(link) ?: throw Said("That does not look like a link.")
        val first = fetch(url)
        val (at, text) = if (isCalendar(first)) url to first else Links.within(first, url).take(3).firstNotNullOfOrNull { next ->
            try { fetch(next).takeIf(::isCalendar)?.let { next to it } } catch (_: IOException) { null }
        } ?: throw Said("That link opens a web page without a calendar in it. Look on the page for Subscribe, Export or iCal, and copy that link.")
        val name = Ical.name(text) ?: url.host.removePrefix("www.")
        return LocalCalendar(name, "$at", area) to Ical.spots(Ical.read(text, today, today.plusDays(60), ZoneId.systemDefault()), LocalCalendar(name, "$at", area)).size
    }

    private suspend fun text(url: HttpUrl): String = fetch(url).also { if (!isCalendar(it)) throw Said("no longer has a calendar at that link") }
    private suspend fun fetch(url: HttpUrl) = http.bytes(url).decodeToString()
    private fun isCalendar(s: String) = "BEGIN:VCALENDAR" in s.take(2000).uppercase()

    internal object Links {
        /** Turns what people copy into the address of the calendar itself. */
        fun tidy(link: String): HttpUrl? {
            val s = link.trim().let { if ("://" in it) it else "https://$it" }.replaceFirst(Regex("^(?:webcals?|feed)://", RegexOption.IGNORE_CASE), "https://")
            if (' ' in s || '.' !in s && "localhost" !in s) return null
            val url = s.toHttpUrlOrNull() ?: return null
            if (url.host == "calendar.google.com" && "ical" !in url.pathSegments) {
                val id = url.queryParameter("src") ?: url.queryParameter("cid")?.let { c -> if ('@' in c) c else runCatching { String(Base64.getUrlDecoder().decode(c.trimEnd('='))) }.getOrNull() }
                if (id != null) return HttpUrl.Builder().scheme("https").host("calendar.google.com").addPathSegments("calendar/ical").addEncodedPathSegment(id.replace("%", "%25").replace("#", "%23").replace("@", "%40")).addPathSegments("public/basic.ics").build()
            }
            // Android refuses unprotected connections, and nearly every site answers on the protected one too.
            return if (url.scheme == "http" && url.host != "localhost" && url.host != "127.0.0.1") url.newBuilder().scheme("https").port(if (url.port == 80) 443 else url.port).build() else url
        }

        /** Calendars that a web page links to or shows, the likeliest first. */
        fun within(page: String, base: HttpUrl): List<HttpUrl> {
            val links = Regex("""(?:href|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).findAll(page).map { it.groupValues[1].replace("&amp;", "&").replace("&#038;", "&") }.distinct().toList()
            fun rank(s: String) = when {
                "calendar.google.com/calendar/embed" in s -> 0
                Regex("""\.ics(?:\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> 1
                s.startsWith("webcal", ignoreCase = true) -> 2
                Regex("""[?&](?:outlook-)?ical=1|icalendar\.aspx|format=ical|feed=calendar""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> 3
                else -> 9
            }
            return links.filter { rank(it) < 9 }.sortedBy(::rank).mapNotNull { l -> if (l.startsWith("webcal", ignoreCase = true)) tidy(l) else base.resolve(l)?.let { tidy("$it") } }.distinct()
        }
    }
}

/** Reads the iCalendar format (RFC 5545), as far as finding out what is on during a few weeks needs. */
internal object Ical {
    /** One event on one date. */
    data class On(
        val name: String, val date: LocalDate, val start: LocalTime?, val end: LocalTime?, val place: String?, val about: String?, val url: String?, val at: Point?, val tags: String = "",
    )

    private class Line(val name: String, val params: Map<String, String>, val value: String)

    fun name(text: String): String? = lines(text).takeWhile { it.name != "BEGIN" || it.value != "VEVENT" }.firstOrNull { it.name == "X-WR-CALNAME" || it.name == "NAME" }?.value?.let(::plain)?.takeIf { it.isNotBlank() }

    /** Long lines are broken up, with a space at the start of each part after the first. */
    private fun lines(text: String): Sequence<Line> = sequence {
        val held = StringBuilder()
        for (l in text.lineSequence()) {
            if (l.startsWith(' ') || l.startsWith('\t')) { held.append(l, 1, l.length); continue }
            line("$held")?.let { yield(it) }
            held.clear().append(l)
        }
        line("$held")?.let { yield(it) }
    }

    private fun line(s: String): Line? {
        var quoted = false
        val colon = s.indices.firstOrNull { i -> if (s[i] == '"') quoted = !quoted; s[i] == ':' && !quoted } ?: return null
        val parts = Regex(""";(?=(?:[^"]*"[^"]*")*[^"]*$)""").split(s.substring(0, colon))
        return Line(parts[0].trim().uppercase(), parts.drop(1).associate { it.substringBefore('=').uppercase() to it.substringAfter('=', "").trim('"') }, s.substring(colon + 1).trim())
    }

    private fun plain(s: String): String = Regex("""\\([\\;,nN])""").replace(s) { m -> if (m.groupValues[1].lowercase() == "n") "\n" else m.groupValues[1] }

    private class Event(val fields: List<Line>) {
        operator fun get(name: String) = fields.firstOrNull { it.name == name }
        fun all(name: String) = fields.filter { it.name == name }
        fun text(name: String) = get(name)?.value?.let(::plain)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Everything on between [from] and [to], in order. */
    fun read(text: String, from: LocalDate, to: LocalDate, zone: ZoneId): List<On> {
        var usual = zone
        val events = mutableListOf<Event>()
        val open = ArrayDeque<String>()
        var fields = mutableListOf<Line>()
        for (l in lines(text)) when (l.name) {
            "BEGIN" -> { open += l.value.uppercase(); if (open.last() == "VEVENT") fields = mutableListOf() }
            "END" -> { if (open.removeLastOrNull() == "VEVENT") events += Event(fields) }
            "X-WR-TIMEZONE" -> usual = zone(l.value) ?: usual
            // Alarms sit inside events and have descriptions of their own.
            else -> if (open.lastOrNull() == "VEVENT") fields += l
        }
        // One date of a repeating event that was moved or changed is listed again by itself.
        val changed = events.mapNotNull { e -> e["RECURRENCE-ID"]?.let { r -> moment(r, usual)?.first?.toLocalDate()?.let { (e["UID"]?.value ?: "") to it } } }.toSet()
        return events.flatMap { e -> runCatching { dates(e, from, to, zone, usual, changed) }.getOrDefault(emptyList()) }.sortedWith(compareBy({ it.date }, { it.start ?: LocalTime.MIN }))
    }

    private fun dates(e: Event, from: LocalDate, to: LocalDate, zone: ZoneId, usual: ZoneId, changed: Set<Pair<String, LocalDate>>): List<On> {
        if (e["STATUS"]?.value.equals("CANCELLED", ignoreCase = true)) return emptyList()
        val name = e.text("SUMMARY")?.replace('\n', ' ') ?: return emptyList()
        val (start, own) = moment(e["DTSTART"] ?: return emptyList(), usual) ?: return emptyList()
        val wholeDays = own == null
        val given = e["DTEND"]?.let { moment(it, usual) }?.let { (end, z) -> ChronoUnit.MINUTES.between(start, if (z != null && own != null) end.atZone(z).withZoneSameInstant(own).toLocalDateTime() else end) }
            ?: e["DURATION"]?.value?.let(::minutes) ?: 0
        // A day ends as the next begins, but some calendars write the same day twice.
        val length = maxOf(given, if (wholeDays) DAY else 0)
        val uid = e["UID"]?.value ?: ""
        val skip = e.all("EXDATE").flatMap { l -> l.value.split(',').mapNotNull { v -> moment(Line(l.name, l.params, v), usual)?.first?.toLocalDate() } }.toSet() +
            if (e["RECURRENCE-ID"] == null) changed.filter { it.first == uid }.map { it.second } else emptyList()
        // Zones can shift an event to the day before or after, and long ones may have begun earlier.
        val early = from.minusDays(1 + length / DAY)
        val rule = e["RRULE"]?.value?.takeIf { e["RECURRENCE-ID"] == null }
        val on = (if (rule == null) listOf(start.toLocalDate()) else Rule(rule, start, own ?: usual).between(early, to.plusDays(1))) +
            e.all("RDATE").flatMap { l -> l.value.split(',').mapNotNull { v -> moment(Line(l.name, l.params, v.substringBefore('/')), usual)?.first?.toLocalDate() } }
        val place = e.text("LOCATION")?.replace('\n', ' ')
        val geo = e["GEO"]?.value?.split(';')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 && (it[0] != 0.0 || it[1] != 0.0) }?.let { Point(it[0], it[1]) }
        val said = e.text("DESCRIPTION")?.let(::words)
        val url = (e["URL"]?.value ?: e.text("DESCRIPTION")?.let { Regex("""https?://[^\s"'<>)]+""").find(it)?.value })?.takeIf { it.startsWith("http") }
        return on.distinct().filter { it !in skip }.flatMap { d ->
            val begin = LocalDateTime.of(d, start.toLocalTime()).let { t -> if (own == null || own == zone) t else t.atZone(own).withZoneSameInstant(zone).toLocalDateTime() }
            val end = begin.plusMinutes(length)
            val long = wholeDays || length >= DAY
            // An exhibition that opened last month is on every day of the trip.
            val last = if (long) end.minusMinutes(1).toLocalDate() else begin.toLocalDate()
            generateSequence(maxOf(begin.toLocalDate(), from)) { it.plusDays(1) }.takeWhile { it <= minOf(last, to) }.map { day ->
                On(name, day, begin.toLocalTime().takeUnless { long }, end.toLocalTime().takeIf { !long && length > 0 && end.toLocalDate() == begin.toLocalDate() }, place, said, url, geo, e.all("CATEGORIES").joinToString(" ") { plain(it.value) })
            }.toList()
        }
    }

    private const val DAY = 1440L

    /** When, and in which zone. A date without a time has no zone. */
    private fun moment(l: Line, usual: ZoneId): Pair<LocalDateTime, ZoneId?>? {
        val v = l.value.trim()
        return try {
            when {
                v.length == 8 -> LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay() to null
                v.endsWith("Z") -> LocalDateTime.parse(v.dropLast(1), STAMP).atOffset(ZoneOffset.UTC).let { t -> (l.params["TZID"]?.let(::zone) ?: usual).let { z -> t.atZoneSameInstant(z).toLocalDateTime() to z } }
                else -> LocalDateTime.parse(v, STAMP) to (l.params["TZID"]?.let(::zone) ?: usual)
            }
        } catch (_: java.time.DateTimeException) {
            null
        }
    }
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    private fun zone(id: String): ZoneId? = runCatching { ZoneId.of(id) }.getOrNull() ?: runCatching { ZoneId.of(id.split('/').takeLast(2).joinToString("/")) }.getOrNull() ?: outlook[id]?.let(ZoneId::of)
    /** Outlook has names of its own. */
    private val outlook = mapOf(
        "Eastern Standard Time" to "America/New_York", "US Eastern Standard Time" to "America/Indiana/Indianapolis", "Central Standard Time" to "America/Chicago", "Mountain Standard Time" to "America/Denver",
        "US Mountain Standard Time" to "America/Phoenix", "Pacific Standard Time" to "America/Los_Angeles", "Alaskan Standard Time" to "America/Anchorage", "Hawaiian Standard Time" to "Pacific/Honolulu",
        "Atlantic Standard Time" to "America/Halifax", "GMT Standard Time" to "Europe/London", "W. Europe Standard Time" to "Europe/Berlin", "Romance Standard Time" to "Europe/Paris", "Central Europe Standard Time" to "Europe/Budapest",
    )

    /** "PT1H30M" or "P2D". */
    private fun minutes(s: String): Long? = Regex("""P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:\d+S)?)?""").matchEntire(s.trim('+'))?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: 0 }?.let { (w, d, h, m) -> (w * 7 + d) * DAY + h * 60 + m }

    /** How an event repeats, such as "every second Tuesday of the month". */
    internal class Rule(text: String, private val start: LocalDateTime, zone: ZoneId) {
        private val first = start.toLocalDate()
        private val parts = text.uppercase().split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        private fun numbers(key: String) = parts[key]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        private val every = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        private val count = parts["COUNT"]?.toIntOrNull()
        private val until = parts["UNTIL"]?.let { moment(Line("UNTIL", emptyMap(), it), zone)?.first?.toLocalDate() }
        private val byDay = parts["BYDAY"]?.split(',')?.mapNotNull { d -> DAYS[d.takeLast(2)]?.let { (d.dropLast(2).toIntOrNull() ?: 0) to it } }.orEmpty()
        private val byDate = numbers("BYMONTHDAY")
        private val byMonth = numbers("BYMONTH")
        private val bySet = numbers("BYSETPOS")
        private val week = DAYS[parts["WKST"]] ?: DayOfWeek.MONDAY

        fun between(from: LocalDate, to: LocalDate): List<LocalDate> {
            val last = if (until != null && until < to) until else to
            // Counting has to begin at the beginning.
            val out = generateSequence(if (count != null) first else maxOf(first, from)) { it.plusDays(1) }.takeWhile { it <= last }.filter { it == first || matches(it) }
            return (if (count != null) out.take(count) else out).filter { it >= from }.toList()
        }

        private fun matches(d: LocalDate): Boolean {
            if (byMonth.isNotEmpty() && d.monthValue !in byMonth) return false
            return when (parts["FREQ"]) {
                "DAILY" -> ChronoUnit.DAYS.between(first, d) % every == 0L && (byDay.isEmpty() || byDay.any { it.second == d.dayOfWeek }) && (byDate.isEmpty() || d in dated(d))
                "WEEKLY" -> ChronoUnit.WEEKS.between(monday(first), monday(d)) % every == 0L && if (byDay.isEmpty()) d.dayOfWeek == first.dayOfWeek else byDay.any { it.second == d.dayOfWeek }
                "MONTHLY" -> ChronoUnit.MONTHS.between(first.withDayOfMonth(1), d.withDayOfMonth(1)) % every == 0L && d in inMonth(d)
                "YEARLY" -> (d.year - first.year) % every == 0 && (byMonth.isNotEmpty() || d.month == first.month) && d in inMonth(d)
                else -> false
            }
        }
        private fun monday(d: LocalDate) = d.with(TemporalAdjusters.previousOrSame(week))
        private fun dated(d: LocalDate) = byDate.mapNotNull { n -> (if (n > 0) n else d.lengthOfMonth() + 1 + n).takeIf { it in 1..d.lengthOfMonth() }?.let(d::withDayOfMonth) }

        /** The dates it picks in the month of [d]. */
        private fun inMonth(d: LocalDate): List<LocalDate> {
            val all = (1..d.lengthOfMonth()).map(d::withDayOfMonth)
            val picked = when {
                byDay.isNotEmpty() -> byDay.flatMap { (n, day) -> all.filter { it.dayOfWeek == day }.let { l -> if (n == 0) l else listOfNotNull(l.getOrNull(if (n > 0) n - 1 else l.size + n)) } }.filter { byDate.isEmpty() || it in dated(d) }
                byDate.isNotEmpty() -> dated(d)
                else -> all.filter { it.dayOfMonth == first.dayOfMonth }
            }.distinct().sorted()
            return if (bySet.isEmpty()) picked else bySet.mapNotNull { n -> picked.getOrNull(if (n > 0) n - 1 else picked.size + n) }
        }

        private companion object {
            val DAYS = mapOf("MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY, "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY)
        }
    }

    /** Makes suggestions of events, one for each however often it repeats. */
    fun spots(all: List<On>, c: LocalCalendar): List<Spot> = all.filter { e -> !official.containsMatchIn(e.name) && !online(e) }.groupBy { "${it.name.lowercase().filter(Char::isLetterOrDigit)} ${it.place?.lowercase()?.filter(Char::isLetterOrDigit).orEmpty()}" }.map { (key, same) ->
        val e = same.first()
        val text = "${e.name} ${e.tags}"
        val (kind, detail) = sort(text)
        // "Old First Church, 1 Monument Circle, Bennington" is a name and then an address.
        val venue = e.place?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() && !it.first().isDigit() }
        Spot(
            id = "cal:${"%08x%08x".format(key.hashCode(), (c.area.name + key.reversed()).hashCode())}", name = e.name.take(120), kind = kind, at = e.at ?: c.area.at, rough = e.at == null,
            details = setOfNotNull(detail, "free".takeIf { free.containsMatchIn("${e.name} ${e.about.orEmpty()}") }), about = e.about?.takeIf { it.length > 20 }?.let(Wikivoyage::shorten), fame = 0.3,
            address = e.place?.takeIf { it != venue }, website = e.url, sources = setOf(Source.CALENDAR),
            showing = Showing("${e.date}", e.start?.let { "%02d:%02d".format(it.hour, it.minute) }, venue ?: c.name.takeIf { e.place == null }, end = e.end?.let { "%02d:%02d".format(it.hour, it.minute) }, allDay = e.start == null, again = same.drop(1).map { "${it.date}" }.distinct() - "${e.date}"),
        )
    }

    private fun online(e: On) = Regex("""\b(?:zoom|virtual|online|webinar|teams meeting)\b""", RegexOption.IGNORE_CASE).containsMatchIn("${e.name} ${e.place.orEmpty()}")
    private fun rx(s: String) = Regex("""\b(?:$s)\b""", RegexOption.IGNORE_CASE)
    private val free = rx("free (?:admission|entry|event|concert|show)|admission is free|free and open|free to (?:the public|attend)")
    /** Town calendars are mostly the business of running a town. */
    private val official = rx("meetings?|board of|(?:select|school|planning|zoning|review|library|advisory|governing) ?board|boards?|committees?|commission(?:ers?)?|subcommittee|council|trustees?|hearings?|agenda|closed|closing|no school|holiday hours|office hours|deadline|due date|tax(?:es)? due|trash|recycling|collection day|elections?|voting|caucus|training|staff|payroll|budget|work ?session|street sweeping|leaf pickup|support group|blood drive|vaccin\\w+|clinic|registration (?:opens|closes|begins|ends)")
    private val kinds = listOf(
        rx("jazz") to (Kind.CONCERT to "jazz"), rx("concerts?|live music|symphony|orchestra|band|choir|chorale?|recital|quartet|trio|philharmonic|sing-?along|open mic|dj|music") to (Kind.CONCERT to null),
        rx("comedy|stand-?up|improv") to (Kind.SHOW to "comedy"), rx("ballet") to (Kind.SHOW to "ballet"), rx("opera") to (Kind.SHOW to "opera"), rx("musical") to (Kind.SHOW to "musical"),
        rx("theat(?:er|re)|a play|plays|performance|dance performance|puppet|magic show|circus") to (Kind.SHOW to "theater"), rx("films?|movies?|screening|cinema") to (Kind.SHOW to "film"),
        rx("vs\\.?|tournament|championship|game day|playoffs?|5k|10k|marathon|race") to (Kind.GAME to null), rx("farmers'? ?market|farmers’ market|craft (?:fair|market)|market|bazaar|flea market|makers? fair") to (Kind.EVENT to "market"),
        rx("festival|fest|fair|carnival|parade|fireworks|celebration") to (Kind.EVENT to "festival"), rx("exhibit(?:s|ion)?|gallery|art opening|artist reception") to (Kind.EVENT to "exhibition"),
        rx("lecture|talk|author|book (?:club|signing|discussion)|reading|panel") to (Kind.EVENT to "talk"), rx("hikes?|walk|nature|bird(?:ing| walk)?|stargazing|snowshoe\\w*|paddle") to (Kind.EVENT to "outdoor"),
        rx("story ?times?|kids|children(?:'s)?|toddlers?|family|lego|teens?|baby|preschool\\w*") to (Kind.EVENT to "children's"), rx("class(?:es)?|workshop|lessons?|yoga|craft\\w*|paint\\w*|pottery|knitting") to (Kind.EVENT to "class"),
        rx("tastings?|dinner|brunch|breakfast|supper|food truck\\w*|beer|wine") to (Kind.EVENT to "food"), rx("tours?") to (Kind.EVENT to "tour"),
    )
    internal fun sort(text: String): Pair<Kind, String?> = kinds.firstOrNull { it.first.containsMatchIn(text) }?.second ?: (Kind.EVENT to null)

    /** Without the tags and codes that web calendars leave in. */
    internal fun words(html: String): String = html.replace(Regex("""<(?:br|/p|/div|/li)[^>]*>""", RegexOption.IGNORE_CASE), " ").replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { runCatching { String(Character.toChars(it)) }.getOrNull() } ?: "" }
        .replace(Regex("&(?:rsquo|lsquo|apos);"), "'").replace(Regex("&[lr]dquo;"), "\"").replace(Regex("&[mn]dash;"), ", ").replace(Regex("https?://\\S+"), "").replace(Regex("""\s+"""), " ").trim()
}
