package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class NexusRelease(
    val version: String,
    val title: String,
    val notes: String,
    val pageUrl: String,
    val apkUrl: String?,
    val apkDigest: String?
)

sealed interface NexusUpdateResult {
    data class Available(val release: NexusRelease) : NexusUpdateResult
    data class UpToDate(val currentVersion: String, val latestVersion: String) : NexusUpdateResult
}

class NexusUpdateChecker(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    suspend fun check(currentVersion: String): NexusUpdateResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "NEXUS-Android-Updater")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub вернул HTTP ${response.code}.")
            }
            val payload = response.body?.string()
                ?: throw IOException("GitHub вернул пустой ответ.")
            selectRelease(org.json.JSONArray(payload), currentVersion)
        }
    }

    internal fun selectRelease(releases: org.json.JSONArray, currentVersion: String): NexusUpdateResult {
        var best: NexusRelease? = null
        for (index in 0 until releases.length()) {
            val item = releases.optJSONObject(index) ?: continue
            if (item.optBoolean("draft") || item.optBoolean("prerelease")) continue
            val tag = item.optString("tag_name")
            if (!tag.startsWith(NEXUS_TAG_PREFIX)) continue
            val version = tag.removePrefix(NEXUS_TAG_PREFIX)
            if (!isSemVer(version)) continue
            val assets = item.optJSONArray("assets") ?: continue
            val apk = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
                .filter { asset ->
                    val name = asset.optString("name")
                    name.endsWith(".apk", true) &&
                        asset.optString("browser_download_url") == "$RELEASES_URL/download/$tag/$name" &&
                        asset.optString("digest").matches(Regex("sha256:[0-9a-fA-F]{64}"))
                }.maxByOrNull { it.optString("name") == "NEXUS-Android.apk" } ?: continue
            if (best == null || compareVersions(version, best.version) > 0) {
                best = NexusRelease(version, item.optString("name").ifBlank { "NEXUS $version" },
                    item.optString("body").take(4000), "$RELEASES_URL/tag/$tag",
                    apk.getString("browser_download_url"), apk.getString("digest"))
            }
        }
        val release = best ?: throw IOException("На GitHub пока нет готового APK NEXUS.")
        return if (compareVersions(release.version, currentVersion) > 0) NexusUpdateResult.Available(release)
            else NexusUpdateResult.UpToDate(currentVersion, release.version)
    }

    private fun isSemVer(value: String): Boolean =
        Regex("^\\d+\\.\\d+\\.\\d+$").matches(value)

    private fun compareVersions(left: String, right: String): Int {
        fun parts(value: String) = value.substringBefore('-').substringBefore('+')
            .split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(left)
        val b = parts(right)
        for (index in 0 until maxOf(a.size, b.size)) {
            val comparison = (a.getOrElse(index) { 0 }).compareTo(b.getOrElse(index) { 0 })
            if (comparison != 0) return comparison
        }
        return 0
    }

    private companion object {
        const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/gar725908-afk/AI-Council/releases?per_page=100"
        const val NEXUS_TAG_PREFIX = "nexus-v"
        const val RELEASES_URL = "https://github.com/gar725908-afk/AI-Council/releases"
    }
}
