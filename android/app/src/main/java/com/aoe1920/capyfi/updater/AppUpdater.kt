package com.aoe1920.capyfi.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.aoe1920.capyfi.BuildConfig
import com.aoe1920.capyfi.core.DefaultConfig
import com.aoe1920.capyfi.core.UpdateInfo
import com.aoe1920.capyfi.core.VersionUtils
import com.aoe1920.capyfi.data.PreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt

sealed class DownloadOutcome {
    data object StartedInstall : DownloadOutcome()
    data object NeedsInstallPermission : DownloadOutcome()
    data object Cancelled : DownloadOutcome()
    data class Failed(val message: String) : DownloadOutcome()
}

class AppUpdater(private val context: Context) {
    private val prefs = PreferencesStore(context)
    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    suspend fun checkForUpdate(force: Boolean): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://api.github.com/repos/${DefaultConfig.GITHUB_REPO}/releases?per_page=10")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                useCaches = false
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "CapyFi-Android/${BuildConfig.VERSION_NAME}")
            }
            val body = conn.useAndRead()
            val list = JSONArray(body)
            val newer = mutableListOf<ReleaseCandidate>()
            for (i in 0 until list.length()) {
                val obj = list.optJSONObject(i) ?: continue
                if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) continue
                val tag = obj.optString("tag_name", "")
                val version = VersionUtils.normalizeVersion(tag)
                if (version.isEmpty()) continue
                if (VersionUtils.compareVersions(version, BuildConfig.VERSION_NAME) <= 0) continue
                val assets = obj.optJSONArray("assets")
                var apkUrl = ""
                var apkSize = 0L
                if (assets != null) {
                    for (j in 0 until assets.length()) {
                        val asset = assets.optJSONObject(j) ?: continue
                        val name = asset.optString("name", "").lowercase()
                        if (name.endsWith(".apk")) {
                            apkUrl = asset.optString("browser_download_url", "")
                            apkSize = asset.optLong("size", 0L)
                            break
                        }
                    }
                }
                if (apkUrl.isEmpty()) continue
                newer.add(
                    ReleaseCandidate(
                        version = version,
                        tag = tag.ifEmpty { "v$version" },
                        body = obj.optString("body", ""),
                        releaseUrl = obj.optString(
                            "html_url",
                            "https://github.com/${DefaultConfig.GITHUB_REPO}/releases/latest"
                        ),
                        apkUrl = apkUrl,
                        sizeBytes = apkSize
                    )
                )
            }

            if (newer.isEmpty()) return@runCatching null
            newer.sortWith { a, b -> VersionUtils.compareVersions(b.version, a.version) }
            val latest = newer.first()
            if (!force && prefs.skippedUpdateVersion.isNotEmpty() &&
                VersionUtils.normalizeVersion(prefs.skippedUpdateVersion) == latest.version
            ) {
                return@runCatching null
            }

            UpdateInfo(
                version = latest.version,
                tag = latest.tag,
                notes = VersionUtils.mergeReleaseNotes(newer.map { it.body }),
                releaseUrl = latest.releaseUrl,
                apkUrl = latest.apkUrl,
                sizeBytes = latest.sizeBytes
            )
        }
    }

    fun skipVersion(version: String) {
        prefs.skippedUpdateVersion = version
    }

    fun cancelDownload() {
        cancelled.set(true)
        val conn = activeConnection ?: return
        Thread {
            runCatching { conn.disconnect() }
        }.start()
    }

    suspend fun downloadAndInstall(
        apkUrl: String,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): DownloadOutcome = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return@withContext DownloadOutcome.NeedsInstallPermission
        }

        cancelled.set(false)
        var conn: HttpURLConnection? = null
        var apkFile: File? = null
        try {
            var currentUrl = apkUrl
            var redirects = 0
            while (redirects < MAX_REDIRECTS) {
                if (cancelled.get()) return@withContext DownloadOutcome.Cancelled
                val url = URL(currentUrl)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "CapyFi-Android/${BuildConfig.VERSION_NAME}")
                }
                activeConnection = conn
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 ||
                    code == 308
                ) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrEmpty()) {
                        return@withContext DownloadOutcome.Failed("Thiếu địa chỉ chuyển hướng")
                    }
                    currentUrl = URL(url, location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    return@withContext DownloadOutcome.Failed("HTTP $code")
                }
                break
            }

            val active = conn ?: return@withContext DownloadOutcome.Failed("Không thể kết nối")
            val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
            apkFile = File(updateDir, "capyfi-update.apk").apply {
                if (exists()) delete()
            }

            val total = active.contentLengthLong
            var downloaded = 0L
            var lastEmit = 0L

            active.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        if (cancelled.get()) {
                            apkFile.delete()
                            return@withContext DownloadOutcome.Cancelled
                        }
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || (total > 0L && downloaded >= total)) {
                            lastEmit = now
                            val pct = if (total > 0L) {
                                min(100, ((downloaded * 100.0) / total).roundToInt())
                            } else {
                                -1
                            }
                            onProgress(pct, downloaded, total)
                        }
                    }
                    output.flush()
                }
            }

            if (cancelled.get()) {
                apkFile.delete()
                return@withContext DownloadOutcome.Cancelled
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            DownloadOutcome.StartedInstall
        } catch (e: Exception) {
            if (cancelled.get()) {
                apkFile?.delete()
                DownloadOutcome.Cancelled
            } else {
                DownloadOutcome.Failed(e.message ?: "Tải xuống thất bại")
            }
        } finally {
            activeConnection = null
            conn?.disconnect()
        }
    }

    private fun HttpURLConnection.useAndRead(): String {
        return try {
            val code = responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            inputStream.bufferedReader().use { it.readText() }
        } finally {
            disconnect()
        }
    }

    private data class ReleaseCandidate(
        val version: String,
        val tag: String,
        val body: String,
        val releaseUrl: String,
        val apkUrl: String,
        val sizeBytes: Long
    )

    companion object {
        private const val MAX_REDIRECTS = 6
    }
}
