package com.aoe1920.capyfi.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aoe1920.capyfi.core.ConnectionState
import com.aoe1920.capyfi.data.PreferencesStore

class CapyFiTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = PreferencesStore(this)
        if (prefs.paused) {
            prefs.paused = false
            CapyFiService.startOrAction(this, CapyFiService.ACTION_RESUME)
        } else {
            prefs.paused = true
            CapyFiService.updateSnapshot(
                CapyFiService.snapshot.value.copy(state = ConnectionState.PAUSED)
            )
            CapyFiService.startOrAction(this, CapyFiService.ACTION_STOP)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val prefs = PreferencesStore(this)
        val snap = CapyFiService.snapshot.value
        tile.label = "CapyFi"
        if (prefs.paused) {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = "Đã tạm dừng"
        } else {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = when (snap.state) {
                ConnectionState.CONNECTED -> "Đã kết nối"
                ConnectionState.STANDBY -> "Đang chờ"
                ConnectionState.RECONNECTING -> "Đang kết nối lại"
                ConnectionState.CHECKING -> "Đang kiểm tra"
                ConnectionState.ERROR -> "Lỗi kết nối"
                ConnectionState.PAUSED -> "Đã tạm dừng"
                ConnectionState.DISCONNECTED -> "Đang chờ Wi-Fi"
            }
        }
        tile.updateTile()
    }
}
