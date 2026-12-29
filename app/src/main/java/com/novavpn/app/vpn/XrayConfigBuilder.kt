package com.novavpn.app.vpn

import com.novavpn.app.data.DnsProvider
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds clean Xray-core JSON configs for Android built-in TUN (`startLoop(config, tunFd)`)
 * and for real end-to-end delay probing (`Libv2ray.measureOutboundDelay`).
 */
object XrayConfigBuilder {

    fun buildTunnelConfig(
        outboundJson: String,
        dnsProvider: DnsProvider,
        bypassLan: Boolean
    ): String {
        val outbound = JSONObject(outboundJson).apply {
            put("tag", "proxy")
        }

        val stats = JSONObject()
        val log = JSONObject().put("loglevel", "warning")
        val policy = JSONObject()
            .put(
                "levels",
                JSONObject().put(
                    "8",
                    JSONObject()
                        .put("handshake", 4)
                        .put("connIdle", 300)
                        .put("uplinkOnly", 1)
                        .put("downlinkOnly", 1)
                )
            )
            .put(
                "system",
                JSONObject()
                    .put("statsOutboundUplink", true)
                    .put("statsOutboundDownlink", true)
            )

        val tunInbound = JSONObject()
            .put("tag", "tun")
            .put("protocol", "tun")
            .put(
                "settings",
                JSONObject()
                    .put("name", "xray0")
                    .put("MTU", 1500)
                    .put("userLevel", 8)
            )
            .put(
                "sniffing",
                JSONObject()
                    .put("enabled", true)
                    .put("destOverride", JSONArray().put("http").put("tls").put("quic"))
            )

        val directOutbound = JSONObject()
            .put("tag", "direct")
            .put("protocol", "freedom")

        val blockOutbound = JSONObject()
            .put("tag", "block")
            .put("protocol", "blackhole")

        val rules = JSONArray()
        if (bypassLan) {
            rules.put(
                JSONObject()
                    .put("type", "field")
                    .put(
                        "ip",
                        JSONArray()
                            .put("10.0.0.0/8")
                            .put("172.16.0.0/12")
                            .put("192.168.0.0/16")
                            .put("127.0.0.0/8")
                    )
                    .put("outboundTag", "direct")
            )
        }
        rules.put(
            JSONObject()
                .put("type", "field")
                .put("network", "tcp,udp")
                .put("outboundTag", "proxy")
        )

        val dns = JSONObject().put(
            "servers",
            JSONArray()
                .put(dnsProvider.primaryIp)
                .put(dnsProvider.secondaryIp)
        )

        return JSONObject()
            .put("stats", stats)
            .put("log", log)
            .put("policy", policy)
            .put("inbounds", JSONArray().put(tunInbound))
            .put("outbounds", JSONArray().put(outbound).put(directOutbound).put(blockOutbound))
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rules))
            .put("dns", dns)
            .toString()
    }

    fun buildProbeConfig(outboundJson: String): String {
        val outbound = JSONObject(outboundJson).apply {
            put("tag", "proxy")
        }
        return JSONObject()
            .put("log", JSONObject().put("loglevel", "none"))
            .put("outbounds", JSONArray().put(outbound))
            .toString()
    }
}
