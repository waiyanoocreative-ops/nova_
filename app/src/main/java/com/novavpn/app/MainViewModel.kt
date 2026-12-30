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
import kotlinx.coroutines.Job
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
    private var failoverQueue: List<VpnServer> = emptyList()
    private var failoverIndex = 0
    private var authTimeoutExtended = false
    private var connectWatchdogJob: Job? = null
    private var switchJob: Job? = null
    // Temporarily skip servers that refused/timed out on this user's network (5-min cooldown)
    private val failedServerUntilMs = mutableMapOf<String, Long>()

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
                _uiState.update { prev ->
                    val displayMsg = if (
                        userWantsConnected &&
                        failoverQueue.size > 1 &&
                        status.state == VpnState.CONNECTING
                    ) {
                        val srv = status.activeServer ?: failoverQueue.getOrNull(failoverIndex)
                        val name = srv?.displayCountryName ?: "server"
                        "Trying $name (${failoverIndex + 1}/${failoverQueue.size})…"
                    } else {
                        status.message
                    }
                    prev.copy(vpnStatus = status.copy(message = displayMsg))
                }

                when (status.state) {
                    VpnState.CONNECTING -> {
                        if (status.isServerReplied && !authTimeoutExtended) {
                            authTimeoutExtended = true
                            // Server already replied (TLS/AUTH active) — give it room to finish!
                            scheduleWatchdog(AUTH_TIMEOUT_MS)
                        }
                    }
                    VpnState.CONNECTED -> {
                        connectWatchdogJob?.cancel()
                        connectWatchdogJob = null
                        adManager.markConnectedOnce()
                        status.activeServer?.let { connectedSrv ->
                            _uiState.update { it.copy(selectedServer = connectedSrv) }
                        }
                    }
                    VpnState.ERROR -> {
                        if (userWantsConnected) {
                            failoverQueue.getOrNull(failoverIndex)?.let { bad ->
                                failedServerUntilMs[bad.id] = System.currentTimeMillis() + FAILED_COOLDOWN_MS
                            }
                            tryNextFailoverServer()
                        }
                    }
                    else -> Unit
                }
            }
        }
        loadStartupData()
    }

    private fun loadStartupData() {
        viewModelScope.launch {
            val initial = repository.loadInitialServers()
            val sortedInitial = sortByQuality(initial.servers)
            _uiState.update { current ->
                current.copy(
                    servers = sortedInitial,
                    serverSource = initial.source,
                    serversUpdatedAt = initial.updatedAt,
                    selectedServer = resolveSelectedServer(sortedInitial, current.settings)
                )
            }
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
                val sortedRemote = sortByQuality(result.servers)
                current.copy(
                    servers = sortedRemote,
                    serverSource = result.source,
                    serversUpdatedAt = result.updatedAt,
                    appConfig = config,
                    isRefreshing = false,
                    selectedServer = resolveSelectedServer(sortedRemote, current.settings),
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
            val updated = sortByQuality(
                currentServers.map { srv ->
                    if (results.containsKey(srv.id)) srv.copy(pingMs = results[srv.id]) else srv
                }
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

    fun selectServer(server: VpnServer, autoSwitchIfActive: Boolean = false): Boolean {
        val currentState = _uiState.value
        val currentVpn = currentState.vpnStatus.state
        val isActive = currentVpn == VpnState.CONNECTED || currentVpn == VpnState.CONNECTING
        val isSameServer = currentState.vpnStatus.activeServer?.id == server.id

        viewModelScope.launch { prefs.setSelectedServerId(server.id) }
        _uiState.update { it.copy(selectedServer = server) }

        if (autoSwitchIfActive && isActive && !isSameServer) {
            switchJob?.cancel()
            switchJob = viewModelScope.launch {
                cancelConnectionAttempt()
                vpnEngine.disconnect()
                delay(400L)
                userWantsConnected = true
                failoverQueue = buildFailoverQueue(server, _uiState.value.servers)
                failoverIndex = 0
                attemptCurrentCandidate()
            }
            return true
        }
        return false
    }

    fun connectSelectedOrDisconnect() {
        val currentVpn = _uiState.value.vpnStatus.state
        if (currentVpn == VpnState.DISCONNECTING) return

        viewModelScope.launch {
            if (currentVpn == VpnState.CONNECTED || currentVpn == VpnState.CONNECTING) {
                switchJob?.cancel()
                switchJob = null
                cancelConnectionAttempt()
                vpnEngine.disconnect()
            } else {
                val target = _uiState.value.selectedServer ?: return@launch
                userWantsConnected = true
                failoverQueue = buildFailoverQueue(target, _uiState.value.servers)
                failoverIndex = 0
                attemptCurrentCandidate()
            }
        }
    }

    private fun buildFailoverQueue(primary: VpnServer, all: List<VpnServer>): List<VpnServer> {
        val now = System.currentTimeMillis()
        failedServerUntilMs.entries.removeAll { it.value <= now }

        val candidates = mutableListOf<VpnServer>()
        val usedIds = mutableSetOf<String>()
        val usedCountries = mutableSetOf<String>()

        // Put user's chosen server first ONLY if it hasn't just failed
        if (primary.id !in failedServerUntilMs) {
            candidates.add(primary)
            usedIds.add(primary.id)
            usedCountries.add(primary.countryShort)
        }

        // Prefer healthy backup servers in the SAME country first
        val rankedSameCountry = all.filter {
            it.isXray &&
                it.id !in usedIds &&
                it.id !in failedServerUntilMs &&
                it.countryShort == primary.countryShort
        }.sortedWith(
            compareBy<VpnServer> { it.quality.sortOrder }
                .thenBy { it.pingMs ?: Int.MAX_VALUE }
        )
        for (srv in rankedSameCountry.take(3)) {
            if (candidates.size >= MAX_FAILOVER_SERVERS) break
            candidates.add(srv)
            usedIds.add(srv.id)
        }

        // Then fill remaining slots with best healthy servers from different countries
        val rankedOthers = all.filter {
            it.isXray && it.id !in usedIds && it.id !in failedServerUntilMs
        }.sortedWith(
            compareBy<VpnServer> { it.quality.sortOrder }
                .thenBy { it.pingMs ?: Int.MAX_VALUE }
        )

        for (srv in rankedOthers) {
            if (candidates.size >= MAX_FAILOVER_SERVERS) break
            if (srv.countryShort !in usedCountries) {
                candidates.add(srv)
                usedIds.add(srv.id)
                usedCountries.add(srv.countryShort)
            }
        }
        for (srv in rankedOthers) {
            if (candidates.size >= MAX_FAILOVER_SERVERS) break
            if (srv.id !in usedIds) {
                candidates.add(srv)
                usedIds.add(srv.id)
            }
        }

        // If every server was in cooldown, clear cooldown and try primary again
        if (candidates.isEmpty()) {
            failedServerUntilMs.clear()
            candidates.add(primary)
        }
        return candidates
    }

    private suspend fun attemptCurrentCandidate() {
        val candidate = failoverQueue.getOrNull(failoverIndex) ?: run {
            cancelConnectionAttempt()
            return
        }
        connectWatchdogJob?.cancel()
        authTimeoutExtended = false
        _uiState.update { it.copy(selectedServer = candidate) }
        connectToServer(candidate)
        scheduleWatchdog(WAIT_REPLY_TIMEOUT_MS)
    }

    private fun scheduleWatchdog(timeoutMs: Long) {
        connectWatchdogJob?.cancel()
        connectWatchdogJob = viewModelScope.launch {
            delay(timeoutMs)
            if (userWantsConnected && _uiState.value.vpnStatus.state != VpnState.CONNECTED) {
                tryNextFailoverServer()
            }
        }
    }

    private fun tryNextFailoverServer() {
        connectWatchdogJob?.cancel()
        connectWatchdogJob = null
        if (!userWantsConnected) return

        failoverQueue.getOrNull(failoverIndex)?.let { bad ->
            failedServerUntilMs[bad.id] = System.currentTimeMillis() + FAILED_COOLDOWN_MS
        }

        val nextIdx = failoverIndex + 1
        if (nextIdx >= failoverQueue.size) {
            userWantsConnected = false
            viewModelScope.launch {
                vpnEngine.disconnect()
                _uiState.update {
                    it.copy(
                        vpnStatus = VpnStatus(
                            state = VpnState.ERROR,
                            message = "Could not connect. Try tapping Ping or another server."
                        )
                    )
                }
            }
            return
        }

        failoverIndex = nextIdx
        viewModelScope.launch {
            vpnEngine.disconnect()
            delay(250L)
            if (userWantsConnected) {
                attemptCurrentCandidate()
            }
        }
    }

    private fun cancelConnectionAttempt() {
        userWantsConnected = false
        connectWatchdogJob?.cancel()
        connectWatchdogJob = null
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

    private fun sortByQuality(list: List<VpnServer>): List<VpnServer> {
        return list.sortedWith(
            compareByDescending<VpnServer> { it.pinned }
                .thenBy { it.quality.sortOrder }
                .thenBy { it.pingMs ?: Int.MAX_VALUE }
                .thenByDescending { it.speedMbps }
        )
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

    companion object {
        private const val MAX_FAILOVER_SERVERS = 6
        private const val WAIT_REPLY_TIMEOUT_MS = 6_000L
        private const val AUTH_TIMEOUT_MS = 12_000L
        private const val FAILED_COOLDOWN_MS = 5 * 60_000L
    }
}
