package ir.masque.snifinder.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import ir.masque.snifinder.model.NetworkStatus
import ir.masque.snifinder.service.MasqueVpnService

/**
 * Detects active third-party VPNs (to prevent false scan results),
 * active network transport (Wi-Fi / Cellular), and mobile carrier name.
 */
object NetworkMonitor {

    fun inspect(context: Context): NetworkStatus {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNet = cm.activeNetwork
        val caps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null

        var anyVpn = false
        for (net in cm.allNetworks) {
            val c = cm.getNetworkCapabilities(net)
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                anyVpn = true
                break
            }
        }
        val ownVpnRunning = MasqueVpnService.state.value.isRunning
        val otherVpnActive = anyVpn && !ownVpnRunning

        val transport = when {
            caps == null -> "آفلاین"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "اینترنت همراه"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "اترنت"
            else -> "متصل"
        }

        val operator = runCatching {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            tm.networkOperatorName?.trim().orEmpty()
        }.getOrDefault("")

        return NetworkStatus(
            isConnected = caps != null,
            isAnyVpnActive = anyVpn,
            isOtherVpnActive = otherVpnActive,
            transportLabel = transport,
            operatorName = operator,
        )
    }
}
