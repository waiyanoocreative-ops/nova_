package com.novavpn.app.data

import android.content.Context
import android.util.Base64
import com.novavpn.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight, zero-dependency repository for NovaVPN server lists and remote Admin config.
 *
 * Loading priority (NO Cloudflare used):
 * 1. GitHub raw URL (fast direct JSON)
 * 2. GitHub REST API contents endpoint (fallback if raw.githubusercontent.com is throttled)
 * 3. Local on-device cache
 * 4. Bundled assets/seed_servers.json (baked with real VPN Gate servers during CI build)
 */
class ServerRepository(private val context: Context) {

    private val serversCacheFile = File(context.filesDir, "servers_cache.json")
    private val configCacheFile = File(context.filesDir, "app_config_cache.json")

    private val serversApiFallback =
        "https://api.github.com/repos/waiyanoocreative-ops/nova_/contents/data/servers.json?ref=main"
    private val configApiFallback =
        "https://api.github.com/repos/waiyanoocreative-ops/nova_/contents/data/app_config.json?ref=main"

    suspend fun loadInitialServers(): ServerListResult = withContext(Dispatchers.IO) {
        if (serversCacheFile.exists()) {
            parseServerList(serversCacheFile.readText(), ServerSource.CACHE)?.let {
                if (it.servers.any { s -> s.isXray }) return@withContext it
            }
        }
        loadSeedServers()
    }

    suspend fun refreshServers(): ServerListResult = withContext(Dispatchers.IO) {
        val remoteJson = fetchRemoteText(BuildConfig.SERVERS_URL, serversApiFallback)
        if (remoteJson != null) {
            val parsed = parseServerList(remoteJson, ServerSource.REMOTE)
            if (parsed != null && parsed.servers.isNotEmpty()) {
                runCatching { serversCacheFile.writeText(remoteJson) }
                return@withContext parsed
            }
        }
        if (serversCacheFile.exists()) {
            parseServerList(serversCacheFile.readText(), ServerSource.CACHE)?.let {
                if (it.servers.isNotEmpty()) return@withContext it
            }
        }
        loadSeedServers()
    }

    suspend fun fetchAppConfig(): AppConfig = withContext(Dispatchers.IO) {
        val remoteJson = fetchRemoteText(BuildConfig.CONFIG_URL, configApiFallback)
        if (remoteJson != null) {
            parseAppConfig(remoteJson)?.let { cfg ->
                runCatching { configCacheFile.writeText(remoteJson) }
                return@withContext cfg
            }
        }
        if (configCacheFile.exists()) {
            parseAppConfig(configCacheFile.readText())?.let { return@withContext it }
        }
        AppConfig()
    }

    private fun fetchRemoteText(rawUrl: String, apiFallbackUrl: String): String? {
        if (isConfiguredUrl(rawUrl)) {
            httpGet(rawUrl)?.let { return it }
        }
        // Fallback: GitHub Contents REST API (returns JSON with base64 content)
        val apiBody = httpGet(apiFallbackUrl, isGitHubApi = true) ?: return null
        return try {
            val encoded = JSONObject(apiBody).optString("content").replace("\n", "")
            if (encoded.isBlank()) null
            else String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadSeedServers(): ServerListResult {
        val raw = context.assets.open("seed_servers.json").bufferedReader().use { it.readText() }
        return parseServerList(raw, ServerSource.SEED)
            ?: ServerListResult(emptyList(), ServerSource.SEED, "")
    }

    private fun isConfiguredUrl(url: String): Boolean {
        return url.startsWith("https://") &&
            !url.contains("YOUR_GITHUB_USER") &&
            !url.contains("YOUR_REPO_NAME")
    }

    private fun httpGet(urlString: String, isGitHubApi: Boolean = false): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("User-Agent", "NovaVPN-Android/${BuildConfig.VERSION_NAME}")
                if (isGitHubApi) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                useCaches = false
            }
            if (connection.responseCode in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun parseServerList(jsonText: String, source: ServerSource): ServerListResult? {
        return try {
            val root = JSONObject(jsonText)
            val updatedAt = root.optString("updatedAt", "")
            val array = root.optJSONArray("servers") ?: return null
            val list = ArrayList<VpnServer>(array.length())

            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (id.isBlank()) continue
                val pingVal = if (obj.isNull("pingMs")) null else obj.optInt("pingMs", -1).takeIf { it > 0 }
                list.add(
                    VpnServer(
                        id = id,
                        name = obj.optString("name", obj.optString("countryLong", "Unknown")),
                        hostName = obj.optString("hostName", ""),
                        ip = obj.optString("ip", ""),
                        countryLong = obj.optString("countryLong", "Unknown"),
                        countryShort = obj.optString("countryShort", "XX").uppercase(),
                        protocol = obj.optString("protocol", "udp").lowercase(),
                        port = obj.optInt("port", 1194),
                        cipher = obj.optString("cipher", "AES-128-CBC"),
                        legacyCipher = obj.optBoolean("legacyCipher", true),
                        score = obj.optLong("score", 0L),
                        pingMs = pingVal,
                        speedMbps = obj.optDouble("speedMbps", 0.0),
                        sessions = obj.optInt("sessions", 0),
                        uptimeMinutes = obj.optInt("uptimeMinutes", 0),
                        operator = obj.optString("operator", "Community"),
                        pinned = obj.optBoolean("pinned", false),
                        ovpnBase64 = obj.optString("ovpnBase64", ""),
                        xrayOutboundJson = obj.optJSONObject("xrayOutbound")?.toString().orEmpty()
                    )
                )
            }
            ServerListResult(list, source, updatedAt)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseAppConfig(jsonText: String): AppConfig? {
        return try {
            val root = JSONObject(jsonText)
            val annObj = root.optJSONObject("announcement")
            val adsObj = root.optJSONObject("ads")
            AppConfig(
                schemaVersion = root.optInt("schemaVersion", 1),
                minVersionCode = root.optInt("minVersionCode", 1),
                latestVersionName = root.optString("latestVersionName", BuildConfig.VERSION_NAME),
                updateApkUrl = root.optString("updateApkUrl", ""),
                websiteUrl = root.optString("websiteUrl", ""),
                maintenanceMode = root.optBoolean("maintenanceMode", false),
                maintenanceMessage = root.optString("maintenanceMessage", ""),
                announcement = AnnouncementConfig(
                    enabled = annObj?.optBoolean("enabled", false) ?: false,
                    title = annObj?.optString("title", "") ?: "",
                    message = annObj?.optString("message", "") ?: "",
                    url = annObj?.optString("url", "") ?: ""
                ),
                ads = AdConfig(
                    enabled = adsObj?.optBoolean("enabled", false) ?: false,
                    provider = adsObj?.optString("provider", "none") ?: "none",
                    appId = adsObj?.optString("appId", "") ?: "",
                    bannerEnabled = adsObj?.optBoolean("bannerEnabled", false) ?: false,
                    interstitialEnabled = adsObj?.optBoolean("interstitialEnabled", false) ?: false,
                    rewardedEnabled = adsObj?.optBoolean("rewardedEnabled", false) ?: false,
                    interstitialCooldownSeconds = adsObj?.optInt("interstitialCooldownSeconds", 180) ?: 180
                )
            )
        } catch (_: Exception) {
            null
        }
    }
}
