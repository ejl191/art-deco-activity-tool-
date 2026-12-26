package com.ejl191.outings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ejl191.outings.Actions
import com.ejl191.outings.core.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Day = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaceScreen(spot: Spot, s: Screen, actions: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val trip = s.discover.trip
    val m = s.settings.measures
    val answer = remember(s.likes, s.learned) { (s.likes.here + s.likes.elsewhere).firstOrNull { a -> a.spot.ids.any { it in spot.ids } } }
    PageTitle(spot.name, spot.kind.label + (Details.main(spot.details)?.takeIf { it !in setOf("offbeat", "free") }?.let { ", ${Details.word(it)}" } ?: ""), actions::back)
    if (spot.photo != null) {
        Picture(spot, Modifier.fillMaxWidth().height(230.dp))
        Help("Photo from the Wikipedia article, where its author is credited.")
    }
    spot.about?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    Panel("When") {
        if (spot.showing != null) Text(if (trip != null) spot.timing(trip, s) else spot.showing!!.date, style = MaterialTheme.typography.bodyLarge)
        else {
            val days = trip?.days(s.now.toLocalDate())?.take(7).orEmpty().ifEmpty { listOf(s.now.toLocalDate()) }
            if (Hours.parse(spot.hours) == null) Text(spot.hours?.let { "Listed as: $it" } ?: "Nobody has listed hours. Check before you go.", style = MaterialTheme.typography.bodyMedium)
            else days.forEach { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(d.format(Day), Modifier.width(120.dp), color = Deco.Muted, style = MaterialTheme.typography.bodyMedium)
                    Text(m.opening(spot, d, null), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (spot.hours != null) Help(if (spot.googleHours) "Hours from Google Maps. Holidays may differ." else "Hours kept by volunteers. Holidays may differ.", Modifier.padding(top = 8.dp))
        }
    }
    Panel("Details") {
        Facts(
            "Distance" to trip?.let { m.distance(it.area.at.to(spot.at)) }, "Typical visit" to Planner.length(spot.kind.minutes),
            "Rating" to spot.rating?.let { "$it on Google Maps" }, "Price" to (spot.price?.let { "$".repeat(it) } ?: spot.showing?.price), "Address" to spot.address, "Venue" to spot.showing?.venue,
        )
        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ actions.map(spot) }) { Text("Map") }
            spot.website?.let { w -> TextButton({ actions.browse(w) }) { Text(if (spot.showing != null) "Tickets" else "Website") } }
            spot.atlasUrl?.let { w -> TextButton({ actions.browse(w) }) { Text("Atlas Obscura") } }
            spot.articleUrl?.let { w -> TextButton({ actions.browse(w) }) { Text("Wikipedia") } }
        }
        Help("Found in ${spot.sources.joinToString { it.label }}", Modifier.padding(top = 4.dp))
    }
    if (answer != null) Panel("On Your List") {
        SwitchRow("I have been here", answer.done) { actions.done(answer, it) }
        Help("Places you have been are left out of plans, and still count toward your taste.")
        TextButton({ actions.withdraw(answer); actions.back() }) { Text("Take off the list") }
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton({ actions.answer(spot, Verdict.NO); actions.back() }, Modifier.weight(1f).heightIn(min = 52.dp), shape = MaterialTheme.shapes.extraSmall) { Text("No", textAlign = TextAlign.Center) }
        Button({ actions.answer(spot, Verdict.YES); actions.back() }, Modifier.weight(1f).heightIn(min = 52.dp), shape = MaterialTheme.shapes.extraSmall) { Text("Yes", textAlign = TextAlign.Center) }
    }
}
