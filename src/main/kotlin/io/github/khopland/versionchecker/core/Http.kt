package io.github.khopland.versionchecker.core

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.util.net.JdkProxyProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

class HttpResult(val status: Int, val body: ByteArray, private val headers: Map<String, List<String>>) {
    val ok get() = status in 200..299
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    fun text() = String(body, Charsets.UTF_8)
}

open class HttpFailure(message: String) : IOException(message)

/** One HTTP/2 client for every repository, limited per host. It uses the IDE proxy settings. */
@Service
class Http internal constructor(private val client: HttpClient, private val cache: HttpCache? = null,
                                /** How long one request may take in all, also when the server stops halfway. */
                                private val deadline: Duration = 2.minutes) {
    @Suppress("unused") // Created by the platform.
    constructor() : this(defaultClient(), HttpCache(com.intellij.openapi.application.PathManager.getSystemDir().resolve("version-checker").resolve("http")))

    private val hosts = ConcurrentHashMap<String, Semaphore>()

    /**
     * A GET that revalidates a cached copy with `If-None-Match` or `If-Modified-Since`. A `304` returns the cached body as `200`.
     * Without [store], nothing is cached, for answers that only matter once.
     */
    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), store: Boolean = true): HttpResult {
        val cache = cache?.takeIf { store } ?: return send(url, "GET", headers)
        val key = cache.key(url, headers)
        val cached = cache.get(key)
        val conditions = buildMap {
            cached?.etag?.let { put("If-None-Match", it) }
            cached?.lastModified?.let { put("If-Modified-Since", it) }
        }
        val response = send(url, "GET", headers + conditions)
        if (response.status == 304 && cached != null) return HttpResult(200, cached.body, emptyMap())
        if (response.status == 200) cache.put(key, HttpCache.Entry(response.body, response.header("ETag"), response.header("Last-Modified")))
        return response
    }

    /**
     * A GET whose response changes only with [version], such as an advisory and its modification time.
     * A cached copy of the same version is used without a request.
     */
    suspend fun getVersioned(url: String, version: String): HttpResult {
        val cache = cache ?: return send(url, "GET", emptyMap())
        val key = cache.key(url, mapOf("version" to version))
        cache.get(key)?.let { return HttpResult(200, it.body, emptyMap()) }
        val response = send(url, "GET", emptyMap())
        if (response.status == 200) cache.put(key, HttpCache.Entry(response.body, version, null))
        return response
    }

    suspend fun head(url: String, headers: Map<String, String> = emptyMap()) = send(url, "HEAD", headers)

    /** A POST with a JSON body. It is not cached, and not sent again when it fails. */
    suspend fun post(url: String, json: String, headers: Map<String, String> = emptyMap()) =
        send(url, "POST", headers + ("Content-Type" to "application/json"), json)

    /**
     * Follows redirects like [HttpClient.Redirect.NORMAL], but leaves the credentials out when the redirect goes to another
     * host. The JDK client keeps custom headers there, such as GitLab's `Private-Token`, and older ones `Authorization` too.
     */
    private suspend fun send(url: String, method: String, headers: Map<String, String>, body: String? = null): HttpResult {
        var uri = URI(url)
        var verb = method
        var fields = headers
        var content = body
        var response = exchange(uri, verb, fields, content)
        repeat(MAX_REDIRECTS) {
            if (response.status !in REDIRECTS) return response
            val target = response.header("Location")?.let { location -> runCatching { uri.resolve(location) }.getOrNull() } ?: return response
            if (target.host == null || target.scheme != "https" && target.scheme != uri.scheme) return response
            if (!keepsCredentials(uri, target)) fields = fields.filterKeys { it.lowercase() in NOT_SECRET }
            if (response.status == 303 && verb != "HEAD" || verb == "POST" && response.status in 301..302) {
                verb = "GET"
                content = null
            }
            uri = target
            response = exchange(uri, verb, fields, content)
        }
        return response
    }

    /** One request, sent once more after a moment when it failed in a way that often passes. A POST may do something, so it is sent once. */
    private suspend fun exchange(uri: URI, method: String, headers: Map<String, String>, body: String?): HttpResult {
        val wait = try {
            val response = attempt(uri, method, headers, body)
            if (method == "POST" || response.status !in BUSY) return response
            val seconds = response.header("Retry-After")?.trim()?.let { it.toLongOrNull() ?: Long.MAX_VALUE }
            if (seconds != null && seconds > MAX_WAIT.inWholeSeconds) return response
            seconds?.seconds ?: RETRY_AFTER
        } catch (e: IOException) {
            if (method == "POST" || !passes(e)) throw HttpFailure("${uri.host}: ${reason(e)}")
            RETRY_AFTER
        }
        delay(wait)
        return try {
            attempt(uri, method, headers, body)
        } catch (e: IOException) {
            throw HttpFailure("${uri.host}: ${reason(e)}")
        }
    }

    private suspend fun attempt(uri: URI, method: String, headers: Map<String, String>, body: String?): HttpResult {
        val request = HttpRequest.newBuilder(uri).timeout(TIMEOUT)
            .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
            .header("User-Agent", "IntelliJ-Version-Checker")
            // The JDK client does not ask for compression by itself. An npm document is five times smaller with it.
            .header("Accept-Encoding", "gzip")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        val permits = hosts.computeIfAbsent(uri.authority.orEmpty()) { Semaphore(PER_HOST) }
        // The request's own timeout ends when the headers arrive, so a body that stops halfway would wait forever.
        val response = permits.withPermit { withTimeoutOrNull(deadline) { client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await() } }
            ?: throw HttpTimeoutException("no complete answer within $deadline")
        val bytes = response.body() ?: ByteArray(0)
        val gzip = response.headers().firstValue("Content-Encoding").orElse("").equals("gzip", ignoreCase = true) && bytes.isNotEmpty()
        return HttpResult(response.statusCode(), if (gzip) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes, response.headers().map())
    }

    companion object {
        private const val PER_HOST = 12
        private val TIMEOUT = 20.seconds.toJavaDuration()
        private const val MAX_REDIRECTS = 5
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        /** A server that is overloaded or restarting, or that limits requests. */
        private val BUSY = setOf(429, 502, 503, 504)
        private val RETRY_AFTER = 500.milliseconds
        private val MAX_WAIT = 5.seconds
        /** The headers this plugin sends that say nothing about the user, so they may follow a redirect to another host. */
        private val NOT_SECRET = setOf("accept", "content-type", "if-none-match", "if-modified-since")

        fun getInstance(): Http = ApplicationManager.getApplication().getService(Http::class.java)

        private fun defaultClient(): HttpClient {
            val proxy = JdkProxyProvider.getInstance()
            return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(10.seconds.toJavaDuration())
                .proxy(proxy.proxySelector)
                .authenticator(proxy.authenticator)
                .build()
        }

        /** The same server, or the same host over TLS instead of plain HTTP. */
        private fun keepsCredentials(from: URI, to: URI): Boolean {
            fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
            return from.host.equals(to.host, ignoreCase = true) &&
                (from.scheme == to.scheme && port(from) == port(to) || from.scheme == "http" && to.scheme == "https")
        }

        /** Whether [error] is one that a second try often gets past, such as a connection the server closed while it was reused. */
        private fun passes(error: IOException) = generateSequence<Throwable>(error) { it.cause }.none {
            it is HttpTimeoutException || it is java.net.ConnectException || it is java.net.UnknownHostException ||
                it is java.nio.channels.UnresolvedAddressException || it is javax.net.ssl.SSLException || it is java.util.zip.ZipException
        }

        /** A short reason people can act on. The JDK client often leaves the message empty. */
        internal fun reason(error: Throwable): String {
            val cause = generateSequence(error) { it.cause }.toList()
            return when {
                cause.any { it is java.net.http.HttpConnectTimeoutException } -> "connection timed out"
                cause.any { it is java.net.http.HttpTimeoutException } -> "timed out"
                cause.any { it is java.net.UnknownHostException || it is java.nio.channels.UnresolvedAddressException } -> "unknown host"
                cause.any { it is java.net.ConnectException } -> "could not connect"
                cause.any { it is javax.net.ssl.SSLException } -> "TLS error: ${cause.first { it is javax.net.ssl.SSLException }.message}"
                else -> error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            }
        }

        fun basicAuth(user: String, password: String): String =
            "Basic " + java.util.Base64.getEncoder().encodeToString("$user:$password".toByteArray())
    }
}
