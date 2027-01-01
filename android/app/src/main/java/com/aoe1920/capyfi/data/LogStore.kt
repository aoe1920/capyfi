package com.aoe1920.capyfi.data

import android.content.Context
import com.aoe1920.capyfi.core.LogCategory
import com.aoe1920.capyfi.core.LogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, LOG_FILE_NAME)
    private val lock = Any()
    private val _entries = MutableStateFlow(loadEntries())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun append(
        title: String,
        detail: String,
        category: LogCategory,
        latencyMs: Long? = null
    ) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val entry = LogEntry(
                id = now * 1000L + (seq++ % 1000L),
                timestampMs = now,
                title = title,
                detail = detail,
                category = category,
                latencyMs = latencyMs
            )
            val updated = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
            _entries.value = updated
            persist(updated)
        }
    }

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
            runCatching { file.delete() }
        }
    }

    fun formatForClipboard(items: List<LogEntry> = _entries.value): String {
        val formatter = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
        return items.joinToString("\n") { entry ->
            val time = formatter.format(Date(entry.timestampMs))
            val latency = entry.latencyMs?.let { " (${it} ms)" }.orEmpty()
            "[$time] ${entry.title} — ${entry.detail}$latency"
        }
    }

    private fun loadEntries(): List<LogEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val category = runCatching {
                        LogCategory.valueOf(obj.optString("category", LogCategory.SKIPPED.name))
                    }.getOrDefault(LogCategory.SKIPPED)
                    add(
                        LogEntry(
                            id = obj.optLong("id", i.toLong()),
                            timestampMs = obj.optLong("timestampMs", 0L),
                            title = obj.optString("title", ""),
                            detail = obj.optString("detail", ""),
                            category = category,
                            latencyMs = if (obj.has("latencyMs") && !obj.isNull("latencyMs")) {
                                obj.optLong("latencyMs")
                            } else {
                                null
                            }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(items: List<LogEntry>) {
        runCatching {
            val array = JSONArray()
            for (item in items) {
                val obj = JSONObject()
                    .put("id", item.id)
                    .put("timestampMs", item.timestampMs)
                    .put("title", item.title)
                    .put("detail", item.detail)
                    .put("category", item.category.name)
                if (item.latencyMs != null) {
                    obj.put("latencyMs", item.latencyMs)
                }
                array.put(obj)
            }
            file.writeText(array.toString())
        }
    }

    companion object {
        private const val LOG_FILE_NAME = "capyfi_logs.json"
        private const val MAX_ENTRIES = 200
        private var seq = 0L

        @Volatile
        private var instance: LogStore? = null

        fun getInstance(context: Context): LogStore {
            return instance ?: synchronized(this) {
                instance ?: LogStore(context).also { instance = it }
            }
        }
    }
}
