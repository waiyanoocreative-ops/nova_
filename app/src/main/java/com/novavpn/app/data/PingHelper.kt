package com.novavpn.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.random.Random

/**
 * Real OpenVPN handshake latency checker for BOTH TCP and UDP servers.
 *
 * Sends a real `P_CONTROL_HARD_RESET_CLIENT_V2` packet and waits for
 * `P_CONTROL_HARD_RESET_SERVER_V2` (opcode 8).
 * Immediately filters out dead, overloaded, or ISP-blocked servers.
 */
object PingHelper {

    private const val CONNECT_TIMEOUT_MS = 2000
    private const val READ_TIMEOUT_MS = 2200
    private const val MAX_CONCURRENT = 6

    suspend fun measureAll(servers: List<VpnServer>): Map<String, Int?> = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT)
        servers.map { server ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    server.id to if (server.isUdp) {
                        measureOpenVpnUdpMs(server.ip, server.port)
                    } else {
                        measureOpenVpnTcpMs(server.ip, server.port)
                    }
                }
            }
        }.awaitAll().toMap()
    }

    private fun buildOpenVpnResetPayload(): ByteArray {
        val buf = ByteArray(14)
        buf[0] = 0x38 // opcode 7 (HARD_RESET_CLIENT_V2) << 3 | key_id 0
        for (i in 1..8) {
            buf[i] = Random.nextInt(256).toByte()
        }
        buf[9] = 0x00 // ack count = 0
        return buf
    }

    private fun buildOpenVpnTcpProbe(): ByteArray {
        val payload = buildOpenVpnResetPayload()
        val buf = ByteArray(16)
        buf[0] = 0x00
        buf[1] = payload.size.toByte()
        System.arraycopy(payload, 0, buf, 2, payload.size)
        return buf
    }

    private suspend fun measureOpenVpnUdpMs(host: String, port: Int): Int? =
        withContext(Dispatchers.IO) {
            if (host.isBlank() || host == "0.0.0.0" || port !in 1..65535) return@withContext null
            val startNs = System.nanoTime()
            return@withContext try {
                DatagramSocket().use { socket ->
                    socket.soTimeout = READ_TIMEOUT_MS
                    val addr = InetAddress.getByName(host)
                    val probe = buildOpenVpnResetPayload()
                    socket.send(DatagramPacket(probe, probe.size, addr, port))
                    val recvBuf = ByteArray(64)
                    val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
                    socket.receive(recvPkt)
                    if (recvPkt.length >= 1 && ((recvBuf[0].toInt() and 0xFF) shr 3) == 8) {
                        ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    } else {
                        null
                    }
                }
            } catch (_: Exception) {
                null
            }
        }

    private suspend fun measureOpenVpnTcpMs(host: String, port: Int): Int? =
        withContext(Dispatchers.IO) {
            if (host.isBlank() || host == "0.0.0.0" || port !in 1..65535) return@withContext null
            val startNs = System.nanoTime()
            return@withContext try {
                Socket().use { socket ->
                    socket.soTimeout = READ_TIMEOUT_MS
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    val out = socket.getOutputStream()
                    out.write(buildOpenVpnTcpProbe())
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
}
