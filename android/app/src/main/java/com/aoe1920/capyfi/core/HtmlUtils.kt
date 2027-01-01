package com.aoe1920.capyfi.core

import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object HtmlUtils {
    private val metaRefreshRegex = Regex(
        """<meta[^>]+http-equiv=["']?refresh["']?[^>]+content=["']?\d+\s*;\s*url=([^"'>\s]+)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val jsReplaceRegex = Regex(
        """(?:window\.|self\.|top\.)?location\.(?:replace|assign)\(\s*["']([^"']+)["']\s*\)""",
        RegexOption.IGNORE_CASE
    )

    private val jsRedirectRegex = Regex(
        """(?:window\.|self\.|top\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )

    private val awingUrlRegex = Regex(
        """https?://[^\s"'<>]*awingconnect\.vn[^\s"'<>]*""",
        RegexOption.IGNORE_CASE
    )

    private val wifiInfoObjectRegex = Regex(
        """const\s+wifiInfo\s*=\s*(\{.*?\})""",
        RegexOption.DOT_MATCHES_ALL
    )

    private val jsKvRegex = Regex(
        """["']?([a-zA-Z0-9_-]+)["']?\s*:\s*["']([^"']*)["']"""
    )

    fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
        val trimmed = relativeOrAbsolute.trim()
        if (trimmed.isEmpty()) return baseUrl
        return runCatching {
            URI(baseUrl).resolve(trimmed).toString()
        }.getOrDefault(trimmed)
    }

    fun extractOrigin(url: String): String? {
        return runCatching {
            val uri = URI(url)
            val host = uri.host ?: return null
            val scheme = uri.scheme ?: "http"
            if (uri.port != -1) "$scheme://$host:${uri.port}" else "$scheme://$host"
        }.getOrNull()
    }

    fun extractHtmlRedirect(html: String, baseUrl: String): String? {
        if (html.isBlank()) return null
        val match = metaRefreshRegex.find(html)
            ?: jsReplaceRegex.find(html)
            ?: jsRedirectRegex.find(html)
            ?: return null
        val raw = match.groupValues.getOrNull(1)?.trim()?.replace("&amp;", "&").orEmpty()
        if (raw.isEmpty()) return null
        return resolveUrl(baseUrl, raw)
    }

    fun buildAwingUrlFromParams(
        params: Map<String, String>,
        baseUrl: String,
        defaultSerial: String?
    ): String? {
        val lowered = params
            .filterValues { it.isNotEmpty() }
            .mapKeys { it.key.lowercase() }

        val serial = lowered["serial"]
            ?: lowered["ap_mac"]
            ?: lowered["ap-mac"]
            ?: lowered["nasid"]
            ?: lowered["nas-id"]
            ?: defaultSerial?.takeIf { it.isNotBlank() }
            ?: lowered["identity"]

        val mac = lowered["client_mac"] ?: lowered["mac"]
        val ip = lowered["client_ip"] ?: lowered["ip"]

        if (serial == null && (mac == null || ip == null)) {
            return null
        }

        val defaultLogin = extractOrigin(baseUrl)?.let { "$it/login" } ?: baseUrl
        val userUrl = lowered["userurl"]
            ?: lowered["link-orig"]
            ?: lowered["dst"]
            ?: "http://www.msftconnecttest.com/redirect"
        val loginUrl = lowered["login_url"]
            ?: lowered["link-login-only"]
            ?: defaultLogin

        val query = buildList {
            if (serial != null) add("serial" to serial)
            if (mac != null) add("client_mac" to mac)
            if (ip != null) add("client_ip" to ip)
            add("userurl" to userUrl)
            add("login_url" to loginUrl)
        }.joinToString("&") { (k, v) ->
            "${encode(k)}=${encode(v)}"
        }

        return "http://v1.awingconnect.vn/login?$query"
    }

    fun extractAwingRedirectUrl(
        html: String,
        baseUrl: String,
        defaultSerial: String?
    ): String? {
        if (html.isBlank()) return null

        awingUrlRegex.find(html)?.let { match ->
            return match.value.replace("&amp;", "&")
        }

        wifiInfoObjectRegex.find(html)?.let { match ->
            val map = linkedMapOf<String, String>()
            jsKvRegex.findAll(match.groupValues[1]).forEach { kv ->
                map[kv.groupValues[1]] = kv.groupValues[2]
            }
            buildAwingUrlFromParams(map, baseUrl, defaultSerial)?.let { return it }
        }

        val document = Jsoup.parse(html, baseUrl)
        for (div in document.select("div")) {
            val id = div.attr("id").lowercase()
            if (!id.startsWith("wi")) continue

            val attrs = linkedMapOf<String, String>()
            for (attr in div.attributes()) {
                if (attr.key.startsWith("data-")) {
                    attrs[attr.key.removePrefix("data-")] = attr.value
                }
            }
            buildAwingUrlFromParams(attrs, baseUrl, defaultSerial)?.let { return it }

            val text = div.text().trim()
            if (text.startsWith("{")) {
                val json = runCatching { JSONObject(text) }.getOrNull() ?: continue
                val map = linkedMapOf<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!json.isNull(key)) {
                        map[key] = json.optString(key, "")
                    }
                }
                buildAwingUrlFromParams(map, baseUrl, defaultSerial)?.let { return it }
            }
        }
        return null
    }

    fun parseHtmlForm(html: String, baseUrl: String): ParsedForm? {
        if (html.isBlank()) return null
        val document = Jsoup.parse(html, baseUrl)
        val form = document.selectFirst("form") ?: return null
        val method = form.attr("method").trim().ifEmpty { "POST" }.uppercase()
        val rawAction = form.attr("action").trim()
        val actionUrl = if (rawAction.isEmpty()) baseUrl else resolveUrl(baseUrl, rawAction)

        val fields = linkedMapOf<String, String>()
        for (input in form.select("input")) {
            val name = input.attr("name")
            if (name.isEmpty()) continue
            val inputType = input.attr("type").trim().lowercase().ifEmpty { "text" }
            if (inputType == "hidden" || inputType == "text" || inputType == "password") {
                fields[name] = input.attr("value")
            }
        }
        return ParsedForm(method = method, actionUrl = actionUrl, fields = fields)
    }

    private fun encode(value: String): String {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    }
}
