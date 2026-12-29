package com.novavpn.app.vpn

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.novavpn.app.data.VpnServer
import kotlinx.coroutines.flow.StateFlow

/**
 * Modular Xray (VLESS / Trojan / Shadowsocks) engine implementing [VpnEngine].
 * Runs DPI-resistant TLS/Reality protocols via official `libv2ray.aar` (`v2rayNG` core).
 */
class XrayVpnEngine(private val appContext: Context) : VpnEngine {

    override val engineName: String = "Xray Core (VLESS / Trojan / SS)"

    override val status: StateFlow<VpnStatus> = NovaXrayVpnService.sharedStatus

    override suspend fun connect(server: VpnServer, options: VpnConnectionOptions) {
        if (server.xrayOutboundJson.isBlank()) {
            return
        }
        val configJson = XrayConfigBuilder.buildTunnelConfig(
            outboundJson = server.xrayOutboundJson,
            dnsProvider = options.dnsProvider,
            bypassLan = options.bypassLan
        )
        NovaXrayVpnService.setActiveServer(server)

        val intent = Intent(appContext, NovaXrayVpnService::class.java).apply {
            action = NovaXrayVpnService.ACTION_START
            putExtra(NovaXrayVpnService.EXTRA_CONFIG_JSON, configJson)
            putExtra(NovaXrayVpnService.EXTRA_SERVER_NAME, server.displayCountryName)
            putExtra(NovaXrayVpnService.EXTRA_DNS1, options.dnsProvider.primaryIp)
            putExtra(NovaXrayVpnService.EXTRA_DNS2, options.dnsProvider.secondaryIp)
            putStringArrayListExtra(
                NovaXrayVpnService.EXTRA_BYPASS_APPS,
                ArrayList(if (options.splitTunnelingEnabled) options.splitTunnelPackages else emptySet())
            )
        }
        ContextCompat.startForegroundService(appContext, intent)
    }

    override suspend fun disconnect() {
        val intent = Intent(appContext, NovaXrayVpnService::class.java).apply {
            action = NovaXrayVpnService.ACTION_STOP
        }
        appContext.startService(intent)
    }
}
