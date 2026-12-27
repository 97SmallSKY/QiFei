package com.example.update

import java.io.File
import java.security.MessageDigest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject

enum class UpdateSourceMode { AUTO, SELF_HOSTED, GITHUB }

internal const val SELF_HOSTED_LABEL = "自有服务器"

data class RemoteReleaseInfo(
    val versionCode: Int?,
    val versionName: String,
    val tag: String,
    val notes: String,
    val apkUrl: String,
    val sha256: String?,
    val sourceLabel: String
)

fun compareSemanticVersions(a: String, b: String): Int {
    fun parts(version: String) = version.trim().trimStart('v', 'V')
        .substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }

    val left = parts(a)
    val right = parts(b)
    for (index in 0 until maxOf(left.size, right.size)) {
        val order = left.getOrElse(index) { 0 }.compareTo(right.getOrElse(index) { 0 })
        if (order != 0) return order
    }
    return 0
}

fun isRemoteNewer(currentVersionName: String, currentVersionCode: Int, remote: RemoteReleaseInfo): Boolean {
    val code = remote.versionCode
    return if (code != null && code > 0 && code != currentVersionCode) {
        code > currentVersionCode
    } else {
        compareSemanticVersions(remote.versionName, currentVersionName) > 0
    }
}

internal fun httpsUrl(value: String): HttpUrl? {
    if (!value.startsWith("https://", ignoreCase = true)) return null
    return value.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
}

private fun parseObject(text: String): JSONObject? = try {
    JSONObject(text)
} catch (_: JSONException) {
    null
}

private fun JSONObject.text(key: String) = (opt(key) as? String).orEmpty().trim()
private val releaseVersion = Regex("""[0-9]+(?:\.[0-9]+)*(?:[-+].+)?""")

fun parseSelfHostedFeed(jsonText: String): RemoteReleaseInfo? {
    val feed = parseObject(jsonText) ?: return null
    val version = feed.text("versionName").trimStart('v', 'V')
    if (!releaseVersion.matches(version)) return null
    val apk = httpsUrl(feed.text("apkUrl")) ?: return null
    return RemoteReleaseInfo(
        versionCode = feed.optString("versionCode").toIntOrNull()?.takeIf { it > 0 },
        versionName = version,
        tag = feed.text("tag").ifBlank { "v$version" },
        notes = feed.text("notes"),
        apkUrl = apk.toString(),
        sha256 = if (feed.isNull("sha256")) null else feed.optString("sha256").trim().ifEmpty { null },
        sourceLabel = SELF_HOSTED_LABEL
    )
}

fun parseGitHubRelease(jsonText: String): RemoteReleaseInfo? {
    val release = parseObject(jsonText) ?: return null
    val tag = release.text("tag_name")
    val version = tag.trimStart('v', 'V')
    if (!releaseVersion.matches(version)) return null
    val assets = release.optJSONArray("assets") ?: return null
    for (index in 0 until assets.length()) {
        val asset = assets.optJSONObject(index) ?: continue
        val apk = httpsUrl(asset.text("browser_download_url")) ?: continue
        val name = asset.text("name").ifEmpty { apk.pathSegments.last() }
        if (!name.endsWith(".apk", ignoreCase = true)) continue
        val digest = asset.text("digest")
        return RemoteReleaseInfo(
            versionCode = null,
            versionName = version,
            tag = tag,
            notes = release.text("body"),
            apkUrl = apk.toString(),
            sha256 = digest.takeIf { it.startsWith("sha256:", ignoreCase = true) }?.substringAfter(':'),
            sourceLabel = "GitHub"
        )
    }
    return null
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString()
}

internal fun verifyDownloadedApk(file: File, sha256: String?): Boolean {
    val valid = file.length() > 0 && (sha256.isNullOrBlank() || sha256Hex(file).equals(sha256, ignoreCase = true))
    if (!valid) file.delete()
    return valid
}
