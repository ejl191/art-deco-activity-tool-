package com.ejl191.outings.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ejl191.outings.Actions
import com.ejl191.outings.SearchState
import com.ejl191.outings.core.Area
import com.ejl191.outings.core.EVERYTHING
import com.ejl191.outings.core.Measures
import com.ejl191.outings.core.Trip
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt

/** How far around to look, in kilometers. */
val REACHES = listOf(2.0, 5.0, 10.0, 25.0, 50.0, 81.0, 121.0, 161.0)
private val MILES = listOf(1, 3, 6, 15, 30, 50, 75, 100)

/** Round numbers in both units. The few in between come from trips saved with other choices. */
internal fun reachLabel(km: Double, m: Measures): String {
    val i = REACHES.indexOf(km)
    return if (m.miles) "${if (i >= 0) MILES[i] else (km / 1.609344).roundToInt()} mi" else "${if (km > 50) km.toInt() / 10 * 10 else km.toInt()} km"
}

/** Says what changes once a search is too wide to list everything. */
@Composable
private fun WideNote(km: Double, m: Measures) {
    if (km > EVERYTHING) Help("Beyond ${reachLabel(EVERYTHING, m)}, only better-known places are shown. Places to eat are mostly near the center.", Modifier.padding(top = 6.dp))
}

/** What a search for a town found. */
@Composable
internal fun Towns(search: SearchState, onPick: (Area) -> Unit) {
    if (search.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
    search.message?.let { Help(it, Modifier.padding(top = 8.dp)) }
    search.areas.forEach { a ->
        Column(Modifier.fillMaxWidth().clickable { onPick(a) }.padding(vertical = 10.dp)) {
            Text(a.name, style = MaterialTheme.typography.bodyLarge)
            if (a.region.isNotEmpty()) Help(a.region)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhereScreen(s: Screen, actions: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val today = LocalDate.now()
    val now = s.discover.trip
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val area = chosen?.let { Json.decodeFromString<Area>(it) }
    var from by rememberSaveable { mutableStateOf(now?.takeIf { !it.here && it.last >= today }?.from ?: "$today") }
    var to by rememberSaveable { mutableStateOf(now?.takeIf { !it.here && it.last >= today }?.to ?: "${today.plusDays(2)}") }
    var reach by rememberSaveable { mutableStateOf(now?.takeIf { !it.here }?.reach ?: 10.0) }
    var picking by rememberSaveable { mutableStateOf(false) }

    PageTitle("Where To?", null, actions::back)
    Panel("Near Me") {
        Text("Things to do around you today.", style = MaterialTheme.typography.bodyMedium)
        if (now?.here == true) {
            Help("How far to look", Modifier.padding(top = 10.dp))
            Chips(REACHES, now.reach, { reachLabel(it, s.settings.measures) }) { actions.go(now.copy(reach = it)) }
            WideNote(now.reach, s.settings.measures)
        }
        MainButton("Look near me", modifier = Modifier.padding(top = 10.dp)) { actions.here(); actions.back() }
    }
    Panel("A Trip") {
        if (area == null) {
            OutlinedTextField(s.search.query, actions::find, Modifier.fillMaxWidth(), label = { Text("Town or city") }, singleLine = true, shape = MaterialTheme.shapes.extraSmall)
            Towns(s.search) { chosen = Json.encodeToString(it) }
            if (now != null && !now.here && s.search.query.isEmpty()) TextButton({ chosen = Json.encodeToString(now.area) }) { Text("Keep ${now.area.name} and change the dates") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(area.name, style = MaterialTheme.typography.titleMedium); if (area.region.isNotEmpty()) Help(area.region) }
                TextButton({ chosen = null }) { Text("Change") }
            }
        }
        val dates = Measures.dates(LocalDate.parse(from), LocalDate.parse(to))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Help("Dates"); Text(dates, style = MaterialTheme.typography.bodyLarge) }
            TextButton({ picking = true }, Modifier.semantics { contentDescription = "Choose dates" }) { Text("Choose") }
        }
        Help("How far to look", Modifier.padding(top = 10.dp))
        Chips(REACHES, reach, { reachLabel(it, s.settings.measures) }) { reach = it }
        WideNote(reach, s.settings.measures)
        MainButton("Find things to do", enabled = area != null, modifier = Modifier.padding(top = 10.dp)) { actions.go(area!!, LocalDate.parse(from), LocalDate.parse(to), reach); actions.find("") }
    }
    if (s.trips.isNotEmpty()) Panel("Your Trips") {
        s.trips.forEach { t ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { actions.go(t) }.padding(vertical = 8.dp)) { Text(t.area.name, style = MaterialTheme.typography.bodyLarge); Help(Measures.dates(t.first, t.last) + if (t.last < today) ", past" else "") }
                TextButton({ actions.removeTrip(t) }, Modifier.semantics { contentDescription = "Remove ${t.area.name}" }) { Text("Remove") }
            }
        }
    }
    if (picking) {
        fun millis(d: String) = LocalDate.parse(d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        fun day(ms: Long) = "${Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()}"
        val state = rememberDateRangePickerState(
            millis(from), millis(to), yearRange = today.year..today.year + 2,
            selectableDates = object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= millis("$today") },
        )
        val end = state.selectedEndDateMillis ?: state.selectedStartDateMillis
        val long = end != null && LocalDate.parse(day(end)) > LocalDate.parse(day(state.selectedStartDateMillis!!)).plusDays(Trip.MAX_DAYS - 1L)
        DatePickerDialog(
            { picking = false },
            { TextButton({ from = day(state.selectedStartDateMillis!!); to = day(end!!); picking = false }, enabled = end != null && !long) { Text("Use these dates") } },
            dismissButton = { TextButton({ picking = false }) { Text("Cancel") } }, shape = MaterialTheme.shapes.extraSmall,
        ) {
            DateRangePicker(
                state, Modifier.weight(1f), showModeToggle = false,
                title = { Text(if (long) "At most ${Trip.MAX_DAYS} days" else "First and last day", Modifier.padding(start = 24.dp, top = 16.dp), color = if (long) Deco.Warning else Deco.Muted) },
                headline = { Text(if (end == null) "Choose dates" else Measures.dates(LocalDate.parse(day(state.selectedStartDateMillis!!)), LocalDate.parse(day(end))), Modifier.padding(start = 24.dp, bottom = 12.dp), style = MaterialTheme.typography.titleMedium, color = Deco.Accent) },
                colors = DatePickerDefaults.colors(containerColor = Deco.Panel, dayInSelectionRangeContainerColor = Deco.Line, dayInSelectionRangeContentColor = Deco.Ink),
            )
        }
    }
}
