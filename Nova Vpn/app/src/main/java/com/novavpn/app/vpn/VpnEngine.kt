package com.novavpn.app.vpn

import com.novavpn.app.data.DnsProvider
import com.novavpn.app.data.VpnServer
import kotlinx.coroutines.flow.StateFlow

enum class VpnState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
    ERROR
}

data class VpnStatus(
    val state: VpnState = VpnState.DISCONNECTED,
    val activeServer: VpnServer? = null,
    val connectedAtEpochMs: Long? = null,
    val message: String? = null
)

data class VpnConnectionOptions(
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
    val bypassLan: Boolean = true,
    val splitTunnelingEnabled: Boolean = false,
    val splitTunnelPackages: Set<String> = emptySet(),
    /**
     * Public VPN Gate OpenVPN credentials.
     * Phase 2 (ics-openvpn) should supply these credentials when starting a VPN Gate profile.
     */
    val username: String = DEFAULT_VPNGATE_USER,
    val password: String = DEFAULT_VPNGATE_PASS
) {
    companion object {
        const val DEFAULT_VPNGATE_USER = "vpn"
        const val DEFAULT_VPNGATE_PASS = "vpn"
    }
}

/**
 * Modular VPN engine interface.
 *
 * Phase 1 uses [StubVpnEngine] so UI, server sync, and settings can be built and verified
 * without native OpenVPN dependencies.
 *
 * Phase 2 will plug in an `ics-openvpn` implementation:
 * - Decode [VpnServer.ovpnBase64] to obtain the raw .ovpn profile.
 * - Supply `vpn` / `vpn` credentials from [VpnConnectionOptions].
 * - Legacy cipher note: many VPN Gate servers still use `AES-128-CBC` (or `AES-256-CBC`).
 *   When [VpnServer.legacyCipher] is true, configure OpenVPN with:
 *   `data-ciphers AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-128-CBC`
 *   `data-ciphers-fallback AES-128-CBC`
 * - Apply selected DNS servers, LAN bypass routes, and split-tunnel excluded apps.
 *
 * Because all UI code depends only on this interface, another protocol engine
 * (such as WireGuard for self-hosted servers) can also be plugged in later.
 */
interface VpnEngine {
    val engineName: String
    val status: StateFlow<VpnStatus>

    suspend fun connect(server: VpnServer, options: VpnConnectionOptions)
    suspend fun disconnect()
}
