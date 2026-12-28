package com.novavpn.app

import android.app.Application
import com.novavpn.app.ads.AdManager
import com.novavpn.app.ads.NoOpAdManager
import com.novavpn.app.data.ServerRepository
import com.novavpn.app.data.UserPreferences
import com.novavpn.app.vpn.IcsOpenVpnEngine
import com.novavpn.app.vpn.VpnEngine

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
        // Real OpenVPN engine powered by open-source ics-openvpn (vpnLib)
        vpnEngine = IcsOpenVpnEngine(this)
        // Modular AdManager stub — swap to AdMob implementation later when ready
        adManager = NoOpAdManager()
    }
}
