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
