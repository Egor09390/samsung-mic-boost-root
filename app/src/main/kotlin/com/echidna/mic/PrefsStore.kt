package com.echidna.mic

import android.content.Context

object PrefsStore {
    private const val PREFS_NAME = "echidna_mic_prefs"
    private const val KEY_BOOST_DB = "boost_db"
    private const val KEY_SCOPE = "target_scope"
    private const val KEY_APPLY_ON_BOOT = "apply_on_boot"
    private const val KEY_ACTIVE = "is_active"

    fun getBoostDb(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_BOOST_DB, 12)

    fun setBoostDb(context: Context, db: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_BOOST_DB, db).apply()
    }

    fun getScope(context: Context): TargetScope {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SCOPE, TargetScope.DICTATION_ONLY.name)
        return runCatching { TargetScope.valueOf(raw!!) }.getOrDefault(TargetScope.DICTATION_ONLY)
    }

    fun setScope(context: Context, scope: TargetScope) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SCOPE, scope.name).apply()
    }

    fun isApplyOnBoot(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_APPLY_ON_BOOT, true)

    fun setApplyOnBoot(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_APPLY_ON_BOOT, enabled).apply()
    }

    fun isActive(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)

    fun setActive(context: Context, active: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ACTIVE, active).apply()
    }
}
