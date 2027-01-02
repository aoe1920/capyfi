package com.aoe1920.capyfi.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aoe1920.capyfi.BuildConfig
import com.aoe1920.capyfi.R
import com.aoe1920.capyfi.core.ConnectionState
import com.aoe1920.capyfi.core.ConnectivityProbe
import com.aoe1920.capyfi.core.DefaultConfig
import com.aoe1920.capyfi.core.LogCategory
import com.aoe1920.capyfi.core.NetworkClientFactory
import com.aoe1920.capyfi.core.ProfileAuthenticator
import com.aoe1920.capyfi.core.RateLimiter
import com.aoe1920.capyfi.core.ServiceSnapshot
import com.aoe1920.capyfi.data.LogStore
import com.aoe1920.capyfi.data.PreferencesStore
import com.aoe1920.capyfi.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.Dns
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class CapyFiService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: PreferencesStore
    private lateinit var logStore: LogStore
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var powerManager: PowerManager
    private val rateLimiter = RateLimiter()
    private val checkMutex = Mutex()
    private var monitorJob: Job? = null
    private var wifiNetwork: Network? = null
    private var cachedSsid: String? = null
    private var callbackRegistered = false
    private var lastTriggerMs = 0L
    private var lastTriggerKey = ""
    private var lastNetworkValidated: Boolean? = null
    private var lastCaptivePortal: Boolean? = null
    private var transientRetryUntilMs = 0L
    private var lastTransientLogMs = 0L
    private var lastPortalUrl: String? = null
    private val dnsCache = ConcurrentHashMap<String, List<InetAddress>>().apply {
        runCatching {
            put("v1.awingconnect.vn", listOf(InetAddress.getByName("1.52.48.205")))
        }
    }

    private val networkCallback = buildNetworkCallback()

    private fun buildNetworkCallback(): ConnectivityManager.NetworkCallback {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) = handleWifiAvailable(network)
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                    handleWifiCapabilitiesChanged(network, networkCapabilities)
                override fun onLost(network: Network) = handleWifiLost(network)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = handleWifiAvailable(network)
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                    handleWifiCapabilitiesChanged(network, networkCapabilities)
                override fun onLost(network: Network) = handleWifiLost(network)
            }
        }
    }

    private fun handleWifiAvailable(network: Network) {
        wifiNetwork = network
        val ssid = WifiHelper.getCurrentSsid(this, network)
        cachedSsid = ssid
        val caps = connectivityManager.getNetworkCapabilities(network)
        lastNetworkValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        lastCaptivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        rateLimiter.resetAllFailures()
        triggerImmediateCheckIfNeeded("$network|${ssid.orEmpty()}")
    }

    private fun handleWifiCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
        val newSsid = WifiHelper.extractSsid(caps)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isCaptive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val connectivityDropped = (lastNetworkValidated == true && !isValidated) ||
            (lastCaptivePortal == false && isCaptive)
        val changed = wifiNetwork != network ||
            (newSsid != null && newSsid != cachedSsid) ||
            connectivityDropped
        wifiNetwork = network
        lastNetworkValidated = isValidated
        lastCaptivePortal = isCaptive
        if (newSsid != null) {
            cachedSsid = newSsid
        }
        if (changed) {
            rateLimiter.resetAllFailures()
            triggerImmediateCheckIfNeeded("$network|${cachedSsid.orEmpty()}|$isValidated|$isCaptive")
        }
    }

    private fun triggerImmediateCheckIfNeeded(key: String) {
        val now = System.currentTimeMillis()
        if (key == lastTriggerKey && now - lastTriggerMs < 1500L) return
        lastTriggerKey = key
        lastTriggerMs = now
        triggerImmediateCheck()
    }

    private fun handleWifiLost(network: Network) {
        if (wifiNetwork == network) {
            wifiNetwork = null
            cachedSsid = null
            lastNetworkValidated = null
            lastCaptivePortal = null
            transientRetryUntilMs = 0L
            lastPortalUrl = null
            updateSnapshot(
                _snapshot.value.copy(
                    state = if (prefs.paused) ConnectionState.PAUSED else ConnectionState.DISCONNECTED,
                    activeSsid = null,
                    activeProfileId = null,
                    lastCheckedMs = System.currentTimeMillis()
                )
            )
            refreshNotification()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PreferencesStore(this)
        logStore = LogStore.getInstance(this)
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        ensureNotificationChannel()
        wifiNetwork = WifiHelper.findWifiNetwork(this)
        cachedSsid = WifiHelper.getCurrentSsid(this, wifiNetwork)
        if (!prefs.paused && wifiNetwork != null) {
            updateSnapshot(
                _snapshot.value.copy(
                    state = ConnectionState.CHECKING,
                    activeSsid = cachedSsid
                )
            )
        }
        startForeground(NOTIFICATION_ID, buildNotification(_snapshot.value))

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        runCatching {
            connectivityManager.registerNetworkCallback(request, networkCallback)
            callbackRegistered = true
        }
        startLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                prefs.paused = true
                updateSnapshot(_snapshot.value.copy(state = ConnectionState.PAUSED))
                logStore.append("Đã tạm dừng", "Tạm ngưng tự kiểm tra kết nối", LogCategory.SKIPPED)
                refreshNotification()
                requestTileUpdate(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                prefs.paused = false
                rateLimiter.resetAllFailures()
                triggerImmediateCheck()
                requestTileUpdate(this)
            }
            ACTION_CHECK_NOW -> {
                rateLimiter.resetAllFailures()
                triggerImmediateCheck()
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return if (prefs.autoStart && !prefs.paused) START_STICKY else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (prefs.autoStart && !prefs.paused) {
            val restartIntent = Intent(applicationContext, CapyFiService::class.java).apply {
                action = ACTION_START
            }
            val pendingIntent = PendingIntent.getService(
                applicationContext,
                99,
                restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 1500L,
                pendingIntent
            )
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        if (callbackRegistered) {
            runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
            callbackRegistered = false
        }
        serviceScope.cancel()
        requestTileUpdate(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startLoop() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (isActive) {
                runCheckCycle(force = false)
                delay(DefaultConfig.POLL_INTERVAL_MS)
            }
        }
    }

    private fun triggerImmediateCheck() {
        serviceScope.launch {
            withShortWakeLock {
                runCheckCycle(force = true)
            }
        }
    }

    private inline fun <T> withShortWakeLock(timeoutMs: Long = RECONNECT_WAKELOCK_MS, block: () -> T): T {
        val wakeLock = runCatching {
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }.getOrNull()
        return try {
            block()
        } finally {
            if (wakeLock != null && wakeLock.isHeld) {
                runCatching { wakeLock.release() }
            }
        }
    }

    private suspend fun runCheckCycle(force: Boolean) {
        if (!force && !checkMutex.tryLock()) return
        if (force) checkMutex.lock()
        try {
            runCheckCycleLocked(force)
        } finally {
            checkMutex.unlock()
        }
    }

    private fun runCheckCycleLocked(force: Boolean) {
        if (prefs.paused) {
            val currentNet = wifiNetwork ?: WifiHelper.findWifiNetwork(this)
            val ssid = currentNet?.let { WifiHelper.getCurrentSsid(this, it) ?: cachedSsid }
            val profiles = DefaultConfig.PROFILES.map {
                it.copy(enabled = prefs.isProfileEnabled(it.id))
            }
            val matched = DefaultConfig.matchProfile(ssid, profiles)
            updateSnapshot(
                _snapshot.value.copy(
                    state = ConnectionState.PAUSED,
                    activeSsid = ssid,
                    activeProfileId = matched?.id
                )
            )
            refreshNotification()
            return
        }

        val currentNetwork = wifiNetwork ?: WifiHelper.findWifiNetwork(this)
        if (currentNetwork == null) {
            cachedSsid = null
            updateSnapshot(
                _snapshot.value.copy(
                    state = ConnectionState.DISCONNECTED,
                    activeSsid = null,
                    activeProfileId = null,
                    lastCheckedMs = System.currentTimeMillis()
                )
            )
            refreshNotification()
            return
        }
        wifiNetwork = currentNetwork

        val ssid = WifiHelper.getCurrentSsid(this, currentNetwork) ?: cachedSsid
        if (ssid != null) cachedSsid = ssid
        val profiles = DefaultConfig.PROFILES.map {
            it.copy(enabled = prefs.isProfileEnabled(it.id))
        }
        var matched = DefaultConfig.matchProfile(ssid, profiles)
        val socketFactory = currentNetwork.socketFactory
        val wifiOnlyDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                runCatching {
                    val addrs = currentNetwork.getAllByName(hostname)
                    if (addrs.isNotEmpty()) return addrs.toList()
                }
                runCatching { Thread.sleep(250L) }
                val retry = currentNetwork.getAllByName(hostname)
                if (retry.isNotEmpty()) return retry.toList()
                throw java.net.UnknownHostException("Wi-Fi DNS failed for $hostname")
            }
        }
        val authDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val key = hostname.lowercase()
                runCatching {
                    val addrs = currentNetwork.getAllByName(hostname)
                    if (addrs.isNotEmpty()) {
                        val list = addrs.toList()
                        dnsCache[key] = list
                        return list
                    }
                }
                runCatching { Thread.sleep(250L) }
                runCatching {
                    val addrs = currentNetwork.getAllByName(hostname)
                    if (addrs.isNotEmpty()) {
                        val list = addrs.toList()
                        dnsCache[key] = list
                        return list
                    }
                }
                findFallbackDnsNetworks(currentNetwork).forEach { fallbackNet ->
                    runCatching {
                        val addrs = fallbackNet.getAllByName(hostname)
                        if (addrs.isNotEmpty()) {
                            val list = addrs.toList()
                            dnsCache[key] = list
                            return list
                        }
                    }
                }
                val previousBound = connectivityManager.boundNetworkForProcess
                runCatching { connectivityManager.bindProcessToNetwork(null) }
                try {
                    runCatching {
                        val addrs = Dns.SYSTEM.lookup(hostname)
                        if (addrs.isNotEmpty()) {
                            dnsCache[key] = addrs
                            return addrs
                        }
                    }
                } finally {
                    runCatching { connectivityManager.bindProcessToNetwork(previousBound) }
                }
                dnsCache[key]?.takeIf { it.isNotEmpty() }?.let { return it }
                throw java.net.UnknownHostException("Unable to resolve host \"$hostname\"")
            }
        }

        if (force) {
            transientRetryUntilMs = 0L
            updateSnapshot(
                _snapshot.value.copy(
                    state = ConnectionState.CHECKING,
                    activeSsid = ssid,
                    activeProfileId = matched?.id
                )
            )
            refreshNotification()
        }

        val probe = ConnectivityProbe(
            client = NetworkClientFactory.createProbeClient(
                socketFactory = socketFactory,
                dns = wifiOnlyDns
            ),
            userAgent = "CapyFi-Android/${BuildConfig.VERSION_NAME}"
        )

        val previousBound = connectivityManager.boundNetworkForProcess
        runCatching { connectivityManager.bindProcessToNetwork(currentNetwork) }
        try {
            val result = probe.check()
            val now = System.currentTimeMillis()

            if (result.online) {
                val prevState = _snapshot.value.state
                transientRetryUntilMs = 0L
                lastPortalUrl = null
                rateLimiter.recordSuccess(matched?.id ?: "default")
                if (lastNetworkValidated == false || lastCaptivePortal == true) {
                    reportNetworkStatus(currentNetwork, true)
                }
                val isManaged = matched != null
                val nextState = if (isManaged) ConnectionState.CONNECTED else ConnectionState.STANDBY
                updateSnapshot(
                    ServiceSnapshot(
                        state = nextState,
                        activeSsid = ssid ?: matched?.subtitle,
                        activeProfileId = matched?.id,
                        lastCheckedMs = now,
                        lastLatencyMs = result.latencyMs,
                        lastDebugDetail = if (isManaged) {
                            "HTTP ${result.httpStatus ?: 204} OK (${result.latencyMs} ms)"
                        } else {
                            "Wi-Fi ngoài hồ sơ (HTTP ${result.httpStatus ?: 204})"
                        }
                    )
                )
                if (prevState != nextState || force) {
                    logStore.append(
                        title = if (isManaged) "Đã kết nối" else "Đang chờ",
                        detail = if (isManaged) {
                            ssid ?: matched?.title ?: "Wi-Fi"
                        } else {
                            ssid?.let { "$it · Ngoài hồ sơ" } ?: "Wi-Fi ngoài hồ sơ"
                        },
                        category = if (isManaged) LogCategory.CONNECTED else LogCategory.SKIPPED,
                        latencyMs = result.latencyMs
                    )
                }
                refreshNotification()
                return
            }

            if (matched == null && result.captiveDetected) {
                matched = DefaultConfig.matchProfileByRedirectUrl(result.redirectUrl, profiles)
            }

            if (matched == null) {
                updateSnapshot(
                    _snapshot.value.copy(
                        state = ConnectionState.STANDBY,
                        activeSsid = ssid,
                        activeProfileId = null,
                        lastCheckedMs = now,
                        lastLatencyMs = result.latencyMs,
                        lastDebugDetail = "Không khớp hồ sơ Wi-Fi (HTTP ${result.httpStatus ?: "-"}, redirect=${result.redirectUrl ?: "-"})"
                    )
                )
                if (force) {
                    logStore.append(
                        title = if (ssid.isNullOrBlank()) "Chưa xác định tên Wi-Fi" else "Đang chờ",
                        detail = if (ssid.isNullOrBlank()) "Hãy bật Vị trí để đọc tên Wi-Fi" else "$ssid · Ngoài hồ sơ",
                        category = LogCategory.SKIPPED
                    )
                }
                refreshNotification()
                return
            }

            lastPortalUrl = result.redirectUrl?.takeIf { it.isNotBlank() } ?: matched.portalUrl

            if (!force && now < transientRetryUntilMs) {
                return
            }

            val decision = rateLimiter.canAttempt(matched.id, matched.cooldownSeconds)
            if (!force && !decision.allowed) {
                if (lastNetworkValidated == true) {
                    reportNetworkStatus(currentNetwork, false)
                }
                updateSnapshot(
                    _snapshot.value.copy(
                        state = ConnectionState.ERROR,
                        activeSsid = ssid ?: matched.subtitle,
                        activeProfileId = matched.id,
                        lastCheckedMs = now,
                        lastLatencyMs = result.latencyMs
                    )
                )
                refreshNotification()
                return
            }

            updateSnapshot(
                _snapshot.value.copy(
                    state = ConnectionState.RECONNECTING,
                    activeSsid = ssid ?: matched.subtitle,
                    activeProfileId = matched.id,
                    lastCheckedMs = now
                )
            )
            refreshNotification()

            val authenticator = ProfileAuthenticator(
                userAgent = "Mozilla/5.0 (Linux; Android) CapyFi/${BuildConfig.VERSION_NAME}",
                socketFactory = socketFactory,
                dns = authDns
            )
            var authResult = authenticator.authenticate(matched, result.redirectUrl)
            val postAuthProbe = ConnectivityProbe(
                client = NetworkClientFactory.createProbeClient(
                    socketFactory = socketFactory,
                    dns = authDns
                ),
                userAgent = "CapyFi-Android/${BuildConfig.VERSION_NAME}"
            )
            var afterAuth = postAuthProbe.check()
            if (authResult.success && !afterAuth.online) {
                repeat(4) {
                    runCatching { Thread.sleep(1200L) }
                    afterAuth = postAuthProbe.check()
                    if (afterAuth.online) return@repeat
                }
            }
            var usedWebViewFallback = false
            if (!afterAuth.online && (result.captiveDetected || authResult.httpStatus != null)) {
                val fallbackUrl = result.redirectUrl?.takeIf { it.isNotBlank() } ?: matched.portalUrl
                val webResult = HeadlessWebViewAuth.tryAuthenticate(this, fallbackUrl)
                if (webResult.attempted) {
                    usedWebViewFallback = true
                    var webProbe = postAuthProbe.check()
                    if (!webProbe.online && webResult.submitted) {
                        repeat(3) {
                            runCatching { Thread.sleep(1200L) }
                            webProbe = postAuthProbe.check()
                            if (webProbe.online) return@repeat
                        }
                    }
                    afterAuth = webProbe
                    authResult = authResult.copy(
                        success = authResult.success || webProbe.online,
                        detail = "${authResult.detail} | ${webResult.detail}"
                    )
                }
            }
            val finishTime = System.currentTimeMillis()

            if (afterAuth.online) {
                transientRetryUntilMs = 0L
                lastPortalUrl = null
                rateLimiter.recordSuccess(matched.id)
                reportNetworkStatus(currentNetwork, true)
                updateSnapshot(
                    ServiceSnapshot(
                        state = ConnectionState.CONNECTED,
                        activeSsid = ssid ?: matched.subtitle,
                        activeProfileId = matched.id,
                        lastCheckedMs = finishTime,
                        lastLatencyMs = afterAuth.latencyMs,
                        lastDebugDetail = authResult.detail
                    )
                )
                logStore.append(
                    title = "Tự kết nối lại thành công",
                    detail = if (usedWebViewFallback) {
                        "${ssid ?: matched.title} · WebView"
                    } else {
                        ssid ?: matched.title
                    },
                    category = LogCategory.CONNECTED,
                    latencyMs = afterAuth.latencyMs
                )
            } else {
                val isTransientNoPortal = !result.captiveDetected &&
                    !authResult.success &&
                    authResult.httpStatus == null
                if (isTransientNoPortal) {
                    transientRetryUntilMs = finishTime + TRANSIENT_RETRY_MS
                    updateSnapshot(
                        ServiceSnapshot(
                            state = ConnectionState.ERROR,
                            activeSsid = ssid ?: matched.subtitle,
                            activeProfileId = matched.id,
                            lastCheckedMs = finishTime,
                            lastLatencyMs = afterAuth.latencyMs,
                            lastDebugDetail = authResult.detail
                        )
                    )
                    if (finishTime - lastTransientLogMs >= 60_000L || force) {
                        lastTransientLogMs = finishTime
                        logStore.append(
                            title = "Chưa có phản hồi mạng (thử lại sau 12s)",
                            detail = "${ssid ?: matched.title} · ${authResult.detail}",
                            category = LogCategory.ERROR
                        )
                    }
                } else {
                    transientRetryUntilMs = 0L
                    val waitSec = rateLimiter.recordFailure(matched.id, matched.cooldownSeconds).toInt()
                    val failureReason = if (authResult.success) {
                        "Đã gửi đăng nhập nhưng chưa có Internet (HTTP ${afterAuth.httpStatus ?: "-"} · ${authResult.detail})"
                    } else {
                        authResult.detail
                    }
                    updateSnapshot(
                        ServiceSnapshot(
                            state = ConnectionState.ERROR,
                            activeSsid = ssid ?: matched.subtitle,
                            activeProfileId = matched.id,
                            lastCheckedMs = finishTime,
                            lastLatencyMs = afterAuth.latencyMs,
                            lastDebugDetail = failureReason
                        )
                    )
                    logStore.append(
                        title = "Đăng nhập thất bại (chờ ${waitSec}s)",
                        detail = "${ssid ?: matched.title} · $failureReason",
                        category = LogCategory.ERROR
                    )
                }
            }
            refreshNotification()
        } finally {
            runCatching { connectivityManager.bindProcessToNetwork(previousBound) }
        }
    }

    private fun reportNetworkStatus(network: Network, hasConnectivity: Boolean) {
        runCatching {
            connectivityManager.reportNetworkConnectivity(network, hasConnectivity)
        }
    }

    private fun findFallbackDnsNetworks(exclude: Network): List<Network> {
        @Suppress("DEPRECATION")
        return connectivityManager.allNetworks.filter { candidate ->
            if (candidate == exclude) return@filter false
            val caps = connectivityManager.getNetworkCapabilities(candidate) ?: return@filter false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Trạng thái kết nối",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Hiển thị trạng thái CapyFi khi đang chạy nền"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun refreshNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(_snapshot.value))
        requestTileUpdate(this)
    }

    private fun buildNotification(snap: ServiceSnapshot): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseOrResumeIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CapyFiService::class.java).apply {
                action = if (snap.state == ConnectionState.PAUSED) ACTION_RESUME else ACTION_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val checkIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, CapyFiService::class.java).apply {
                action = ACTION_CHECK_NOW
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = when (snap.state) {
            ConnectionState.CONNECTED -> "Đã kết nối · ${snap.activeSsid ?: "Wi-Fi"}"
            ConnectionState.STANDBY -> "Đang chờ · ${snap.activeSsid ?: "Wi-Fi ngoài hồ sơ"}"
            ConnectionState.CHECKING -> "Đang kiểm tra kết nối..."
            ConnectionState.RECONNECTING -> "Đang tự kết nối lại..."
            ConnectionState.PAUSED -> "Đã tạm dừng"
            ConnectionState.ERROR -> "Chưa thể đăng nhập · ${snap.activeSsid ?: "Wi-Fi"}"
            ConnectionState.DISCONNECTED -> "Đang chờ kết nối Wi-Fi"
        }

        val toggleLabel = if (snap.state == ConnectionState.PAUSED) "Tiếp tục" else "Tạm dừng"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_capyfi)
            .setContentTitle("CapyFi")
            .setContentText(contentText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, toggleLabel, pauseOrResumeIntent)
            .addAction(0, "Kiểm tra lại", checkIntent)

        val portalFallback = lastPortalUrl
        if (snap.state == ConnectionState.ERROR && !portalFallback.isNullOrBlank()) {
            val openPortalIntent = PendingIntent.getActivity(
                this,
                3,
                Intent(Intent.ACTION_VIEW, Uri.parse(portalFallback))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Đăng nhập", openPortalIntent)
        }

        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "capyfi_status"
        const val NOTIFICATION_ID = 1001
        const val TRANSIENT_RETRY_MS = 12_000L
        const val RECONNECT_WAKELOCK_MS = 25_000L
        const val WAKELOCK_TAG = "CapyFi:ReconnectWakeLock"
        const val ACTION_START = "com.aoe1920.capyfi.START"
        const val ACTION_PAUSE = "com.aoe1920.capyfi.PAUSE"
        const val ACTION_RESUME = "com.aoe1920.capyfi.RESUME"
        const val ACTION_CHECK_NOW = "com.aoe1920.capyfi.CHECK_NOW"
        const val ACTION_STOP = "com.aoe1920.capyfi.STOP"

        private val _snapshot = MutableStateFlow(ServiceSnapshot())
        val snapshot: StateFlow<ServiceSnapshot> = _snapshot.asStateFlow()

        fun updateSnapshot(next: ServiceSnapshot) {
            _snapshot.value = next
        }

        fun startOrAction(context: Context, action: String) {
            val prefs = PreferencesStore(context)
            if (action == ACTION_START && prefs.paused) {
                updateSnapshot(
                    _snapshot.value.copy(
                        state = ConnectionState.PAUSED,
                        activeSsid = WifiHelper.getCurrentSsid(context)
                    )
                )
                return
            }
            val intent = Intent(context, CapyFiService::class.java).apply { this.action = action }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }

        fun requestTileUpdate(context: Context) {
            runCatching {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, CapyFiTileService::class.java)
                )
            }
        }
    }
}
