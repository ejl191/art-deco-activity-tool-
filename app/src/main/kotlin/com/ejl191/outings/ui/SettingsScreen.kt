package com.ejl191.outings.ui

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
import com.ejl191.outings.*
import com.ejl191.outings.core.*

@Composable
fun SettingsScreen(s: Screen, actions: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val m = s.settings.measures
    fun set(next: Measures) = actions.update { it.copy(measures = next) }
    TabTitle("Settings")
    Panel("Your Taste") {
        LinkRow("Tastes", "What you enjoy, and what has been ruled out") { actions.open(Page.Tastes) }
        LinkRow("Places you have been", if (s.settings.tracking) "Google Maps history. Learning from where you go is on" else "Google Maps history, and learning from where you go") { actions.open(Page.History) }
    }
    Panel("Extra Sources") {
        LinkRow("Google and Ticketmaster", listOf(if (s.keys.google != null) "Google key added" else "Ratings and better hours", if (s.keys.ticketmaster != null) "Ticketmaster key added" else "concerts, games and shows").joinToString(", ")) { actions.open(Page.KeyPage) }
    }
    Panel("Units") {
        Help("Distance")
        Chips(listOf(true, false), m.miles, { if (it) "Miles" else "Kilometers" }) { set(m.copy(miles = it)) }
        Help("Temperature", Modifier.padding(top = 10.dp))
        Chips(listOf(true, false), m.fahrenheit, { if (it) "Fahrenheit" else "Celsius" }) { set(m.copy(fahrenheit = it)) }
        Help("Clock", Modifier.padding(top = 10.dp))
        Chips(listOf(false, true), m.twentyFour, { if (it) "24-hour" else "12-hour" }) { set(m.copy(twentyFour = it)) }
    }
    Panel("Colors") {
        Chips(Look.entries, s.settings.look, { it.label }) { look -> actions.update { it.copy(look = look) } }
        if (s.settings.look == Look.CLOCK) Help("Ivory by day, copper early and late, midnight at night.")
    }
    Panel("Your Data") {
        Text("Your answers, history, trips and plans stay on this phone, apart from the backup Android makes to your Google account if you have that turned on. Keys are left out of that backup.", style = MaterialTheme.typography.bodyMedium)
        Text("To find places, the app sends the position you are looking around to the sources below. To recognize places in your history, it sends their positions to OpenStreetMap, or to Google if you add a key, but skips your home and work.", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    }
    Panel("Sources") {
        Text("Places and hours: OpenStreetMap contributors, under the Open Database License. Volunteers keep these, so check hours before a long journey.", style = MaterialTheme.typography.bodyMedium)
        Text("Descriptions and photos: Wikipedia and Wikivoyage, under Creative Commons Attribution-ShareAlike.", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
        Text("Atlas Obscura has no feed for apps. The app learns which places it covers from Wikidata, which knows about 12,000 of them, and opens its page for the story.", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
        Text("Towns and weather: Open-Meteo.com.", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Stated likes, and everything ruled out so far. */
@Composable
fun TastesScreen(s: Screen, actions: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    PageTitle("Your Taste", null, actions::back)
    val places = Kind.entries.filter { it.group != Group.EVENTS } + if (s.keys.ticketmaster != null) Kind.entries.filter { it.group == Group.EVENTS } else emptyList()
    Panel("What You Enjoy") {
        Help("These come up more. Pick as many as you like.", Modifier.padding(bottom = 6.dp))
        Toggles(places, s.settings.loves, { it.plural.replaceFirstChar(Char::uppercase) }) { next -> actions.update { it.copy(loves = next, never = it.never - next) } }
    }
    Panel("Never Suggest") {
        Help("These are left out entirely.", Modifier.padding(bottom = 6.dp))
        Toggles(places, s.settings.never, { it.plural.replaceFirstChar(Char::uppercase) }) { next -> actions.update { it.copy(never = next, loves = it.loves - next) } }
    }
    LinkPanel(s, actions)
    if (s.learned.ruledOut.isNotEmpty()) Panel("Ruled Out by Your Answers") {
        Help("A no also hides places like it, unless you have liked something just as similar.", Modifier.padding(bottom = 6.dp))
        s.learned.ruledOut.forEach { a ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(a.spot.name, style = MaterialTheme.typography.bodyLarge)
                Help(if (a.narrow) "Hides only this one" else "Also hides ${Taste.describe(Opinion.of(a.spot, Verdict.NO))}")
                Row {
                    TextButton({ actions.narrow(a, !a.narrow) }, Modifier.semantics { contentDescription = if (a.narrow) "Hide places like ${a.spot.name}" else "Hide only ${a.spot.name}" }) { Text(if (a.narrow) "Hide similar too" else "Hide only this") }
                    TextButton({ actions.withdraw(a) }, Modifier.semantics { contentDescription = "Allow ${a.spot.name} again" }) { Text("Allow again") }
                }
            }
        }
    }
}

@Composable
private fun LinkPanel(s: Screen, actions: Actions) = Panel("Places You Have Been") {
    val known = s.learned.visits.count { it.spot != null }
    LinkRow(if (known == 0) "Use my Google Maps history" else "Learning from $known places", "Where you have been says a lot about what you enjoy") { actions.open(Page.History) }
}

@Composable
fun HistoryScreen(s: Screen, actions: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    PageTitle("Places You Have Been", null, actions::back)
    Panel("Google Maps History") {
        Text("Google does not let apps read your Timeline, but your phone can export it as a file.", style = MaterialTheme.typography.bodyMedium)
        listOf("Open your phone's Settings, then Location, Location services, Timeline.", "Tap Export Timeline data and save the file.", "Come back here and choose that file.").forEachIndexed { i, step ->
            Row(Modifier.padding(top = 8.dp)) { Text("${i + 1}", Modifier.width(24.dp), style = MaterialTheme.typography.titleMedium, color = Deco.Accent); Text(step, style = MaterialTheme.typography.bodyMedium) }
        }
        Help("The file is read on your phone. Home and work are skipped. The positions of the other places are sent to OpenStreetMap, or to Google if you added a key, to learn what each one is. A long history is looked up ${OutingsViewModel.MOST_VISITS} places at a time.", Modifier.padding(top = 10.dp))
        val i = s.import
        MainButton(if (i.busy) "Reading" else "Choose the file", enabled = !i.busy, modifier = Modifier.padding(top = 10.dp), onClick = actions::chooseHistory)
        if (i.busy) {
            if (i.total > 0) LinearProgressIndicator({ i.done.toFloat() / i.total }, Modifier.fillMaxWidth().padding(top = 10.dp)) else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
            Help(if (i.total > 0) "Recognized ${i.done} of ${i.total} places" else "Reading the file", Modifier.padding(top = 6.dp))
        }
        i.message?.let { Text(it, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Deco.Accent) }
    }
    Panel("Learn From Where I Go") {
        SwitchRow("Notice where I spend time", s.settings.tracking, onChange = actions::track)
        Text("Checks your position about every 15 minutes, even while the app is closed, and remembers places you stay for 20 minutes or more. Wherever you spend the night is skipped.", style = MaterialTheme.typography.bodyMedium)
        Help("Off unless you turn it on. Android asks for location, then again for \"Allow all the time\". Positions stay on the phone for two days at most.", Modifier.padding(top = 8.dp))
        if (s.trackingBlocked) {
            Text("Android is not allowing this. Location for this app must be set to \"Allow all the time\".", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Deco.Warning)
            TextButton({ actions.track(true) }) { Text("Fix this") }
        }
    }
    val known = s.learned.visits.filter { it.spot != null }.sortedWith(compareByDescending<Past> { it.been.times }.thenByDescending { it.been.last })
    if (s.learned.visits.isNotEmpty()) Panel("What It Knows") {
        if (known.isEmpty()) Text("Nothing recognized yet.", style = MaterialTheme.typography.bodyMedium)
        known.take(25).forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(p.spot!!.name, style = MaterialTheme.typography.bodyLarge); Help(p.spot.kind.label + if (p.been.away) ", on a trip" else "") }
                Text(if (p.been.times == 1) "Once" else "${p.been.times} times", style = MaterialTheme.typography.bodyMedium, color = Deco.Muted)
            }
        }
        if (known.size > 25) Help("And ${known.size - 25} more", Modifier.padding(top = 6.dp))
        TextButton(actions::forgetHistory) { Text("Forget all of this") }
    }
}

const val GUIDE = "https://github.com/ejl191/art-deco-activity-tool-/blob/HEAD/docs/KEYS.md"

@Composable
fun KeysScreen(s: Screen, actions: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    PageTitle("Extra Sources", "Both are optional", actions::back)
    Panel("Google Places") {
        Text("Adds ratings, prices and hours that are nearly always listed. You need a Google Cloud account with a payment card on file.", style = MaterialTheme.typography.bodyMedium)
        Text("Google includes 1,000 of these searches a month. Each look at an area uses 6, and the app stops at ${Keyring.SEARCH_LIMIT} a month so that it stays inside that.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        KeyField("Google key", s.keys.google) { actions.putKeys(s.keys.copy(google = it)) }
        if (s.keys.google != null) Help("${s.searchesUsed} of ${Keyring.SEARCH_LIMIT} searches used this month", Modifier.padding(top = 6.dp))
        s.identity?.let { id ->
            Help("To lock the key to this app, Google asks for these:", Modifier.padding(top = 12.dp))
            CopyRow("Package name", id.packageName, actions)
            CopyRow("SHA-1 fingerprint", id.certificate.chunked(2).joinToString(":"), actions)
        }
        TextButton({ actions.browse("$GUIDE#google-places") }) { Text("Step-by-step guide") }
    }
    Panel("Ticketmaster") {
        Text("Adds concerts, sports, theater and other ticketed events within your dates. The key is free and needs no card.", style = MaterialTheme.typography.bodyMedium)
        KeyField("Ticketmaster key", s.keys.ticketmaster) { actions.putKeys(s.keys.copy(ticketmaster = it)) }
        TextButton({ actions.browse("$GUIDE#ticketmaster") }) { Text("Step-by-step guide") }
    }
    s.discover.problems.filterKeys { it == Source.GOOGLE || it == Source.TICKETMASTER }.forEach { (k, v) -> Text("${k.label} $v.", style = MaterialTheme.typography.bodyMedium, color = Deco.Warning) }
    Help("Keys stay on this phone and are left out of Android's backup.")
}

@Composable
private fun KeyField(label: String, saved: String?, onSave: (String?) -> Unit) {
    var text by rememberSaveable(saved) { mutableStateOf("") }
    if (saved == null) Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it }, Modifier.weight(1f), label = { Text(label) }, singleLine = true, shape = MaterialTheme.shapes.extraSmall)
        TextButton({ onSave(text) }, enabled = text.trim().length > 10) { Text("Save") }
    } else Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        // Enough to tell keys apart without showing one.
        Column(Modifier.weight(1f)) { Help(label); Text("Ends in ${saved.takeLast(4)}", style = MaterialTheme.typography.bodyLarge) }
        TextButton({ onSave(null) }, Modifier.semantics { contentDescription = "Remove $label" }) { Text("Remove") }
    }
}

@Composable
private fun CopyRow(label: String, value: String, actions: Actions) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(vertical = 4.dp)) { Help(label); Text(value, style = MaterialTheme.typography.bodySmall) }
    TextButton({ actions.copy(label, value) }, Modifier.semantics { contentDescription = "Copy $label" }) { Text("Copy") }
}
