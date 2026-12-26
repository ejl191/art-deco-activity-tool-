package com.ejl191.outings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.ejl191.outings.core.Area
import com.ejl191.outings.core.Point
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.resume

/** Finds the phone with Android's own services, so it also works without Google Play. */
class Locator(private val context: Context) {
    private fun has(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    fun allowed() = has(Manifest.permission.ACCESS_COARSE_LOCATION)
    fun exact() = has(Manifest.permission.ACCESS_FINE_LOCATION)
    /** True when the phone may also be found while the app is closed. */
    fun always() = exact() && (Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION))

    /** Where the phone is now, or was last seen. */
    suspend fun fix(): Location? {
        if (!allowed()) return null
        val manager = context.getSystemService(LocationManager::class.java)
        return withTimeoutOrNull(12_000) { fresh(manager) } ?: lastKnown(manager)
    }

    suspend fun find(): Area? {
        val fix = fix() ?: return null
        val address = withContext(Dispatchers.IO) {
            @Suppress("DEPRECATION")
            runCatching { Geocoder(context, Locale.getDefault()).getFromLocation(fix.latitude, fix.longitude, 1)?.firstOrNull() }.getOrNull()
        }
        return Area(
            name = address?.subLocality ?: address?.locality ?: address?.subAdminArea ?: "Near you", region = listOfNotNull(address?.locality?.takeIf { address.subLocality != null }, address?.adminArea).joinToString(", "),
            at = Point(fix.latitude, fix.longitude), zone = ZoneId.systemDefault().id,
        )
    }

    /** Finds an address near a town, or null when the phone has no service for it or finds nothing. */
    suspend fun place(address: String, near: Area): Point? = withContext(Dispatchers.IO) {
        val (lat, lon) = near.at
        // An address without its town could be anywhere, so the town is added and the search kept to about 60 km.
        val whole = if (near.name.lowercase() in address.lowercase()) address else listOf(address, near.name, near.region).filter { it.isNotEmpty() }.joinToString(", ")
        @Suppress("DEPRECATION")
        runCatching { Geocoder(context, Locale.US).getFromLocationName(whole, 1, lat - 0.55, lon - 0.8, lat + 0.55, lon + 0.8)?.firstOrNull() }.getOrNull()?.let { Point(it.latitude, it.longitude) }
    }

    private suspend fun fresh(manager: LocationManager): Location? {
        val provider = listOf("fused", LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(
                    manager, provider, signal, ContextCompat.getMainExecutor(context),
                ) { if (cont.isActive) cont.resume(it) }
            } catch (_: SecurityException) {
                cont.resume(null)
            }
        }
    }

    private fun lastKnown(manager: LocationManager): Location? = manager.getProviders(true)
        .mapNotNull { p -> try { manager.getLastKnownLocation(p) } catch (_: SecurityException) { null } }
        .maxByOrNull { it.time }
}
