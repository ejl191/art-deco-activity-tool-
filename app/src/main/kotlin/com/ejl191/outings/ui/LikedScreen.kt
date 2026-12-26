package com.ejl191.outings.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ejl191.outings.Actions
import com.ejl191.outings.Answer
import com.ejl191.outings.Likes
import com.ejl191.outings.Page

@Composable
fun LikedScreen(s: Screen, actions: Actions) {
    val trip = s.discover.trip
    if (s.likes == Likes()) {
        Blank("Nothing liked yet", "Places you say yes to on Discover are kept here, ready to plan a day around.")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { TabTitle("Liked") }
        val (done, open) = s.likes.here.partition { it.done }
        if (open.isNotEmpty()) item { Panel("Around ${trip?.area?.name.orEmpty()}") { open.forEach { LikedRow(it, s, actions) } } }
        else if (trip != null) item { Help("Nothing liked around ${trip.area.name} yet.", Modifier.fillMaxWidth()) }
        if (done.isNotEmpty()) item { Panel("Been There") { done.forEach { LikedRow(it, s, actions) } } }
        if (s.likes.elsewhere.isNotEmpty()) item { Panel("Elsewhere") { s.likes.elsewhere.forEach { LikedRow(it, s, actions, near = false) } } }
        if (s.likes.later.isNotEmpty()) item {
            Panel("Not Now") {
                Help("Hidden ${if (trip?.here == true) "for today" else "for this trip"}. Remove one to see it in Discover again.", Modifier.padding(bottom = 6.dp))
                s.likes.later.forEach { LikedRow(it, s, actions, remove = "Remove ${it.spot.name} from Not Now") }
            }
        }
    }
}

@Composable
private fun LikedRow(a: Answer, s: Screen, actions: Actions, near: Boolean = true, remove: String = "Remove ${a.spot.name}") = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    val trip = s.discover.trip
    Column(Modifier.weight(1f).clickable { actions.open(Page.Place(a.spot)) }.padding(vertical = 8.dp)) {
        Text(a.spot.name, style = MaterialTheme.typography.bodyLarge)
        Help(if (near && trip != null) a.spot.caption(trip.area.at.to(a.spot.at), s.settings.measures, trip.here) else a.spot.kind.label)
        if (near && trip != null && !a.done) Help(a.spot.timing(trip, s))
    }
    TextButton({ actions.withdraw(a) }, Modifier.semantics { contentDescription = remove }) { Text("Remove") }
}
