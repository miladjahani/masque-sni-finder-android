package ir.masque.snifinder

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import ir.masque.snifinder.ui.MainViewModel
import ir.masque.snifinder.ui.MasqueAppScreen
import ir.masque.snifinder.ui.theme.MasqueTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional notification permission */ }

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            vm.startVpnAfterConsent()
        } else {
            vm.onVpnConsentDenied()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setContent {
            MasqueTheme {
                MasqueAppScreen(
                    vm = vm,
                    onRequestStartVpn = {
                        val prepIntent = VpnService.prepare(this)
                        if (prepIntent != null) {
                            vpnConsentLauncher.launch(prepIntent)
                        } else {
                            vm.startVpnAfterConsent()
                        }
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshNetworkStatus()
    }
}
