package com.aoe1920.capyfi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private data class SimpleHttpRequest(
    val path: String,
    val body: String
)

private data class SimpleHttpResponse(
    val status: Int,
    val reason: String = "OK",
    val headers: Map<String, String> = emptyMap(),
    val body: String = ""
)

private class LocalTestServer(
    private val handler: (Int, SimpleHttpRequest) -> SimpleHttpResponse
) : Closeable {
    private val running = AtomicBoolean(true)
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port: Int = serverSocket.localPort

    private val worker = Thread {
        while (running.get()) {
            val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
            Thread { handleSocket(socket) }.start()
        }
    }.apply {
        isDaemon = true
        start()
    }

    private fun handleSocket(socket: Socket) {
        socket.use { s ->
            val input = s.getInputStream()
            val rawHeader = ByteArrayOutputStream()
            var state = 0
            while (true) {
                val b = input.read()
                if (b == -1) break
                rawHeader.write(b)
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> 4
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (state == 4) break
            }

            val headerText = rawHeader.toString(StandardCharsets.UTF_8.name())
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            var contentLength = 0
            for (line in lines.drop(1)) {
                val sep = line.indexOf(':')
                if (sep > 0) {
                    val key = line.substring(0, sep).trim().lowercase()
                    if (key == "content-length") {
                        contentLength = line.substring(sep + 1).trim().toIntOrNull() ?: 0
                    }
                }
            }

            val bodyBytes = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(bodyBytes, offset, contentLength - offset)
                if (read == -1) break
                offset += read
            }

            val response = handler(
                port,
                SimpleHttpRequest(
                    path = path,
                    body = String(bodyBytes, 0, offset, StandardCharsets.UTF_8)
                )
            )
            val respBodyBytes = response.body.toByteArray(StandardCharsets.UTF_8)
            val headerBuilder = StringBuilder()
            headerBuilder.append("HTTP/1.1 ${response.status} ${response.reason}\r\n")
            response.headers.forEach { (k, v) ->
                headerBuilder.append("$k: $v\r\n")
            }
            if (response.status != 204) {
                headerBuilder.append("Content-Length: ${respBodyBytes.size}\r\n")
            }
            headerBuilder.append("Connection: close\r\n\r\n")

            val out = s.getOutputStream()
            out.write(headerBuilder.toString().toByteArray(StandardCharsets.UTF_8))
            if (response.status != 204 && respBodyBytes.isNotEmpty()) {
                out.write(respBodyBytes)
            }
            out.flush()
        }
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        worker.join(1000L)
    }
}

class CapyFiCoreTest {

    @Test
    fun extractHtmlRedirectHandlesMetaAndJs() {
        val meta = """<html><head><meta http-equiv="refresh" content="0;url=/login?a=1&amp;b=2"></head></html>"""
        assertEquals(
            "http://10.0.0.1/login?a=1&b=2",
            HtmlUtils.extractHtmlRedirect(meta, "http://10.0.0.1/index.html")
        )

        val js = """<script>window.location.href = "/portal/start";</script>"""
        assertEquals(
            "http://10.0.0.1/portal/start",
            HtmlUtils.extractHtmlRedirect(js, "http://10.0.0.1/")
        )

        assertNull(HtmlUtils.extractHtmlRedirect("<html>ok</html>", "http://10.0.0.1/"))
    }

    @Test
    fun extractAwingRedirectUrlHandlesDirectAndWifiInfo() {
        val direct = """<a href="http://v1.awingconnect.vn/login?serial=AA&amp;ip=1.2.3.4">Go</a>"""
        assertEquals(
            "http://v1.awingconnect.vn/login?serial=AA&ip=1.2.3.4",
            HtmlUtils.extractAwingRedirectUrl(direct, "http://186.186.0.1/login", null)
        )

        val jsObj = """<script>const wifiInfo = { mac: "11:22:33", ip: "10.1.1.2" };</script>"""
        val built = HtmlUtils.extractAwingRedirectUrl(jsObj, "http://186.186.0.1/login", "CC:2D:E0:1C:00:65")
        assertNotNull(built)
        assertTrue(built!!.contains("v1.awingconnect.vn/login"))
        assertTrue(built.contains("serial=CC%3A2D%3AE0%3A1C%3A00%3A65"))
    }

    @Test
    fun parseHtmlFormExtractsInputsAndAction() {
        val html = """
            <form method="post" action="/submit">
                <input type="hidden" name="token" value="abc123" />
                <input type="text" name="user" value="" />
                <input type="submit" name="btn" value="Go" />
            </form>
        """.trimIndent()
        val form = HtmlUtils.parseHtmlForm(html, "http://127.0.0.1:8080/login")
        assertNotNull(form)
        assertEquals("POST", form!!.method)
        assertEquals("http://127.0.0.1:8080/submit", form.actionUrl)
        assertEquals("abc123", form.fields["token"])
        assertEquals("", form.fields["user"])
        assertFalse(form.fields.containsKey("btn"))
    }

    @Test
    fun rateLimiterEnforcesCooldownAndBackoffCap() {
        var nowMs = 1_000_000L
        val limiter = RateLimiter(
            minCooldownSeconds = 60L,
            maxBackoffSeconds = 180L,
            multiplier = 2.0,
            clockMs = { nowMs }
        )

        assertTrue(limiter.canAttempt("hcmus").allowed)
        val firstDelay = limiter.recordFailure("hcmus")
        assertEquals(60.0, firstDelay, 0.01)
        assertFalse(limiter.canAttempt("hcmus").allowed)

        nowMs += 61_000L
        val secondDelay = limiter.recordFailure("hcmus")
        assertEquals(120.0, secondDelay, 0.01)

        nowMs += 121_000L
        val thirdDelay = limiter.recordFailure("hcmus")
        assertEquals(180.0, thirdDelay, 0.01)

        limiter.resetAllFailures()
        assertFalse(limiter.hasFailures("hcmus"))
    }

    @Test
    fun versionUtilsComparesAndMergesNotes() {
        assertEquals("1.0.5", VersionUtils.normalizeVersion("v1.0.5-beta"))
        assertEquals(1, VersionUtils.compareVersions("1.0.6", "1.0.5"))
        assertEquals(0, VersionUtils.compareVersions("v1.0.5", "1.0.5"))
        assertEquals(-1, VersionUtils.compareVersions("1.0.4", "1.0.10"))
        assertEquals("4.8 MB", VersionUtils.formatBytes((4.8 * 1024 * 1024).toLong()))

        val merged = VersionUtils.mergeReleaseNotes(
            listOf(
                "### Changes\n- Fix Wi-Fi probe\n- **Improve** speed",
                "- Fix Wi-Fi probe\n- Add Quick Tile"
            )
        )
        assertEquals(listOf("Fix Wi-Fi probe", "Improve speed", "Add Quick Tile"), merged)
    }

    @Test
    fun connectivityProbeDetectsOnlineAndCaptiveRedirect() {
        LocalTestServer { port, req ->
            when (req.path) {
                "/ok" -> SimpleHttpResponse(status = 204, reason = "No Content")
                "/captive" -> SimpleHttpResponse(
                    status = 302,
                    reason = "Found",
                    headers = mapOf("Location" to "http://127.0.0.1:$port/portal")
                )
                else -> SimpleHttpResponse(status = 404, reason = "Not Found")
            }
        }.use { srv ->
            val onlineProbe = ConnectivityProbe(
                endpoints = listOf(ProbeEndpoint("http://127.0.0.1:${srv.port}/ok", 204))
            )
            val ok = onlineProbe.check()
            assertTrue(ok.online)
            assertFalse(ok.captiveDetected)

            val captiveProbe = ConnectivityProbe(
                endpoints = listOf(ProbeEndpoint("http://127.0.0.1:${srv.port}/captive", 204))
            )
            val cap = captiveProbe.check()
            assertFalse(cap.online)
            assertTrue(cap.captiveDetected)
            assertEquals("http://127.0.0.1:${srv.port}/portal", cap.redirectUrl)
        }
    }

    @Test
    fun authenticatorHandlesHcmusAuthorizedFlow() {
        val receivedBody = AtomicReference("")
        LocalTestServer { _, req ->
            if (req.path == "/api/captiveportal/access/logon/") {
                receivedBody.set(req.body)
                SimpleHttpResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"clientState":"AUTHORIZED"}"""
                )
            } else {
                SimpleHttpResponse(status = 404, reason = "Not Found")
            }
        }.use { srv ->
            val profile = ProfileConfig(
                id = "hcmus_wifi",
                title = "HCMUS Wi-Fi",
                subtitle = "",
                ssids = listOf("HCMUS-Student"),
                portalUrl = "http://127.0.0.1:${srv.port}/index.html",
                strategy = ProfileStrategy.HCMUS_WIFI,
                extraPayload = mapOf("user" to "", "password" to "")
            )
            val result = ProfileAuthenticator().authenticate(profile)
            assertTrue(result.success)
            assertEquals(200, result.httpStatus)
            assertTrue(receivedBody.get().contains("user="))
        }
    }

    @Test
    fun authenticatorHandlesGenericFormFlow() {
        val receivedBody = AtomicReference("")
        LocalTestServer { _, req ->
            when (req.path) {
                "/login" -> SimpleHttpResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "text/html"),
                    body = """<form method="POST" action="/submit"><input type="hidden" name="token" value="xyz999"/></form>"""
                )
                "/submit" -> {
                    receivedBody.set(req.body)
                    SimpleHttpResponse(status = 200, body = "ok")
                }
                else -> SimpleHttpResponse(status = 404, reason = "Not Found")
            }
        }.use { srv ->
            val profile = ProfileConfig(
                id = "generic",
                title = "Generic",
                subtitle = "",
                ssids = listOf("Cafe"),
                portalUrl = "http://127.0.0.1:${srv.port}/login",
                strategy = ProfileStrategy.GENERIC_FORM
            )
            val result = ProfileAuthenticator().authenticate(profile)
            assertTrue(result.success)
            assertTrue(receivedBody.get().contains("token=xyz999"))
        }
    }

    @Test
    fun matchProfileIsCaseInsensitiveAndRespectsEnabled() {
        val disabled = DefaultConfig.PROFILES.map {
            if (it.id == "ktx_awing") it.copy(enabled = false) else it
        }
        assertNull(DefaultConfig.matchProfile("Free Wi-MESH - Rescue", disabled))
        assertEquals("hcmus_wifi", DefaultConfig.matchProfile("hcmus-student", disabled)?.id)
    }

    @Test
    fun matchProfileByRedirectUrlMatchesPortalHostsAndAwing() {
        assertEquals(
            "hcmus_wifi",
            DefaultConfig.matchProfileByRedirectUrl("http://10.232.0.1:8000/index.html", DefaultConfig.PROFILES)?.id
        )
        assertEquals(
            "ktx_awing",
            DefaultConfig.matchProfileByRedirectUrl("http://v1.awingconnect.vn/login?serial=abc", DefaultConfig.PROFILES)?.id
        )
        assertEquals(
            "ktx_awing",
            DefaultConfig.matchProfileByRedirectUrl("http://186.186.0.1/login", DefaultConfig.PROFILES)?.id
        )
        assertNull(
            DefaultConfig.matchProfileByRedirectUrl("http://example.com/portal", DefaultConfig.PROFILES)
        )
    }

    @Test
    fun cookieJarStoresAndReplaysSessionCookies() {
        val jar = InMemoryCookieJar()
        val loginUrl = okhttp3.HttpUrl.Builder()
            .scheme("http")
            .host("127.0.0.1")
            .port(8080)
            .addPathSegment("login")
            .build()
        val cookie = okhttp3.Cookie.parse(loginUrl, "sid=capy123; Path=/")
        assertNotNull(cookie)
        jar.saveFromResponse(loginUrl, listOf(cookie!!))
        val submitUrl = loginUrl.newBuilder().setPathSegment(0, "submit").build()
        val loaded = jar.loadForRequest(submitUrl)
        assertEquals(1, loaded.size)
        assertEquals("sid", loaded[0].name)
        assertEquals("capy123", loaded[0].value)
    }
}
