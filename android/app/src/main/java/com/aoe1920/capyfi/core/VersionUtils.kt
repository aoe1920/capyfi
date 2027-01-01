package com.aoe1920.capyfi.core

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

object VersionUtils {
    private val headingRegex = Regex("""^#{1,6}\s""")
    private val fullChangelogRegex = Regex("""^\*\*full changelog\*\*""", RegexOption.IGNORE_CASE)
    private val bulletPrefixRegex = Regex("""^[-*•]\s+""")
    private val prSuffixRegex = Regex("""\s+by\s+@\S+\s+in\s+https?://\S+$""", RegexOption.IGNORE_CASE)
    private val leadingCodeRegex = Regex("""^`([^`]+)`""")
    private val boldRegex = Regex("""\*\*([^*]+)\*\*""")

    fun normalizeVersion(raw: String): String {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
    }

    fun compareVersions(a: String, b: String): Int {
        val pa = normalizeVersion(a).split(".").map { it.toIntOrNull() ?: 0 }
        val pb = normalizeVersion(b).split(".").map { it.toIntOrNull() ?: 0 }
        val len = max(pa.size, pb.size)
        for (i in 0 until len) {
            val da = pa.getOrElse(i) { 0 }
            val db = pb.getOrElse(i) { 0 }
            if (da > db) return 1
            if (da < db) return -1
        }
        return 0
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            if (mb >= 10.0) String.format(Locale.US, "%.0f MB", mb)
            else String.format(Locale.US, "%.1f MB", mb)
        } else {
            val kb = max(1L, (bytes / 1024.0).roundToLong())
            "$kb KB"
        }
    }

    fun parseReleaseNotes(body: String): List<String> {
        val items = mutableListOf<String>()
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (headingRegex.containsMatchIn(line)) continue
            if (fullChangelogRegex.containsMatchIn(line)) continue
            if (line.startsWith(">") || line.startsWith("|") || line.startsWith("---")) continue
            val stripped = line
                .replace(bulletPrefixRegex, "")
                .replace(prSuffixRegex, "")
                .trim()
            if (stripped.isEmpty()) continue
            val clean = stripped
                .replace(leadingCodeRegex, "$1")
                .replace(boldRegex, "$1")
                .trim()
            if (clean.isNotEmpty()) {
                items.add(clean)
            }
            if (items.size >= 10) break
        }
        return items
    }

    fun mergeReleaseNotes(bodies: List<String>): List<String> {
        val seen = linkedSetOf<String>()
        for (body in bodies) {
            for (item in parseReleaseNotes(body)) {
                seen.add(item)
            }
        }
        return seen.toList()
    }
}
