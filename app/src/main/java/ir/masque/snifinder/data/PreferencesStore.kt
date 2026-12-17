package ir.masque.snifinder.data

import android.content.Context
import ir.masque.snifinder.engine.MasqueScanner
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import org.json.JSONArray

class PreferencesStore(context: Context) {

    private val prefs = context.getSharedPreferences("masque_sni_finder_prefs", Context.MODE_PRIVATE)

    fun saveAccount(account: WarpMasqueAccount) {
        prefs.edit().putString(KEY_ACCOUNT, account.toUsqueJson()).apply()
    }

    fun loadAccount(): WarpMasqueAccount? {
        val raw = prefs.getString(KEY_ACCOUNT, null) ?: return null
        return runCatching { WarpMasqueAccount.fromUsqueJson(raw) }.getOrNull()
    }

    fun saveResults(results: List<TunnelTestResult>) {
        val arr = JSONArray()
        results.take(250).forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_RESULTS, arr.toString()).apply()
    }

    fun loadResults(): List<TunnelTestResult> {
        val raw = prefs.getString(KEY_RESULTS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { TunnelTestResult.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun saveCustomSnis(snis: List<String>) {
        prefs.edit().putString(KEY_CUSTOM_SNIS, snis.joinToString("\n")).apply()
    }

    fun loadCustomSnis(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_SNIS, null) ?: return emptyList()
        return raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    fun saveEndpoints(endpoints: List<String>) {
        prefs.edit().putString(KEY_ENDPOINTS, endpoints.joinToString("\n")).apply()
    }

    fun loadEndpoints(): List<String> {
        val raw = prefs.getString(KEY_ENDPOINTS, null) ?: return MasqueScanner.DEFAULT_ENDPOINTS
        return raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .ifEmpty { MasqueScanner.DEFAULT_ENDPOINTS }
    }

    companion object {
        private const val KEY_ACCOUNT = "warp_account_json"
        private const val KEY_RESULTS = "scan_results_json"
        private const val KEY_CUSTOM_SNIS = "custom_snis_v3"
        private const val KEY_ENDPOINTS = "custom_endpoints"
    }
}
