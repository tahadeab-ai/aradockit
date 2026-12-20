package com.tahadeab.aradockit.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(
    val tagName: String,
    val htmlUrl: String,
    val releaseNotes: String,
    val apkDownloadUrl: String?,
)

/**
 * Checks GitHub Releases for newer AraDocKit APK versions and downloads them to cache.
 */
class AppUpdateChecker(
    private val latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL,
) {
    suspend fun checkForUpdate(currentVersion: String): AppReleaseInfo? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(latestReleaseUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val info = parseReleaseJson(body) ?: return@withContext null
            if (isNewerVersion(info.tagName, currentVersion)) info else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadApk(
        apkUrl: String,
        targetFile: File,
        onProgress: (Int) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        targetFile.parentFile?.mkdirs()
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                return@withContext Result.failure(IllegalStateException("HTTP ${conn.responseCode}"))
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            onProgress(((downloaded * 100L) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            Result.success(targetFile)
        } catch (e: Exception) {
            targetFile.delete()
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_URL: String =
            "https://api.github.com/repos/tahadeab-ai/aradockit/releases/latest"

        fun parseReleaseJson(json: String): AppReleaseInfo? {
            return try {
                val root = JSONObject(json)
                val tag = root.optString("tag_name", "").trim()
                if (tag.isEmpty()) return null
                val htmlUrl = root.optString("html_url", "")
                val notes = root.optString("body", "")
                var apkUrl: String? = null
                val assets = root.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", null)
                            break
                        }
                    }
                }
                AppReleaseInfo(
                    tagName = tag,
                    htmlUrl = htmlUrl,
                    releaseNotes = notes,
                    apkDownloadUrl = apkUrl,
                )
            } catch (_: Exception) {
                null
            }
        }

        fun isNewerVersion(latestTag: String, currentVersion: String): Boolean {
            val latest = parseSemVer(latestTag) ?: return false
            val current = parseSemVer(currentVersion) ?: return false
            for (i in 0 until 3) {
                if (latest[i] != current[i]) return latest[i] > current[i]
            }
            return false
        }

        private fun parseSemVer(raw: String): IntArray? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
            val parts = cleaned.split(".")
            if (parts.size < 3) return null
            val major = parts[0].toIntOrNull() ?: return null
            val minor = parts[1].toIntOrNull() ?: return null
            val patch = parts[2].toIntOrNull() ?: return null
            return intArrayOf(major, minor, patch)
        }
    }
}
