package com.ejl191.outings.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ejl191.outings.Actions
import com.ejl191.outings.Page
import com.ejl191.outings.core.*
import java.time.LocalDate

@Composable
fun PlanScreen(s: Screen, actions: Actions) {
    val trip = s.discover.trip
    if (trip == null) {
        Blank("No trip yet", "Choose where you are going, and a plan can be built around opening hours, distance and meals.") { Button({ actions.open(Page.Where) }, shape = MaterialTheme.shapes.extraSmall) { Text("Choose where") } }
        return
    }
    val today = s.now.toLocalDate()
    val plan = s.plan.plan
    var changing by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { TabTitle("Itinerary", "${trip.area.name}, ${trip.whenText(today)}") }
        val liked = s.likes.here.count { !it.done }
        if (plan == null || changing) {
            item { Choices(s, actions) }
            item {
                Column {
                    MainButton(if (s.plan.busy) "Building" else if (plan == null) "Build my itinerary" else "Rebuild", enabled = !s.plan.busy) { changing = false; actions.plan() }
                    Help(
                        when (liked) { 0 -> "You have not liked anything here yet, so this will use suggestions."; 1 -> "This will use the 1 place you liked here."; else -> "This will use the $liked places you liked here." },
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ changing = true }) { Text("Change") }
                    TextButton({ actions.plan() }, enabled = !s.plan.busy) { Text(if (s.plan.busy) "Building" else "Rebuild") }
                    TextButton({ actions.share(plan.asText(trip, s.settings.measures)) }) { Text("Share") }
                }
            }
            if (s.plan.stale) item { Text("Something has changed since this was built. Rebuild to include it.", Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, color = Deco.Accent, textAlign = TextAlign.Center) }
        }
        if (plan != null) {
            items(plan.days, key = { it.date }) { DayPanel(it, s, plan.travel, actions) }
            if (plan.left.isNotEmpty()) item {
                Panel("Left Out") {
                    plan.left.forEach { l ->
                        Column(Modifier.fillMaxWidth().clickable { actions.open(Page.Place(l.spot)) }.padding(vertical = 6.dp)) { Text(l.spot.name, style = MaterialTheme.typography.bodyLarge); Help(l.reason) }
                    }
                }
            }
            item { Help("Travel times are estimates from the distance. Check hours marked unconfirmed before you go.", Modifier.fillMaxWidth()) }
            item { TextButton(actions::clearPlan) { Text("Clear this itinerary") } }
        }
    }
}

@Composable
private fun Choices(s: Screen, actions: Actions) = Panel("How You Like Your Days") {
    val p = s.settings.plan
    val m = s.settings.measures
    fun set(next: PlanChoices) = actions.update { it.copy(plan = next) }
    Help("Getting around")
    Chips(Travel.entries, p.travel, { it.label }) { set(p.copy(travel = it)) }
    Help("Pace", Modifier.padding(top = 10.dp))
    Chips(Pace.entries, p.pace, { "${it.label}, up to ${it.stops}" }) { set(p.copy(pace = it)) }
    Stepper("Start", m.clock(p.start), "start", Modifier.padding(top = 10.dp), p.start > 6 * 60, p.start < 14 * 60) { set(p.copy(start = p.start + it * 30)) }
    Stepper("Finish", m.clock(p.end), "finish", Modifier, p.end > 15 * 60, p.end < 24 * 60) { set(p.copy(end = p.end + it * 30)) }
    for (meal in Meal.entries) {
        val at = p.meals[meal]
        val usual = when (meal) { Meal.BREAKFAST -> 9 * 60; Meal.LUNCH -> 12 * 60 + 30; Meal.DINNER -> 18 * 60 + 30 }
        SwitchRow(meal.label, at != null) { on -> set(p.copy(meals = if (on) p.meals + (meal to usual) else p.meals - meal)) }
        if (at != null) Stepper("Around", m.clock(at), meal.label.lowercase(), Modifier, at > usual - 120, at < usual + 150) { set(p.copy(meals = p.meals + (meal to at + it * 30))) }
    }
    SwitchRow("Fill free time with suggestions", p.fill) { set(p.copy(fill = it)) }
}

@Composable
private fun Stepper(label: String, value: String, what: String, modifier: Modifier = Modifier, less: Boolean, more: Boolean, onStep: (Int) -> Unit) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Help(label); Text(value, style = MaterialTheme.typography.bodyLarge) }
    TextButton({ onStep(-1) }, Modifier.semantics { contentDescription = "Earlier $what" }, enabled = less) { Text("Earlier") }
    TextButton({ onStep(1) }, Modifier.semantics { contentDescription = "Later $what" }, enabled = more) { Text("Later") }
}

@Composable
private fun DayPanel(d: DayPlan, s: Screen, travel: Travel, actions: Actions) = Panel(LocalDate.parse(d.date).format(WeekdayDate)) {
    val m = s.settings.measures
    d.weather?.let { Text(m.weather(it), Modifier.fillMaxWidth().padding(bottom = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Deco.Muted, textAlign = TextAlign.Center) }
    if (d.stops.isEmpty()) Text("Nothing planned.", style = MaterialTheme.typography.bodyMedium)
    d.stops.forEachIndexed { i, stop ->
        if (stop.travel > 0) Leg(travel, stop, m)
        else if (i > 0) Leg(null, stop, m)
        StopRow(stop, m, actions)
    }
}

/** The line between two stops, with how long it takes to cross. */
@Composable
private fun Leg(travel: Travel?, stop: Stop, m: Measures) = Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.width(20.dp).fillMaxHeight()) { drawLine(Deco.Line, Offset(center.x, 0f), Offset(center.x, size.height), 1.dp.toPx()) }
    if (travel != null) {
        // Short hops are on foot whatever the choice, as in the estimate itself.
        val how = if (stop.travel <= 10 && stop.travel == Travel.WALK.minutes(stop.distance)) "walk" else when (travel) { Travel.WALK -> "walk"; Travel.CYCLE -> "ride"; Travel.TRANSIT -> "by transit"; Travel.DRIVE -> "drive" }
        Help("About ${Planner.length(stop.travel)} $how, ${m.distance(stop.distance)}", Modifier.padding(start = 10.dp))
    }
}

@Composable
private fun StopRow(stop: Stop, m: Measures, actions: Actions) = Row(Modifier.fillMaxWidth()) {
    Canvas(Modifier.width(20.dp).height(24.dp)) { drawIntoCanvas { Glyphs.diamond(it.nativeCanvas, center.x, center.y, 5.dp.toPx(), if (stop.suggested) Glyphs.stroke(Deco.Accent.toArgb(), 1.3f.dp.toPx()) else Glyphs.fill(Deco.Accent.toArgb())) } }
    val spot = stop.spot
    Column(Modifier.weight(1f).padding(start = 10.dp).then(if (spot != null) Modifier.clickable { actions.open(Page.Place(spot)) } else Modifier)) {
        Text("${m.clock(stop.start)} to ${m.clock(stop.end)}", style = MaterialTheme.typography.labelMedium, color = Deco.Accent)
        Text(if (spot == null) stop.meal!!.label else if (stop.meal != null) "${stop.meal!!.label} at ${spot.name}" else spot.name, style = MaterialTheme.typography.bodyLarge)
        val notes = listOfNotNull(
            if (spot == null) "Wherever suits you nearby" else spot.showing?.venue ?: spot.kind.label, if (stop.suggested) "suggested" else null, if (spot != null && !stop.confirmed) "hours unconfirmed" else null,
        )
        Text(notes.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = if (spot != null && !stop.confirmed) Deco.Warning else Deco.Muted)
    }
    if (spot != null) TextButton({ actions.leaveOut(spot) }, Modifier.semantics { contentDescription = "Swap out ${spot.name}" }) { Text("Swap") }
}

/** The itinerary as plain text, for a message or notes. */
internal fun Itinerary.asText(trip: Trip, m: Measures): String = buildString {
    append(trip.area.name).append("\n")
    for (d in days) {
        append("\n").append(LocalDate.parse(d.date).format(WeekdayDate)).append("\n")
        if (d.stops.isEmpty()) append("Nothing planned\n")
        for (s in d.stops) {
            val spot = s.spot
            append(m.clock(s.start)).append("  ").append(if (spot == null) s.meal!!.label else if (s.meal != null) "${s.meal!!.label} at ${spot.name}" else spot.name)
            spot?.address?.let { append(", ").append(it) }
            if (spot != null && !s.confirmed) append(" (check hours)")
            append("\n")
        }
    }
}.trim()
