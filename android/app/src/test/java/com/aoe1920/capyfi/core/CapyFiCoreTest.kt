package com.aoe1920.capyfi.core

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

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
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/ok") { ex ->
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        server.createContext("/captive") { ex ->
            ex.responseHeaders.add("Location", "http://127.0.0.1:$port/portal")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.start()
        try {
            val onlineProbe = ConnectivityProbe(
                endpoints = listOf(ProbeEndpoint("http://127.0.0.1:$port/ok", 204))
            )
            val ok = onlineProbe.check()
            assertTrue(ok.online)
            assertFalse(ok.captiveDetected)

            val captiveProbe = ConnectivityProbe(
                endpoints = listOf(ProbeEndpoint("http://127.0.0.1:$port/captive", 204))
            )
            val cap = captiveProbe.check()
            assertFalse(cap.online)
            assertTrue(cap.captiveDetected)
            assertEquals("http://127.0.0.1:$port/portal", cap.redirectUrl)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun authenticatorHandlesHcmusAuthorizedFlow() {
        val receivedBody = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/api/captiveportal/access/logon/") { ex ->
            receivedBody.set(ex.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            val json = """{"clientState":"AUTHORIZED"}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()
        try {
            val profile = ProfileConfig(
                id = "hcmus_wifi",
                title = "HCMUS Wi-Fi",
                subtitle = "",
                ssids = listOf("HCMUS-Student"),
                portalUrl = "http://127.0.0.1:$port/index.html",
                strategy = ProfileStrategy.HCMUS_WIFI,
                extraPayload = mapOf("user" to "", "password" to "")
            )
            val result = ProfileAuthenticator().authenticate(profile)
            assertTrue(result.success)
            assertEquals(200, result.httpStatus)
            assertTrue(receivedBody.get().contains("user="))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun authenticatorHandlesGenericFormFlow() {
        val receivedBody = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/login") { ex ->
            val html = """<form method="POST" action="/submit"><input type="hidden" name="token" value="xyz999"/></form>"""
                .toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.createContext("/submit") { ex ->
            receivedBody.set(ex.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            val ok = "ok".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, ok.size.toLong())
            ex.responseBody.use { it.write(ok) }
        }
        server.start()
        try {
            val profile = ProfileConfig(
                id = "generic",
                title = "Generic",
                subtitle = "",
                ssids = listOf("Cafe"),
                portalUrl = "http://127.0.0.1:$port/login",
                strategy = ProfileStrategy.GENERIC_FORM
            )
            val result = ProfileAuthenticator().authenticate(profile)
            assertTrue(result.success)
            assertTrue(receivedBody.get().contains("token=xyz999"))
        } finally {
            server.stop(0)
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
}
