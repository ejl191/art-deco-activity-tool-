package com.ejl191.outings

import android.app.Application
import androidx.work.Configuration
import com.ejl191.outings.core.Endpoints
import com.ejl191.outings.core.Finder
import com.ejl191.outings.core.Http
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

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
    val finder by lazy { Finder(http, endpoints, Keyring.identity(this)) }
    val photos by lazy { Photos(http) }

    override fun onCreate() {
        super.onCreate()
        TrackWorker.sync(this, journal.settings.value.tracking)
    }
}
