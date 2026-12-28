package com.novavpn.app.vpn

import com.novavpn.app.data.VpnServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 1 preview implementation of [VpnEngine].
 * Simulates connecting/disconnecting transitions without opening a real OS VPN tunnel.
 * Replaced by `IcsOpenVpnEngine` in Phase 2.
 */
class StubVpnEngine : VpnEngine {

    override val engineName: String = "StubPreviewEngine (ics-openvpn ready)"

    private val _status = MutableStateFlow(VpnStatus())
    override val status: StateFlow<VpnStatus> = _status.asStateFlow()

    override suspend fun connect(server: VpnServer, options: VpnConnectionOptions) {
        _status.value = VpnStatus(
            state = VpnState.CONNECTING,
            activeServer = server,
            message = "Preparing ${server.protocolLabel} (DNS ${options.dnsProvider.primaryIp})"
        )
        delay(900)
        _status.value = VpnStatus(
            state = VpnState.CONNECTED,
            activeServer = server,
            connectedAtEpochMs = System.currentTimeMillis(),
            message = if (server.legacyCipher) {
                "Preview active · legacy cipher fallback ready (${server.cipher})"
            } else {
                "Preview active · ${server.cipher}"
            }
        )
    }

    override suspend fun disconnect() {
        val currentServer = _status.value.activeServer
        _status.value = VpnStatus(
            state = VpnState.DISCONNECTING,
            activeServer = currentServer,
            message = "Closing preview tunnel…"
        )
        delay(450)
        _status.value = VpnStatus(state = VpnState.DISCONNECTED)
    }
}
