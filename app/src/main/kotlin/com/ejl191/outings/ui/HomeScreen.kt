package com.ejl191.outings.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ejl191.outings.*
import com.ejl191.outings.core.AppIdentity
import com.ejl191.outings.core.Keys
import com.ejl191.outings.core.Trip
import java.time.LocalDateTime

private enum class Tab(val label: String) { DISCOVER("Discover"), LIKED("Liked"), PLAN("Plan"), SETTINGS("Settings") }

/** Everything the screens show. */
data class Screen(
    val settings: Settings,
    /** The time where the trip is. */
    val now: LocalDateTime,
    val pages: List<Page> = emptyList(),
    val discover: Discover = Discover(),
    val likes: Likes = Likes(),
    val plan: PlanState = PlanState(),
    val trips: List<Trip> = emptyList(),
    val search: SearchState = SearchState(),
    val learned: Learned = Learned(),
    val import: Import = Import(),
    val adding: Adding = Adding(),
    val keys: Keys = Keys(),
    val searchesUsed: Int = 0,
    val identity: AppIdentity? = null,
    /** Tracking is on, but Android does not allow it. */
    val trackingBlocked: Boolean = false,
    val notice: Notice? = null,
) {
    /** Whether anything the person has added can list events. */
    val hasEvents: Boolean get() = keys.ticketmaster != null || keys.parks != null || settings.calendars.isNotEmpty()
}

/** Loads a picture. Tests supply their own. */
val LocalPhotos = staticCompositionLocalOf<suspend (String) -> Bitmap?> { { null } }

@Composable
fun HomeScreen(s: Screen, onNoticeShown: (Notice) -> Unit, actions: Actions) {
    var tab by rememberSaveable { mutableStateOf(Tab.DISCOVER) }
    val page = s.pages.lastOrNull()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.notice) {
        val notice = s.notice ?: return@LaunchedEffect
        val answer = snack.showSnackbar(notice.text, if (notice.undo != null) "Undo" else null, duration = if (notice.undo == null) SnackbarDuration.Long else SnackbarDuration.Short)
        onNoticeShown(notice)
        if (answer == SnackbarResult.ActionPerformed) notice.undo?.invoke()
    }
    BackHandler(page == null && tab != Tab.DISCOVER) { tab = Tab.DISCOVER }
    BackHandler(page != null) { actions.back() }
    val kept = rememberSaveableStateHolder()
    val keys = s.pages.mapIndexed { i, p -> "$i $p" }
    var held by remember { mutableStateOf(keys) }
    LaunchedEffect(keys) { // A page that has closed opens fresh next time.
        (held - keys.toSet()).forEach(kept::removeState)
        held = keys
    }

    Scaffold(
        containerColor = Deco.Ground,
        snackbarHost = {
            // The bar goes above the three answers, so it never covers them.
            val lift = if (page == null && tab == Tab.DISCOVER && s.discover.cards.isNotEmpty()) Modifier.padding(bottom = 92.dp) else if (page is Page.Place) Modifier.navigationBarsPadding().padding(bottom = 92.dp) else if (page != null) Modifier.navigationBarsPadding().imePadding() else Modifier
            SnackbarHost(snack, lift) {
                Snackbar(it, shape = MaterialTheme.shapes.extraSmall, containerColor = Deco.Ink, contentColor = Deco.Ground, actionColor = if (Deco.palette.light) Palette.MIDNIGHT.accent else Palette.IVORY.accent)
            }
        },
        bottomBar = {
            if (page == null) TabRow(tab.ordinal, Modifier.navigationBarsPadding(), containerColor = Deco.Ground, contentColor = Deco.Accent) {
                Tab.entries.forEach { t -> Tab(tab == t, { tab = t }, Modifier.height(48.dp)) { Text(t.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelLarge) } }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            if (page != null) kept.SaveableStateProvider(keys.last()) {
                when (page) {
                    Page.Where -> WhereScreen(s, actions)
                    is Page.Place -> PlaceScreen(page.spot, s, actions)
                    Page.Tastes -> TastesScreen(s, actions)
                    Page.History -> HistoryScreen(s, actions)
                    Page.SavedPlaces -> SavedScreen(s, actions)
                    Page.Calendars -> CalendarsScreen(s, actions)
                    Page.KeyPage -> KeysScreen(s, actions)
                }
            } else kept.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.DISCOVER -> DiscoverScreen(s, actions)
                    Tab.LIKED -> LikedScreen(s, actions)
                    Tab.PLAN -> PlanScreen(s, actions)
                    Tab.SETTINGS -> SettingsScreen(s, actions)
                }
            }
        }
    }
}

/** Back button and title at the top of a page. */
@Composable
fun PageTitle(title: String, detail: String?, onBack: () -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    TextButton(onBack, Modifier.align(Alignment.Start)) { Text("Back") }
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = Deco.Accent, textAlign = TextAlign.Center)
    if (!detail.isNullOrEmpty()) Text(detail, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = Deco.Muted, textAlign = TextAlign.Center)
    Ornament(Modifier.padding(top = 10.dp))
}

/** The heading of a tab. */
@Composable
fun TabTitle(title: String, detail: String? = null) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = Deco.Accent, textAlign = TextAlign.Center)
    if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Deco.Muted, textAlign = TextAlign.Center)
}

/** What fills a tab before there is anything in it. */
@Composable
fun Blank(title: String, text: String, buttons: @Composable ColumnScope.() -> Unit = {}) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = Deco.Accent, textAlign = TextAlign.Center)
        Ornament(Modifier.padding(vertical = 12.dp))
        Text(text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        buttons()
    }
}
