package ir.masque.snifinder.service

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import ir.masque.snifinder.MainActivity

/**
 * Android Quick Settings Tile for 1-Tap MASQUE VPN Toggle from notification shade.
 */
class MasqueTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val running = MasqueVpnService.state.value.isRunning
        if (running) {
            MasqueVpnService.stop(this)
        } else {
            val prepareIntent = VpnService.prepare(this)
            if (prepareIntent != null) {
                // First time VPN consent required -> open app
                val openApp = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivityAndCollapse(openApp)
            } else {
                MasqueVpnService.start(this, 1080)
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val st = MasqueVpnService.state.value
        tile.state = if (st.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (st.isRunning) "MASQUE متصل" else "MASQUE VPN"
        tile.updateTile()
    }
}
