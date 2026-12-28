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
    val message: String? = null,
    val isServerReplied: Boolean = false,
    val bytesIn: Long = 0L,
    val bytesOut: Long = 0L,
    val speedInBytesPerSec: Long = 0L,
    val speedOutBytesPerSec: Long = 0L
)

data class VpnConnectionOptions(
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
    val bypassLan: Boolean = true,
    val splitTunnelingEnabled: Boolean = false,
    val splitTunnelPackages: Set<String> = emptySet(),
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
 * Phase 2 uses [IcsOpenVpnEngine] powered by open-source `ics-openvpn` (`vpnLib`).
 * Another engine (such as WireGuard for self-hosted servers) can be swapped in later
 * without changing any UI screens.
 */
interface VpnEngine {
    val engineName: String
    val status: StateFlow<VpnStatus>

    suspend fun connect(server: VpnServer, options: VpnConnectionOptions)
    suspend fun disconnect()
}
