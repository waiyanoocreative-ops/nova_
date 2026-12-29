package com.novavpn.app

import android.app.Application
import com.novavpn.app.ads.AdManager
import com.novavpn.app.ads.NoOpAdManager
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
        // Modular AdManager stub — ready for Start.io / Unity Ads / AdMob later
        adManager = NoOpAdManager()
    }
}
