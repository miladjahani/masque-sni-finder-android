package ir.masque.snifinder.model

import org.json.JSONObject

data class WarpMasqueAccount(
    val privateKeyB64: String,
    val endpointPubKeyPem: String,
    val endpointV4: String = "162.159.198.1",
    val endpointV6: String = "",
    val endpointH2V4: String = "162.159.198.2",
    val endpointH2V6: String = "",
    val ipv4: String = "172.16.0.2",
    val ipv6: String = "",
    val deviceId: String = "",
    val accessToken: String = "",
    val license: String = "",
) {
    fun toUsqueJson(): String {
        val obj = JSONObject()
        obj.put("private_key", privateKeyB64)
        obj.put("endpoint_v4", endpointV4)
        obj.put("endpoint_v6", endpointV6)
        obj.put("endpoint_h2_v4", endpointH2V4)
        obj.put("endpoint_h2_v6", endpointH2V6)
        obj.put("endpoint_pub_key", endpointPubKeyPem)
        obj.put("license", license)
        obj.put("id", deviceId)
        obj.put("access_token", accessToken)
        obj.put("ipv4", ipv4)
        obj.put("ipv6", ipv6)
        return obj.toString(2)
    }

    companion object {
        fun fromUsqueJson(raw: String): WarpMasqueAccount {
            val obj = JSONObject(raw)
            return WarpMasqueAccount(
                privateKeyB64 = obj.getString("private_key"),
                endpointPubKeyPem = obj.optString("endpoint_pub_key", ""),
                endpointV4 = obj.optString("endpoint_v4", "162.159.198.1").ifBlank { "162.159.198.1" },
                endpointV6 = obj.optString("endpoint_v6", ""),
                endpointH2V4 = obj.optString("endpoint_h2_v4", "162.159.198.2").ifBlank { "162.159.198.2" },
                endpointH2V6 = obj.optString("endpoint_h2_v6", ""),
                ipv4 = obj.optString("ipv4", "172.16.0.2").ifBlank { "172.16.0.2" },
                ipv6 = obj.optString("ipv6", ""),
                deviceId = obj.optString("id", ""),
                accessToken = obj.optString("access_token", ""),
                license = obj.optString("license", ""),
            )
        }
    }
}

enum class ScanMode(val labelFa: String) {
    AUTO("خودکار H2+H3"),
    H2_ONLY("HTTP/2 TCP"),
    H3_ONLY("HTTP/3 QUIC"),
}

enum class ExportFormat(val labelFa: String) {
    AETHER("مکمل Aether"),
    URI_QR("لینک + QR"),
    SINGBOX("Husi / sing-box"),
    USQUE("usque CLI"),
    CSV_REPORT("گزارش CSV/TXT"),
}

enum class TunnelStage {
    FAILED,
    TLS_OK,
    CONNECT_OK,
    TUNNEL_VERIFIED,
}

data class NetworkStatus(
    val isConnected: Boolean = true,
    val isAnyVpnActive: Boolean = false,
    val isOtherVpnActive: Boolean = false,
    val transportLabel: String = "نامشخص",
    val operatorName: String = "",
)

data class TunnelTestResult(
    val transport: String,
    val endpoint: String,
    val port: Int,
    val sni: String,
    val stage: TunnelStage = TunnelStage.FAILED,
    val pinVerified: Boolean = false,
    val tlsRttMs: Double? = null,
    val connectRttMs: Double? = null,
    val tunnelRttAvgMs: Double? = null,
    val tunnelJitterMs: Double? = null,
    val packetLossPct: Double = 100.0,
    val dnsVerified: Boolean = false,
    val icmpReceived: Int = 0,
    val icmpSent: Int = 0,
    val connectStatus: Int? = null,
    val operatorTag: String = "",
    val error: String? = null,
    val score: Double = 0.0,
) {
    val isWorking: Boolean
        get() = stage == TunnelStage.TUNNEL_VERIFIED && packetLossPct < 100.0

    fun withComputedScore(): TunnelTestResult {
        val computed = when (stage) {
            TunnelStage.FAILED -> 0.0
            TunnelStage.TLS_OK -> if (pinVerified) 18.0 else 10.0
            TunnelStage.CONNECT_OK -> 35.0
            TunnelStage.TUNNEL_VERIFIED -> {
                val lossScore = (50.0 * (1.0 - packetLossPct / 100.0)).coerceAtLeast(0.0)
                val rtt = tunnelRttAvgMs ?: 500.0
                val rttScore = (30.0 - (rtt / 15.0)).coerceAtLeast(0.0)
                val dnsBonus = if (dnsVerified) 12.0 else 0.0
                val jitter = tunnelJitterMs ?: 0.0
                val jitterScore = (8.0 - (jitter / 10.0)).coerceAtLeast(0.0)
                (lossScore + rttScore + dnsBonus + jitterScore).coerceIn(0.0, 100.0)
            }
        }
        return copy(score = kotlin.math.round(computed * 10.0) / 10.0)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("transport", transport)
        put("endpoint", endpoint)
        put("port", port)
        put("sni", sni)
        put("stage", stage.name)
        put("pinVerified", pinVerified)
        put("tlsRttMs", tlsRttMs)
        put("connectRttMs", connectRttMs)
        put("tunnelRttAvgMs", tunnelRttAvgMs)
        put("packetLossPct", packetLossPct)
        put("dnsVerified", dnsVerified)
        put("operatorTag", operatorTag)
        put("score", score)
        put("error", error)
    }

    companion object {
        fun fromJson(obj: JSONObject): TunnelTestResult = TunnelTestResult(
            transport = obj.getString("transport"),
            endpoint = obj.getString("endpoint"),
            port = obj.getInt("port"),
            sni = obj.getString("sni"),
            stage = runCatching { TunnelStage.valueOf(obj.getString("stage")) }.getOrDefault(TunnelStage.FAILED),
            pinVerified = obj.optBoolean("pinVerified", false),
            tlsRttMs = if (obj.isNull("tlsRttMs")) null else obj.optDouble("tlsRttMs"),
            connectRttMs = if (obj.isNull("connectRttMs")) null else obj.optDouble("connectRttMs"),
            tunnelRttAvgMs = if (obj.isNull("tunnelRttAvgMs")) null else obj.optDouble("tunnelRttAvgMs"),
            packetLossPct = obj.optDouble("packetLossPct", 100.0),
            dnsVerified = obj.optBoolean("dnsVerified", false),
            operatorTag = obj.optString("operatorTag", ""),
            score = obj.optDouble("score", 0.0),
            error = obj.optString("error").ifBlank { null },
        )
    }
}

data class TunnelRuntimeState(
    val isRunning: Boolean = false,
    val isVpnActive: Boolean = false,
    val statusText: String = "متوقف",
    val activeTransport: String = "-",
    val activeEndpoint: String = "-",
    val activeSni: String = "-",
    val socksPort: Int = 1080,
    val lastRttMs: Double? = null,
    val edgeColo: String = "-",
    val rxBytesPerSec: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val totalRxBytes: Long = 0L,
    val totalTxBytes: Long = 0L,
    val failoverCount: Int = 0,
    val logs: List<String> = emptyList(),
)
