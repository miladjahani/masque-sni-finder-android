package ir.masque.snifinder.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ir.masque.snifinder.data.PreferencesStore
import ir.masque.snifinder.engine.ConfigExporters
import ir.masque.snifinder.engine.MasqueScanner
import ir.masque.snifinder.engine.NetworkMonitor
import ir.masque.snifinder.engine.SniRepository
import ir.masque.snifinder.engine.WarpApiClient
import ir.masque.snifinder.model.ExportFormat
import ir.masque.snifinder.model.NetworkStatus
import ir.masque.snifinder.model.ScanMode
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import ir.masque.snifinder.service.MasqueVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MainUiState(
    val account: WarpMasqueAccount? = null,
    val networkStatus: NetworkStatus = NetworkStatus(),
    val isRegistering: Boolean = false,
    val isScanning: Boolean = false,
    val isDownloadingSnis: Boolean = false,
    val scanMode: ScanMode = ScanMode.AUTO,
    val batchSize: Int = 200,
    val shuffleSnis: Boolean = false,
    val concurrency: Int = 12,
    val enableStun: Boolean = true,
    val verifyPin: Boolean = true,
    val scanDone: Int = 0,
    val scanTotal: Int = 0,
    val verifiedCount: Int = 0,
    val results: List<TunnelTestResult> = emptyList(),
    val totalSniPoolCount: Int = 0,
    val customSniText: String = "",
    val endpointsText: String = "",
    val portsText: String = "443",
    val socksPort: Int = 1080,
    val selectedExportFormat: ExportFormat = ExportFormat.AETHER,
    val showVpnConflictDialog: Boolean = false,
    val statusBanner: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val store = PreferencesStore(application)
    private var scanJob: Job? = null
    private var loadedSniPool: List<String> = emptyList()

    private val _ui = MutableStateFlow(
        MainUiState(
            account = store.loadAccount(),
            networkStatus = NetworkMonitor.inspect(application),
            results = store.loadResults(),
            verifiedCount = store.loadResults().count { it.isWorking },
            customSniText = store.loadCustomSnis().joinToString("\n"),
            endpointsText = store.loadEndpoints().joinToString("\n"),
        )
    )
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()
    val tunnelState = MasqueVpnService.state

    init {
        reloadSniPool()
    }

    fun reloadSniPool() {
        viewModelScope.launch(Dispatchers.IO) {
            val pool = SniRepository.loadAllSnis(getApplication(), store.loadCustomSnis())
            loadedSniPool = pool
            _ui.value = _ui.value.copy(totalSniPoolCount = pool.size)
        }
    }

    fun refreshNetworkStatus() {
        val status = NetworkMonitor.inspect(getApplication())
        _ui.value = _ui.value.copy(networkStatus = status)
    }

    fun setScanMode(mode: ScanMode) { _ui.value = _ui.value.copy(scanMode = mode) }
    fun setBatchSize(size: Int) { _ui.value = _ui.value.copy(batchSize = size) }
    fun setShuffle(enabled: Boolean) { _ui.value = _ui.value.copy(shuffleSnis = enabled) }
    fun setConcurrency(c: Int) { _ui.value = _ui.value.copy(concurrency = c.coerceIn(2, 32)) }
    fun setEnableStun(enabled: Boolean) { _ui.value = _ui.value.copy(enableStun = enabled) }
    fun setVerifyPin(enabled: Boolean) { _ui.value = _ui.value.copy(verifyPin = enabled) }
    fun updatePorts(ports: String) { _ui.value = _ui.value.copy(portsText = ports) }
    fun setExportFormat(fmt: ExportFormat) { _ui.value = _ui.value.copy(selectedExportFormat = fmt) }
    fun dismissVpnConflictDialog() { _ui.value = _ui.value.copy(showVpnConflictDialog = false) }

    fun saveCustomSnisAndEndpoints(customRaw: String, endpointsRaw: String) {
        val custom = customRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val eps = endpointsRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        store.saveCustomSnis(custom)
        store.saveEndpoints(eps)
        _ui.value = _ui.value.copy(
            customSniText = custom.joinToString("\n"),
            endpointsText = eps.joinToString("\n"),
            statusBanner = "ذخیره شد (${custom.size} SNI سفارشی / ${eps.size} Endpoint)",
        )
        reloadSniPool()
    }

    fun downloadOnlineSnis(url: String) {
        if (_ui.value.isDownloadingSnis) return
        _ui.value = _ui.value.copy(isDownloadingSnis = true, statusBanner = "در حال دریافت آنلاین لیست SNI...")
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SniRepository.fetchOnlineSnis(getApplication(), url) }
                .onSuccess { count ->
                    val pool = SniRepository.loadAllSnis(getApplication(), store.loadCustomSnis())
                    loadedSniPool = pool
                    _ui.value = _ui.value.copy(
                        isDownloadingSnis = false,
                        totalSniPoolCount = pool.size,
                        statusBanner = "$count دامنه جدید آنلاین دریافت شد! مجموع مخزن: ${pool.size} SNI",
                    )
                }
                .onFailure { err ->
                    _ui.value = _ui.value.copy(
                        isDownloadingSnis = false,
                        statusBanner = "خطای دانلود آنلاین SNI: ${err.message}",
                    )
                }
        }
    }

    fun importUsqueJson(rawJson: String) {
        runCatching { WarpMasqueAccount.fromUsqueJson(rawJson) }
            .onSuccess { acc ->
                store.saveAccount(acc)
                _ui.value = _ui.value.copy(account = acc, statusBanner = "اکانت usque با موفقیت وارد شد")
            }
            .onFailure { err ->
                _ui.value = _ui.value.copy(statusBanner = "فرمت JSON نامعتبر: ${err.message}")
            }
    }

    fun registerWarpAccount() {
        if (_ui.value.isRegistering) return
        _ui.value = _ui.value.copy(isRegistering = true, statusBanner = "در حال ثبت‌نام اکانت جدید WARP MASQUE...")
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { WarpApiClient.registerMasqueAccount() }
                .onSuccess { acc ->
                    store.saveAccount(acc)
                    _ui.value = _ui.value.copy(
                        account = acc,
                        isRegistering = false,
                        statusBanner = "اکانت WARP MASQUE ساخته شد (IP: ${acc.ipv4})",
                    )
                }
                .onFailure { err ->
                    _ui.value = _ui.value.copy(
                        isRegistering = false,
                        statusBanner = "خطای ثبت‌نام: ${err.message}",
                    )
                }
        }
    }

    fun requestStartScan(forceIgnoreVpn: Boolean = false) {
        refreshNetworkStatus()
        val net = _ui.value.networkStatus
        if (!forceIgnoreVpn && net.isAnyVpnActive) {
            // Warn user that an active VPN will distort real SNI scan results!
            _ui.value = _ui.value.copy(showVpnConflictDialog = true)
            return
        }
        _ui.value = _ui.value.copy(showVpnConflictDialog = false)
        startScanInternal()
    }

    private fun startScanInternal() {
        val acc = _ui.value.account
        if (acc == null) {
            _ui.value = _ui.value.copy(statusBanner = "ابتدا اکانت WARP MASQUE را ثبت یا ایمپورت کنید.")
            return
        }
        scanJob?.cancel()

        val snis = loadedSniPool.ifEmpty { SniRepository.loadAllSnis(getApplication(), store.loadCustomSnis()) }
        val eps = _ui.value.endpointsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { MasqueScanner.DEFAULT_ENDPOINTS }
        val ports = _ui.value.portsText.split(",").mapNotNull { it.trim().toIntOrNull() }.ifEmpty { listOf(443) }
        val opTag = _ui.value.networkStatus.operatorName.ifBlank { _ui.value.networkStatus.transportLabel }

        val effectiveBatch = _ui.value.batchSize.coerceAtMost(snis.size.coerceAtLeast(1))
        val totalEst = effectiveBatch * (if (_ui.value.scanMode == ScanMode.AUTO) 2 else 1)

        _ui.value = _ui.value.copy(
            isScanning = true,
            scanDone = 0,
            scanTotal = totalEst,
            verifiedCount = 0,
            results = emptyList(),
            statusBanner = "در حال اسکن واقعی $effectiveBatch دامنه روی $opTag...",
        )

        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val liveList = mutableListOf<TunnelTestResult>()
            var lastUiPush = 0L
            val sorted = MasqueScanner.scan(
                account = acc,
                mode = _ui.value.scanMode,
                endpoints = eps,
                ports = ports,
                snis = snis,
                batchSize = effectiveBatch,
                shuffle = _ui.value.shuffleSnis,
                concurrency = _ui.value.concurrency,
                verifyPin = _ui.value.verifyPin,
                enableStun = _ui.value.enableStun,
                operatorTag = opTag,
                timeoutMs = 4500,
            ) { res, done, total ->
                synchronized(liveList) {
                    liveList.add(res)
                    val now = System.currentTimeMillis()
                    if (now - lastUiPush >= 250 || done == total || res.isWorking) {
                        lastUiPush = now
                        val topSnapshot = liveList.sortedWith(
                            compareByDescending<TunnelTestResult> { if (it.isWorking) 1 else 0 }
                                .thenByDescending { it.score }
                        ).take(200)
                        _ui.value = _ui.value.copy(
                            scanDone = done,
                            scanTotal = total,
                            verifiedCount = liveList.count { it.isWorking },
                            results = topSnapshot,
                        )
                    }
                }
            }
            store.saveResults(sorted)
            val okCount = sorted.count { it.isWorking }
            _ui.value = _ui.value.copy(
                isScanning = false,
                verifiedCount = okCount,
                results = sorted.take(250),
                statusBanner = "اسکن کامل شد: $okCount تونل واقعی تاییدشده از ${sorted.size} تست!",
            )
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _ui.value = _ui.value.copy(isScanning = false, statusBanner = "اسکن متوقف شد.")
    }

    fun stopVpn() {
        MasqueVpnService.stop(getApplication())
        refreshNetworkStatus()
    }

    fun startVpnAfterConsent() {
        MasqueVpnService.start(getApplication(), _ui.value.socksPort)
        refreshNetworkStatus()
    }

    fun onVpnConsentDenied() {
        _ui.value = _ui.value.copy(statusBanner = "مجوز VPN اندروید تایید نشد.")
    }

    fun buildExportContent(): String {
        val acc = _ui.value.account ?: return "# ابتدا اکانت WARP را ثبت کنید."
        return ConfigExporters.exportByFormat(
            format = _ui.value.selectedExportFormat,
            account = acc,
            results = _ui.value.results,
            socksPort = _ui.value.socksPort,
        )
    }
}
