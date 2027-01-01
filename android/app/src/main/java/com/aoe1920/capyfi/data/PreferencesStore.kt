package com.aoe1920.capyfi.data

import android.content.Context
import android.content.SharedPreferences
import com.aoe1920.capyfi.core.VersionUtils

class PreferencesStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var autoStart: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START, value).apply()

    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()

    var paused: Boolean
        get() = prefs.getBoolean(KEY_PAUSED, false)
        set(value) = prefs.edit().putBoolean(KEY_PAUSED, value).apply()

    var onboardingShown: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_SHOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_SHOWN, value).apply()

    var skippedUpdateVersion: String
        get() = prefs.getString(KEY_SKIPPED_UPDATE, "").orEmpty()
        set(value) = prefs.edit()
            .putString(KEY_SKIPPED_UPDATE, VersionUtils.normalizeVersion(value))
            .apply()

    fun isProfileEnabled(profileId: String): Boolean {
        return prefs.getBoolean("$KEY_PROFILE_PREFIX$profileId", true)
    }

    fun setProfileEnabled(profileId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$KEY_PROFILE_PREFIX$profileId", enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "capyfi_prefs"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val KEY_PAUSED = "paused"
        private const val KEY_ONBOARDING_SHOWN = "onboarding_shown"
        private const val KEY_SKIPPED_UPDATE = "skipped_update_version"
        private const val KEY_PROFILE_PREFIX = "profile_enabled_"
    }
}
