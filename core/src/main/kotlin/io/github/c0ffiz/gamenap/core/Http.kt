package io.github.c0ffiz.gamenap.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** 1, 2, 4, 8… seconds with ±10 % jitter, capped at [maxSeconds]. */
class Backoff(private val maxSeconds: Double = 180.0) {
    var steps = 0
        private set

    fun nextMillis(): Long =
        (min(maxSeconds, 2.0.pow(steps++.coerceAtMost(16))) * Random.nextDouble(0.9, 1.1) * 1000).toLong()

    fun reset() { steps = 0 }
}

class HttpResponse(val status: Int, val body: String, val url: String, val setCookies: List<String> = emptyList(), val location: String? = null) {
    val ok get() = status in 200..299
}

/**
 * Suspending HTTP with retries: dropped connections, TLS hiccups, timeouts and 5xx answers are
 * retried with back-off instead of stopping the miner; certificate errors are never retried.
 */
class Http(val client: OkHttpClient, private val log: Log) {

    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        contentType: String = "application/json",
        maxTries: Int = Int.MAX_VALUE,
        okhttp: OkHttpClient = client,
        /** False: the answer is the redirect itself ([HttpResponse.location]). */
        followRedirects: Boolean = true,
        /** Something that must not happen twice (an order): OkHttp itself sends a request again when a connection breaks. */
        once: Boolean = false,
        /** Put before [url]. */
        base: String = "",
    ): HttpResponse {
        val caller = if (followRedirects && !once) okhttp else okhttp.newBuilder().followRedirects(followRedirects && !once).retryOnConnectionFailure(!once).build()
        val request = Request.Builder().url(base + url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            method(method, body?.toByteArray()?.toRequestBody(contentType.toMediaType()))
        }.build()
        val shown = "$method ${request.url.host}${request.url.encodedPath.take(40)}" // no query: it may hold tokens
        val backoff = Backoff()
        val maxTries = if (once) 1 else maxTries
        while (true) {
            val problem = try {
                val answer = caller.newCall(request).await()
                if (answer.status < 500 || backoff.steps + 1 >= maxTries) return answer
                "HTTP ${answer.status}"
            } catch (e: IOException) {
                if (backoff.steps + 1 >= maxTries || e.isCertificateProblem()) throw e
                "${e.javaClass.simpleName}: ${e.message}"
            }
            val wait = backoff.nextMillis()
            if (backoff.steps > 2) log.debug("net", "$shown: $problem, retrying in ${wait / 1000}s")
            delay(wait)
        }
    }

    private fun IOException.isCertificateProblem() =
        this is SSLPeerUnverifiedException || generateSequence<Throwable>(this) { it.cause }.any { it is CertificateException }
}

private suspend fun Call.await(): HttpResponse = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val result = runCatching { response.use { HttpResponse(it.code, it.body.string(), it.request.url.toString(), it.headers("Set-Cookie"), it.header("Location")) } }
            result.fold(
                { cont.resume(it) },
                { cont.resumeWithException(it as? IOException ?: IOException(it)) },
            )
        }
    })
}

/** Runs [block]; failures are logged instead of propagating (cancellation still does). */
suspend fun guarded(log: Log, tag: String, what: String, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn(tag, "$what: ${e.message ?: e.javaClass.simpleName}")
    }
}

suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
