package com.egor.micboost.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.egor.micboost.core.MicBoostCoordinator
import com.egor.micboost.data.SettingsStore
import com.egor.micboost.model.EngineMode

class MicBoostTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        MicBoostCoordinator.init(applicationContext)
        val current = SettingsStore.load(applicationContext)
        val nextEnabled = !current.enabled
        val updated = MicBoostCoordinator.updateSettings(applicationContext) {
            it.copy(enabled = nextEnabled)
        }

        when {
            !nextEnabled -> {
                if (updated.engineMode == EngineMode.LIVE_ALSA_PER_APP) {
                    MicBoostService.stop(applicationContext)
                } else {
                    MicBoostService.stop(applicationContext)
                    Thread { MicBoostCoordinator.resetAllToStock(applicationContext) }.start()
                }
            }
            updated.engineMode == EngineMode.XML_BIND_MOUNT -> {
                Thread { MicBoostCoordinator.applyXmlBoost(updated) }.start()
            }
            else -> {
                MicBoostService.start(applicationContext)
            }
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val settings = SettingsStore.load(applicationContext)
        tile.state = if (settings.enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (settings.enabled) "Mic +${settings.boostDb}dB" else "MicBoost"
        tile.updateTile()
    }
}
