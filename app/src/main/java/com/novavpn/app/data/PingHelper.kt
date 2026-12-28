package com.novavpn.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Real latency checker using fast concurrent TCP connect probes.
 * Helps users identify the most responsive VPN Gate server from their current network.
 */
object PingHelper {

    private const val TIMEOUT_MS = 1800
    private const val MAX_CONCURRENT = 6

    suspend fun measureAll(servers: List<VpnServer>): Map<String, Int?> = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT)
        servers.map { server ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    server.id to measureTcpPingMs(server.ip, server.port)
                }
            }
        }.awaitAll().toMap()
    }

    private suspend fun measureTcpPingMs(host: String, port: Int): Int? = withContext(Dispatchers.IO) {
        if (host.isBlank() || host == "0.0.0.0" || port !in 1..65535) return@withContext null
        val startNs = System.nanoTime()
        return@withContext try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            }
            ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            null
        }
    }
}
