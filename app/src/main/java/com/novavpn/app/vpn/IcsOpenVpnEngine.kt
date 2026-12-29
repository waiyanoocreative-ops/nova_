package com.novavpn.app.vpn

import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import com.novavpn.app.data.VpnServer
import de.blinkt.openvpn.core.ConfigParser
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.LogItem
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
 * Real OpenVPN engine backed by open-source `ics-openvpn` (`vpnLib` v0.7.69).
 *
 * Configured specifically for reliable VPN Gate connectivity on OpenVPN 2.6 / OpenSSL 3:
 * - `mCompatMode = 20400` (`compat-mode 2.4.0`)
 * - `mUseLegacyProvider = true`
 * - `mTlSCertProfile = "insecure"` (needed for older VPN Gate RSA/SHA1 certs)
 * - `data-ciphers-fallback AES-128-CBC`
 * - Short connect timeouts so dead servers fail fast instead of hanging forever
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

    private val logListener = LibVpnStatus.LogListener { item: LogItem? ->
        if (item != null) {
            val text = item.getString(appContext)
            if (!text.isNullOrBlank()) {
                Log.i(TAG, text)
            }
        }
    }

    private val stateListener = object : LibVpnStatus.StateListener {
        override fun updateState(
            state: String?,
            logmessage: String?,
            localizedResId: Int,
            level: ConnectionStatus?,
            intent: Intent?
        ) {
            Log.i(TAG, "STATE=$state LEVEL=$level MSG=$logmessage")
            val isInstantFail = state == "RECONNECTING" &&
                connectedTimestampMs == null &&
                (logmessage?.contains("connection-failed", ignoreCase = true) == true ||
                    logmessage?.contains("server_poll", ignoreCase = true) == true)

            val mapped = when {
                isInstantFail -> VpnState.ERROR
                level == ConnectionStatus.LEVEL_CONNECTED -> VpnState.CONNECTED
                level == ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET ||
                    level == ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED ||
                    level == ConnectionStatus.LEVEL_START ||
                    level == ConnectionStatus.LEVEL_WAITING_FOR_USER_INPUT ||
                    level == ConnectionStatus.LEVEL_VPNPAUSED -> VpnState.CONNECTING
                level == ConnectionStatus.LEVEL_AUTH_FAILED -> VpnState.ERROR
                level == ConnectionStatus.LEVEL_NONETWORK -> VpnState.ERROR
                level == ConnectionStatus.LEVEL_NOTCONNECTED ||
                    level == ConnectionStatus.UNKNOWN_LEVEL ||
                    level == null -> VpnState.DISCONNECTED
                else -> VpnState.DISCONNECTED
            }

            if (mapped == VpnState.CONNECTED && connectedTimestampMs == null) {
                connectedTimestampMs = System.currentTimeMillis()
            } else if (mapped == VpnState.DISCONNECTED || mapped == VpnState.ERROR) {
                connectedTimestampMs = null
                lastByteUpdateMs = 0L
            }

            val serverLabel = currentServer?.displayCountryName
            val friendlyMsg = when (level) {
                ConnectionStatus.LEVEL_CONNECTED ->
                    if (serverLabel != null) "Connected to $serverLabel" else "Secure tunnel active"
                ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET ->
                    if (serverLabel != null) "Connecting to $serverLabel…" else "Waiting for server…"
                ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED ->
                    if (serverLabel != null) "Handshaking with $serverLabel…" else "Authenticating…"
                ConnectionStatus.LEVEL_START ->
                    if (serverLabel != null) "Starting $serverLabel…" else "Starting OpenVPN…"
                ConnectionStatus.LEVEL_AUTH_FAILED ->
                    "Authentication failed"
                ConnectionStatus.LEVEL_NONETWORK ->
                    "No internet connection"
                ConnectionStatus.LEVEL_VPNPAUSED ->
                    "Connection paused"
                else -> logmessage?.takeIf { it.isNotBlank() }
            }

            val replied = level == ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED ||
                level == ConnectionStatus.LEVEL_CONNECTED

            _status.update { prev ->
                val resetStats = mapped == VpnState.DISCONNECTED || mapped == VpnState.ERROR
                prev.copy(
                    state = mapped,
                    activeServer = if (resetStats) null else (currentServer ?: prev.activeServer),
                    connectedAtEpochMs = connectedTimestampMs,
                    message = friendlyMsg,
                    isServerReplied = if (resetStats) false else (replied || prev.isServerReplied),
                    bytesIn = if (resetStats) 0L else prev.bytesIn,
                    bytesOut = if (resetStats) 0L else prev.bytesOut,
                    speedInBytesPerSec = if (resetStats) 0L else prev.speedInBytesPerSec,
                    speedOutBytesPerSec = if (resetStats) 0L else prev.speedOutBytesPerSec
                )
            }
        }

        override fun setConnectedVPN(uuid: String?) = Unit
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
        LibVpnStatus.addLogListener(logListener)
        LibVpnStatus.addStateListener(stateListener)
        LibVpnStatus.addByteCountListener(byteCountListener)
    }

    override suspend fun connect(server: VpnServer, options: VpnConnectionOptions) {
        if (server.ovpnBase64.isBlank()) {
            _status.value = VpnStatus(
                state = VpnState.ERROR,
                activeServer = null,
                message = "Missing server profile. Pull to refresh Servers."
            )
            return
        }

        currentServer = server
        connectedTimestampMs = null
        lastByteUpdateMs = 0L

        _status.value = VpnStatus(
            state = VpnState.CONNECTING,
            activeServer = server,
            message = "Connecting to ${server.countryLong} (${server.protocolLabel})…"
        )

        val prepResult = withContext(Dispatchers.IO) {
            runCatching {
                val rawOvpn = String(
                    Base64.decode(server.ovpnBase64, Base64.DEFAULT),
                    Charsets.UTF_8
                )
                val normalizedOvpn = prepareFastCompatOvpn(rawOvpn, server.legacyCipher)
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
                profile.mSearchDomain = ""
                profile.mAllowLocalLAN = options.bypassLan
                profile.mTemporaryProfile = true

                // OpenVPN 2.6 + OpenSSL 3 compatibility for VPN Gate servers
                profile.mCompatMode = 20400 // compat-mode 2.4.0
                profile.mUseLegacyProvider = true
                profile.mTlSCertProfile = "insecure"
                if (rawOvpn.contains("auth SHA1", ignoreCase = true) || profile.mAuth.isNullOrBlank()) {
                    profile.mAuth = "SHA1"
                }
                val cipherList = "AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-128-CBC:AES-256-CBC"
                profile.mDataCiphers = cipherList
                if (profile.mCipher.isNullOrBlank()) {
                    profile.mCipher = server.cipher.ifBlank { "AES-128-CBC" }
                }

                // Split tunneling (defaults to empty = all apps protected)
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
                Log.i(TAG, "Starting OpenVPN -> ${server.countryLong} ${server.ip}:${server.port} (${server.protocol})")
                VPNLaunchHelper.startOpenVpn(profile, appContext, "NovaVPN connect", true)
            } catch (e: Exception) {
                Log.e(TAG, "startOpenVpn failed", e)
                currentServer = null
                _status.value = VpnStatus(
                    state = VpnState.ERROR,
                    activeServer = null,
                    message = "Failed to start OpenVPN: ${e.message}"
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "Profile prep failed", err)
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
            currentServer = null
            connectedTimestampMs = null
            _status.value = VpnStatus(state = VpnState.DISCONNECTED)
        }
    }

    private fun prepareFastCompatOvpn(rawOvpn: String, isLegacy: Boolean): String {
        val cleaned = rawOvpn
            .replace(Regex("(?im)^\\s*resolv-retry\\s+infinite\\s*$"), "resolv-retry 8")
            .replace(Regex("(?im)^\\s*verb\\s+\\d+\\s*$"), "verb 1")
            .trimEnd()
        val sb = StringBuilder(cleaned)
        sb.append('\n')
        if (isLegacy && !cleaned.contains("data-ciphers-fallback", ignoreCase = true)) {
            sb.append("data-ciphers-fallback AES-128-CBC\n")
        }
        if (!cleaned.contains("connect-timeout", ignoreCase = true)) {
            sb.append("connect-timeout 8\n")
        }
        if (!cleaned.contains("connect-retry-max", ignoreCase = true)) {
            sb.append("connect-retry-max 2\n")
        }
        if (!cleaned.contains("server-poll-timeout", ignoreCase = true)) {
            sb.append("server-poll-timeout 7\n")
        }
        if (!cleaned.contains("pull-filter ignore \"dhcp-option DNS\"", ignoreCase = true)) {
            sb.append("pull-filter ignore \"dhcp-option DNS\"\n")
        }
        if (!cleaned.contains("verb ", ignoreCase = true)) {
            sb.append("verb 1\n")
        }
        return sb.toString()
    }

    companion object {
        private const val TAG = "NovaOVPN"
    }
}
