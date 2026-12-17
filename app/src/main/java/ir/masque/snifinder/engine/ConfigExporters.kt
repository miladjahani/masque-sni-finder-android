package ir.masque.snifinder.engine

import ir.masque.snifinder.model.ExportFormat
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

object ConfigExporters {

    fun exportByFormat(
        format: ExportFormat,
        account: WarpMasqueAccount,
        results: List<TunnelTestResult>,
        socksPort: Int = 1080,
    ): String {
        val winner = results.firstOrNull { it.isWorking } ?: results.firstOrNull()
            ?: return "# ابتدا اسکن را انجام دهید تا بهترین SNI و Endpoint پیدا شود."

        return when (format) {
            ExportFormat.AETHER -> buildAetherCompanionBundle(winner, socksPort)
            ExportFormat.URI_QR -> buildMasqueUri(account, winner)
            ExportFormat.SINGBOX -> buildSingBoxMasqueJson(account, winner, socksPort)
            ExportFormat.USQUE -> buildUsqueBundle(account, winner, socksPort)
            ExportFormat.CSV_REPORT -> buildCsvReport(results)
        }
    }

    /**
     * Companion output tailored directly for ArasTey/Aether Client & CLI!
     */
    fun buildAetherCompanionBundle(winner: TunnelTestResult, socksPort: Int = 1819): String {
        val transportFlag = if (winner.transport == "h2") "--mode h2 --fragment" else "--mode h3 --stun"
        return buildString {
            appendLine("# ═══ پروفایل مکمل Aether (تولیدشده توسط MASQUE Pro | @miliconfig) ═══")
            appendLine("# Endpoint تاییدشده: ${winner.endpoint}:${winner.port}")
            appendLine("# SNI تاییدشده:      ${winner.sni}")
            appendLine("# پروتکل برتر:       ${winner.transport.uppercase()} | RTT=${winner.tunnelRttAvgMs ?: "-"}ms | Loss=${winner.packetLossPct}%")
            appendLine()
            appendLine("# ۱) اجرای مستقیم Aether CLI (لینوکس / ترموکس / ویندوز):")
            appendLine("aether --endpoint ${winner.endpoint}:${winner.port} --sni ${winner.sni} $transportFlag --bind 127.0.0.1:$socksPort")
            appendLine()
            appendLine("# ۲) حالت اتصال دوگانه (Nested MASQUE / MIM روی Aether):")
            appendLine("aether --mim --endpoint ${winner.endpoint}:${winner.port} --sni ${winner.sni} $transportFlag --bind 127.0.0.1:$socksPort")
            appendLine()
            appendLine("# ۳) مقادیر جهت وارد کردن دستی در Aether Client v0.5.0:")
            appendLine("Endpoint = ${winner.endpoint}:${winner.port}")
            appendLine("SNI      = ${winner.sni}")
            appendLine("Mode     = ${winner.transport.uppercase()}")
            appendLine("Support  = https://t.me/miliconfig")
        }
    }

    /**
     * Compact shareable `masque://` URI (ideal for QR Code & Telegram sharing).
     */
    fun buildMasqueUri(account: WarpMasqueAccount, winner: TunnelTestResult): String {
        val spki = WarpApiClient.computeSpkiSha256B64(account.endpointPubKeyPem)
        val encSni = URLEncoder.encode(winner.sni, "UTF-8")
        val encPin = URLEncoder.encode(spki, "UTF-8")
        val encTag = URLEncoder.encode("Miliconfig-MASQUE-${winner.transport.uppercase()}", "UTF-8")
        return "masque://${account.ipv4}@${winner.endpoint}:${winner.port}" +
            "?transport=${winner.transport}&sni=$encSni&proto=cf-connect-ip&pin=$encPin#$encTag"
    }

    fun buildUsqueBundle(account: WarpMasqueAccount, winner: TunnelTestResult, socksPort: Int = 1080): String {
        val h2Flag = if (winner.transport == "h2") " --http2" else ""
        val updated = account.copy(
            endpointV4 = if (winner.transport == "h3") winner.endpoint else account.endpointV4,
            endpointH2V4 = if (winner.transport == "h2") winner.endpoint else account.endpointH2V4,
        )
        return buildString {
            appendLine("# دستور اجرای مستقیم usque (Termux / Linux):")
            appendLine("usque socks -c config.json -b 127.0.0.1 -p $socksPort -P ${winner.port} -s ${winner.sni}$h2Flag")
            appendLine()
            appendLine("# محتوای config.json:")
            appendLine(updated.toUsqueJson())
        }
    }

    fun buildCsvReport(results: List<TunnelTestResult>): String {
        val sb = StringBuilder()
        sb.appendLine("# MASQUE Pro Report (@miliconfig) - Total=${results.size}, Verified=${results.count { it.isWorking }}")
        sb.appendLine("score,transport,endpoint,port,sni,stage,pin_ok,rtt_ms,loss_pct,dns_ok,operator")
        results.take(100).forEach { r ->
            sb.appendLine(
                "${r.score},${r.transport},${r.endpoint},${r.port},${r.sni},${r.stage.name}," +
                    "${r.pinVerified},${r.tunnelRttAvgMs ?: ""},${r.packetLossPct},${r.dnsVerified},${r.operatorTag}"
            )
        }
        return sb.toString()
    }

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
            put("tag", "Miliconfig-MASQUE-${winner.transport.uppercase()}")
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
            put("route", JSONObject().put("final", outbound.getString("tag")))
        }
        return root.toString(2)
    }
}
