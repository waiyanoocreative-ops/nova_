package com.novavpn.app.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import com.novavpn.app.MainActivity
import com.novavpn.app.R
import go.Seq
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

/**
 * Native Android VpnService powered by official Xray-core (`libv2ray.aar` v26.12.22).
 * Uses Xray's built-in TUN inbound (`startLoop(configJson, tunFd)`).
 */
class NovaXrayVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreController: CoreController? = null
    private var statsJob: Job? = null
    private var lastBytesIn = 0L
    private var lastBytesOut = 0L
    private var lastStatsTimeMs = 0L
    private var currentServerName = "NovaVPN"

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        runCatching {
            Seq.setContext(applicationContext)
            Libv2ray.initCoreEnv(filesDir.absolutePath, "")
        }.onFailure {
            Log.e(TAG, "Failed to init Xray core env", it)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val configJson = intent.getStringExtra(EXTRA_CONFIG_JSON).orEmpty()
                val serverName = intent.getStringExtra(EXTRA_SERVER_NAME).orEmpty().ifBlank { "NovaVPN" }
                val dns1 = intent.getStringExtra(EXTRA_DNS1).orEmpty().ifBlank { "1.1.1.1" }
                val dns2 = intent.getStringExtra(EXTRA_DNS2).orEmpty().ifBlank { "1.0.0.1" }
                val bypassApps = intent.getStringArrayListExtra(EXTRA_BYPASS_APPS) ?: arrayListOf()
                if (configJson.isBlank()) {
                    emitState(VpnState.ERROR, "Missing Xray server configuration.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                currentServerName = serverName
                startForegroundWithNotification("Connecting to $serverName…")
                scope.launch {
                    startTunnel(configJson, serverName, dns1, dns2, bypassApps)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun startTunnel(
        configJson: String,
        serverName: String,
        dns1: String,
        dns2: String,
        bypassApps: List<String>
    ) {
        val startAttemptMs = System.currentTimeMillis()
        cleanupCoreOnly()
        emitState(VpnState.CONNECTING, "Connecting to $serverName…")

        try {
            val builder = Builder()
                .setSession(serverName)
                .setMtu(1500)
                .addAddress("10.0.0.2", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(dns1)
                .addDnsServer(dns2)

            // Prevent routing loop: Xray's own outbound sockets bypass tun0 natively
            runCatching { builder.addDisallowedApplication(packageName) }
            for (pkg in bypassApps) {
                if (pkg.isNotBlank() && pkg != packageName) {
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }

            val pfd = builder.establish()
                ?: throw IllegalStateException("Android VPN permission was revoked or denied.")
            vpnInterface = pfd

            val callback = object : CoreCallbackHandler {
                override fun startup(): Long = 0L
                override fun shutdown(): Long = 0L
                override fun onEmitStatus(code: Long, status: String?): Long {
                    if (!status.isNullOrBlank()) Log.i(TAG, "[$code] $status")
                    return 0L
                }
            }

            val controller = Libv2ray.newCoreController(callback)
            coreController = controller
            Log.i(TAG, "Starting Xray core for $serverName (fd=${pfd.fd})")
            controller.startLoop(configJson, pfd.fd)

            if (!controller.isRunning) {
                throw IllegalStateException("Xray core failed to start.")
            }

            // Hold Connecting radar animation briefly so transition feels smooth and intentional
            val elapsedMs = System.currentTimeMillis() - startAttemptMs
            if (elapsedMs < MIN_CONNECTING_MS) {
                delay(MIN_CONNECTING_MS - elapsedMs)
                if (!controller.isRunning) {
                    throw IllegalStateException("Xray core stopped while connecting.")
                }
            }

            lastBytesIn = 0L
            lastBytesOut = 0L
            lastStatsTimeMs = System.currentTimeMillis()
            val connectedAt = System.currentTimeMillis()
            _status.update {
                it.copy(
                    state = VpnState.CONNECTED,
                    connectedAtEpochMs = connectedAt,
                    isServerReplied = true,
                    message = "Connected to $serverName",
                    bytesIn = 0L,
                    bytesOut = 0L,
                    speedInBytesPerSec = 0L,
                    speedOutBytesPerSec = 0L
                )
            }
            updateNotification("Connected · $serverName")
            showConnectedAlertNotification(serverName)
            startStatsPolling(controller, serverName)
        } catch (e: Exception) {
            Log.e(TAG, "Xray startTunnel failed", e)
            cleanupCoreOnly()
            emitState(VpnState.ERROR, e.message ?: "Failed to connect.")
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun startStatsPolling(controller: CoreController, serverName: String) {
        statsJob?.cancel()
        val uid = Process.myUid()
        val baseRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
        val baseTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
        lastBytesIn = 0L
        lastBytesOut = 0L
        lastStatsTimeMs = System.currentTimeMillis()

        statsJob = scope.launch {
            while (isActive && controller.isRunning) {
                delay(1000L)
                try {
                    val uidRx = TrafficStats.getUidRxBytes(uid)
                    val uidTx = TrafficStats.getUidTxBytes(uid)
                    val totalIn = if (uidRx >= baseRx && uidRx != TrafficStats.UNSUPPORTED.toLong()) {
                        uidRx - baseRx
                    } else {
                        lastBytesIn
                    }
                    val totalOut = if (uidTx >= baseTx && uidTx != TrafficStats.UNSUPPORTED.toLong()) {
                        uidTx - baseTx
                    } else {
                        lastBytesOut
                    }

                    val now = System.currentTimeMillis()
                    val elapsedSec = ((now - lastStatsTimeMs) / 1000.0).coerceAtLeast(0.5)
                    val speedIn = ((totalIn - lastBytesIn).coerceAtLeast(0L) / elapsedSec).toLong()
                    val speedOut = ((totalOut - lastBytesOut).coerceAtLeast(0L) / elapsedSec).toLong()
                    lastBytesIn = totalIn
                    lastBytesOut = totalOut
                    lastStatsTimeMs = now

                    _status.update { prev ->
                        if (prev.state == VpnState.CONNECTED) {
                            prev.copy(
                                bytesIn = totalIn,
                                bytesOut = totalOut,
                                speedInBytesPerSec = speedIn,
                                speedOutBytesPerSec = speedOut
                            )
                        } else prev
                    }
                } catch (_: Exception) {
                    // Ignore transient stats read error
                }
            }
            if (_status.value.state == VpnState.CONNECTED) {
                updateNotification("Disconnected")
                emitState(VpnState.DISCONNECTED, null)
            }
        }
    }

    private fun stopTunnel() {
        emitState(VpnState.DISCONNECTING, "Disconnecting…")
        scope.launch {
            cleanupCoreOnly()
            emitState(VpnState.DISCONNECTED, null)
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun cleanupCoreOnly() {
        statsJob?.cancel()
        statsJob = null
        runCatching { coreController?.stopLoop() }
        coreController = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    private fun emitState(state: VpnState, message: String?) {
        _status.update { prev ->
            val reset = state == VpnState.DISCONNECTED || state == VpnState.ERROR
            prev.copy(
                state = state,
                activeServer = if (reset) null else prev.activeServer,
                connectedAtEpochMs = if (reset) null else prev.connectedAtEpochMs,
                isServerReplied = if (reset) false else prev.isServerReplied,
                message = message,
                bytesIn = if (reset) 0L else prev.bytesIn,
                bytesOut = if (reset) 0L else prev.bytesOut,
                speedInBytesPerSec = if (reset) 0L else prev.speedInBytesPerSec,
                speedOutBytesPerSec = if (reset) 0L else prev.speedOutBytesPerSec
            )
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NovaVPN Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows active NovaVPN connection status"
                setShowBadge(false)
            }
            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "NovaVPN Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts you when NovaVPN finishes connecting"
                enableVibration(true)
            }
            mgr.createNotificationChannel(channel)
            mgr.createNotificationChannel(alertChannel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, NovaXrayVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nova_stat)
            .setColor(0xFFD8FA00.toInt())
            .setContentTitle("NovaVPN")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
    }

    private fun startForegroundWithNotification(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(text: String) {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.notify(NOTIF_ID, buildNotification(text))
    }

    private fun showConnectedAlertNotification(serverName: String) {
        val mgr = getSystemService(NotificationManager::class.java)
        val openAppIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val alert = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nova_stat)
            .setColor(0xFFD8FA00.toInt())
            .setContentTitle("NovaVPN Protected")
            .setContentText("Connected to $serverName · Your traffic is encrypted")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()
        runCatching { mgr.notify(NOTIF_ALERT_ID, alert) }
    }

    private fun stopForegroundCompat() {
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIF_ALERT_ID) }
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        cleanupCoreOnly()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NovaXray"
        private const val CHANNEL_ID = "novavpn_xray"
        private const val ALERT_CHANNEL_ID = "novavpn_alerts"
        private const val NOTIF_ID = 2001
        private const val NOTIF_ALERT_ID = 2002
        private const val MIN_CONNECTING_MS = 1800L

        const val ACTION_START = "com.novavpn.app.XRAY_START"
        const val ACTION_STOP = "com.novavpn.app.XRAY_STOP"
        const val EXTRA_CONFIG_JSON = "extra_config_json"
        const val EXTRA_SERVER_NAME = "extra_server_name"
        const val EXTRA_DNS1 = "extra_dns1"
        const val EXTRA_DNS2 = "extra_dns2"
        const val EXTRA_BYPASS_APPS = "extra_bypass_apps"

        private val _status = MutableStateFlow(VpnStatus())
        val sharedStatus: StateFlow<VpnStatus> = _status.asStateFlow()

        internal fun setActiveServer(server: com.novavpn.app.data.VpnServer?) {
            _status.update { it.copy(activeServer = server) }
        }
    }
}
