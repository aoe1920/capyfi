package com.aoe1920.capyfi.core

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val key = url.host.lowercase()
        val list = store.getOrPut(key) { mutableListOf() }
        synchronized(list) {
            cookies.forEach { incoming ->
                list.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
                if (incoming.expiresAt > System.currentTimeMillis()) {
                    list.add(incoming)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()
        store.values.forEach { list ->
            synchronized(list) {
                list.removeAll { it.expiresAt <= now }
                list.forEach { cookie ->
                    if (cookie.matches(url)) {
                        result.add(cookie)
                    }
                }
            }
        }
        return result
    }
}

object NetworkClientFactory {
    fun createProbeClient(
        timeoutMs: Long = DefaultConfig.PROBE_TIMEOUT_MS,
        socketFactory: SocketFactory? = null,
        dns: Dns? = null
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .apply {
                if (socketFactory != null) {
                    socketFactory(socketFactory)
                }
                if (dns != null) {
                    dns(dns)
                }
            }
            .build()
    }

    fun createAuthClient(
        timeoutSeconds: Long,
        socketFactory: SocketFactory? = null,
        dns: Dns? = null
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .cookieJar(InMemoryCookieJar())
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .apply {
                if (socketFactory != null) {
                    socketFactory(socketFactory)
                }
                if (dns != null) {
                    dns(dns)
                }
            }
            .build()
    }
}

class ConnectivityProbe(
    private val endpoints: List<ProbeEndpoint> = listOf(
        DefaultConfig.PRIMARY_PROBE,
        DefaultConfig.FALLBACK_PROBE,
        DefaultConfig.CAPTIVE_PROBE
    ),
    private val client: OkHttpClient = NetworkClientFactory.createProbeClient(),
    private val userAgent: String = "CapyFi-Android/1.0.5"
) {
    fun check(): ProbeResult {
        var lastError: ProbeResult? = null
        for (endpoint in endpoints) {
            val result = checkEndpoint(endpoint)
            if (result.online || result.captiveDetected) {
                return result
            }
            lastError = result
        }
        return lastError ?: ProbeResult(online = false, captiveDetected = false)
    }

    private fun checkEndpoint(endpoint: ProbeEndpoint): ProbeResult {
        val started = System.nanoTime()
        val request = Request.Builder()
            .url(endpoint.url)
            .header("User-Agent", userAgent)
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .get()
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val status = response.code
                val location = response.header("Location")
                if (status in 300..399) {
                    val target = location?.let { HtmlUtils.resolveUrl(endpoint.url, it) }
                    return ProbeResult(
                        online = false,
                        captiveDetected = true,
                        httpStatus = status,
                        redirectUrl = target,
                        latencyMs = elapsedMs(started)
                    )
                }

                val body = response.body?.string().orEmpty()
                val latency = elapsedMs(started)

                if (status == endpoint.expectedStatus) {
                    val expectedBody = endpoint.expectedBody
                    if (!expectedBody.isNullOrEmpty() && !body.contains(expectedBody)) {
                        val redirect = HtmlUtils.extractHtmlRedirect(body, endpoint.url)
                            ?: endpoint.url
                        return ProbeResult(
                            online = false,
                            captiveDetected = true,
                            httpStatus = status,
                            redirectUrl = redirect,
                            latencyMs = latency
                        )
                    }
                    return ProbeResult(
                        online = true,
                        captiveDetected = false,
                        httpStatus = status,
                        latencyMs = latency
                    )
                }

                HtmlUtils.extractHtmlRedirect(body, endpoint.url)?.let { redirect ->
                    return ProbeResult(
                        online = false,
                        captiveDetected = true,
                        httpStatus = status,
                        redirectUrl = redirect,
                        latencyMs = latency
                    )
                }

                if (status == 200 && endpoint.expectedStatus == 204) {
                    return ProbeResult(
                        online = false,
                        captiveDetected = true,
                        httpStatus = status,
                        redirectUrl = endpoint.url,
                        latencyMs = latency
                    )
                }

                ProbeResult(
                    online = false,
                    captiveDetected = false,
                    httpStatus = status,
                    latencyMs = latency
                )
            }
        } catch (_: Exception) {
            ProbeResult(
                online = false,
                captiveDetected = false,
                latencyMs = elapsedMs(started)
            )
        }
    }

    private fun elapsedMs(startedNanos: Long): Long {
        return ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
    }
}

class ProfileAuthenticator(
    private val userAgent: String = "Mozilla/5.0 (Linux; Android) CapyFi/1.0.5",
    private val socketFactory: SocketFactory? = null,
    private val dns: Dns? = null
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val emptyBody = ByteArray(0).toRequestBody(null, 0, 0)

    fun authenticate(profile: ProfileConfig, redirectUrl: String? = null): AuthResult {
        val client = NetworkClientFactory.createAuthClient(
            timeoutSeconds = profile.timeoutSeconds,
            socketFactory = socketFactory,
            dns = dns
        )
        return when (profile.strategy) {
            ProfileStrategy.HCMUS_WIFI -> authenticateHcmus(client, profile, redirectUrl)
            ProfileStrategy.KTX_AWING -> authenticateKtxAwing(client, profile, redirectUrl)
            ProfileStrategy.GENERIC_FORM -> authenticateGenericForm(client, profile, redirectUrl)
        }
    }

    private fun resolveTargetUrl(profile: ProfileConfig, redirectUrl: String?): String {
        return if (!redirectUrl.isNullOrBlank()) redirectUrl.trim() else profile.portalUrl
    }

    private fun resolveHcmusLogonUrl(profile: ProfileConfig, targetUrl: String): String? {
        if (profile.submitUrl.isNotBlank()) return profile.submitUrl.trim()
        val origin = HtmlUtils.extractOrigin(targetUrl) ?: return null
        val path = profile.logonPath.ifBlank { "/api/captiveportal/access/logon/" }
        return HtmlUtils.resolveUrl(origin, path)
    }

    private fun authenticateHcmus(
        client: OkHttpClient,
        profile: ProfileConfig,
        redirectUrl: String?
    ): AuthResult {
        val target = resolveTargetUrl(profile, redirectUrl)
        val logonUrl = resolveHcmusLogonUrl(profile, target)
            ?: return AuthResult(success = false, detail = "Invalid HCMUS portal URL: $target")

        val payload = linkedMapOf("user" to "", "password" to "")
        payload.putAll(profile.extraPayload)
        val formBuilder = FormBody.Builder()
        payload.forEach { (k, v) -> formBuilder.add(k, v) }

        val request = Request.Builder()
            .url(logonUrl)
            .header("User-Agent", userAgent)
            .header("Referer", target)
            .header("X-Requested-With", "XMLHttpRequest")
            .post(formBuilder.build())
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val status = response.code
                val body = response.body?.string().orEmpty()
                val clientState = runCatching {
                    JSONObject(body).optString("clientState", "").uppercase()
                }.getOrDefault("")
                if (status == 200 && clientState == "AUTHORIZED") {
                    AuthResult(
                        success = true,
                        httpStatus = status,
                        detail = "OPNsense clientState=AUTHORIZED via $logonUrl"
                    )
                } else {
                    AuthResult(
                        success = false,
                        httpStatus = status,
                        detail = "OPNsense HTTP $status, clientState=${clientState.ifEmpty { "None" }}"
                    )
                }
            }
        } catch (e: Exception) {
            AuthResult(success = false, detail = "HCMUS logon POST failed: ${e.message}")
        }
    }

    private fun authenticateGenericForm(
        client: OkHttpClient,
        profile: ProfileConfig,
        redirectUrl: String?
    ): AuthResult {
        var currentUrl = resolveTargetUrl(profile, redirectUrl)
        var finalUrl = currentUrl
        var finalBody = ""
        var finalStatus = 0

        for (ignored in 0 until 4) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", userAgent)
                .get()
                .build()
            try {
                client.newCall(req).execute().use { response ->
                    finalStatus = response.code
                    finalUrl = response.request.url.toString()
                    if (finalStatus >= 400) {
                        return AuthResult(
                            success = false,
                            httpStatus = finalStatus,
                            detail = "GET returned HTTP $finalStatus"
                        )
                    }
                    finalBody = response.body?.string().orEmpty()
                }
            } catch (e: Exception) {
                return AuthResult(success = false, detail = "GET failed: ${e.message}")
            }

            val next = HtmlUtils.extractHtmlRedirect(finalBody, finalUrl)
            if (next != null && next != finalUrl) {
                currentUrl = next
            } else {
                break
            }
        }

        val parsedForm = HtmlUtils.parseHtmlForm(finalBody, finalUrl)
            ?: return AuthResult(
                success = false,
                httpStatus = finalStatus,
                detail = "No HTML form found at $finalUrl"
            )

        return submitForm(client, profile, parsedForm, finalUrl, "generic")
    }

    private fun authenticateKtxAwing(
        client: OkHttpClient,
        profile: ProfileConfig,
        redirectUrl: String?
    ): AuthResult {
        val defaultSerial = profile.defaultSerial.takeIf { it.isNotBlank() }
        var currentUrl = resolveTargetUrl(profile, redirectUrl)
        var finalUrl = currentUrl
        var finalBody = ""
        var finalStatus = 0

        for (ignored in 0 until 4) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", userAgent)
                .get()
                .build()
            try {
                client.newCall(req).execute().use { response ->
                    finalStatus = response.code
                    finalUrl = response.request.url.toString()
                    if (finalStatus >= 400) {
                        return AuthResult(
                            success = false,
                            httpStatus = finalStatus,
                            detail = "GET returned HTTP $finalStatus"
                        )
                    }
                    finalBody = response.body?.string().orEmpty()
                }
            } catch (e: Exception) {
                return AuthResult(success = false, detail = "GET failed: ${e.message}")
            }

            var next = HtmlUtils.extractHtmlRedirect(finalBody, finalUrl)
            if (next == null && !finalUrl.lowercase().contains("awingconnect.vn")) {
                next = HtmlUtils.extractAwingRedirectUrl(finalBody, finalUrl, defaultSerial)
            }
            if (next != null && next != finalUrl) {
                currentUrl = next
            } else {
                break
            }
        }

        var form = HtmlUtils.parseHtmlForm(finalBody, finalUrl)
        var ajaxErr: String? = null
        if (form == null && finalUrl.lowercase().contains("awingconnect.vn")) {
            val fetched = fetchAwingCampaignForm(client, finalUrl)
            form = fetched.getOrNull()
            ajaxErr = fetched.exceptionOrNull()?.message
        }

        if (form == null) {
            val detail = if (ajaxErr != null) {
                "Awing AJAX flow failed at $finalUrl: $ajaxErr"
            } else {
                "No static HTML form found at $finalUrl"
            }
            return AuthResult(success = false, httpStatus = finalStatus, detail = detail)
        }

        return submitForm(client, profile, form, finalUrl, "Awing")
    }

    private fun extractAuthenForm(dto: JSONObject, pageUrl: String): ParsedForm? {
        val ctx = dto.optJSONObject("captiveContext") ?: return null
        val contentForm = ctx.optString("contentAuthenForm", "")
        if (contentForm.isNotEmpty()) {
            HtmlUtils.parseHtmlForm(contentForm, pageUrl)?.let { return it }
        }
        val loginHtml = ctx.optJSONObject("campaignData")?.optString("loginHtml", "").orEmpty()
        if (loginHtml.isNotEmpty()) {
            return HtmlUtils.parseHtmlForm(loginHtml, pageUrl)
        }
        return null
    }

    private fun fetchAwingCampaignForm(client: OkHttpClient, pageUrl: String): Result<ParsedForm> {
        val origin = HtmlUtils.extractOrigin(pageUrl)
            ?: return Result.failure(IllegalArgumentException("Invalid Awing URL: $pageUrl"))

        val verifyReq = Request.Builder()
            .url("$origin/Home/VerifyUrl")
            .header("User-Agent", userAgent)
            .header("Referer", pageUrl)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(emptyBody)
            .build()

        val verifyDto = try {
            client.newCall(verifyReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("VerifyUrl HTTP ${resp.code}"))
                }
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("VerifyUrl failed: ${e.message}"))
        }

        var captiveDto = JSONObject()
            .put("token", verifyDto.opt("token") ?: JSONObject.NULL)
            .put("captiveContext", verifyDto.opt("captiveContext") ?: JSONObject.NULL)

        extractAuthenForm(captiveDto, pageUrl)?.let { return Result.success(it) }

        val customerReq = Request.Builder()
            .url("$origin/Content/GetCustomer")
            .header("User-Agent", userAgent)
            .header("Referer", pageUrl)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(captiveDto.toString().toRequestBody(jsonMediaType))
            .build()

        runCatching {
            client.newCall(customerReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val custDto = JSONObject(resp.body?.string().orEmpty())
                if (custDto.has("captiveContext") && !custDto.isNull("captiveContext")) {
                    val token = if (custDto.has("token") && !custDto.isNull("token")) {
                        custDto.opt("token")
                    } else {
                        captiveDto.opt("token") ?: JSONObject.NULL
                    }
                    captiveDto = JSONObject()
                        .put("token", token)
                        .put("captiveContext", custDto.opt("captiveContext"))
                    extractAuthenForm(captiveDto, pageUrl)?.let { return Result.success(it) }
                }
            }
        }

        val customer = captiveDto.optJSONObject("captiveContext")
            ?.optJSONObject("customer")
            ?: JSONObject()
        val campaignPayload = JSONObject()
            .put("captiveContextDTO", captiveDto)
            .put("updateCustomerFlag", false)
            .put("customer", customer)

        val campaignReq = Request.Builder()
            .url("$origin/Content/GetCampaignHtml")
            .header("User-Agent", userAgent)
            .header("Referer", pageUrl)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(campaignPayload.toString().toRequestBody(jsonMediaType))
            .build()

        val campDto = try {
            client.newCall(campaignReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("GetCampaignHtml HTTP ${resp.code}"))
                }
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("GetCampaignHtml failed: ${e.message}"))
        }

        return extractAuthenForm(campDto, pageUrl)
            ?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("No <form> found in contentAuthenForm or loginHtml"))
    }

    private fun submitForm(
        client: OkHttpClient,
        profile: ProfileConfig,
        parsedForm: ParsedForm,
        refererUrl: String,
        label: String
    ): AuthResult {
        if (profile.countdownSeconds > 0.0) {
            runCatching { Thread.sleep((profile.countdownSeconds * 1000.0).toLong()) }
        }

        val submitUrl = profile.submitUrl.trim().ifEmpty { parsedForm.actionUrl }
        val method = profile.method.trim().ifEmpty { parsedForm.method }.uppercase()
        val mergedFields = linkedMapOf<String, String>()
        mergedFields.putAll(parsedForm.fields)
        mergedFields.putAll(profile.extraPayload)

        val request = if (method == "GET") {
            val httpUrlBuilder = submitUrl.toHttpUrlOrNull()?.newBuilder()
                ?: return AuthResult(success = false, detail = "Invalid submit URL: $submitUrl")
            mergedFields.forEach { (k, v) -> httpUrlBuilder.addQueryParameter(k, v) }
            Request.Builder()
                .url(httpUrlBuilder.build())
                .header("User-Agent", userAgent)
                .header("Referer", refererUrl)
                .get()
                .build()
        } else {
            val formBuilder = FormBody.Builder()
            mergedFields.forEach { (k, v) -> formBuilder.add(k, v) }
            Request.Builder()
                .url(submitUrl)
                .header("User-Agent", userAgent)
                .header("Referer", refererUrl)
                .post(formBuilder.build())
                .build()
        }

        return try {
            client.newCall(request).execute().use { response ->
                val status = response.code
                AuthResult(
                    success = status in 200..399,
                    httpStatus = status,
                    detail = "Submitted $label form to $submitUrl"
                )
            }
        } catch (e: Exception) {
            AuthResult(success = false, detail = "Submit failed: ${e.message}")
        }
    }
}
