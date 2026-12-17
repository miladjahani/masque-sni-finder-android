package ir.masque.snifinder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import ir.masque.snifinder.data.PreferencesStore
import ir.masque.snifinder.engine.H2MasqueVerifier
import ir.masque.snifinder.model.TunnelRuntimeState
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground Service managing the real MASQUE tunnel with Auto-Failover Watchdog.
 *
 * Uses the bundled native `libusque.so` binary from `applicationInfo.nativeLibraryDir`
 * to expose a real local SOCKS5 proxy on `127.0.0.1:<socksPort>`, monitors actual
 * `/cdn-cgi/trace` egress every 15s, and automatically rotates SNI/Endpoint/Transport
 * (H3 <-> H2) whenever the active path stalls or drops.
 */
class MasqueTunnelService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchdogJob: Job? = null
    private var activeProcess: Process? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val socksPort = intent.getIntExtra(EXTRA_SOCKS_PORT, 1080)
                startForeground(NOTIF_ID, buildNotification("در حال راه‌اندازی تونل MASQUE..."))
                startFailoverWatchdog(socksPort)
            }
        }
        return START_STICKY
    }

    private fun startFailoverWatchdog(socksPort: Int) {
        watchdogJob?.cancel()
        val store = PreferencesStore(this)
        val account = store.loadAccount()
        val candidates = store.loadResults().filter { it.isWorking }
            .ifEmpty { store.loadResults().take(5) }

        if (account == null || candidates.isEmpty()) {
            appendLog("خطا: ابتدا اکانت WARP ثبت کنید و اسکن را انجام دهید.")
            updateState { copy(isRunning = false, statusText = "نیازمند اسکن اولیه") }
            stopSelf()
            return
        }

        val usqueBin = File(applicationInfo.nativeLibraryDir, "libusque.so")
        watchdogJob = scope.launch {
            updateState { copy(isRunning = true, socksPort = socksPort, statusText = "در حال اتصال...") }
            var idx = 0
            while (isActive) {
                val cand = candidates[idx % candidates.size]
                if (usqueBin.exists() && usqueBin.canExecute()) {
                    runUsqueCandidate(usqueBin, account, cand, socksPort)
                } else {
                    appendLog("باینری libusque.so یافت نشد؛ پایش زنده تونل H2 بومی اجرا می‌شود.")
                    runNativeH2Keepalive(account, cand)
                }
                idx++
                delay(1500)
            }
        }
    }

    private suspend fun runUsqueCandidate(
        usqueBin: File,
        account: WarpMasqueAccount,
        cand: TunnelTestResult,
        socksPort: Int,
    ) {
        val updated = account.copy(
            endpointV4 = if (cand.transport == "h3") cand.endpoint else account.endpointV4,
            endpointH2V4 = if (cand.transport == "h2") cand.endpoint else account.endpointH2V4,
        )
        val cfgFile = File(filesDir, "active_usque_config.json")
        cfgFile.writeText(updated.toUsqueJson())

        val cmd = mutableListOf(
            usqueBin.absolutePath,
            "socks",
            "-c", cfgFile.absolutePath,
            "-b", "127.0.0.1",
            "-p", socksPort.toString(),
            "-P", cand.port.toString(),
            "-s", cand.sni,
        )
        if (cand.transport == "h2") cmd += "--http2"

        appendLog("اتصال usque -> ${cand.transport.uppercase()} | ${cand.endpoint}:${cand.port} | SNI=${cand.sni}")
        updateState {
            copy(
                isRunning = true,
                statusText = "متصل (SOCKS5: 127.0.0.1:$socksPort)",
                activeTransport = cand.transport.uppercase(),
                activeEndpoint = "${cand.endpoint}:${cand.port}",
                activeSni = cand.sni,
                socksPort = socksPort,
            )
        }
        updateNotification("متصل: ${cand.sni} (${cand.transport.uppercase()}) | 127.0.0.1:$socksPort")

        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        activeProcess = proc

        delay(2500)
        var failures = 0
        while (scope.isActive && proc.isAlive) {
            val (ok, rtt, colo) = checkSocks5Trace("127.0.0.1", socksPort)
            if (ok) {
                failures = 0
                updateState { copy(lastRttMs = rtt, edgeColo = colo ?: "OK", statusText = "متصل و پایدار") }
                appendLog("سالم | SNI=${cand.sni} | RTT=${rtt}ms | Edge=${colo ?: "CF"}")
            } else {
                failures++
                appendLog("افت اتصال ($failures/2) روی ${cand.sni}: $colo")
                if (failures >= 2) {
                    appendLog("سوییچ خودکار به SNI/Endpoint پشتیبان بعدی...")
                    break
                }
            }
            delay(15_000)
        }
        runCatching { proc.destroyForcibly() }
        activeProcess = null
    }

    private suspend fun runNativeH2Keepalive(account: WarpMasqueAccount, cand: TunnelTestResult) {
        updateState {
            copy(
                isRunning = true,
                statusText = "پایش زنده H2 بومی",
                activeTransport = "H2",
                activeEndpoint = "${cand.endpoint}:${cand.port}",
                activeSni = cand.sni,
            )
        }
        var failures = 0
        while (scope.isActive) {
            val res = H2MasqueVerifier.verify(
                account = account,
                endpoint = cand.endpoint,
                port = cand.port,
                sni = cand.sni,
                icmpCount = 1,
                verifyDns = false,
                timeoutMs = 4500,
            )
            if (res.isWorking) {
                failures = 0
                updateState { copy(lastRttMs = res.tunnelRttAvgMs, edgeColo = "H2-LIVE") }
                appendLog("پایش زنده H2 موفق | SNI=${cand.sni} | RTT=${res.tunnelRttAvgMs}ms")
            } else {
                failures++
                appendLog("خطای پایش زنده ($failures/2): ${res.error}")
                if (failures >= 2) break
            }
            delay(12_000)
        }
    }

    private fun checkSocks5Trace(host: String, port: Int): Triple<Boolean, Double?, String?> {
        var sock: Socket? = null
        return try {
            val t0 = System.nanoTime()
            sock = Socket()
            sock.connect(InetSocketAddress(host, port), 5000)
            sock.soTimeout = 5000
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()

            // SOCKS5 No-Auth Greeting
            out.write(byteArrayOf(5, 1, 0))
            out.flush()
            val greet = ByteArray(2)
            if (inp.read(greet) != 2 || greet[0] != 5.toByte() || greet[1] != 0.toByte()) {
                return Triple(false, null, "SOCKS5 auth failed")
            }

            // CONNECT 1.1.1.1:80
            val target = "1.1.1.1".toByteArray(Charsets.US_ASCII)
            val req = byteArrayOf(5, 1, 0, 3, target.size.toByte()) + target + byteArrayOf(0, 80)
            out.write(req)
            out.flush()
            val rep = ByteArray(10)
            if (inp.read(rep) < 4 || rep[1] != 0.toByte()) {
                return Triple(false, null, "SOCKS5 CONNECT failed")
            }

            // HTTP GET /cdn-cgi/trace
            val http = "GET /cdn-cgi/trace HTTP/1.1\r\nHost: 1.1.1.1\r\nConnection: close\r\n\r\n"
            out.write(http.toByteArray(Charsets.US_ASCII))
            out.flush()
            val buf = ByteArray(2048)
            val n = inp.read(buf)
            val rtt = kotlin.math.round(((System.nanoTime() - t0) / 1_000_000.0) * 10.0) / 10.0
            val text = if (n > 0) String(buf, 0, n, Charsets.ISO_8859_1) else ""
            if (text.contains("200 OK") && (text.contains("warp=") || text.contains("colo="))) {
                val colo = text.lines().firstOrNull { it.startsWith("colo=") }?.substringAfter("=")?.trim()
                Triple(true, rtt, colo ?: "CF")
            } else {
                Triple(false, rtt, "Bad HTTP response")
            }
        } catch (e: Exception) {
            Triple(false, null, e.message ?: "timeout")
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun stopTunnel() {
        watchdogJob?.cancel()
        runCatching { activeProcess?.destroyForcibly() }
        activeProcess = null
        appendLog("تونل توسط کاربر متوقف شد.")
        updateState { copy(isRunning = false, statusText = "متوقف", lastRttMs = null) }
    }

    override fun onDestroy() {
        stopTunnel()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "MASQUE Tunnel", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MASQUE SNI Finder")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "ir.masque.snifinder.START"
        const val ACTION_STOP = "ir.masque.snifinder.STOP"
        const val EXTRA_SOCKS_PORT = "socks_port"
        private const val CHANNEL_ID = "masque_tunnel_channel"
        private const val NOTIF_ID = 2026

        private val _state = MutableStateFlow(TunnelRuntimeState())
        val state: StateFlow<TunnelRuntimeState> = _state.asStateFlow()

        private fun updateState(transform: TunnelRuntimeState.() -> TunnelRuntimeState) {
            _state.value = _state.value.transform()
        }

        private fun appendLog(msg: String) {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val line = "[$ts] $msg"
            _state.value = _state.value.copy(logs = (_state.value.logs + line).takeLast(60))
        }

        fun start(context: Context, socksPort: Int = 1080) {
            val intent = Intent(context, MasqueTunnelService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SOCKS_PORT, socksPort)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MasqueTunnelService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }
    }
}
