package com.aoe1920.capyfi.core

enum class ProfileStrategy {
    HCMUS_WIFI,
    KTX_AWING,
    GENERIC_FORM
}

data class ProbeEndpoint(
    val url: String,
    val expectedStatus: Int,
    val expectedBody: String? = null
)

data class ProfileConfig(
    val id: String,
    val title: String,
    val subtitle: String,
    val ssids: List<String>,
    val portalUrl: String,
    val strategy: ProfileStrategy,
    val cooldownSeconds: Long = 60L,
    val timeoutSeconds: Long = 15L,
    val method: String = "POST",
    val submitUrl: String = "",
    val logonPath: String = "/api/captiveportal/access/logon/",
    val defaultSerial: String = "",
    val countdownSeconds: Double = 0.0,
    val extraPayload: Map<String, String> = emptyMap(),
    val enabled: Boolean = true
)

object DefaultConfig {
    const val POLL_INTERVAL_MS = 5000L
    const val MIN_COOLDOWN_SECONDS = 60L
    const val MAX_BACKOFF_SECONDS = 900L
    const val BACKOFF_MULTIPLIER = 2.0
    const val PROBE_TIMEOUT_MS = 2500L
    const val GITHUB_REPO = "aoe1920/capyfi"

    val PRIMARY_PROBE = ProbeEndpoint(
        url = "http://connectivitycheck.gstatic.com/generate_204",
        expectedStatus = 204
    )

    val FALLBACK_PROBE = ProbeEndpoint(
        url = "http://www.msftconnecttest.com/connecttest.txt",
        expectedStatus = 200,
        expectedBody = "Microsoft Connect Test"
    )

    val CAPTIVE_PROBE = ProbeEndpoint(
        url = "http://captive.apple.com/hotspot-detect.html",
        expectedStatus = 200,
        expectedBody = "Success"
    )

    val PROFILES = listOf(
        ProfileConfig(
            id = "hcmus_wifi",
            title = "HCMUS Wi-Fi",
            subtitle = "HCMUS-Student / HCMUS-Public",
            ssids = listOf("HCMUS-Student", "HCMUS-Public"),
            portalUrl = "http://10.232.0.1:8000/index.html",
            strategy = ProfileStrategy.HCMUS_WIFI,
            cooldownSeconds = 60L,
            timeoutSeconds = 15L,
            logonPath = "/api/captiveportal/access/logon/",
            extraPayload = mapOf("user" to "", "password" to "")
        ),
        ProfileConfig(
            id = "ktx_awing",
            title = "KTX Wi-Fi",
            subtitle = "Free Wi-MESH - Rescue",
            ssids = listOf("Free-Wifimesh", "Free Wi-MESH - Rescue"),
            portalUrl = "http://186.186.0.1/login",
            strategy = ProfileStrategy.KTX_AWING,
            cooldownSeconds = 60L,
            timeoutSeconds = 20L,
            defaultSerial = "CC:2D:E0:1C:00:65"
        )
    )

    fun matchProfile(ssid: String?, profiles: List<ProfileConfig>): ProfileConfig? {
        if (ssid.isNullOrBlank()) return null
        val normalized = ssid.trim().lowercase()
        return profiles.firstOrNull { profile ->
            profile.enabled && profile.ssids.any { it.trim().lowercase() == normalized }
        }
    }

    fun matchProfileByRedirectUrl(redirectUrl: String?, profiles: List<ProfileConfig>): ProfileConfig? {
        if (redirectUrl.isNullOrBlank()) return null
        val lowered = redirectUrl.trim().lowercase()
        return profiles.firstOrNull { profile ->
            if (!profile.enabled) return@firstOrNull false
            val portalHost = runCatching {
                java.net.URI(profile.portalUrl).host?.lowercase()
            }.getOrNull()
            when (profile.strategy) {
                ProfileStrategy.HCMUS_WIFI -> {
                    (portalHost != null && lowered.contains(portalHost)) ||
                        lowered.contains("/api/captiveportal/") ||
                        lowered.contains(":8000/index.html")
                }
                ProfileStrategy.KTX_AWING -> {
                    (portalHost != null && lowered.contains(portalHost)) ||
                        lowered.contains("awingconnect.vn")
                }
                ProfileStrategy.GENERIC_FORM -> {
                    portalHost != null && lowered.contains(portalHost)
                }
            }
        }
    }
}

data class ProbeResult(
    val online: Boolean,
    val captiveDetected: Boolean,
    val httpStatus: Int? = null,
    val redirectUrl: String? = null,
    val latencyMs: Long = 0L
)

data class AuthResult(
    val success: Boolean,
    val httpStatus: Int? = null,
    val detail: String = ""
)

data class ParsedForm(
    val method: String,
    val actionUrl: String,
    val fields: Map<String, String>
)

enum class ConnectionState {
    CONNECTED,
    STANDBY,
    CHECKING,
    RECONNECTING,
    PAUSED,
    DISCONNECTED,
    ERROR
}

enum class LogCategory {
    CONNECTED,
    SKIPPED,
    ERROR
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val title: String,
    val detail: String,
    val category: LogCategory,
    val latencyMs: Long? = null
)

data class UpdateInfo(
    val version: String,
    val tag: String,
    val notes: List<String>,
    val releaseUrl: String,
    val apkUrl: String,
    val sizeBytes: Long
)

data class ServiceSnapshot(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val activeSsid: String? = null,
    val activeProfileId: String? = null,
    val lastCheckedMs: Long? = null,
    val lastLatencyMs: Long? = null,
    val lastDebugDetail: String = ""
)
