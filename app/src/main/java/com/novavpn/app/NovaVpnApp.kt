package com.novavpn.app

import android.app.Application
import com.novavpn.app.ads.AdManager
import com.novavpn.app.ads.StartIoAdManager
import com.novavpn.app.data.ServerRepository
import com.novavpn.app.data.UserPreferences
import com.novavpn.app.vpn.VpnEngine
import com.novavpn.app.vpn.XrayVpnEngine

class NovaVpnApp : Application() {

    lateinit var serverRepository: ServerRepository
        private set

    lateinit var userPreferences: UserPreferences
        private set

    lateinit var vpnEngine: VpnEngine
        private set

    lateinit var adManager: AdManager
        private set

    override fun onCreate() {
        super.onCreate()
        serverRepository = ServerRepository(this)
        userPreferences = UserPreferences(this)
        // DPI-resistant Xray Core (VLESS / Trojan / Shadowsocks) via libv2ray.aar
        vpnEngine = XrayVpnEngine(this)
        // Modular Start.io Ads behind AdManager (disabled by default via data/app_config.json)
        adManager = StartIoAdManager(this)
    }
}
