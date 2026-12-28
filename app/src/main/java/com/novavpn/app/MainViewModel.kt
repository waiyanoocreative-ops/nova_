package com.novavpn.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novavpn.app.data.AppConfig
import com.novavpn.app.data.DnsProvider
import com.novavpn.app.data.PingHelper
import com.novavpn.app.data.ServerSource
import com.novavpn.app.data.UserSettings
import com.novavpn.app.data.VpnServer
import com.novavpn.app.vpn.VpnConnectionOptions
import com.novavpn.app.vpn.VpnState
import com.novavpn.app.vpn.VpnStatus
import kotlinx.coroutines.delay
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
    val isPinging: Boolean = false,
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

    private var userWantsConnected = false
    private var autoReconnectAttempted = false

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
                if (status.state == VpnState.CONNECTED) {
                    autoReconnectAttempted = false
                } else if (
                    status.state == VpnState.ERROR &&
                    userWantsConnected &&
                    !autoReconnectAttempted &&
                    _uiState.value.settings.autoReconnect
                ) {
                    autoReconnectAttempted = true
                    val retryTarget = _uiState.value.selectedServer
                    if (retryTarget != null) {
                        viewModelScope.launch {
                            delay(3000L)
                            if (userWantsConnected && _uiState.value.vpnStatus.state == VpnState.ERROR) {
                                connectToServer(retryTarget)
                            }
                        }
                    }
                }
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

    fun pingAllServers() {
        val currentServers = _uiState.value.servers
        if (currentServers.isEmpty() || _uiState.value.isPinging) return
        viewModelScope.launch {
            _uiState.update { it.copy(isPinging = true) }
            val results = PingHelper.measureAll(currentServers)
            val updated = currentServers.map { srv ->
                if (results.containsKey(srv.id)) {
                    srv.copy(pingMs = results[srv.id])
                } else {
                    srv
                }
            }.sortedWith(
                compareByDescending<VpnServer> { it.pinned }
                    .thenBy { it.pingMs ?: Int.MAX_VALUE }
                    .thenByDescending { it.speedMbps }
            )
            _uiState.update { current ->
                current.copy(
                    servers = updated,
                    isPinging = false,
                    selectedServer = resolveSelectedServer(updated, current.settings),
                    lastRefreshMessage = app.getString(R.string.servers_ping_complete)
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

    fun connectSelectedOrDisconnect() {
        val currentVpn = _uiState.value.vpnStatus.state
        if (currentVpn == VpnState.DISCONNECTING) return

        viewModelScope.launch {
            if (currentVpn == VpnState.CONNECTED || currentVpn == VpnState.CONNECTING) {
                userWantsConnected = false
                autoReconnectAttempted = false
                vpnEngine.disconnect()
            } else {
                val target = _uiState.value.selectedServer ?: return@launch
                userWantsConnected = true
                autoReconnectAttempted = false
                connectToServer(target)
            }
        }
    }

    private suspend fun connectToServer(target: VpnServer) {
        val settings = _uiState.value.settings
        val options = VpnConnectionOptions(
            dnsProvider = settings.dnsProvider,
            bypassLan = settings.bypassLan,
            splitTunnelingEnabled = settings.splitTunnelingEnabled,
            splitTunnelPackages = settings.splitTunnelPackages
        )
        vpnEngine.connect(target, options)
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

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch { prefs.setAutoReconnect(enabled) }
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
