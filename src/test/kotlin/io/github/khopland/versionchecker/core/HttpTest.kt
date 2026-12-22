package io.github.khopland.versionchecker.core

import io.github.khopland.versionchecker.repo.FakeRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.http.HttpClient
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

class HttpTest {
    private val credentials = mapOf("Authorization" to "Bearer secret", "Private-Token" to "secret", "Accept" to "application/json")

    @Test
    fun aRedirectToAnotherServerGetsNoCredentials() = runBlocking {
        FakeRepository().use { storage ->
            FakeRepository().use { repository ->
                storage.routes["/blob"] = FakeRepository.Response(200, "blob")
                repository.routes["/moved"] = FakeRepository.Response(302, headers = mapOf("Location" to "/here"))
                repository.routes["/here"] = FakeRepository.Response(307, headers = mapOf("Location" to "${storage.url}/blob"))
                assertEquals("blob", repository.http.get("${repository.url}/moved", credentials).text())
                assertEquals("The same server keeps them", listOf("secret", "secret"), repository.tokens)
                assertEquals(listOf<String?>("Bearer secret", "Bearer secret"), repository.authorizations)
                assertEquals(listOf<String?>(null), storage.tokens)
                assertEquals(listOf<String?>(null), storage.authorizations)
            }
        }
    }

    @Test
    fun redirectsEnd() = runBlocking {
        FakeRepository().use { repository ->
            repository.routes["/loop"] = FakeRepository.Response(302, headers = mapOf("Location" to "/loop"))
            assertEquals(302, repository.http.get("${repository.url}/loop").status)
            assertEquals(6, repository.requests.size)
            repository.routes["/file"] = FakeRepository.Response(302, headers = mapOf("Location" to "file:///etc/hosts"))
            assertEquals(302, repository.http.get("${repository.url}/file").status)
        }
    }

    @Test
    fun aBusyServerIsAskedOnceMore() = runBlocking {
        FakeRepository().use { repository ->
            fun answers(vararg responses: FakeRepository.Response) {
                repository.requests.clear()
                repository.queued["/x"] = ArrayDeque(responses.toList())
            }
            repository.routes["/x"] = FakeRepository.Response(200, "ok")
            answers(FakeRepository.Response(503))
            assertEquals("ok", repository.http.get("${repository.url}/x").text())
            answers(FakeRepository.Response(429, headers = mapOf("Retry-After" to "0")))
            assertEquals("ok", repository.http.get("${repository.url}/x").text())
            answers(FakeRepository.Response(429, headers = mapOf("Retry-After" to "3600")))
            assertEquals("Too long to wait", 429, repository.http.get("${repository.url}/x").status)
            assertEquals(1, repository.requests.size)
            answers(FakeRepository.Response(502), FakeRepository.Response(502))
            assertEquals("Only once", 502, repository.http.get("${repository.url}/x").status)
            answers(FakeRepository.Response(503))
            assertEquals("A POST can do something, so it is not repeated", 503, repository.http.post("${repository.url}/x", "{}").status)
            assertEquals(1, repository.requests.size)
        }
    }

    /** A server that sends [answer] on every connection. It then keeps the connection open, or closes it with [close]. */
    private fun <T> raw(answer: String, close: Boolean, test: (String, () -> Int) -> T): T =
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            val open = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().let { socket ->
                        open += socket
                        socket.getInputStream().read(ByteArray(8192))
                        socket.getOutputStream().apply { write(answer.toByteArray()); flush() }
                        if (close) socket.close()
                    }
                }
            }
            try {
                test("http://127.0.0.1:${server.localPort}/x") { open.size }
            } finally {
                open.toList().forEach { it.close() }
            }
        }

    @Test
    fun aBodyThatStopsHalfwayFails() = raw("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nhalf", close = false) { url, connections ->
        val http = Http(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(), deadline = 300.milliseconds)
        val failure = runCatching { runBlocking { http.get(url) } }.exceptionOrNull()
        assertTrue("$failure", failure is HttpFailure)
        assertEquals("127.0.0.1: timed out", failure!!.message)
        assertEquals("A timeout is not tried again", 1, connections())
    }

    @Test
    fun aDroppedConnectionIsTriedOnceMore() = raw("", close = true) { url, connections ->
        val http = Http(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build())
        assertTrue(runCatching { runBlocking { http.get(url) } }.exceptionOrNull() is HttpFailure)
        // The JDK client may repeat a dropped GET by itself too.
        assertTrue("${connections()}", connections() >= 2)
    }
}
