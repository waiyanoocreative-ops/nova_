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
    val ovpnBase64: String
) {
    val isUdp: Boolean get() = protocol.equals("udp", ignoreCase = true)
    val protocolLabel: String get() = "${protocol.uppercase()} $port"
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
    val bannerEnabled: Boolean = false,
    val interstitialEnabled: Boolean = false,
    val rewardedEnabled: Boolean = false,
    val interstitialCooldownSeconds: Int = 180
)

data class AppConfig(
    val schemaVersion: Int = 1,
    val minVersionCode: Int = 1,
    val latestVersionName: String = "1.0.0",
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
