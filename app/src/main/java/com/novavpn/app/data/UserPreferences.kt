package com.novavpn.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.novaDataStore: DataStore<Preferences> by preferencesDataStore(name = "novavpn_prefs")

data class UserSettings(
    val selectedServerId: String? = null,
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
    val preferUdp: Boolean = true,
    val bypassLan: Boolean = true,
    val autoReconnect: Boolean = false,
    val splitTunnelingEnabled: Boolean = false,
    val splitTunnelPackages: Set<String> = emptySet()
)

class UserPreferences(private val context: Context) {

    private object Keys {
        val SELECTED_SERVER_ID = stringPreferencesKey("selected_server_id")
        val DNS_PROVIDER = stringPreferencesKey("dns_provider")
        val PREFER_UDP = booleanPreferencesKey("prefer_udp")
        val BYPASS_LAN = booleanPreferencesKey("bypass_lan")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val SPLIT_TUNNEL_ENABLED = booleanPreferencesKey("split_tunnel_enabled")
        val SPLIT_TUNNEL_PACKAGES = stringSetPreferencesKey("split_tunnel_packages")
    }

    val settingsFlow: Flow<UserSettings> = context.novaDataStore.data.map { prefs ->
        UserSettings(
            selectedServerId = prefs[Keys.SELECTED_SERVER_ID],
            dnsProvider = DnsProvider.fromId(prefs[Keys.DNS_PROVIDER]),
            preferUdp = prefs[Keys.PREFER_UDP] ?: true,
            bypassLan = prefs[Keys.BYPASS_LAN] ?: true,
            autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: false,
            splitTunnelingEnabled = prefs[Keys.SPLIT_TUNNEL_ENABLED] ?: false,
            splitTunnelPackages = prefs[Keys.SPLIT_TUNNEL_PACKAGES] ?: emptySet()
        )
    }

    suspend fun setSelectedServerId(serverId: String) {
        context.novaDataStore.edit { it[Keys.SELECTED_SERVER_ID] = serverId }
    }

    suspend fun setDnsProvider(provider: DnsProvider) {
        context.novaDataStore.edit { it[Keys.DNS_PROVIDER] = provider.id }
    }

    suspend fun setPreferUdp(enabled: Boolean) {
        context.novaDataStore.edit { it[Keys.PREFER_UDP] = enabled }
    }

    suspend fun setBypassLan(enabled: Boolean) {
        context.novaDataStore.edit { it[Keys.BYPASS_LAN] = enabled }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        context.novaDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
    }

    suspend fun setSplitTunnelingEnabled(enabled: Boolean) {
        context.novaDataStore.edit { it[Keys.SPLIT_TUNNEL_ENABLED] = enabled }
    }

    suspend fun setSplitTunnelPackages(packages: Set<String>) {
        context.novaDataStore.edit { it[Keys.SPLIT_TUNNEL_PACKAGES] = packages }
    }
}
