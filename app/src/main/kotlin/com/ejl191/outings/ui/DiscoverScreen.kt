package com.ejl191.outings.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ejl191.outings.*
import com.ejl191.outings.core.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val WeekdayDate: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)

/** "Today" or the dates of the trip. */
internal fun Trip.whenText(today: LocalDate) = if (here || first == last && first == today) "Today" else Measures.dates(first, last)

@Composable
fun DiscoverScreen(s: Screen, actions: Actions) {
    val d = s.discover
    val trip = d.trip
    if (trip == null) {
        if (d.locating) Waiting("Finding where you are")
        else Blank("Where to?", d.message ?: "Get ideas for things to see and do where you are now, or somewhere you are going.") {
            Button(actions::here, shape = MaterialTheme.shapes.extraSmall) { Text("Near me, today") }
            TextButton({ actions.open(Page.Where) }) { Text("Plan a trip") }
        }
        return
    }
    val today = s.now.toLocalDate()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(trip.area.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = Deco.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${trip.whenText(today)}, within ${reachLabel(trip.reach, s.settings.measures)}", style = MaterialTheme.typography.bodyMedium, color = Deco.Muted)
            }
            TextButton({ actions.open(Page.Where) }) { Text("Change") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val all = d.groups.size == Group.entries.size
            FilterChip(all, { actions.show(Group.entries.toSet()) }, { Text("All") })
            Group.entries.filter { it != Group.EVENTS || s.hasEvents }.forEach { g -> FilterChip(!all && g in d.groups, { actions.show(setOf(g)) }, { Text(g.label) }) }
        }
        val card = d.cards.firstOrNull()
        val waiting = d.waiting.isNotEmpty() || d.locating
        if (card == null) {
            Box(Modifier.weight(1f)) { if (waiting) Waiting("Looking around ${trip.area.name}") else NothingLeft(d, trip, today, actions) }
            return
        }
        Column(Modifier.weight(1f).verticalScroll(key(card.spot.id) { rememberScrollState() }).padding(horizontal = 16.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (trip.last < today) Text("These dates have passed.", Modifier.padding(bottom = 8.dp), color = Deco.Warning, style = MaterialTheme.typography.bodyMedium)
            SpotCard(card, s, trip) { actions.open(Page.Place(card.spot)) }
            if (!d.informed && !s.settings.tasteOffered) TasteOffer(actions)
            Status(d, actions)
        }
        Answers { actions.answer(card.spot, it) }
    }
}

@Composable
private fun Waiting(text: String) = Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
    CircularProgressIndicator()
    Text(text, Modifier.padding(top = 16.dp), color = Deco.Muted, textAlign = TextAlign.Center)
}

@Composable
private fun NothingLeft(d: Discover, trip: Trip, today: LocalDate, actions: Actions) = Blank(
    if (d.total == 0) "Nothing found" else "That is everything",
    d.message ?: when {
        d.problems.isNotEmpty() -> d.problems.entries.joinToString(" ") { (k, v) -> "${k.label} $v." } + " Try again in a minute."
        d.total == 0 -> "No places are listed here. Try looking further out."
        d.groups.size < Group.entries.size -> "You have been through everything of this sort. Try another, or look further out."
        else -> "You have been through what is worth suggesting within reach. Look further out, or build a plan from what you liked."
    },
) {
    val retry = d.problems.isNotEmpty() || d.total == 0
    if (retry) Button(actions::refresh, shape = MaterialTheme.shapes.extraSmall) { Text("Try again") }
    val further: (() -> Unit)? = REACHES.firstOrNull { it > trip.reach }?.let { km -> { actions.go(trip.copy(reach = km)) } }
    if (further != null) { if (retry) TextButton(further) { Text("Look further out") } else Button(further, shape = MaterialTheme.shapes.extraSmall) { Text("Look further out") } }
    TextButton({ actions.open(Page.Where) }) { Text(if (trip.last < today) "Choose new dates" else "Go somewhere else") }
}

/** One suggestion in a stepped frame. */
@Composable
fun SpotCard(card: Card, s: Screen, trip: Trip, onOpen: () -> Unit) {
    val spot = card.spot
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val path = Glyphs.steppedFrame(android.graphics.RectF(1f, 1f, size.width - 1f, size.height - 1f), 7.dp.toPx()).asComposePath()
            drawPath(path, Deco.Panel)
            drawPath(path, Deco.Accent, style = Stroke(1.5f.dp.toPx()))
        }.clickable(onClickLabel = "More about ${spot.name}", role = Role.Button, onClick = onOpen).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Picture(spot, Modifier.fillMaxWidth().height(if (spot.photo != null) (LocalConfiguration.current.screenHeightDp * 0.23f).coerceIn(110f, 260f).dp else 130.dp))
        Text(spot.name, Modifier.padding(top = 14.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = Deco.Accent, textAlign = TextAlign.Center)
        Ornament(Modifier.padding(vertical = 8.dp))
        Text(spot.caption(card.distance, s.settings.measures, trip.here), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        Text(spot.timing(trip, s), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = Deco.Muted, textAlign = TextAlign.Center)
        spot.ratingText()?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = Deco.Muted, textAlign = TextAlign.Center) }
        spot.about?.let { Text(it, Modifier.fillMaxWidth().padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 5, overflow = TextOverflow.Ellipsis) }
        val why = card.reason ?: when {
            spot.atlas != null -> "Featured in Atlas Obscura"
            spot.famous -> "One of the best-known places here"
            else -> null
        }
        why?.let { Text(it, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge, color = Deco.Accent, textAlign = TextAlign.Center) }
    }
}

/** A photo in a thin frame, or an emblem over a sunburst. */
@Composable
fun Picture(spot: Spot, modifier: Modifier = Modifier) {
    val load = LocalPhotos.current
    var photo by remember(spot.photo) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(spot.photo) { spot.photo?.let { photo = load(it) } }
    val shot = photo
    if (shot != null) Image(shot.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
    else Canvas(modifier.clipToBounds()) {
        drawIntoCanvas {
            val h = size.height * 0.78f
            val base = size.height * 0.96f
            Glyphs.sunburst(it.nativeCanvas, center.x, base, h * 0.55f, size.width * 0.6f, 32, Glyphs.stroke(Deco.Accent.toArgb(), 1.dp.toPx()).apply { alpha = 55 })
            Glyphs.emblem(it.nativeCanvas, spot.kind.group, center.x, base, h, Glyphs.stroke(Deco.Accent.toArgb(), 1.6f.dp.toPx()), Glyphs.fill(Deco.Accent.toArgb()))
        }
    }
}

/** "Museum, 0.8 mi away" */
internal fun Spot.caption(km: Double, m: Measures, here: Boolean): String {
    val what = showing?.venue?.let { "${kind.label} at $it" } ?: kind.label
    // Only the town is known, so a distance would be a guess.
    if (rough) return what
    return "$what, ${m.distance(km)} " + if (here) "away" else "from the center"
}

/** Opening hours today, or how many of the trip's days it is open. */
internal fun Spot.timing(trip: Trip, s: Screen): String {
    val today = s.now.toLocalDate()
    showing?.let { w ->
        val day = w.day?.let { if (it == today) "Today" else it.format(WeekdayDate) } ?: w.date
        val m = s.settings.measures
        val time = w.minute?.let { t -> w.finish?.takeIf { w.dropIn }?.let { " from ${m.clock(t)} to ${m.clock(it)}" } ?: " at ${m.clock(t)}" } ?: if (w.allDay) ", all day" else ", time to be announced"
        val more = w.again.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
        val again = when (more.size) { 0 -> null; 1 -> "Also on ${Measures.dates(more[0], more[0])}"; else -> "Also on ${more.size} more days, until ${Measures.dates(more.last(), more.last())}" }
        return listOfNotNull(day + time, again, w.price).joinToString(". ")
    }
    val days = trip.days(today)
    if (days.size <= 1) return s.settings.measures.opening(this, days.firstOrNull() ?: today, s.now)
    val shut = days.filter { Opening.of(this, it) == Opening.Closed }
    return when {
        Opening.of(this, days.first()) == Opening.Unknown -> "Hours not listed"
        shut.isEmpty() -> "Open every day of your trip"
        days.size - shut.size == 1 -> "Open only on ${(days - shut.toSet()).single().format(WeekdayDate)}"
        shut.size == 1 -> "Closed ${shut.single().format(WeekdayDate)}"
        else -> "Open ${days.size - shut.size} of your ${days.size} days"
    }
}

/** Google asks to be named beside its ratings. */
internal fun Spot.ratingText(): String? = rating?.let { r -> "Rated $r" + (ratings?.let { " by ${"%,d".format(Locale.US, it)}" } ?: "") + " on Google Maps" + (price?.let { ", ${"$".repeat(it)}" } ?: "") }

@Composable
private fun Status(d: Discover, actions: Actions) {
    if (d.waiting.isNotEmpty()) Help("Still asking ${d.waiting.joinToString { it.label }}", Modifier.padding(top = 12.dp))
    if (d.problems.isEmpty()) return
    val said = d.problems.entries.joinToString(" ") { (k, v) -> "${k.label} $v." }
    // Nothing needs doing while the app keeps trying by itself.
    if (d.trying) return Help("$said Trying again shortly.", Modifier.padding(top = 12.dp))
    Text(said, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = Deco.Warning, textAlign = TextAlign.Center)
    if (d.waiting.isEmpty()) TextButton(actions::retry) { Text("Try again") }
}

@Composable
private fun TasteOffer(actions: Actions) = Panel("Make It Yours", Modifier.padding(top = 16.dp)) {
    Text("Pick what you enjoy, or open your Google Maps history, and suggestions will start closer to your taste. Your answers teach it from there.", style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ actions.update { it.copy(tasteOffered = true) } }) { Text("No thanks") }
        TextButton({ actions.update { it.copy(tasteOffered = true) }; actions.open(Page.Tastes) }) { Text("Set my tastes") }
    }
}

/** The three answers. They stay in the same place, so they can be pressed one after another. */
@Composable
internal fun Answers(onAnswer: (Verdict) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    AnswerButton("No", Verdict.NO, Modifier.weight(1f), onAnswer)
    AnswerButton("Not now", Verdict.LATER, Modifier.weight(1f), onAnswer)
    AnswerButton("Yes", Verdict.YES, Modifier.weight(1f), onAnswer)
}

@Composable
private fun AnswerButton(label: String, verdict: Verdict, modifier: Modifier, onAnswer: (Verdict) -> Unit) {
    val yes = verdict == Verdict.YES
    val ink = if (yes) Deco.Ground else Deco.Accent
    Column(
        modifier.height(76.dp).drawBehind {
            val path = Glyphs.steppedFrame(android.graphics.RectF(1f, 1f, size.width - 1f, size.height - 1f), 4.dp.toPx()).asComposePath()
            drawPath(path, if (yes) Deco.Accent else Deco.Panel)
            drawPath(path, Deco.Accent, style = Stroke(1.dp.toPx()))
        }.clickable(role = Role.Button) { onAnswer(verdict) },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(26.dp)) {
            val path = (if (verdict == Verdict.LATER) Glyphs.hourglass(center.x, center.y, size.minDimension / 2) else Glyphs.thumb(center.x, center.y, size.minDimension / 2, yes)).asComposePath()
            if (yes) drawPath(path, ink) else drawPath(path, ink, style = Stroke(1.6f.dp.toPx()))
        }
        Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
    }
}
