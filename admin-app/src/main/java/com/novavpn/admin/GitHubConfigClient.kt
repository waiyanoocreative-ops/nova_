package com.novavpn.admin

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class GitHubTarget(
    val owner: String,
    val repo: String,
    val branch: String,
    val token: String
)

data class RemoteConfigResult(
    val sha: String,
    val json: JSONObject
)

/**
 * Lightweight zero-dependency client for managing NovaVPN's `data/app_config.json`
 * and triggering `.github/workflows/update-servers.yml` via the GitHub REST API ($0 free).
 *
 * Security: The owner's GitHub Personal Access Token is only passed at runtime
 * and is never hardcoded or bundled in source code.
 */
class GitHubConfigClient {

    private val configPath = "data/app_config.json"
    private val workflowFile = "update-servers.yml"

    suspend fun loadConfig(target: GitHubTarget): Result<RemoteConfigResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://api.github.com/repos/${target.owner}/${target.repo}/contents/$configPath?ref=${target.branch}"
                val (code, body) = request("GET", url, target.token, null)
                if (code !in 200..299) {
                    throw IllegalStateException("GitHub GET failed (HTTP $code): ${extractMessage(body)}")
                }
                val root = JSONObject(body)
                val sha = root.getString("sha")
                val encoded = root.getString("content").replace("\n", "")
                val decoded = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
                RemoteConfigResult(sha = sha, json = JSONObject(decoded))
            }
        }

    suspend fun saveConfig(
        target: GitHubTarget,
        sha: String?,
        configJson: JSONObject
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://api.github.com/repos/${target.owner}/${target.repo}/contents/$configPath"
            val formatted = configJson.toString(2) + "\n"
            val contentBase64 = Base64.encodeToString(formatted.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

            val payload = JSONObject().apply {
                put("message", "chore(config): update app_config.json via NovaVPN Admin")
                put("content", contentBase64)
                put("branch", target.branch)
                if (!sha.isNullOrBlank()) put("sha", sha)
            }

            val (code, body) = request("PUT", url, target.token, payload.toString())
            if (code !in 200..299) {
                throw IllegalStateException("GitHub PUT failed (HTTP $code): ${extractMessage(body)}")
            }
            val newSha = JSONObject(body).optJSONObject("content")?.optString("sha").orEmpty()
            newSha
        }
    }

    suspend fun triggerServerRefresh(target: GitHubTarget): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://api.github.com/repos/${target.owner}/${target.repo}/actions/workflows/$workflowFile/dispatches"
                val payload = JSONObject().apply {
                    put("ref", target.branch)
                }
                val (code, body) = request("POST", url, target.token, payload.toString())
                if (code !in 200..299) {
                    throw IllegalStateException("Workflow trigger failed (HTTP $code): ${extractMessage(body)}")
                }
            }
        }

    suspend fun publishReleaseApk(
        target: GitHubTarget,
        versionName: String,
        apkFileName: String,
        fileSizeBytes: Long,
        openStream: () -> java.io.InputStream?,
        onProgress: (uploaded: Long, total: Long) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanVer = versionName.trim().removePrefix("v").removePrefix("V")
            if (cleanVer.isBlank()) throw IllegalArgumentException("Version name is required (e.g. 2.4.0).")
            val tag = "v$cleanVer"
            val safeName = apkFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "NovaVPN-$tag.apk" }
                .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }

            // 1. Find existing release by tag or create a new one
            val tagUrl = "https://api.github.com/repos/${target.owner}/${target.repo}/releases/tags/$tag"
            var (code, body) = request("GET", tagUrl, target.token, null)
            if (code !in 200..299) {
                val createUrl = "https://api.github.com/repos/${target.owner}/${target.repo}/releases"
                val payload = JSONObject().apply {
                    put("tag_name", tag)
                    put("target_commitish", target.branch)
                    put("name", "NovaVPN $tag")
                    put("body", "Published via NovaVPN Admin app.")
                    put("draft", false)
                    put("prerelease", false)
                }
                val created = request("POST", createUrl, target.token, payload.toString())
                code = created.first
                body = created.second
                if (code !in 200..299) {
                    throw IllegalStateException("Create release failed (HTTP $code): ${extractMessage(body)}")
                }
            }

            val releaseJson = JSONObject(body)
            val uploadUrlRaw = releaseJson.getString("upload_url").substringBefore("{")

            // 2. Delete existing asset with same name so re-uploads succeed
            val assets = releaseJson.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name") == safeName) {
                        val assetId = asset.optLong("id")
                        if (assetId > 0L) {
                            request(
                                "DELETE",
                                "https://api.github.com/repos/${target.owner}/${target.repo}/releases/assets/$assetId",
                                target.token,
                                null
                            )
                        }
                    }
                }
            }

            // 3. Stream APK directly to GitHub Releases object storage
            val uploadUrl = "$uploadUrlRaw?name=${java.net.URLEncoder.encode(safeName, "UTF-8")}"
            val conn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20000
                readTimeout = 180000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Authorization", "Bearer ${target.token}")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("Content-Type", "application/vnd.android.package-archive")
                setRequestProperty("User-Agent", "NovaVPN-Admin/2.0")
                if (fileSizeBytes > 0L) {
                    setFixedLengthStreamingMode(fileSizeBytes)
                } else {
                    setChunkedStreamingMode(64 * 1024)
                }
            }

            val (uploadCode, uploadBody) = try {
                val input = openStream() ?: throw IllegalStateException("Could not open selected APK file.")
                input.use { src ->
                    conn.outputStream.use { out ->
                        val buf = ByteArray(32 * 1024)
                        var uploaded = 0L
                        var lastEmit = 0L
                        while (true) {
                            val read = src.read(buf)
                            if (read == -1) break
                            out.write(buf, 0, read)
                            uploaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 200L || (fileSizeBytes > 0L && uploaded == fileSizeBytes)) {
                                lastEmit = now
                                onProgress(uploaded, fileSizeBytes)
                            }
                        }
                        out.flush()
                    }
                }
                val rc = conn.responseCode
                val stream = if (rc in 200..299) conn.inputStream else conn.errorStream
                rc to (stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
            } finally {
                conn.disconnect()
            }

            if (uploadCode !in 200..299) {
                throw IllegalStateException("APK upload failed (HTTP $uploadCode): ${extractMessage(uploadBody)}")
            }

            JSONObject(uploadBody).getString("browser_download_url")
        }
    }

    private fun request(
        method: String,
        urlString: String,
        token: String,
        jsonBody: String?
    ): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "NovaVPN-Admin/1.0")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (jsonBody != null) {
                conn.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(jsonBody) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun extractMessage(body: String): String {
        return try {
            JSONObject(body).optString("message", body.take(160))
        } catch (_: Exception) {
            body.take(160)
        }
    }

    companion object {
        fun csvToJsonArray(raw: String): JSONArray {
            val arr = JSONArray()
            raw.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { arr.put(it) }
            return arr
        }

        fun jsonArrayToCsv(arr: JSONArray?): String {
            if (arr == null) return ""
            return (0 until arr.length())
                .mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                .joinToString(", ")
        }
    }
}
