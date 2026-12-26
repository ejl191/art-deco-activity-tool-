package com.ejl191.outings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.ejl191.outings.core.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** Loads pictures of places, keeping the last few in memory. */
class Photos(private val http: Http) {
    private val kept = object : LruCache<String, Bitmap>(24 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024 }

    fun ready(url: String): Bitmap? = kept.get(url)

    suspend fun load(url: String): Bitmap? = kept.get(url) ?: try {
        val bytes = http.bytes(url.toHttpUrlOrNull() ?: return null)
        withContext(Dispatchers.Default) {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            var shrink = 1
            while (size.outWidth / (shrink * 2) >= 800) shrink *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = shrink })
        }?.also { kept.put(url, it) }
    } catch (_: IOException) {
        null
    }
}
