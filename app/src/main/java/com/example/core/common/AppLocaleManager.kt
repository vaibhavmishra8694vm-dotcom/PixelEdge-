package com.example.core.common

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Zero-dependency per-app language manager.
 * - API 33+: delegates to system [LocaleManager] (syncs with Android App Languages settings).
 * - API 26–32: persists synchronously in SharedPreferences and wraps [Context] in attachBaseContext.
 */
object AppLocaleManager {
    const val TAG_SYSTEM = ""
    const val TAG_ENGLISH = "en"
    const val TAG_HINDI = "hi"

    private const val PREFS_NAME = "pixeledge_locale_prefs"
    private const val KEY_LANGUAGE_TAG = "language_tag"

    fun normalizeTag(tag: String?): String = when (tag?.trim()?.lowercase(Locale.ROOT)) {
        TAG_ENGLISH -> TAG_ENGLISH
        TAG_HINDI -> TAG_HINDI
        else -> TAG_SYSTEM
    }

    fun getSavedTag(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return normalizeTag(prefs.getString(KEY_LANGUAGE_TAG, TAG_SYSTEM))
    }

    fun saveTag(context: Context, tag: String) {
        val normalized = normalizeTag(tag)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE_TAG, normalized)
            .apply()
    }

    /**
     * Wraps [base] with the saved per-app locale on API 26–32.
     * On API 33+, returns [base] unchanged because [LocaleManager] handles it natively.
     */
    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val tag = getSavedTag(base)
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    /**
     * Applies [tag] immediately for the running app.
     * - Persists synchronously so cold starts on API 26–32 use the right locale.
     * - Calls [LocaleManager.setApplicationLocales] on API 33+.
     * - Calls [Activity.recreate] on API 26–32 when the tag actually changed.
     */
    fun applyLanguage(context: Context, activity: Activity?, tag: String) {
        val normalized = normalizeTag(tag)
        val previous = getSavedTag(context)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE_TAG, normalized)
            .commit()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = context.getSystemService(LocaleManager::class.java)
            val targetLocales = if (normalized.isEmpty()) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(normalized)
            }
            if (manager != null && manager.applicationLocales.toLanguageTags() != targetLocales.toLanguageTags()) {
                manager.applicationLocales = targetLocales
            }
        } else if (previous != normalized) {
            activity?.recreate()
        }
    }

    /** Returns true when the active configuration locale is Hindi (Devanagari script). */
    fun isHindiLocale(context: Context): Boolean {
        val lang = context.resources.configuration.locales.get(0)?.language?.lowercase(Locale.ROOT)
        return lang == TAG_HINDI
    }
}
