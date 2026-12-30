package com.novavpn.app.data

data class VpnServer(
    val id: String,
    val name: String,
    val hostName: String,
    val ip: String,
    val countryLong: String,
    val countryShort: String,
    val protocol: String,
    val port: Int,
    val cipher: String,
    val legacyCipher: Boolean,
    val score: Long,
    val pingMs: Int?,
    val speedMbps: Double,
    val sessions: Int,
    val uptimeMinutes: Int,
    val operator: String,
    val pinned: Boolean,
    val ovpnBase64: String,
    val xrayOutboundJson: String = ""
) {
    val isXray: Boolean get() = xrayOutboundJson.isNotBlank()
    val hasConfig: Boolean get() = isXray || ovpnBase64.isNotBlank()
    val isUdp: Boolean get() = protocol.equals("udp", ignoreCase = true)
    val protocolLabel: String get() = protocol.uppercase()

    val displayCountryName: String
        get() = when (countryShort.uppercase()) {
            "KR" -> "South Korea"
            "RU" -> "Russia"
            "LA" -> "Laos"
            "VN" -> "Vietnam"
            "US" -> "United States"
            "GB" -> "United Kingdom"
            "TW" -> "Taiwan"
            "HK" -> "Hong Kong"
            "SG" -> "Singapore"
            "JP" -> "Japan"
            "DE" -> "Germany"
            "FR" -> "France"
            "NL" -> "Netherlands"
            "CA" -> "Canada"
            "TH" -> "Thailand"
            "IN" -> "India"
            "AU" -> "Australia"
            "ID" -> "Indonesia"
            "MY" -> "Malaysia"
            else -> countryLong
        }

    val quality: ServerQuality
        get() = when {
            pingMs != null && pingMs <= 700 -> ServerQuality.GOOD
            pingMs != null && pingMs <= 1600 -> ServerQuality.MEDIUM
            speedMbps >= 150.0 -> ServerQuality.GOOD
            speedMbps >= 60.0 -> ServerQuality.MEDIUM
            else -> ServerQuality.SLOW
        }
}

enum class ServerQuality(val sortOrder: Int) {
    GOOD(0),    // Green: fast & responsive
    MEDIUM(1),  // Yellow: moderate speed
    SLOW(2)     // Red: slow / high latency
}

enum class ServerSource {
    REMOTE,
    CACHE,
    SEED
}

data class ServerListResult(
    val servers: List<VpnServer>,
    val source: ServerSource,
    val updatedAt: String
)

data class AnnouncementConfig(
    val enabled: Boolean = false,
    val title: String = "",
    val message: String = "",
    val url: String = ""
)

data class AdConfig(
    val enabled: Boolean = false,
    val provider: String = "none",
    val appId: String = "",
    val bannerEnabled: Boolean = false,
    val interstitialEnabled: Boolean = false,
    val rewardedEnabled: Boolean = false,
    val interstitialCooldownSeconds: Int = 180
)

data class AppConfig(
    val schemaVersion: Int = 1,
    val minVersionCode: Int = 1,
    val latestVersionName: String = "1.0.0",
    val updateApkUrl: String = "",
    val websiteUrl: String = "",
    val maintenanceMode: Boolean = false,
    val maintenanceMessage: String = "",
    val announcement: AnnouncementConfig = AnnouncementConfig(),
    val ads: AdConfig = AdConfig()
)

enum class DnsProvider(val id: String, val primaryIp: String, val secondaryIp: String, val displayName: String) {
    CLOUDFLARE("cloudflare", "1.1.1.1", "1.0.0.1", "Cloudflare (1.1.1.1)"),
    GOOGLE("google", "8.8.8.8", "8.8.4.4", "Google (8.8.8.8)"),
    QUAD9("quad9", "9.9.9.9", "149.112.112.112", "Quad9 (9.9.9.9)");

    companion object {
        fun fromId(id: String?): DnsProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CLOUDFLARE
    }
}
