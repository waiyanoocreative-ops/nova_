package com.novavpn.app.vpn

import android.content.Context
import android.content.Intent
import android.util.Base64
import com.novavpn.app.data.VpnServer
import de.blinkt.openvpn.VpnProfile
import de.blinkt.openvpn.core.ConfigParser
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.ProfileManager
import de.blinkt.openvpn.core.VPNLaunchHelper
import de.blinkt.openvpn.core.VpnStatus as LibVpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.StringReader
import java.util.HashSet

/**
 * Real OpenVPN engine backed by open-source `ics-openvpn` (`vpnLib` module).
 *
 * Supports:
 * - VPN Gate OpenVPN base64 profiles with `vpn` / `vpn` credentials
 * - Legacy cipher compatibility (`AES-128-CBC` / `data-ciphers-fallback`)
 * - Custom DNS override (Cloudflare / Google / Quad9)
 * - LAN Bypass and Split Tunneling (disallowed/bypassed app packages)
 * - Live connection state and upload/download traffic counters
 */
class IcsOpenVpnEngine(private val appContext: Context) : VpnEngine {

    override val engineName: String = "OpenVPN (ics-openvpn v0.7.69)"

    private val _status = MutableStateFlow(VpnStatus())
    override val status: StateFlow<VpnStatus> = _status.asStateFlow()

    @Volatile
    private var currentServer: VpnServer? = null

    @Volatile
    private var connectedTimestampMs: Long? = null

    private var lastByteUpdateMs: Long = 0L

    private val stateListener = object : LibVpnStatus.StateListener {
        override fun updateState(
            state: String?,
            logmessage: String?,
            localizedResId: Int,
            level: ConnectionStatus?,
            intent: Intent?
        ) {
            val mapped = when (level) {
                ConnectionStatus.LEVEL_CONNECTED -> VpnState.CONNECTED
                ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET,
                ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED,
                ConnectionStatus.LEVEL_START,
                ConnectionStatus.LEVEL_WAITING_FOR_USER_INPUT,
                ConnectionStatus.LEVEL_VPNPAUSED -> VpnState.CONNECTING
                ConnectionStatus.LEVEL_AUTH_FAILED -> VpnState.ERROR
                ConnectionStatus.LEVEL_NONETWORK -> VpnState.ERROR
                ConnectionStatus.LEVEL_NOTCONNECTED,
                ConnectionStatus.UNKNOWN_LEVEL,
                null -> VpnState.DISCONNECTED
            }

            if (mapped == VpnState.CONNECTED && connectedTimestampMs == null) {
                connectedTimestampMs = System.currentTimeMillis()
            } else if (mapped == VpnState.DISCONNECTED || mapped == VpnState.ERROR) {
                connectedTimestampMs = null
                lastByteUpdateMs = 0L
            }

            val friendlyMsg = when (level) {
                ConnectionStatus.LEVEL_CONNECTED ->
                    currentServer?.let { "Connected to ${it.countryLong} (${it.protocolLabel})" }
                        ?: "Secure tunnel active"
                ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET ->
                    "Waiting for server reply…"
                ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED ->
                    "Server replied, authenticating…"
                ConnectionStatus.LEVEL_START ->
                    "Starting OpenVPN tunnel…"
                ConnectionStatus.LEVEL_AUTH_FAILED ->
                    "Authentication failed on server"
                ConnectionStatus.LEVEL_NONETWORK ->
                    "No internet connection"
                ConnectionStatus.LEVEL_VPNPAUSED ->
                    "Connection paused"
                else -> logmessage?.takeIf { it.isNotBlank() }
            }

            _status.update { prev ->
                val resetStats = mapped == VpnState.DISCONNECTED || mapped == VpnState.ERROR
                prev.copy(
                    state = mapped,
                    activeServer = if (resetStats) null else (currentServer ?: prev.activeServer),
                    connectedAtEpochMs = connectedTimestampMs,
                    message = friendlyMsg,
                    bytesIn = if (resetStats) 0L else prev.bytesIn,
                    bytesOut = if (resetStats) 0L else prev.bytesOut,
                    speedInBytesPerSec = if (resetStats) 0L else prev.speedInBytesPerSec,
                    speedOutBytesPerSec = if (resetStats) 0L else prev.speedOutBytesPerSec
                )
            }
        }

        override fun setConnectedVPN(uuid: String?) {
            // Tracked via stateListener + currentServer
        }
    }

    private val byteCountListener = LibVpnStatus.ByteCountListener { bytesIn, bytesOut, diffIn, diffOut ->
        val now = System.currentTimeMillis()
        val elapsedSec = if (lastByteUpdateMs > 0L) {
            ((now - lastByteUpdateMs) / 1000.0).coerceAtLeast(0.5)
        } else {
            2.0
        }
        lastByteUpdateMs = now
        val inRate = (diffIn / elapsedSec).toLong().coerceAtLeast(0L)
        val outRate = (diffOut / elapsedSec).toLong().coerceAtLeast(0L)
        _status.update { prev ->
            if (prev.state == VpnState.CONNECTED) {
                prev.copy(
                    bytesIn = bytesIn,
                    bytesOut = bytesOut,
                    speedInBytesPerSec = inRate,
                    speedOutBytesPerSec = outRate
                )
            } else {
                prev
            }
        }
    }

    init {
        LibVpnStatus.addStateListener(stateListener)
        LibVpnStatus.addByteCountListener(byteCountListener)
    }

    override suspend fun connect(server: VpnServer, options: VpnConnectionOptions) {
        if (server.ovpnBase64.isBlank()) {
            _status.value = VpnStatus(
                state = VpnState.ERROR,
                activeServer = null,
                message = "No .ovpn profile found. Pull to refresh Servers for live VPN Gate nodes."
            )
            return
        }

        currentServer = server
        connectedTimestampMs = null
        lastByteUpdateMs = 0L

        _status.value = VpnStatus(
            state = VpnState.CONNECTING,
            activeServer = server,
            message = "Preparing ${server.protocolLabel} (DNS ${options.dnsProvider.primaryIp})…"
        )

        val prepResult = withContext(Dispatchers.IO) {
            runCatching {
                val rawOvpn = String(
                    Base64.decode(server.ovpnBase64, Base64.DEFAULT),
                    Charsets.UTF_8
                )
                val normalizedOvpn = applyLegacyCipherCompat(rawOvpn, server.legacyCipher)
                val parser = ConfigParser()
                parser.parseConfig(StringReader(normalizedOvpn))
                val profile = parser.convertProfile()
                    ?: throw IllegalStateException("Failed to convert OpenVPN profile.")

                profile.mName = server.name
                profile.mUsername = options.username
                profile.mPassword = options.password
                profile.mUseDefaultRoute = true
                profile.mUsePull = true
                profile.mOverrideDNS = true
                profile.mDNS1 = options.dnsProvider.primaryIp
                profile.mDNS2 = options.dnsProvider.secondaryIp
                profile.mAllowLocalLAN = options.bypassLan
                profile.mTemporaryProfile = true

                if (server.legacyCipher) {
                    val cipherList = "AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-128-CBC:AES-256-CBC"
                    profile.mDataCiphers = cipherList
                    if (profile.mCipher.isNullOrBlank()) {
                        profile.mCipher = server.cipher.ifBlank { "AES-128-CBC" }
                    }
                }

                // Split tunneling: listed apps bypass the VPN tunnel
                profile.mAllowedAppsVpnAreDisallowed = true
                profile.mAllowedAppsVpn = HashSet<String>().apply {
                    if (options.splitTunnelingEnabled) {
                        addAll(options.splitTunnelPackages)
                    }
                }

                val checkRes = profile.checkProfile(appContext)
                if (checkRes != de.blinkt.openvpn.R.string.no_error_found) {
                    throw IllegalStateException("Invalid OpenVPN config: ${appContext.getString(checkRes)}")
                }

                ProfileManager.setTemporaryProfile(appContext, profile)
                profile
            }
        }

        prepResult.onSuccess { profile ->
            try {
                VPNLaunchHelper.startOpenVpn(profile, appContext, "NovaVPN connect", true)
            } catch (e: Exception) {
                currentServer = null
                _status.value = VpnStatus(
                    state = VpnState.ERROR,
                    activeServer = null,
                    message = "Failed to start OpenVPN: ${e.message}"
                )
            }
        }.onFailure { err ->
            currentServer = null
            _status.value = VpnStatus(
                state = VpnState.ERROR,
                activeServer = null,
                message = err.message ?: "Failed to prepare OpenVPN profile."
            )
        }
    }

    override suspend fun disconnect() {
        _status.update {
            it.copy(
                state = VpnState.DISCONNECTING,
                message = "Disconnecting…"
            )
        }
        try {
            val intent = Intent(appContext, OpenVPNService::class.java).apply {
                action = OpenVPNService.DISCONNECT_VPN
            }
            appContext.startService(intent)
        } catch (_: Exception) {
            // If service is already stopped, cleanly reset state
            currentServer = null
            connectedTimestampMs = null
            _status.value = VpnStatus(state = VpnState.DISCONNECTED)
        }
    }

    private fun applyLegacyCipherCompat(rawOvpn: String, isLegacy: Boolean): String {
        if (!isLegacy) return rawOvpn
        val sb = StringBuilder(rawOvpn.trimEnd())
        sb.append('\n')
        if (!rawOvpn.contains("data-ciphers-fallback", ignoreCase = true)) {
            sb.append("data-ciphers-fallback AES-128-CBC\n")
        }
        if (!rawOvpn.contains("data-ciphers ", ignoreCase = true)) {
            sb.append("data-ciphers AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-128-CBC:AES-256-CBC\n")
        }
        return sb.toString()
    }

    private fun VpnProfile.toDebugSummary(): String = "$mName ($mDNS1 / LAN=$mAllowLocalLAN)"
}
