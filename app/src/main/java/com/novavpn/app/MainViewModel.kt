package com.novavpn.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novavpn.app.data.AppConfig
import com.novavpn.app.data.DnsProvider
import com.novavpn.app.data.ServerSource
import com.novavpn.app.data.UserSettings
import com.novavpn.app.data.VpnServer
import com.novavpn.app.vpn.VpnConnectionOptions
import com.novavpn.app.vpn.VpnState
import com.novavpn.app.vpn.VpnStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val servers: List<VpnServer> = emptyList(),
    val serverSource: ServerSource = ServerSource.SEED,
    val serversUpdatedAt: String = "",
    val isRefreshing: Boolean = false,
    val appConfig: AppConfig = AppConfig(),
    val announcementDismissed: Boolean = false,
    val settings: UserSettings = UserSettings(),
    val selectedServer: VpnServer? = null,
    val vpnStatus: VpnStatus = VpnStatus(),
    val lastRefreshMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as NovaVpnApp
    private val repository = app.serverRepository
    private val prefs = app.userPreferences
    val vpnEngine = app.vpnEngine
    val adManager = app.adManager

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            prefs.settingsFlow.collect { settings ->
                _uiState.update { current ->
                    current.copy(
                        settings = settings,
                        selectedServer = resolveSelectedServer(current.servers, settings)
                    )
                }
            }
        }
        viewModelScope.launch {
            vpnEngine.status.collect { status ->
                _uiState.update { it.copy(vpnStatus = status) }
            }
        }
        loadStartupData()
    }

    private fun loadStartupData() {
        viewModelScope.launch {
            // 1. Instant local/seed display for fast startup
            val initial = repository.loadInitialServers()
            _uiState.update { current ->
                current.copy(
                    servers = initial.servers,
                    serverSource = initial.source,
                    serversUpdatedAt = initial.updatedAt,
                    selectedServer = resolveSelectedServer(initial.servers, current.settings)
                )
            }
            // 2. Fetch remote config + latest servers in background
            val config = repository.fetchAppConfig()
            adManager.updateConfig(config.ads)
            _uiState.update { it.copy(appConfig = config) }
            refreshServers(silent = true)
        }
    }

    fun refreshServers(silent: Boolean = false) {
        if (_uiState.value.isRefreshing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, lastRefreshMessage = null) }
            val result = repository.refreshServers()
            val config = if (silent) _uiState.value.appConfig else repository.fetchAppConfig()
            adManager.updateConfig(config.ads)
            _uiState.update { current ->
                val message = if (silent) {
                    null
                } else if (result.source == ServerSource.REMOTE) {
                    app.getString(R.string.servers_refreshed_remote)
                } else {
                    app.getString(R.string.servers_refreshed_fallback)
                }
                current.copy(
                    servers = result.servers,
                    serverSource = result.source,
                    serversUpdatedAt = result.updatedAt,
                    appConfig = config,
                    isRefreshing = false,
                    selectedServer = resolveSelectedServer(result.servers, current.settings),
                    lastRefreshMessage = message
                )
            }
        }
    }

    fun clearRefreshMessage() {
        _uiState.update { it.copy(lastRefreshMessage = null) }
    }

    fun selectServer(server: VpnServer) {
        viewModelScope.launch {
            prefs.setSelectedServerId(server.id)
        }
        _uiState.update { it.copy(selectedServer = server) }
    }

    fun toggleConnection() {
        val state = _uiState.value
        val currentVpn = state.vpnStatus.state
        if (currentVpn == VpnState.CONNECTING || currentVpn == VpnState.DISCONNECTING) return

        viewModelScope.launch {
            if (currentVpn == VpnState.CONNECTED) {
                vpnEngine.disconnect()
            } else {
                val target = state.selectedServer ?: return@launch
                val options = VpnConnectionOptions(
                    dnsProvider = state.settings.dnsProvider,
                    bypassLan = state.settings.bypassLan,
                    splitTunnelingEnabled = state.settings.splitTunnelingEnabled,
                    splitTunnelPackages = state.settings.splitTunnelPackages
                )
                vpnEngine.connect(target, options)
            }
        }
    }

    fun dismissAnnouncement() {
        _uiState.update { it.copy(announcementDismissed = true) }
    }

    fun setDnsProvider(provider: DnsProvider) {
        viewModelScope.launch { prefs.setDnsProvider(provider) }
    }

    fun setPreferUdp(enabled: Boolean) {
        viewModelScope.launch { prefs.setPreferUdp(enabled) }
    }

    fun setBypassLan(enabled: Boolean) {
        viewModelScope.launch { prefs.setBypassLan(enabled) }
    }

    fun setSplitTunnelingEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setSplitTunnelingEnabled(enabled) }
    }

    fun setSplitTunnelPackages(packages: Set<String>) {
        viewModelScope.launch { prefs.setSplitTunnelPackages(packages) }
    }

    private fun resolveSelectedServer(
        servers: List<VpnServer>,
        settings: UserSettings
    ): VpnServer? {
        if (servers.isEmpty()) return null
        settings.selectedServerId?.let { id ->
            servers.firstOrNull { it.id == id }?.let { return it }
        }
        return if (settings.preferUdp) {
            servers.firstOrNull { it.isUdp } ?: servers.first()
        } else {
            servers.first()
        }
    }
}
