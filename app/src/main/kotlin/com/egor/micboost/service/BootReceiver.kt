package com.egor.micboost.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.egor.micboost.core.MicBoostCoordinator
import com.egor.micboost.data.SettingsStore
import com.egor.micboost.model.EngineMode

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val settings = SettingsStore.load(context)
        if (!settings.enabled || !settings.autoStartOnBoot) return

        MicBoostCoordinator.init(context)
        if (settings.engineMode == EngineMode.XML_BIND_MOUNT) {
            val pending = goAsync()
            Thread {
                try {
                    MicBoostCoordinator.applyXmlBoost(settings)
                } finally {
                    pending.finish()
                }
            }.start()
        } else {
            MicBoostService.start(context)
        }
    }
}
