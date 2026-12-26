package com.ejl191.outings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import com.ejl191.outings.core.AppIdentity
import com.ejl191.outings.core.Keys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.MessageDigest
import java.time.YearMonth
import java.time.ZoneId

/** The person's own keys, and how many Google searches they have used. Left out of Android's backup. */
class Keyring(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("keys", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(Keys(store.getString("google", null), store.getString("ticketmaster", null), store.getString("parks", null), store.getString("recreation", null)))
    val keys: StateFlow<Keys> = state

    fun put(keys: Keys) {
        fun tidy(s: String?) = s?.trim()?.ifEmpty { null }
        val tidy = Keys(tidy(keys.google), tidy(keys.ticketmaster), tidy(keys.parks), tidy(keys.recreation))
        store.edit { putString("google", tidy.google); putString("ticketmaster", tidy.ticketmaster); putString("parks", tidy.parks); putString("recreation", tidy.recreation) }
        state.value = tidy
    }

    /** Google counts its free allowance by month, in Pacific time. */
    private fun month(now: YearMonth = YearMonth.now(ZoneId.of("America/Los_Angeles"))) = "$now"
    fun used(what: String = SEARCHES): Int = store.getInt("$what ${month()}", 0)

    /** Counts [n] uses, or refuses when they would pass the limit this app keeps to. */
    @Synchronized
    fun spend(n: Int, what: String = SEARCHES): Boolean {
        val next = used(what) + n
        if (next > if (what == LOOKUPS) LOOKUP_LIMIT else SEARCH_LIMIT) return false
        store.edit { putInt("$what ${month()}", next) }
        return true
    }

    companion object {
        const val SEARCHES = "searches"
        const val LOOKUPS = "lookups"
        /** Finding a saved place by its name. */
        const val NAMES = "names"
        /** Google gives 1,000 of these a month, and at least as many searches by name. The gap leaves room for a miscount. */
        const val SEARCH_LIMIT = 900
        /** Google gives 5,000 of these a month. */
        const val LOOKUP_LIMIT = 4500

        /** The app's package name and signing certificate, for locking a Google key to it. */
        fun identity(context: Context): AppIdentity? = runCatching {
            val pm = context.packageManager
            val signature = if (Build.VERSION.SDK_INT >= 28) {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
            } else {
                @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures!!.first()
            }
            AppIdentity(context.packageName, MessageDigest.getInstance("SHA-1").digest(signature.toByteArray()).joinToString("") { "%02X".format(it) })
        }.getOrNull()
    }
}
