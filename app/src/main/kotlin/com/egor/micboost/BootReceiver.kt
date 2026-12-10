package com.egor.micboost

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            return
        }
        if (!MicBoostManager.loadAutoBoot(context) || !MicBoostManager.loadIsActive(context)) {
            return
        }
        val pending = goAsync()
        Thread {
            try {
                val boost = MicBoostManager.loadBoostDb(context)
                val general = MicBoostManager.loadIncludeGeneral(context)
                MicBoostManager.applyBoost(context, boost, autoBoot = true, includeGeneralMic = general)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
