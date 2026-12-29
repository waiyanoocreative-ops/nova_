package com.novavpn.app.data

import com.novavpn.app.vpn.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.Libv2ray

/**
 * Real end-to-end HTTPS latency checker using Xray-core's `Libv2ray.measureOutboundDelay`.
 * Measures true proxy round-trip speed to Google's generate_204 straight from the user's phone.
 */
object PingHelper {

    private const val DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    private const val MAX_CONCURRENT = 4

    suspend fun measureAll(servers: List<VpnServer>): Map<String, Int?> = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT)
        servers.map { server ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    server.id to measureXrayDelay(server)
                }
            }
        }.awaitAll().toMap()
    }

    private suspend fun measureXrayDelay(server: VpnServer): Int? = withContext(Dispatchers.IO) {
        if (server.xrayOutboundJson.isBlank()) return@withContext null
        return@withContext try {
            val probeConfig = XrayConfigBuilder.buildProbeConfig(server.xrayOutboundJson)
            val delayMs = Libv2ray.measureOutboundDelay(probeConfig, DELAY_TEST_URL)
            if (delayMs > 0) delayMs.toInt() else null
        } catch (_: Exception) {
            null
        }
    }
}
