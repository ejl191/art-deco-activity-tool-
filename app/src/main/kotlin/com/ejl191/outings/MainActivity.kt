package com.ejl191.outings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.ejl191.outings.core.Spot
import com.ejl191.outings.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalTime

class MainActivity : ComponentActivity() {
    private val model: OutingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as OutingsApp
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            var time by remember { mutableStateOf(LocalTime.now()) }
            var mayTrack by remember { mutableStateOf(model.mayTrack()) }
            LifecycleResumeEffect(Unit) {
                mayTrack = model.mayTrack()
                // Someone may have walked a long way since the app was last on screen.
                if (model.trip.value?.here == true) model.here()
                val ticking = lifecycleScope.launch {
                    while (true) {
                        time = LocalTime.now()
                        model.clock.value = System.currentTimeMillis()
                        delay(60_000)
                    }
                }
                onPauseOrDispose { ticking.cancel() }
            }
            val palette = settings.look.palette(time)
            LaunchedEffect(palette) { window.matchBars(palette) }

            val askHere = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.here() }
            fun finishTracking() {
                mayTrack = model.mayTrack()
                if (mayTrack) model.track(true) else model.notice("To learn from where you go, set location for this app to \"Allow all the time\".")
            }
            val askAlways = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { finishTracking() }
            fun always() { if (Build.VERSION.SDK_INT >= 29 && app.locator.exact() && !model.mayTrack()) askAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else finishTracking() }
            // Android refuses to show both questions at once.
            val askExact = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { always() }
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::readHistory) }

            val actions = remember {
                object : Actions by model {
                    override fun here() { if (app.locator.allowed()) model.here() else askHere.launch(LOCATION) }
                    override fun track(on: Boolean) = when { !on -> model.track(false); app.locator.exact() -> always(); else -> askExact.launch(LOCATION) }
                    override fun chooseHistory() {
                        // Some file apps do not know a JSON file when they see one, so allow anything.
                        runCatching { pick.launch(arrayOf("application/json", "application/zip", "application/octet-stream", "text/csv", "text/*", "*/*")) }.onFailure { model.notice("No app on this phone can choose files.") }
                    }
                    override fun browse(url: String) = start(Intent(Intent.ACTION_VIEW, url.toUri()), "No web browser found.")
                    override fun map(spot: Spot) = start(Intent(Intent.ACTION_VIEW, ("geo:${spot.at.latitude},${spot.at.longitude}?q=" + if (spot.rough) Uri.encode(listOfNotNull(spot.showing?.venue, spot.address).joinToString(", ").ifEmpty { spot.name }) else "${spot.at.latitude},${spot.at.longitude}(${Uri.encode(spot.name)})").toUri()), "No maps app found.")
                    override fun share(text: String) = start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null), "Nothing on this phone can share text.")
                    override fun copy(label: String, text: String) {
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
                        if (Build.VERSION.SDK_INT < 33) model.notice("Copied") // Later versions say so themselves.
                    }
                }
            }
            DecoTheme(palette) {
                val discover by model.discover.collectAsStateWithLifecycle()
                val keys by model.keys.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalPhotos provides { app.photos.load(it) }) {
                    HomeScreen(
                        Screen(
                            settings = settings, now = remember(discover.trip, time) { model.now(discover.trip) }, pages = model.pages.collectAsStateWithLifecycle().value, discover = discover,
                            likes = model.likes.collectAsStateWithLifecycle().value, plan = model.plan.collectAsStateWithLifecycle().value, trips = model.trips.collectAsStateWithLifecycle().value,
                            search = model.search.collectAsStateWithLifecycle().value, learned = model.learned.collectAsStateWithLifecycle().value, import = model.import.collectAsStateWithLifecycle().value, adding = model.adding.collectAsStateWithLifecycle().value,
                            keys = keys, searchesUsed = remember(keys, discover.waiting) { model.searchesUsed() }, identity = remember { Keyring.identity(this) },
                            trackingBlocked = settings.tracking && !mayTrack, notice = model.notice.collectAsStateWithLifecycle().value,
                        ),
                        model::noticeShown, actions,
                    )
                }
            }
        }
    }

    private fun start(intent: Intent, problem: String) { runCatching { startActivity(intent) }.onFailure { model.notice(problem) } }

    private companion object {
        val LOCATION = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
}
