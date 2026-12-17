package ir.masque.snifinder.engine

import ir.masque.snifinder.model.ScanMode
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

object MasqueScanner {

    val DEFAULT_ENDPOINTS = listOf(
        "162.159.198.2",
        "162.159.198.1",
        "162.159.197.1",
        "162.159.197.2",
        "162.159.192.1",
        "162.159.193.1",
        "162.159.195.1",
    )

    suspend fun scan(
        account: WarpMasqueAccount,
        mode: ScanMode,
        endpoints: List<String>,
        ports: List<Int>,
        snis: List<String>,
        batchSize: Int = 200,
        shuffle: Boolean = false,
        concurrency: Int = 12,
        verifyPin: Boolean = true,
        enableStun: Boolean = true,
        operatorTag: String = "",
        timeoutMs: Int = 4500,
        onResult: (TunnelTestResult, Int, Int) -> Unit,
    ): List<TunnelTestResult> = coroutineScope {
        val transports = when (mode) {
            ScanMode.AUTO -> listOf("h2", "h3")
            ScanMode.H2_ONLY -> listOf("h2")
            ScanMode.H3_ONLY -> listOf("h3")
        }

        val selectedSnis = (if (shuffle) snis.shuffled() else snis).take(batchSize.coerceAtLeast(1))
        val jobsSpec = ArrayList<Triple<String, Pair<String, Int>, String>>(selectedSnis.size * endpoints.size)

        // Interleave SNIs across endpoints so results stream rapidly even on 10,000+ batches
        for ((idx, sni) in selectedSnis.withIndex()) {
            val ep = endpoints[idx % endpoints.size]
            val port = ports[idx % ports.size]
            for (t in transports) {
                jobsSpec += Triple(t, ep to port, sni)
            }
        }

        val total = jobsSpec.size
        val sem = Semaphore(concurrency.coerceIn(1, 32))
        var done = 0
        val lock = Any()

        val deferred = jobsSpec.map { (transport, epPort, sni) ->
            async(Dispatchers.IO) {
                ensureActive()
                sem.withPermit {
                    ensureActive()
                    val res = if (transport == "h2") {
                        H2MasqueVerifier.verify(
                            account = account,
                            endpoint = epPort.first,
                            port = epPort.second,
                            sni = sni,
                            icmpCount = 2,
                            verifyDns = true,
                            verifyPin = verifyPin,
                            timeoutMs = timeoutMs,
                        ).copy(operatorTag = operatorTag)
                    } else {
                        QuicInitialProbe.probe(
                            endpoint = epPort.first,
                            port = epPort.second,
                            sni = sni,
                            enableStunPrefix = enableStun,
                            operatorTag = operatorTag,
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
