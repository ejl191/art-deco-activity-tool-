package com.ejl191.outings

import android.app.Application
import androidx.work.Configuration
import com.ejl191.outings.core.Endpoints
import com.ejl191.outings.core.Finder
import com.ejl191.outings.core.Http
import com.ejl191.outings.core.Shelf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Keeps answers that rarely change where Android may clear them if space runs short. */
private class Files(private val folder: File) : Shelf {
    override suspend fun get(name: String, days: Int): String? = withContext(Dispatchers.IO) {
        val f = folder.resolve(name)
        if (System.currentTimeMillis() - f.lastModified() > days * 86_400_000L) null else runCatching { f.readText() }.getOrNull()
    }
    override suspend fun put(name: String, text: String) { withContext(Dispatchers.IO) { runCatching { folder.mkdirs(); folder.resolve(name).writeText(text) } } }
}

class OutingsApp : Application(), Configuration.Provider {
    override val workManagerConfiguration = Configuration.Builder().build()
    val journal by lazy { Journal(this) }
    val keyring by lazy { Keyring(this) }
    val locator by lazy { Locator(this) }

    /** The map search can take half a minute over a big city, so reads wait longer than usual. */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).callTimeout(50, TimeUnit.SECONDS)
            .cache(Cache(cacheDir.resolve("http"), 60L * 1024 * 1024)).build()
    }
    private val http by lazy { Http(client) }
    internal var endpoints = Endpoints() // Tests point this at a local server.
    val finder by lazy { Finder(http, endpoints, Keyring.identity(this), shelf = Files(cacheDir.resolve("shelf")), locate = locator::place) }
    val photos by lazy { Photos(http) }

    override fun onCreate() {
        super.onCreate()
        TrackWorker.sync(this, journal.settings.value.tracking)
    }
}
