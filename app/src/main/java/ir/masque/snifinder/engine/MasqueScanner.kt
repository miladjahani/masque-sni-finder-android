package ir.masque.snifinder.engine

import ir.masque.snifinder.model.ScanMode
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

object MasqueScanner {

    val DEFAULT_SNIS = listOf(
        "zt-masque.cloudflareclient.com",
        "consumer-masque.cloudflareclient.com",
        "cloudflareaccess.com",
        "www.cloudflare.com",
        "one.one.one.one",
        "www.apple.com",
        "icloud.com",
        "swcdn.apple.com",
        "www.microsoft.com",
        "update.microsoft.com",
        "teams.microsoft.com",
        "www.bing.com",
        "www.google.com",
        "dl.google.com",
        "fonts.googleapis.com",
        "github.com",
        "cdn.jsdelivr.net",
        "cdnjs.cloudflare.com",
        "www.samsung.com",
        "www.xiaomi.com",
        "www.nvidia.com",
        "store.steampowered.com",
        "www.zoom.us",
        "www.wikipedia.org",
    )

    val DEFAULT_ENDPOINTS = listOf(
        "162.159.198.2",
        "162.159.198.1",
        "162.159.197.1",
        "162.159.197.2",
        "162.159.192.1",
        "162.159.193.1",
    )

    suspend fun scan(
        account: WarpMasqueAccount,
        mode: ScanMode,
        endpoints: List<String>,
        ports: List<Int>,
        snis: List<String>,
        concurrency: Int = 6,
        verifyPin: Boolean = true,
        timeoutMs: Int = 5000,
        onResult: (TunnelTestResult, Int, Int) -> Unit,
    ): List<TunnelTestResult> = coroutineScope {
        val transports = when (mode) {
            ScanMode.AUTO -> listOf("h2", "h3")
            ScanMode.H2_ONLY -> listOf("h2")
            ScanMode.H3_ONLY -> listOf("h3")
        }

        val jobsSpec = mutableListOf<Triple<String, Pair<String, Int>, String>>()
        for (t in transports) {
            for (ep in endpoints) {
                for (port in ports) {
                    for (sni in snis) {
                        jobsSpec += Triple(t, ep to port, sni)
                    }
                }
            }
        }

        val total = jobsSpec.size
        val sem = Semaphore(concurrency.coerceIn(1, 16))
        var done = 0
        val lock = Any()

        val deferred = jobsSpec.map { (transport, epPort, sni) ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val res = if (transport == "h2") {
                        H2MasqueVerifier.verify(
                            account = account,
                            endpoint = epPort.first,
                            port = epPort.second,
                            sni = sni,
                            verifyPin = verifyPin,
                            timeoutMs = timeoutMs,
                        )
                    } else {
                        QuicInitialProbe.probe(
                            endpoint = epPort.first,
                            port = epPort.second,
                            sni = sni,
                            timeoutMs = timeoutMs,
                        )
                    }
                    val curDone = synchronized(lock) {
                        done += 1
                        done
                    }
                    onResult(res, curDone, total)
                    res
                }
            }
        }

        deferred.awaitAll().sortedWith(
            compareByDescending<TunnelTestResult> { if (it.isWorking) 1 else 0 }
                .thenByDescending { it.score }
                .thenBy { it.packetLossPct }
                .thenBy { it.tunnelRttAvgMs ?: 99999.0 }
        )
    }
}
