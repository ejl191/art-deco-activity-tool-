package com.ejl191.outings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ejl191.outings.Actions
import com.ejl191.outings.Answer
import com.ejl191.outings.core.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Day = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

@Composable
fun PlaceScreen(spot: Spot, s: Screen, actions: Actions) = Column(Modifier.fillMaxSize()) {
    val answer = remember(s.likes, s.learned) { (s.likes.here + s.likes.elsewhere).firstOrNull { a -> a.spot.ids.any { it in spot.ids } } }
    About(spot, answer, s, actions, Modifier.weight(1f))
    // The same three answers as on the card, always in view while reading.
    if (answer == null) Answers { actions.answer(spot, it); actions.back() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(spot: Spot, answer: Answer?, s: Screen, actions: Actions, modifier: Modifier) = Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val trip = s.discover.trip
    val m = s.settings.measures
    PageTitle(spot.name, spot.kind.label + (Details.main(spot.details)?.takeIf { it !in setOf("offbeat", "free") }?.let { ", ${Details.word(it)}" } ?: ""), actions::back)
    if (spot.photo != null) {
        Picture(spot, Modifier.fillMaxWidth().height(230.dp))
        Help(when { "nps.gov" in spot.photo!! -> "Photo from the National Park Service."; "recreation.gov" in spot.photo!! -> "Photo from Recreation.gov."; else -> "Photo from the Wikipedia article, where its author is credited." })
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
            if (spot.hours != null) Help(if (spot.googleHours) "Hours from Google Maps. Holidays may differ." else if (Source.PARKS in spot.sources && Source.OSM !in spot.sources) "Hours from the National Park Service." else "Hours kept by volunteers. Holidays may differ.", Modifier.padding(top = 8.dp))
        }
    }
    Panel("Details") {
        Facts(
            "Distance" to trip?.takeIf { !spot.rough }?.let { m.distance(it.area.at.to(spot.at)) }, "Typical visit" to Planner.length(spot.kind.minutes),
            "Rating" to spot.rating?.let { "$it on Google Maps" }, "Price" to (spot.price?.let { "$".repeat(it) } ?: spot.showing?.price), "Address" to spot.address, "Venue" to spot.showing?.venue,
        )
        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ actions.map(spot) }) { Text("Map") }
            spot.website?.let { w -> TextButton({ actions.browse(w) }) { Text(if (Source.TICKETMASTER in spot.sources) "Tickets" else "Website") } }
            spot.atlasUrl?.let { w -> TextButton({ actions.browse(w) }) { Text("Atlas Obscura") } }
            spot.articleUrl?.let { w -> TextButton({ actions.browse(w) }) { Text("Wikipedia") } }
        }
        if (spot.rough) Help("The exact spot is not listed, so plans use the middle of the area.", Modifier.padding(top = 4.dp))
        Help("Found in ${spot.sources.joinToString { it.label }}", Modifier.padding(top = 4.dp))
    }
    if (answer != null) Panel("On Your List") {
        SwitchRow("I have been here", answer.done) { actions.done(answer, it) }
        Help("Places you have been are left out of plans, and still count toward your taste.")
        TextButton({ actions.withdraw(answer); actions.back() }) { Text("Take off the list") }
    }
}
