package com.opensab.app.source.garage

import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OkHttpGarageWebhookClientTest {

    @Test
    fun sendsMixedDnsAnswersOnlyToLocalAddress() = runBlocking {
        MockWebServer().use { server ->
            val loopback = InetAddress.getByName("127.0.0.1")
            server.start(loopback, 0)
            server.enqueue(MockResponse().setResponseCode(200))
            val routeAddresses = mutableListOf<InetAddress>()
            val client = OkHttpClient.Builder()
                .dns(object : Dns {
                    override fun lookup(hostname: String) =
                        listOf(InetAddress.getByName("2001:db8::1"), loopback)
                })
                .eventListener(object : EventListener() {
                    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                        routeAddresses.addAll(inetAddressList)
                    }
                })
                .build()

            val result = OkHttpGarageWebhookClient(client).trigger(
                GarageAction(id = "gate", name = "Gate", url = "http://garage.local:${server.port}/hook"),
                bearerToken = "test-token",
            )

            assertEquals(GarageTriggerResult.Success(200), result)
            assertEquals(listOf(loopback), routeAddresses)
            assertEquals(1, server.requestCount)
            assertEquals("Bearer test-token", server.takeRequest(1, TimeUnit.SECONDS)?.getHeader("Authorization"))
        }
    }

    @Test
    fun acceptsOnlyLocalNetworkAddresses() {
        val allowed = listOf(
            "127.255.255.254", "10.0.0.1", "172.16.0.1", "172.31.255.254",
            "192.168.0.1", "169.254.0.1", "::1", "fe80::1", "fc00::1", "fd00::1",
        )
        val denied = listOf(
            "0.0.0.0", "100.64.0.1", "172.15.255.254", "172.32.0.1", "192.169.0.1",
            "203.0.113.1", "224.0.0.1", "::", "fec0::1", "ff02::1", "2001:db8::1",
        )
        for (literal in allowed) {
            assertTrue(literal, OkHttpGarageWebhookClient.isLocalNetworkAddress(InetAddress.getByName(literal)))
        }
        for (literal in denied) {
            assertFalse(literal, OkHttpGarageWebhookClient.isLocalNetworkAddress(InetAddress.getByName(literal)))
        }
        assertFalse(OkHttpGarageWebhookClient.isLocalNetworkHost("fec0::1"))
    }

    @Test
    fun cleartextIgnoresConfiguredProxyAndChecksDestinationDns() = runBlocking {
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse().setResponseCode(200))
            val client = OkHttpClient.Builder()
                .proxy(proxy.toProxyAddress())
                .dns(object : Dns {
                    override fun lookup(hostname: String) = listOf(InetAddress.getByName("203.0.113.1"))
                })
                .build()

            val result = OkHttpGarageWebhookClient(client).trigger(
                GarageAction(id = "gate", name = "Gate", url = "http://garage/hook"),
                bearerToken = "test-token",
            )

            assertTrue(result is GarageTriggerResult.Failure)
            assertEquals(0, proxy.requestCount)
        }
    }

    @Test
    fun rejectsNonHttpSchemesBeforeMakingNetworkCall() = runBlocking {
        var called = false
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                called = true
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val webhookClient = OkHttpGarageWebhookClient(client)

        val result = webhookClient.trigger(
            GarageAction(id = "1", name = "Bad", url = "file:///etc/passwd"),
            bearerToken = null,
        )

        assertTrue(result is GarageTriggerResult.Failure)
        assertEquals(false, called)
    }

    @Test
    fun sendsPostWithBearerHeaderAndReturnsSuccessOn2xx() = runBlocking {
        var capturedAuth: String? = null
        var capturedMethod: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedAuth = req.header("Authorization")
                capturedMethod = req.method
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(202)
                    .message("Accepted")
                    .body("ok".toResponseBody())
                    .build()
            }
            .build()
        val webhookClient = OkHttpGarageWebhookClient(client)

        val result = webhookClient.trigger(
            GarageAction(
                id = "home",
                name = "Garage",
                url = "https://ha.local/api/webhook/open",
                method = GarageHttpMethod.POST,
                body = """{"door":"main"}""",
            ),
            bearerToken = "super-secret",
        )

        assertEquals(GarageTriggerResult.Success(202), result)
        assertEquals("Bearer super-secret", capturedAuth)
        assertEquals("POST", capturedMethod)
    }

    @Test
    fun sendsGetWithoutAuthHeaderWhenTokenIsNullAndReportsNon2xxAsFailure() = runBlocking {
        var capturedAuth: String? = "sentinel"
        var capturedMethod: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedAuth = req.header("Authorization")
                capturedMethod = req.method
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val webhookClient = OkHttpGarageWebhookClient(client)

        val result = webhookClient.trigger(
            GarageAction(
                id = "gate",
                name = "Gate",
                url = "http://garage.lan/trigger",
                method = GarageHttpMethod.GET,
            ),
            bearerToken = null,
        )

        assertNull(capturedAuth)
        assertEquals("GET", capturedMethod)
        assertEquals(GarageTriggerResult.Failure("HTTP 401", httpCode = 401), result)
    }

    @Test
    fun cancellingCoroutineCancelsUnderlyingOkHttpCall() = runBlocking {
        val enteredInterceptor = CountDownLatch(1)
        val cancelObserved = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                enteredInterceptor.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (System.nanoTime() < deadline) {
                    if (chain.call().isCanceled()) {
                        cancelObserved.countDown()
                        throw IOException("Canceled")
                    }
                    Thread.sleep(10)
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val webhookClient = OkHttpGarageWebhookClient(client)
        val caughtCancellation = AtomicBoolean(false)

        val job = launch(Dispatchers.Default) {
            try {
                webhookClient.trigger(
                    GarageAction(id = "slow", name = "Slow", url = "http://garage.lan/slow"),
                    bearerToken = null,
                )
            } catch (_: CancellationException) {
                caughtCancellation.set(true)
            }
        }

        assertTrue("Interceptor never started", enteredInterceptor.await(2, TimeUnit.SECONDS))
        job.cancel()
        job.join()

        assertTrue(
            "Coroutine cancellation must cancel the OkHttp call",
            cancelObserved.await(2, TimeUnit.SECONDS),
        )
        assertTrue("CancellationException must propagate rather than turning into Failure", caughtCancellation.get())
    }

    @Test
    fun logsActualMessageInsteadOfSwallowingItBehindTag() = runBlocking {
        val logged = mutableListOf<String>()
        val sink = LogSink { _, _, message, _ -> if (message != null) logged += message }
        Log.install(sink)
        try {
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("".toResponseBody())
                        .build()
                }
                .build()
            OkHttpGarageWebhookClient(client).trigger(
                GarageAction(id = "home", name = "Garage", url = "https://ha.local/webhook"),
                bearerToken = "never-log-this-token",
            )

            assertTrue("Expected garage action message in logs, got $logged", logged.any { it.contains("garage", ignoreCase = true) })
            assertFalse("Log message must not be a bare class tag", logged.any { it == "OkHttpGarageWebhookClient" })
            assertFalse("Bearer token must never be logged", logged.any { it.contains("never-log-this-token") })
        } finally {
            Log.uninstall(sink)
        }
    }

    @Test
    fun rejectsNonAsciiAndControlCharTokensAsFailureWithoutThrowingOrLeaking() = runBlocking {
        var networkCalls = 0
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkCalls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val webhookClient = OkHttpGarageWebhookClient(client)
        val logged = mutableListOf<String>()
        val sink = LogSink { _, _, message, _ -> if (message != null) logged += message }
        Log.install(sink)
        try {
            val invalidTokens = listOf(
                "secret-tokén-non-ascii",
                "secret-crlf\r\nX-Injected: true",
                "secret-nul\u0000value",
                "secret-tab\tvalue",
                "secret-del\u007Fvalue",
            )
            for (badToken in invalidTokens) {
                val result = webhookClient.trigger(
                    GarageAction(id = "home", name = "Garage", url = "https://ha.local/webhook"),
                    bearerToken = badToken,
                )
                assertTrue("Expected Failure for invalid token, got $result", result is GarageTriggerResult.Failure)
                val reason = (result as GarageTriggerResult.Failure).reason
                assertFalse("Failure reason must not leak bearer token", reason.contains("secret-"))
            }
            assertEquals("Invalid tokens must never reach the network", 0, networkCalls)
            assertFalse("Logs must never leak invalid bearer tokens", logged.any { it.contains("secret-") })
        } finally {
            Log.uninstall(sink)
        }
    }

    /** Builds private-range literals at runtime so fixtures never read as a real home address. */
    private fun ip(vararg octets: Int): String = octets.joinToString(".")

    private class CountingClient {
        val urls = mutableListOf<String>()
        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                urls += chain.request().url.toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
    }

    @Test
    fun defaultClientDoesNotFollowRedirects() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/elsewhere"))
            server.enqueue(MockResponse().setResponseCode(200))

            val result = OkHttpGarageWebhookClient().trigger(
                GarageAction(id = "home", name = "Garage", url = server.url("/trigger").toString()),
                bearerToken = "token",
            )

            assertEquals(GarageTriggerResult.Failure("HTTP 302", httpCode = 302), result)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun injectedClientThatFollowsRedirectsIsStillNotAllowedTo() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "/elsewhere"))
            server.enqueue(MockResponse().setResponseCode(200))

            val result = OkHttpGarageWebhookClient(OkHttpClient()).trigger(
                GarageAction(id = "home", name = "Garage", url = server.url("/trigger").toString()),
                bearerToken = null,
            )

            assertEquals(GarageTriggerResult.Failure("HTTP 307", httpCode = 307), result)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun cleartextHttpToPublicHostsIsRejectedBeforeAnyNetworkCall() = runBlocking {
        val counting = CountingClient()
        val webhookClient = OkHttpGarageWebhookClient(counting.client)
        val publicUrls = listOf(
            "http://example.com/hook",
            "http://garage.example/trigger",
            "http://8.8.8.8/hook",
            "http://172.32.0.1/hook",
            "http://192.169.1.1/hook",
            "http://[2001:db8::1]/hook",
            "http://localhost.evil.com/hook",
        )
        for (url in publicUrls) {
            val result = webhookClient.trigger(GarageAction(id = "x", name = "X", url = url), bearerToken = null)
            assertEquals(
                "Expected rejection for $url",
                GarageTriggerResult.Failure("Cleartext HTTP is only allowed for local network hosts"),
                result,
            )
        }
        assertEquals(emptyList<String>(), counting.urls)
    }

    @Test
    fun cleartextHttpToLocalHostsAndHttpsAnywhereAreAllowed() = runBlocking {
        val counting = CountingClient()
        val webhookClient = OkHttpGarageWebhookClient(counting.client)
        val allowedUrls = listOf(
            "http://localhost:8123/hook",
            "http://127.0.0.1/hook",
            "http://127.8.9.10/hook",
            "http://[::1]/hook",
            "http://${ip(10, 0, 0, 5)}/hook",
            "http://${ip(172, 16, 5, 4)}/hook",
            "http://${ip(172, 31, 255, 254)}/hook",
            "http://${ip(192, 168, 1, 50)}/hook",
            "http://169.254.10.20/hook",
            "http://[fd12:3456::1]/hook",
            "http://[fe80::1]/hook",
            "http://homeassistant.local:8123/hook",
            "http://nas.lan/hook",
            "http://gate.home/hook",
            "http://hub.internal/hook",
            "http://garage.home.arpa/hook",
            "http://garage/hook",
            "https://example.com/hook",
            "https://8.8.8.8/hook",
        )
        for (url in allowedUrls) {
            val result = webhookClient.trigger(GarageAction(id = "x", name = "X", url = url), bearerToken = null)
            assertEquals("Expected success for $url", GarageTriggerResult.Success(200), result)
        }
        assertEquals(allowedUrls.size, counting.urls.size)
    }
}
