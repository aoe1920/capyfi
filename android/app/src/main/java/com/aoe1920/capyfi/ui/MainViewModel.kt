package com.aoe1920.capyfi.ui

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aoe1920.capyfi.BuildConfig
import com.aoe1920.capyfi.core.ConnectionState
import com.aoe1920.capyfi.core.DefaultConfig
import com.aoe1920.capyfi.core.LogEntry
import com.aoe1920.capyfi.core.ProfileConfig
import com.aoe1920.capyfi.core.ServiceSnapshot
import com.aoe1920.capyfi.core.UpdateInfo
import com.aoe1920.capyfi.data.LogStore
import com.aoe1920.capyfi.data.PreferencesStore
import com.aoe1920.capyfi.service.CapyFiService
import com.aoe1920.capyfi.service.PermissionStatus
import com.aoe1920.capyfi.service.WifiHelper
import com.aoe1920.capyfi.updater.AppUpdater
import com.aoe1920.capyfi.updater.DownloadOutcome
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class UpdateUiState(
    val update: UpdateInfo? = null,
    val downloading: Boolean = false,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val error: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesStore(application)
    private val logStore = LogStore.getInstance(application)
    private val updater = AppUpdater(application)

    val snapshot: StateFlow<ServiceSnapshot> = CapyFiService.snapshot
    val logs: StateFlow<List<LogEntry>> = logStore.entries

    private val _profiles = MutableStateFlow(loadProfiles())
    val profiles: StateFlow<List<ProfileConfig>> = _profiles.asStateFlow()

    private val _autoStart = MutableStateFlow(prefs.autoStart)
    val autoStart: StateFlow<Boolean> = _autoStart.asStateFlow()

    private val _autoCheckUpdates = MutableStateFlow(prefs.autoCheckUpdates)
    val autoCheckUpdates: StateFlow<Boolean> = _autoCheckUpdates.asStateFlow()

    private val _permissions = MutableStateFlow(WifiHelper.checkPermissions(application))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _showPermissionsSheet = MutableStateFlow(false)
    val showPermissionsSheet: StateFlow<Boolean> = _showPermissionsSheet.asStateFlow()

    private val _showLicenseSheet = MutableStateFlow(false)
    val showLicenseSheet: StateFlow<Boolean> = _showLicenseSheet.asStateFlow()

    private val _showDebugSheet = MutableStateFlow(false)
    val showDebugSheet: StateFlow<Boolean> = _showDebugSheet.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateUiState())
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbar: SharedFlow<String> = _snackbar.asSharedFlow()

    private var versionTapCount = 0
    private var lastVersionTapMs = 0L

    init {
        refreshPermissions()
        if (!prefs.onboardingShown && !_permissions.value.allGranted) {
            prefs.onboardingShown = true
            _showPermissionsSheet.value = true
        }
        if (prefs.autoCheckUpdates) {
            checkForUpdates(force = false)
        }
        CapyFiService.startOrAction(application, CapyFiService.ACTION_START)
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        val prev = _permissions.value
        val next = WifiHelper.checkPermissions(ctx)
        _permissions.value = next
        if (!prefs.paused && next.locationGranted && !prev.locationGranted) {
            CapyFiService.startOrAction(ctx, CapyFiService.ACTION_CHECK_NOW)
        }
    }

    fun togglePause() {
        val ctx = getApplication<Application>()
        if (prefs.paused) {
            prefs.paused = false
            CapyFiService.startOrAction(ctx, CapyFiService.ACTION_RESUME)
            _snackbar.tryEmit("Đã tiếp tục tự kết nối")
        } else {
            prefs.paused = true
            CapyFiService.updateSnapshot(snapshot.value.copy(state = ConnectionState.PAUSED))
            CapyFiService.startOrAction(ctx, CapyFiService.ACTION_PAUSE)
            _snackbar.tryEmit("Đã tạm dừng tự kết nối")
        }
    }

    fun checkNow() {
        val ctx = getApplication<Application>()
        if (prefs.paused) {
            prefs.paused = false
        }
        CapyFiService.startOrAction(ctx, CapyFiService.ACTION_CHECK_NOW)
    }

    fun toggleProfile(profileId: String, enabled: Boolean) {
        prefs.setProfileEnabled(profileId, enabled)
        _profiles.value = loadProfiles()
    }

    fun setAutoStart(enabled: Boolean) {
        prefs.autoStart = enabled
        _autoStart.value = enabled
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        prefs.autoCheckUpdates = enabled
        _autoCheckUpdates.value = enabled
    }

    fun dismissPermissionsSheet() {
        _showPermissionsSheet.value = false
    }

    fun openLicenseSheet() {
        _showLicenseSheet.value = true
    }

    fun dismissLicenseSheet() {
        _showLicenseSheet.value = false
    }

    fun dismissDebugSheet() {
        _showDebugSheet.value = false
    }

    fun onVersionTap() {
        val now = System.currentTimeMillis()
        if (now - lastVersionTapMs > 1800L) {
            versionTapCount = 0
        }
        lastVersionTapMs = now
        versionTapCount++
        if (versionTapCount >= 5) {
            versionTapCount = 0
            _showDebugSheet.value = true
        }
    }

    fun shareLogs(items: List<LogEntry>) {
        val ctx = getApplication<Application>()
        if (items.isEmpty()) {
            _snackbar.tryEmit("Chưa có nhật ký để chia sẻ")
            return
        }
        val text = logStore.formatForClipboard(items)
        runCatching {
            val logsDir = File(ctx.cacheDir, "logs").apply { mkdirs() }
            val logFile = File(logsDir, "capyfi.log")
            logFile.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", logFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("capyfi.log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Chia sẻ nhật ký")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(chooser)
        }.onFailure {
            _snackbar.tryEmit("Không thể mở chia sẻ")
        }
    }

    fun clearLogs() {
        logStore.clear()
        _snackbar.tryEmit("Đã xóa nhật ký")
    }

    fun openGitHub() {
        val ctx = getApplication<Application>()
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://github.com/${DefaultConfig.GITHUB_REPO}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }

    fun checkForUpdates(force: Boolean) {
        viewModelScope.launch {
            val result = updater.checkForUpdate(force)
            result.onSuccess { info ->
                if (info != null) {
                    _updateState.value = UpdateUiState(update = info)
                } else if (force) {
                    _snackbar.tryEmit("Đang dùng phiên bản mới nhất (${BuildConfig.VERSION_NAME})")
                }
            }.onFailure {
                if (force) {
                    _snackbar.tryEmit("Không thể kiểm tra cập nhật")
                }
            }
        }
    }

    fun dismissUpdate() {
        val current = _updateState.value.update
        if (current != null) {
            updater.skipVersion(current.version)
        }
        _updateState.value = UpdateUiState()
    }

    fun startUpdateDownload() {
        val info = _updateState.value.update ?: return
        _updateState.value = _updateState.value.copy(
            downloading = true,
            progressPercent = 0,
            downloadedBytes = 0L,
            totalBytes = info.sizeBytes,
            error = null
        )
        viewModelScope.launch {
            when (val outcome = updater.downloadAndInstall(info.apkUrl) { pct, down, total ->
                _updateState.value = _updateState.value.copy(
                    progressPercent = pct,
                    downloadedBytes = down,
                    totalBytes = total
                )
            }) {
                DownloadOutcome.StartedInstall -> {
                    _updateState.value = _updateState.value.copy(
                        downloading = false,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        error = null
                    )
                }
                DownloadOutcome.NeedsInstallPermission -> {
                    _updateState.value = _updateState.value.copy(
                        downloading = false,
                        error = "Hãy bật quyền cài ứng dụng từ nguồn này rồi thử lại."
                    )
                }
                DownloadOutcome.Cancelled -> {
                    _updateState.value = _updateState.value.copy(
                        downloading = false,
                        progressPercent = 0,
                        downloadedBytes = 0L
                    )
                }
                is DownloadOutcome.Failed -> {
                    _updateState.value = _updateState.value.copy(
                        downloading = false,
                        error = outcome.message
                    )
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updater.cancelDownload()
    }

    private fun loadProfiles(): List<ProfileConfig> {
        return DefaultConfig.PROFILES.map {
            it.copy(enabled = prefs.isProfileEnabled(it.id))
        }
    }
}
