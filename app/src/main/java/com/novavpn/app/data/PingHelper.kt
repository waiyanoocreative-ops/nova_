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
import kotlin.random.Random

/**
 * Real OpenVPN handshake latency checker.
 *
 * For TCP OpenVPN servers, sends a real 16-byte `P_CONTROL_HARD_RESET_CLIENT_V2` packet
 * and waits for `P_CONTROL_HARD_RESET_SERVER_V2` (opcode 8).
 * This catches servers that open TCP but are silently overloaded or blocked by ISP DPI.
 */
object PingHelper {

    private const val CONNECT_TIMEOUT_MS = 2000
    private const val READ_TIMEOUT_MS = 2500
    private const val MAX_CONCURRENT = 6

    suspend fun measureAll(servers: List<VpnServer>): Map<String, Int?> = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT)
        servers.map { server ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    server.id to if (server.isUdp) {
                        measureTcpPingMs(server.ip, server.port)
                    } else {
                        measureOpenVpnHandshakeMs(server.ip, server.port)
                    }
                }
            }
        }.awaitAll().toMap()
    }

    private fun buildOpenVpnResetProbe(): ByteArray {
        val buf = ByteArray(16)
        buf[0] = 0x00 // length hi (14 bytes)
        buf[1] = 0x0E // length lo
        buf[2] = 0x38 // opcode 7 (HARD_RESET_CLIENT_V2) << 3 | key_id 0
        for (i in 3..10) {
            buf[i] = Random.nextInt(256).toByte()
        }
        buf[11] = 0x00 // ack count = 0
        // packet id = 0 (bytes 12..15 already zero)
        return buf
    }

    private suspend fun measureOpenVpnHandshakeMs(host: String, port: Int): Int? =
        withContext(Dispatchers.IO) {
            if (host.isBlank() || host == "0.0.0.0" || port !in 1..65535) return@withContext null
            val startNs = System.nanoTime()
            return@withContext try {
                Socket().use { socket ->
                    socket.soTimeout = READ_TIMEOUT_MS
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    val out = socket.getOutputStream()
                    out.write(buildOpenVpnResetProbe())
                    out.flush()
                    val resp = ByteArray(64)
                    val read = socket.getInputStream().read(resp)
                    if (read >= 3 && ((resp[2].toInt() and 0xFF) shr 3) == 8) {
                        ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    } else {
                        null
                    }
                }
            } catch (_: Exception) {
                null
            }
        }

    private suspend fun measureTcpPingMs(host: String, port: Int): Int? =
        withContext(Dispatchers.IO) {
            if (host.isBlank() || host == "0.0.0.0" || port !in 1..65535) return@withContext null
            val startNs = System.nanoTime()
            return@withContext try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                }
                ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
            } catch (_: Exception) {
                null
            }
        }
}
