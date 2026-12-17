package ir.masque.snifinder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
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
 * Real System-Wide Android VpnService + Auto-Failover Watchdog.
 *
 * 1. Establishes a real Android TUN interface (`10.10.0.2/30`), automatically replacing
 *    any conflicting third-party VPN on the device.
 * 2. Runs bundled native `libusque.so` (MASQUE H2/H3 -> SOCKS5 127.0.0.1:1080).
 * 3. Bridges Android TUN -> SOCKS5 via bundled `libtun2socks.so` (`hev-socks5-tunnel`).
 * 4. Monitors live throughput (Rx/Tx bytes/sec) + real `/cdn-cgi/trace` health every 15s
 *    and automatically rotates SNI/Endpoint/Transport on DPI drop or throttle.
 */
class MasqueVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchdogJob: Job? = null
    private var statsJob: Job? = null
    private var usqueProcess: Process? = null
    private var tun2socksProcess: Process? = null
    private var tunInterface: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAll()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val socksPort = intent.getIntExtra(EXTRA_SOCKS_PORT, 1080)
                startForeground(NOTIF_ID, buildNotification("در حال برقراری VPN واقعی MASQUE..."))
                startVpnAndWatchdog(socksPort)
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        appendLog("دسترسی VPN توسط سیستم یا VPN دیگر لغو شد.")
        stopAll()
        stopSelf()
        super.onRevoke()
    }

    private fun startVpnAndWatchdog(socksPort: Int) {
        watchdogJob?.cancel()
        statsJob?.cancel()

        val store = PreferencesStore(this)
        val account = store.loadAccount()
        val candidates = store.loadResults().filter { it.isWorking }
            .ifEmpty { store.loadResults().take(8) }

        if (account == null || candidates.isEmpty()) {
            appendLog("خطا: ابتدا اکانت WARP ثبت کنید و یک اسکن انجام دهید.")
            updateState { copy(isRunning = false, isVpnActive = false, statusText = "نیازمند اسکن اولیه") }
            stopSelf()
            return
        }

        // Establish real Android TUN VPN interface (also disconnects any other active VPN!)
        val vpnEstablished = establishSystemVpn(socksPort)
        startTrafficStatsLoop()

        val usqueBin = File(applicationInfo.nativeLibraryDir, "libusque.so")
        watchdogJob = scope.launch {
            updateState {
                copy(
                    isRunning = true,
                    isVpnActive = vpnEstablished,
                    socksPort = socksPort,
                    statusText = if (vpnEstablished) "در حال اتصال VPN سیستم..." else "در حال اتصال پروکسی محلی...",
                )
            }

            var idx = 0
            while (isActive) {
                val cand = candidates[idx % candidates.size]
                if (idx > 0) {
                    updateState { copy(failoverCount = failoverCount + 1) }
                }
                if (usqueBin.exists() && usqueBin.canExecute()) {
                    runUsqueCandidate(usqueBin, account, cand, socksPort, vpnEstablished)
                } else {
                    appendLog("باینری libusque.so یافت نشد؛ حالت پایش زنده H2 بومی اجرا می‌شود.")
                    runNativeH2Keepalive(account, cand)
                }
                idx++
                delay(1500)
            }
        }
    }

    private fun establishSystemVpn(socksPort: Int): Boolean {
        return try {
            val builder = Builder()
                .setSession("MASQUE Pro (@miliconfig)")
                .setMtu(1280)
                .addAddress("10.10.0.2", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("1.0.0.1")
            // Prevent routing loop: exclude our own app (libusque.so) from the VPN TUN!
            runCatching { builder.addDisallowedApplication(packageName) }

            val pfd = builder.establish() ?: return false
            tunInterface = pfd
            appendLog("رابط VPN واقعی سیستم (TUN) فعال شد — سایر VPNهای مزاحم قطع شدند.")

            // Launch native hev-socks5-tunnel bridge if bundled
            val tun2socksBin = File(applicationInfo.nativeLibraryDir, "libtun2socks.so")
            if (tun2socksBin.exists() && tun2socksBin.canExecute()) {
                // Clear FD_CLOEXEC so child process inherits the TUN fd cleanly on Android
                runCatching { Os.fcntlInt(pfd.fileDescriptor, OsConstants.F_SETFD, 0) }
                val fdNum = pfd.fd
                val cfgYml = File(filesDir, "tun2socks.yml")
                cfgYml.writeText(
                    """
                    tunnel:
                      mtu: 1280
                      ipv4: 10.10.0.2
                    socks5:
                      port: $socksPort
                      address: 127.0.0.1
                      udp: 'udp'
                    misc:
                      task-stack-size: 20480
                      connect-timeout: 5000
                      read-write-timeout: 60000
                      log-level: warn
                    """.trimIndent()
                )
                tun2socksProcess = ProcessBuilder(
                    tun2socksBin.absolutePath,
                    cfgYml.absolutePath,
                    fdNum.toString(),
                ).redirectErrorStream(true).start()
                appendLog("پل ترافیک سیستم (hev-socks5-tunnel -> 127.0.0.1:$socksPort) راه‌اندازی شد.")
            } else {
                appendLog("پل tun2socks در این بیلد نیست؛ پروکسی SOCKS5 روی 127.0.0.1:$socksPort فعال است.")
            }
            true
        } catch (e: Exception) {
            appendLog("هشدار ایجاد TUN: ${e.message} (ادامه در حالت SOCKS5)")
            false
        }
    }

    private fun startTrafficStatsLoop() {
        val uid = Process.myUid()
        val baseRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
        val baseTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
        var prevRx = baseRx
        var prevTx = baseTx

        statsJob = scope.launch {
            while (isActive) {
                delay(1000)
                val curRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(prevRx)
                val curTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(prevTx)
                val rxRate = (curRx - prevRx).coerceAtLeast(0L)
                val txRate = (curTx - prevTx).coerceAtLeast(0L)
                prevRx = curRx
                prevTx = curTx
                updateState {
                    copy(
                        rxBytesPerSec = rxRate,
                        txBytesPerSec = txRate,
                        totalRxBytes = (curRx - baseRx).coerceAtLeast(0L),
                        totalTxBytes = (curTx - baseTx).coerceAtLeast(0L),
                    )
                }
            }
        }
    }

    private suspend fun runUsqueCandidate(
        usqueBin: File,
        account: WarpMasqueAccount,
        cand: TunnelTestResult,
        socksPort: Int,
        vpnMode: Boolean,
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

        appendLog("اتصال -> ${cand.transport.uppercase()} | ${cand.endpoint}:${cand.port} | SNI=${cand.sni}")
        updateState {
            copy(
                isRunning = true,
                isVpnActive = vpnMode,
                statusText = if (vpnMode) "VPN متصل (${cand.transport.uppercase()})" else "پروکسی متصل (127.0.0.1:$socksPort)",
                activeTransport = cand.transport.uppercase(),
                activeEndpoint = "${cand.endpoint}:${cand.port}",
                activeSni = cand.sni,
                socksPort = socksPort,
            )
        }
        updateNotification("متصل: ${cand.sni} (${cand.transport.uppercase()}) • @miliconfig")

        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        usqueProcess = proc

        delay(2500)
        var failures = 0
        while (scope.isActive && proc.isAlive) {
            val (ok, rtt, colo) = checkSocks5Trace("127.0.0.1", socksPort)
            if (ok) {
                failures = 0
                updateState { copy(lastRttMs = rtt, edgeColo = colo ?: "CF") }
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
        usqueProcess = null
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

            out.write(byteArrayOf(5, 1, 0))
            out.flush()
            val greet = ByteArray(2)
            if (inp.read(greet) != 2 || greet[0] != 5.toByte() || greet[1] != 0.toByte()) {
                return Triple(false, null, "SOCKS5 auth failed")
            }
            val target = "1.1.1.1".toByteArray(Charsets.US_ASCII)
            val req = byteArrayOf(5, 1, 0, 3, target.size.toByte()) + target + byteArrayOf(0, 80)
            out.write(req)
            out.flush()
            val rep = ByteArray(10)
            if (inp.read(rep) < 4 || rep[1] != 0.toByte()) {
                return Triple(false, null, "SOCKS5 CONNECT failed")
            }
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

    private fun stopAll() {
        watchdogJob?.cancel()
        statsJob?.cancel()
        runCatching { usqueProcess?.destroyForcibly() }
        runCatching { tun2socksProcess?.destroyForcibly() }
        runCatching { tunInterface?.close() }
        usqueProcess = null
        tun2socksProcess = null
        tunInterface = null
        appendLog("تونل و VPN سیستم متوقف شدند.")
        updateState {
            copy(
                isRunning = false,
                isVpnActive = false,
                statusText = "متوقف",
                lastRttMs = null,
                rxBytesPerSec = 0L,
                txBytesPerSec = 0L,
            )
        }
    }

    override fun onDestroy() {
        stopAll()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "MASQUE Pro VPN", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MASQUE Pro • @miliconfig")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "ir.masque.snifinder.VPN_START"
        const val ACTION_STOP = "ir.masque.snifinder.VPN_STOP"
        const val EXTRA_SOCKS_PORT = "socks_port"
        private const val CHANNEL_ID = "masque_vpn_channel"
        private const val NOTIF_ID = 3001

        private val _state = MutableStateFlow(TunnelRuntimeState())
        val state: StateFlow<TunnelRuntimeState> = _state.asStateFlow()

        private fun updateState(transform: TunnelRuntimeState.() -> TunnelRuntimeState) {
            _state.value = _state.value.transform()
        }

        private fun appendLog(msg: String) {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val line = "[$ts] $msg"
            _state.value = _state.value.copy(logs = (_state.value.logs + line).takeLast(80))
        }

        fun start(context: Context, socksPort: Int = 1080) {
            val intent = Intent(context, MasqueVpnService::class.java).apply {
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
            val intent = Intent(context, MasqueVpnService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }
    }
}
