package com.ejl191.outings.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class HttpException(val code: Int, host: String, val body: String = "", /** Seconds the server asked for before another try. */ val wait: Int? = null) : IOException("$host returned HTTP $code")

class Http(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .build(),
    /** Waits before each retry of a busy server, in milliseconds. */
    internal val retryDelays: List<Long> = listOf(1_000, 4_000),
) {
    suspend fun bytes(url: HttpUrl): ByteArray = retrying { fetch(url, null, emptyMap()) }

    suspend fun json(url: HttpUrl): JsonElement = parse(url, bytes(url))

    /** Sends a form. Not retried: the caller has other servers to turn to. */
    suspend fun form(url: HttpUrl, vararg fields: Pair<String, String>): JsonElement =
        parse(url, fetch(url, FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build(), emptyMap()))

    /** Sends [body] as JSON. Not retried, because each try can count against a paid allowance. */
    suspend fun post(url: HttpUrl, body: JsonObject, headers: Map<String, String>): JsonElement =
        parse(url, fetch(url, body.toString().toRequestBody("application/json".toMediaType()), headers))

    suspend fun json(url: HttpUrl, headers: Map<String, String>): JsonElement = parse(url, fetch(url, null, headers))

    private suspend fun retrying(work: suspend () -> ByteArray): ByteArray {
        for (usual in retryDelays) {
            val asked = try {
                return work()
            } catch (e: HttpException) {
                if (e.code !in BUSY || (e.wait ?: 0) > PATIENCE) throw e
                e.wait
            }
            delay(maxOf(usual, (asked ?: 0) * 1000L))
        }
        return work()
    }

    private suspend fun fetch(url: HttpUrl, body: RequestBody?, headers: Map<String, String>): ByteArray {
        // Wikipedia and OpenStreetMap ask apps to name themselves. This names the app, never the person.
        val request = Request.Builder().url(url)
            .header("User-Agent", "DecoOutings/1.0 (Android; personal trip planner)")
            .header("Accept", "application/json, */*;q=0.5")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .apply { if (body != null) post(body) }
            .build()
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw HttpException(it.code, url.host, runCatching { it.peekBody(4_000).string() }.getOrDefault(""), it.header("Retry-After")?.trim()?.toIntOrNull())
                            it.body!!.bytes()
                        }
                    }
                    result.fold(cont::resume, cont::resumeWithException)
                }
            })
        }
    }

    private fun parse(url: HttpUrl, body: ByteArray): JsonElement {
        val parsed = try {
            Json.parseToJsonElement(body.decodeToString())
        } catch (e: IllegalArgumentException) {
            throw IOException("${url.host} returned unreadable data", e)
        }
        // The parser accepts bare words, so an HTML error page can come back as a "string".
        if (parsed is JsonPrimitive) throw IOException("${url.host} returned unreadable data")
        return parsed
    }

    private companion object {
        val BUSY = setOf(429, 502, 503, 504)
        /** The longest wait worth making someone sit through, in seconds. */
        const val PATIENCE = 20
    }
}

// Lenient accessors: these feeds routinely send null or omit fields.
internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
internal fun JsonElement?.list(): List<JsonElement> = (this as? JsonArray) ?: emptyList()
internal fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
internal fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull
