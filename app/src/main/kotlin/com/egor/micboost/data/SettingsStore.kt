package com.egor.micboost.data

import android.content.Context
import com.egor.micboost.model.CuratedPackages
import com.egor.micboost.model.EngineMode
import com.egor.micboost.model.MicBoostSettings

object SettingsStore {
    private const val PREFS = "micboost_v2_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BOOST_DB = "boost_db"
    private const val KEY_ENGINE_MODE = "engine_mode"
    private const val KEY_PER_APP_ONLY = "per_app_only"
    private const val KEY_WHITELIST = "whitelisted_packages"
    private const val KEY_CALL_SAFETY = "call_safety"
    private const val KEY_PROTECT_SHARED = "protect_shared_xml"
    private const val KEY_INCLUDE_GENERAL = "include_general_xml"
    private const val KEY_AUTO_BOOT = "auto_boot"
    private const val KEY_POLL_MS = "poll_ms"

    fun load(context: Context): MicBoostSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val storedSet = prefs.getStringSet(KEY_WHITELIST, null)
        val cleanWhitelist = (storedSet ?: CuratedPackages.DEFAULT_WHITELIST)
            .filter { it.isNotBlank() && it !in CuratedPackages.DIALER_PACKAGES }
            .toSet()
        return MicBoostSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            boostDb = prefs.getInt(KEY_BOOST_DB, 12).coerceIn(0, 24),
            engineMode = EngineMode.fromId(prefs.getString(KEY_ENGINE_MODE, null)),
            perAppOnly = prefs.getBoolean(KEY_PER_APP_ONLY, true),
            whitelistedPackages = cleanWhitelist,
            callSafetyEnabled = prefs.getBoolean(KEY_CALL_SAFETY, true),
            protectSharedXmlPaths = prefs.getBoolean(KEY_PROTECT_SHARED, true),
            includeGeneralMicXml = prefs.getBoolean(KEY_INCLUDE_GENERAL, false),
            autoStartOnBoot = prefs.getBoolean(KEY_AUTO_BOOT, false),
            pollIntervalMs = prefs.getLong(KEY_POLL_MS, 400L).coerceIn(200L, 2000L),
        )
    }

    fun save(context: Context, settings: MicBoostSettings) {
        val safeWhitelist = settings.whitelistedPackages
            .filter { it.isNotBlank() && it !in CuratedPackages.DIALER_PACKAGES }
            .toSet()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putInt(KEY_BOOST_DB, settings.boostDb.coerceIn(0, 24))
            .putString(KEY_ENGINE_MODE, settings.engineMode.id)
            .putBoolean(KEY_PER_APP_ONLY, settings.perAppOnly)
            .putStringSet(KEY_WHITELIST, safeWhitelist)
            .putBoolean(KEY_CALL_SAFETY, settings.callSafetyEnabled)
            .putBoolean(KEY_PROTECT_SHARED, settings.protectSharedXmlPaths)
            .putBoolean(KEY_INCLUDE_GENERAL, settings.includeGeneralMicXml)
            .putBoolean(KEY_AUTO_BOOT, settings.autoStartOnBoot)
            .putLong(KEY_POLL_MS, settings.pollIntervalMs.coerceIn(200L, 2000L))
            .apply()
    }
}
