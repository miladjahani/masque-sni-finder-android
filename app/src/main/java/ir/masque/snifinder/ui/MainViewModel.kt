package ir.masque.snifinder.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ir.masque.snifinder.data.PreferencesStore
import ir.masque.snifinder.engine.ConfigExporters
import ir.masque.snifinder.engine.MasqueScanner
import ir.masque.snifinder.engine.WarpApiClient
import ir.masque.snifinder.model.ScanMode
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import ir.masque.snifinder.service.MasqueTunnelService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MainUiState(
    val account: WarpMasqueAccount? = null,
    val isRegistering: Boolean = false,
    val isScanning: Boolean = false,
    val scanMode: ScanMode = ScanMode.AUTO,
    val scanDone: Int = 0,
    val scanTotal: Int = 0,
    val results: List<TunnelTestResult> = emptyList(),
    val sniText: String = "",
    val endpointsText: String = "",
    val portsText: String = "443",
    val verifyPin: Boolean = true,
    val socksPort: Int = 1080,
    val statusBanner: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val store = PreferencesStore(application)
    private var scanJob: Job? = null

    private val _ui = MutableStateFlow(
        MainUiState(
            account = store.loadAccount(),
            results = store.loadResults(),
            sniText = store.loadSnis().joinToString("\n"),
            endpointsText = store.loadEndpoints().joinToString("\n"),
        )
    )
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()
    val tunnelState = MasqueTunnelService.state

    fun setScanMode(mode: ScanMode) {
        _ui.value = _ui.value.copy(scanMode = mode)
    }

    fun updatePorts(ports: String) {
        _ui.value = _ui.value.copy(portsText = ports)
    }

    fun toggleVerifyPin(enabled: Boolean) {
        _ui.value = _ui.value.copy(verifyPin = enabled)
    }

    fun saveWordlists(sniRaw: String, endpointsRaw: String) {
        val snis = sniRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val eps = endpointsRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        store.saveSnis(snis)
        store.saveEndpoints(eps)
        _ui.value = _ui.value.copy(
            sniText = snis.joinToString("\n"),
            endpointsText = eps.joinToString("\n"),
            statusBanner = "لیست SNI و Endpointها ذخیره شد (${snis.size} SNI / ${eps.size} IP)",
        )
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

    fun startScan() {
        val acc = _ui.value.account
        if (acc == null) {
            _ui.value = _ui.value.copy(statusBanner = "ابتدا اکانت WARP MASQUE را ثبت یا ایمپورت کنید.")
            return
        }
        scanJob?.cancel()
        val snis = _ui.value.sniText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { MasqueScanner.DEFAULT_SNIS }
        val eps = _ui.value.endpointsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { MasqueScanner.DEFAULT_ENDPOINTS }
        val ports = _ui.value.portsText.split(",").mapNotNull { it.trim().toIntOrNull() }.ifEmpty { listOf(443) }

        _ui.value = _ui.value.copy(
            isScanning = true,
            scanDone = 0,
            scanTotal = snis.size * eps.size * ports.size * (if (_ui.value.scanMode == ScanMode.AUTO) 2 else 1),
            results = emptyList(),
            statusBanner = "در حال اسکن عمیق و تست واقعی بسته‌های درون تونل...",
        )

        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val liveList = mutableListOf<TunnelTestResult>()
            val sorted = MasqueScanner.scan(
                account = acc,
                mode = _ui.value.scanMode,
                endpoints = eps,
                ports = ports,
                snis = snis,
                concurrency = 6,
                verifyPin = _ui.value.verifyPin,
                timeoutMs = 5000,
            ) { res, done, total ->
                synchronized(liveList) {
                    liveList.add(res)
                    val snapshot = liveList.sortedWith(
                        compareByDescending<TunnelTestResult> { if (it.isWorking) 1 else 0 }
                            .thenByDescending { it.score }
                    )
                    _ui.value = _ui.value.copy(
                        scanDone = done,
                        scanTotal = total,
                        results = snapshot,
                    )
                }
            }
            store.saveResults(sorted)
            val okCount = sorted.count { it.isWorking }
            _ui.value = _ui.value.copy(
                isScanning = false,
                results = sorted,
                statusBanner = "اسکن کامل شد: $okCount تونل واقعی تاییدشده پیدا شد.",
            )
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _ui.value = _ui.value.copy(isScanning = false, statusBanner = "اسکن متوقف شد.")
    }

    fun toggleTunnel() {
        val ctx = getApplication<Application>()
        if (tunnelState.value.isRunning) {
            MasqueTunnelService.stop(ctx)
        } else {
            MasqueTunnelService.start(ctx, _ui.value.socksPort)
        }
    }

    fun buildBestSingBoxJson(): String {
        val acc = _ui.value.account ?: return "// ابتدا اکانت WARP را ثبت کنید"
        val best = _ui.value.results.firstOrNull { it.isWorking }
            ?: _ui.value.results.firstOrNull()
            ?: return "// ابتدا اسکن را انجام دهید"
        return ConfigExporters.buildSingBoxMasqueJson(acc, best, _ui.value.socksPort)
    }
}
