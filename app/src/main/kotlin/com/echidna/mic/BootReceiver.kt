package com.echidna.mic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!PrefsStore.isApplyOnBoot(context) || !PrefsStore.isActive(context)) return

        val pending = goAsync()
        Thread {
            try {
                val boostDb = PrefsStore.getBoostDb(context)
                val scope = PrefsStore.getScope(context)
                MixerPatcher.applyBoost(context.applicationContext, boostDb, scope, restartAudio = true)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
