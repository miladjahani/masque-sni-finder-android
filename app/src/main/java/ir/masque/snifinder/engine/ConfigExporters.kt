package ir.masque.snifinder.engine

import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import org.json.JSONArray
import org.json.JSONObject

object ConfigExporters {

    fun buildSingBoxMasqueJson(
        account: WarpMasqueAccount,
        winner: TunnelTestResult,
        socksPort: Int = 1080,
    ): String {
        val (_, certPem, keyPem) = WarpApiClient.generateClientCertAndKeyPem(account)
        val spkiPin = WarpApiClient.computeSpkiSha256B64(account.endpointPubKeyPem)

        val tls = JSONObject().apply {
            put("enabled", true)
            put("server_name", winner.sni)
            put("alpn", JSONArray(listOf(if (winner.transport == "h2") "h2" else "h3")))
            put("certificate", certPem)
            put("key", keyPem)
            if (spkiPin.isNotBlank()) {
                put("certificate_public_key_sha256", JSONArray(listOf(spkiPin)))
            } else {
                put("insecure", true)
            }
        }

        val localAddrs = JSONArray().apply {
            put("${account.ipv4}/32")
            if (account.ipv6.isNotBlank()) put("${account.ipv6}/128")
        }

        val outbound = JSONObject().apply {
            put("type", "masque")
            put("tag", "warp-masque-best")
            put("server", winner.endpoint)
            put("server_port", winner.port)
            put("local_address", localAddrs)
            put("protocol", "cf-connect-ip")
            put("path", "/")
            put("http_version", if (winner.transport == "h2") "h2" else "h3")
            put("http2_connect_mode", "plain")
            put("capsule_include_context_id", false)
            put("headers", JSONObject().apply {
                put("Host", "cloudflareaccess.com")
                put("cf-connect-proto", "cf-connect-ip")
                put("pq-enabled", "false")
            })
            put("tls", tls)
        }

        val root = JSONObject().apply {
            put("log", JSONObject().put("level", "info"))
            put("inbounds", JSONArray().put(JSONObject().apply {
                put("type", "mixed")
                put("tag", "mixed-in")
                put("listen", "127.0.0.1")
                put("listen_port", socksPort)
            }))
            put("outbounds", JSONArray().put(outbound).put(JSONObject().apply {
                put("type", "direct")
                put("tag", "direct")
            }))
            put("route", JSONObject().put("final", "warp-masque-best"))
        }
        return root.toString(2)
    }
}
