package com.ejl191.outings

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.ejl191.outings.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class OutingsViewModel(app: Application, private val handle: SavedStateHandle) : AndroidViewModel(app), Actions {
    private val outings = app as OutingsApp
    private val journal = outings.journal
    private val keyring = outings.keyring
    private val io = Dispatchers.IO

    val settings: StateFlow<Settings> = journal.settings
    val keys: StateFlow<Keys> = keyring.keys

    // Where the person is in the app

    private val stack = handle.getStateFlow("pages", "[]")
    val pages: StateFlow<List<Page>> = stack.map(::decode).stateIn(viewModelScope, SharingStarted.Eagerly, decode(stack.value))
    private fun decode(s: String) = runCatching { Json.decodeFromString<List<Page>>(s) }.getOrDefault(emptyList())
    private fun turn(change: (List<Page>) -> List<Page>) { handle["pages"] = Json.encodeToString(change(decode(stack.value))) }
    override fun open(page: Page) = turn { it + page }
    override fun back() = turn { it.dropLast(1) }

    private val notices = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = notices
    fun noticeShown(n: Notice) { notices.compareAndSet(n, null) }
    override fun notice(text: String) { notices.value = Notice(text) }

    private fun save(work: suspend () -> Unit) = viewModelScope.launch {
        try {
            withContext(io) { work() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            notices.value = Notice("That could not be saved. Check that the phone has free space.")
        }
    }

    // The trip

    private val found = MutableStateFlow(Found())
    private val words = MutableStateFlow<Map<String, Pair<String?, String?>>>(emptyMap())
    private val weather = MutableStateFlow<List<DayWeather>>(emptyList())
    private val locating = MutableStateFlow(false)
    private val trying = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)
    private val groups = MutableStateFlow(Group.entries.toSet())
    private var looking: Job? = null
    private var paidFor: String? = null

    /** Ticks every minute while the app is open, so that "open until" stays true. */
    val clock = MutableStateFlow(System.currentTimeMillis())
    private val current = MutableStateFlow<Trip?>(null)
    val trip: StateFlow<Trip?> = current

    /** The time where the trip is, which may not be the phone's. */
    fun now(trip: Trip?): LocalDateTime = LocalDateTime.now(zone(trip))
    private fun zone(trip: Trip?): ZoneId = trip?.area?.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

    override fun here() {
        if (!outings.locator.allowed()) { message.value = "The app needs your location to find places near you. You can also choose a town instead."; return }
        if (locating.value) return
        locating.value = true
        message.value = null
        viewModelScope.launch {
            val area = try { outings.locator.find() } finally { locating.value = false }
            if (area == null) { message.value = "Your phone could not be found. Check that location is on, or choose a town."; return@launch }
            val today = LocalDate.now()
            val old = current.value?.takeIf { it.here && it.first == today }
            // A short walk does not need a new search.
            if (old != null && old.area.at.to(area.at) < 0.8 && found.value.spots.isNotEmpty()) return@launch
            begin(Trip("here $today", area, "$today", "$today", old?.reach ?: HERE_REACH, here = true))
        }
    }

    override fun go(area: Area, from: LocalDate, to: LocalDate, reach: Double) {
        begin(Trip("${area.name.lowercase()} ${"%.2f,%.2f".format(java.util.Locale.US, area.at.latitude, area.at.longitude)} $from $to", area, "$from", "$to", reach))
        turn { emptyList() }
    }

    override fun go(trip: Trip) { begin(trip); turn { emptyList() } }

    /** Changes how far around to look. */
    fun reach(km: Double) { current.value?.let { begin(it.copy(reach = km)) } }

    override fun removeTrip(trip: Trip) {
        save { journal.removeTrip(trip.id) }
        if (current.value?.id == trip.id) { looking?.cancel(); current.value = null; found.value = Found(); update { it.copy(trip = null) } }
    }

    private fun begin(trip: Trip) {
        val same = current.value?.let { it.id == trip.id && it.area.at == trip.area.at && it.reach == trip.reach } == true
        if (!same) { found.value = Found(); weather.value = emptyList(); shown = null }
        current.value = trip
        message.value = null
        save { journal.putTrip(trip); journal.update { it.copy(trip = trip.id) } }
        look(trip, again = false)
    }

    override fun refresh() {
        val t = current.value
        if (t == null || t.here) here()
        t?.let { look(it, again = true) }
    }

    private fun look(trip: Trip, again: Boolean) {
        looking?.cancel()
        trying.value = false
        looking = viewModelScope.launch {
            launch { weather.value = try { outings.finder.meteo.weather(trip.area.at) } catch (_: IOException) { emptyList() } }
            val kept = withContext(io) { journal.found(trip) }
            val fresh = !again && kept != null && kept.problems.isEmpty() && kept.spots.isNotEmpty() && System.currentTimeMillis() / 1000 - kept.time < FRESH
            if (kept != null) found.value = kept
            // Kept places are good for a few days. Google's cannot be kept and events change, so those are asked for each time the app opens.
            ask(trip, if (fresh) Source.entries.filter { it == Source.GOOGLE || it.dated || it !in kept!!.asked }.toSet() else null, kept, again)
            persist(trip)
        }
    }

    /** The free services have busy moments, so those get more chances while the person looks at the rest. */
    private suspend fun persist(trip: Trip) {
        for (wait in ASK_AGAIN) {
            val stuck = found.value.problems.filter { (k, v) -> v in Finder.PASSING && k != Source.GOOGLE }.keys
            // When nothing at all could be reached, the phone is offline.
            if (stuck.isEmpty() || found.value.spots.isEmpty()) break
            trying.value = true
            delay(wait)
            ask(trip, stuck, found.value, again = false)
        }
        trying.value = false
    }

    override fun retry() {
        val trip = current.value ?: return
        val stuck = found.value.problems.keys
        if (stuck.isEmpty()) return
        looking?.cancel()
        trying.value = false
        looking = viewModelScope.launch { ask(trip, stuck, found.value, again = false); persist(trip) }
    }

    /** Asks [only] some sources, or all of them, and adds what they say to what is [known]. */
    private suspend fun ask(trip: Trip, only: Set<Source>?, known: Found?, again: Boolean) {
        val key = "${trip.id} ${trip.area.at} ${trip.reach}"
        val spend: suspend (Int) -> Boolean = { n -> withContext(io) { keyring.spend(n) } }
        val others = if (only == null) emptyMap() else known?.problems.orEmpty().filterKeys { it !in only }
        outings.finder.find(trip, if (paidFor == key && !again) keys.value.copy(google = null) else keys.value, now(trip).toLocalDate(), zone(trip), only, known?.spots.orEmpty(), settings.value.calendars, spend).collect { f ->
            if (f.waiting.isEmpty() && f.time == 0L) return@collect // Nothing to ask for.
            // Until everything has answered, what was known fills the gaps.
            val old = if (only != null || f.waiting.isNotEmpty() || f.problems.isNotEmpty()) known?.spots.orEmpty() else emptyList()
            val spots = withContext(Dispatchers.Default) { if (old.isEmpty()) f.spots else Merge.all(listOf(old, f.spots)) }
            found.value = Found(spots, f.waiting, others + f.problems, if (only == null || known == null) f.time else known.time, f.asked + if (only == null) emptySet() else known?.asked.orEmpty())
            if (f.waiting.isEmpty()) {
                if (keys.value.google != null && Source.GOOGLE !in f.problems) paidFor = key
                if (spots.isNotEmpty()) withContext(io) { journal.putFound(trip, found.value) }
            }
        }
    }

    // Suggestions

    /** The card on screen stays there while more results arrive behind it. */
    @Volatile private var shown: Set<String>? = null

    private val deck: StateFlow<Triple<Trip?, List<Card>, Boolean>> = combine(current, found, journal.changes, groups, clock) { t, f, _, g, _ -> Triple(t, f, g) }
        .mapLatest { (t, f, g) ->
            withContext(Dispatchers.Default) {
                val taste = journal.taste()
                if (t == null) return@withContext Triple(null, emptyList(), taste.informed)
                val skip = journal.answers().filter { it.verdict != Verdict.LATER || it.trip == t.id }.flatMap { it.spot.ids }.toSet()
                val cards = Deck.order(places(t, f), taste, t, now(t), skip, g)
                val held = shown?.let { ids -> cards.firstOrNull { c -> c.spot.ids.any { it in ids } } }
                val order = if (held == null) cards else listOf(held) + (cards - held)
                shown = order.firstOrNull()?.spot?.ids
                Triple(t, order, taste.informed)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, Triple(null, emptyList(), false))

    /** What was found, along with places in reach that the person saved in Google Maps. */
    private fun places(t: Trip, f: Found): List<Spot> {
        val wanted = journal.wanted().filter { it.at.to(t.area.at) <= t.reach }
        if (wanted.isEmpty()) return f.spots
        joined?.takeIf { it.first === f && it.second == wanted }?.let { return it.third }
        return Merge.all(listOf(f.spots, wanted)).also { joined = Triple(f, wanted, it) }
    }
    @Volatile private var joined: Triple<Found, List<Spot>, List<Spot>>? = null

    private val asking = combine(found, weather, locating, message, trying) { f, w, l, m, t -> Discover(waiting = f.waiting, problems = f.problems, trying = t, weather = w, locating = l, message = m, total = f.spots.size) }

    val discover: StateFlow<Discover> = combine(deck, asking, words, groups) { (t, cards, informed), d, w, g ->
        d.copy(trip = t, groups = g, informed = informed, cards = cards.map { c -> w[c.spot.id]?.let { c.copy(spot = c.spot.told(it)) } ?: c })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Discover())

    private fun Spot.told(more: Pair<String?, String?>) = copy(
        // A travel guide says why to go, which beats an encyclopedia's first line.
        about = about.takeIf { Source.WIKIVOYAGE in sources && (it?.length ?: 0) > 60 } ?: more.first ?: about, photo = photo ?: more.second,
    )

    /** Fetches words and pictures for the next few cards, so they are ready when their turn comes. */
    private fun readAhead() = viewModelScope.launch {
        deck.map { it.second.take(8).map(Card::spot) }.distinctUntilChanged().collectLatest { next ->
            delay(250)
            val missing = next.filter { it.article != null && it.id !in words.value }
            if (missing.isEmpty()) return@collectLatest
            try {
                val more = outings.finder.describe(missing)
                words.update { it + missing.associate { s -> s.id to (more[s.id] ?: (null to null)) } }
            } catch (_: IOException) { }
        }
    }

    override fun show(groups: Set<Group>) { shown = null; this.groups.value = groups }

    private var answeredAt: Long? = null

    override fun answer(spot: Spot, verdict: Verdict) {
        // The second half of a double tap would land on the next card, which nobody has read yet.
        val tapped = System.nanoTime()
        if (answeredAt?.let { tapped - it < DOUBLE_TAP } == true) return
        answeredAt = tapped
        val t = current.value?.id.orEmpty()
        val a = Answer(spot, verdict, t, System.currentTimeMillis())
        shown = null
        save {
            val before = journal.answers().firstOrNull { it.spot.ids.any { id -> id in spot.ids } }
            journal.answer(a)
            val text = when (verdict) {
                Verdict.YES -> "Added ${spot.name} to Liked"
                Verdict.NO -> "No more ${Taste.describe(Opinion.of(spot, Verdict.NO))}"
                Verdict.LATER -> if (current.value?.here == true) "Not today" else "Not this trip"
            }
            notices.value = Notice(text) { shown = spot.ids; save { if (before != null) journal.answer(before) else journal.withdraw(spot.id) } }
        }
    }

    override fun withdraw(answer: Answer) {
        val aside = answer.verdict == Verdict.LATER
        if (aside) shown = answer.spot.ids // It comes back as the next suggestion.
        save {
            journal.withdraw(answer.spot.id)
            notices.value = Notice(if (aside) "${answer.spot.name} is back in Discover" else "Removed ${answer.spot.name}") { save { journal.answer(answer) } }
        }
    }
    override fun narrow(answer: Answer, on: Boolean) { save { journal.answer(answer.copy(narrow = on)) } }
    override fun done(answer: Answer, on: Boolean) { save { journal.answer(answer.copy(done = on)) } }

    // Liked

    val likes: StateFlow<Likes> = combine(journal.changes, current) { _, t -> t }.mapLatest { t ->
        withContext(io) {
            val answers = journal.answers()
            val yes = answers.filter { it.verdict == Verdict.YES }
            val (near, far) = yes.partition { t != null && it.spot.at.to(t.area.at) <= t.reach * 1.5 }
            // Google's hours are not kept, so borrow them again from what was just found.
            val now = found.value.spots
            Likes(near.map { a -> a.copy(spot = now.firstOrNull { s -> s.ids.any { it in a.spot.ids } }?.let { a.spot.copy(hours = it.hours ?: a.spot.hours, googleHours = it.googleHours, rating = it.rating, ratings = it.ratings) } ?: a.spot) }, far, answers.filter { it.verdict == Verdict.LATER && it.trip == t?.id })
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Likes())

    val trips: StateFlow<List<Trip>> = journal.changes.mapLatest { withContext(io) { journal.trips() } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val learned: StateFlow<Learned> = journal.changes.mapLatest {
        withContext(io) { val a = journal.answers(); Learned(a.filter { it.verdict == Verdict.NO }, journal.past(), a.count { it.verdict == Verdict.YES }) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Learned())

    // The plan

    private val planning = MutableStateFlow(false)
    private val stale = MutableStateFlow(false)
    val plan: StateFlow<PlanState> = combine(
        combine(journal.changes, current) { _, t -> t }.mapLatest { t -> withContext(io) { t?.let { journal.plan(it.id) } to t?.let { journal.leftOut(it.id) }.orEmpty() } }, planning, likes, stale,
    ) { (p, out), busy, l, s ->
        // New likes since it was built are worth a mention.
        val used = p?.let { it.days.flatMap { d -> d.stops }.mapNotNull { it.spot?.id } + it.left.map { l -> l.spot.id } }.orEmpty().toSet()
        PlanState(p, busy, p != null && (s || l.here.any { !it.done && it.spot.id !in used && it.spot.id !in out }))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PlanState())

    override fun plan() {
        val t = current.value ?: return
        if (planning.value) return
        planning.value = true
        stale.value = false
        viewModelScope.launch {
            try {
                val now = now(t)
                val days = t.days(now.toLocalDate()).take(MAX_PLAN)
                if (days.isEmpty()) { notices.value = Notice("These dates have passed. Choose new ones to plan."); return@launch }
                val out = withContext(io) { journal.leftOut(t.id) }
                val built = withContext(Dispatchers.Default) {
                    val taste = journal.taste()
                    val wanted = likes.value.here.filter { !it.done }.map { it.spot }.filter { it.id !in out }
                    val answered = journal.answers().filter { it.verdict != Verdict.LATER || it.trip == t.id }.flatMap { it.spot.ids }.toSet()
                    val all = places(t, found.value)
                    val more = Deck.order(all, taste, t, now, answered + out, setOf(Group.SEE, Group.DO), 90).filter { it.spot.kind != Kind.CAMP } + Deck.order(all, taste, t, now, answered + out, setOf(Group.EAT), 200)
                    // Leave a few minutes to get out of the door.
                    val soon = if (days.first() == now.toLocalDate()) mapOf(days.first() to (now.hour * 60 + now.minute + 14) / 15 * 15) else emptyMap()
                    // Close by, it hardly matters where a day begins. For a day trip the drive out does.
                    Planner(settings.value.plan, days, weather.value, t.area.at.takeIf { _ -> t.here || t.reach > EVERYTHING }, soon).plan(wanted, more, taste::fit)
                }
                withContext(io) { journal.putPlan(t.id, built) }
            } finally {
                planning.value = false
            }
        }
    }

    override fun clearPlan() { current.value?.let { t -> save { journal.removePlan(t.id) } } }
    override fun leaveOut(spot: Spot) { current.value?.let { t -> viewModelScope.launch { withContext(io) { journal.leaveOut(t.id, spot.id) }; plan() } } }

    // Settings

    override fun update(change: (Settings) -> Settings) {
        val before = settings.value.plan
        save { journal.update(change); if (settings.value.plan != before) stale.value = true }
    }

    override fun putKeys(keys: Keys) {
        val before = this.keys.value
        keyring.put(keys)
        if (this.keys.value != before) { paidFor = null; current.value?.let { look(it, again = false) } }
    }

    /** How many Google searches this month has used. */
    fun searchesUsed(): Int = keyring.used()

    // Searching for a town

    private val searches = MutableStateFlow(SearchState())
    val search: StateFlow<SearchState> = searches
    private var searching: Job? = null

    override fun find(query: String) {
        searching?.cancel()
        searches.value = SearchState(query, busy = query.trim().length >= 2)
        if (query.trim().length < 2) return
        searching = viewModelScope.launch {
            delay(300)
            searches.value = try {
                val areas = outings.finder.meteo.search(query)
                SearchState(query, areas = areas, message = if (areas.isEmpty()) "No town by that name. Check the spelling, or try a larger one nearby." else null)
            } catch (_: IOException) {
                SearchState(query, message = "Could not search. Check your connection.")
            }
        }
    }

    // History

    private val importing = MutableStateFlow(Import())
    val import: StateFlow<Import> = importing

    fun readHistory(file: Uri) {
        if (importing.value.busy) return
        importing.value = Import(busy = true)
        viewModelScope.launch {
            importing.value = try {
                val been = withContext(io) { outings.contentResolver.openInputStream(file)?.use { readFile(it, name(file)) } ?: throw IOException() }
                val (saved, visits) = been.partition { it.kept != null }
                withContext(io) { if (visits.isNotEmpty()) journal.putBeen(visits, tracked = false); if (saved.isNotEmpty()) journal.putKept(saved) }
                if (been.isEmpty()) Import(message = "The file has no visits in it, apart from home and work.") else identify()
            } catch (e: Timeline.Unreadable) {
                Import(message = e.message)
            } catch (_: IOException) {
                Import(message = "The file could not be opened.")
            }
        }
    }

    /** The name the file was saved under, which for a list is the name of the list. */
    private fun name(file: Uri): String = runCatching {
        outings.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: file.lastPathSegment.orEmpty().substringAfterLast('/')

    /** Reads one file of whichever sort it turns out to be. */
    private fun readPart(input: InputStream, name: String): List<Been> {
        val start = BufferedInputStream(input).apply { mark(PEEK) }
        val head = ByteArray(PEEK)
        var n = 0
        while (n < PEEK) { val more = start.read(head, n, PEEK - n); if (more < 0) break; n += more }
        start.reset()
        val text = head.decodeToString(0, n)
        return when {
            "\"FeatureCollection\"" in text || "\"features\"" in text -> Saved.json(start.reader())
            text.trimStart('\uFEFF', ' ', '\n', '\r', '\t').firstOrNull().let { it == '{' || it == '[' } -> Timeline.read(start.reader())
            name.endsWith(".csv", ignoreCase = true) || "http" in text -> Saved.csv(name.substringAfterLast('/').replace(Regex("""(?:\s*\(\d+\))?\.csv$""", RegexOption.IGNORE_CASE), "").ifBlank { "Saved places" }, start.reader().readText()).ifEmpty { throw Timeline.Unreadable("This list has no Google Maps places in it.") }
            else -> throw Timeline.Unreadable("This is not a file the app can read. Choose Timeline.json, or the zip from Google Takeout.")
        }
    }

    /** Takes a Timeline file, a list or reviews as they are, or a Google Takeout zip with any of them inside. */
    internal fun readFile(input: InputStream, name: String = ""): List<Been> {
        val start = BufferedInputStream(input).apply { mark(4) }
        val zipped = start.read() == 'P'.code && start.read() == 'K'.code
        start.reset()
        if (!zipped) return readPart(start, name)
        val all = mutableListOf<Been>()
        var any = false
        ZipInputStream(start).use { zip ->
            // Raw positions run to hundreds of megabytes and say nothing the monthly files do not.
            generateSequence { zip.nextEntry }.filter { (it.name.endsWith(".json") || it.name.endsWith(".csv")) && !it.name.endsWith("Records.json") }.forEach { entry ->
                try { all += readPart(zip, entry.name); any = true } catch (_: Timeline.Unreadable) { }
            }
        }
        if (!any) throw Timeline.Unreadable("This zip has no Timeline, saved places or reviews in it.")
        // Monthly files each count their own visits, so add them up.
        return all.groupBy { it.key }.values.map { same -> same.first().copy(times = same.sumOf { it.times }, last = same.maxOf { it.last }, away = same.any { it.away }) }
    }

    /** Finds out what visited places are. The most telling come first: trips, then places gone back to, then the latest. */
    private suspend fun identify(): Import {
        val left = withContext(io) { journal.past().filter { !it.checked }.map { it.been } }
            .sortedWith(compareByDescending<Been> { it.kept != null }.thenByDescending { it.away }.thenByDescending { it.times }.thenByDescending { it.last })
        val total = minOf(left.size, MOST_VISITS)
        var done = 0
        var known = 0
        for (batch in left.take(MOST_VISITS).chunked(20)) {
            importing.value = Import(busy = true, done = done, total = total)
            val spots = try {
                outings.finder.identify(batch, keys.value.google, { n -> withContext(io) { keyring.spend(n, Keyring.LOOKUPS) } }, { withContext(io) { keyring.spend(1, Keyring.NAMES) } })
            } catch (_: IOException) {
                return Import(done = done, total = total, message = "Looked up $done of $total places, then lost the connection to OpenStreetMap. The rest will be tried next time you open the app.")
            }
            withContext(io) { journal.identified(batch, spots) }
            done += batch.size
            known += spots.size
        }
        val more = left.size - total
        val read = "Looked up $total ${if (total == 1) "place" else "places"} and recognized $known as somewhere you might go for fun."
        return Import(done = done, total = total, message = if (more > 0) "$read The other $more will be looked up when you next open the app." else read)
    }

    /** Looks up visits noted while the app was closed, or left over from an import. */
    private fun lookUpVisits() = viewModelScope.launch {
        if (withContext(io) { journal.past().any { !it.checked } } && !importing.value.busy) identify()
        importing.value = Import()
    }

    override fun forgetHistory() { save { journal.forgetPast(); notices.value = Notice("Forgot everywhere you have been") } }

    override fun forgetSaved() { save { journal.forgetKept(); notices.value = Notice("Forgot your saved places and reviews") } }

    // Calendars

    private val calendar = MutableStateFlow(Adding())
    val adding: StateFlow<Adding> = calendar

    override fun addCalendar(link: String, area: Area) {
        if (calendar.value.busy) return
        val count = calendar.value.count
        calendar.value = Adding(busy = true, count = count)
        viewModelScope.launch {
            calendar.value = try {
                val (c, on) = outings.finder.calendars.open(link, area, LocalDate.now())
                withContext(io) { journal.update { s -> s.copy(calendars = s.calendars.filter { it.url != c.url } + c) } }
                again()
                Adding(message = "Added ${c.name}. " + when (on) { 0 -> "It lists nothing to go to in the next 60 days."; 1 -> "It lists 1 event in the next 60 days."; else -> "It lists $on events in the next 60 days." }, count = count + 1)
            } catch (e: Said) {
                Adding(message = e.message, count = count)
            } catch (_: IOException) {
                Adding(message = "That link could not be opened. Check it, and your connection.", count = count)
            }
        }
    }

    override fun removeCalendar(calendar: LocalCalendar) {
        this.calendar.update { it.copy(message = null) }
        viewModelScope.launch { withContext(io) { journal.update { s -> s.copy(calendars = s.calendars - calendar) } }; again() }
    }

    /** Asks the calendars afresh for the trip on screen, once whatever is under way has finished. */
    private fun again() {
        val before = looking
        looking = viewModelScope.launch {
            before?.join()
            val trip = current.value ?: return@launch
            found.update { f -> f.copy(spots = f.spots.filterNot { it.sources == setOf(Source.CALENDAR) }, problems = f.problems - Source.CALENDAR) }
            ask(trip, setOf(Source.CALENDAR), found.value, again = false)
        }
    }

    override fun track(on: Boolean) {
        save { journal.update { it.copy(tracking = on) } }
        TrackWorker.sync(outings, on)
    }

    fun mayTrack() = outings.locator.always()

    init {
        viewModelScope.launch {
            val last = withContext(io) { settings.value.trip?.let(journal::trip) } ?: return@launch
            // "Near me" from an earlier day is out of date, so it starts again.
            if (!last.here || last.first == LocalDate.now()) begin(last)
            if (last.here) here()
        }
        readAhead()
        lookUpVisits()
    }

    companion object {
        const val HERE_REACH = 5.0
        const val MAX_PLAN = 14
        const val MOST_VISITS = 300
        /** Kept places are asked for again after three days. */
        const val FRESH = 3 * 86_400L
        /** How long to leave a busy service alone, each time. */
        val ASK_AGAIN = listOf(20_000L, 40_000L, 80_000L)
        const val DOUBLE_TAP = 350_000_000L
        /** Enough of a file to tell what sort it is. */
        private const val PEEK = 8192
    }
}
