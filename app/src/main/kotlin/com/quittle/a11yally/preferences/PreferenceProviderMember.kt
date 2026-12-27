package com.quittle.a11yally.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Abstraction of a specific preference intended to be consumed only by [PreferenceProvider].
 * Subclasses are intended to provide the implementation call to retrieve the preferences.
 * @param context The Android application context
 * @param prefKeyId The string resource representing the preference key id
 * @param defaultValue The default value for the preference if not known or initialized
 * @param getPrefValue The method reference on [SharedPreferences] for getting a preference. e.g.
 *   [SharedPreferences.getString].
 */
internal abstract class PreferenceProviderMember<T>(
    context: Context,
    private val prefKeyId: Int,
    private val defaultValue: T,
    private val getPrefValue: (
        sharedPreferences: SharedPreferences,
        prefKey: String,
        defaultValue: T
    ) -> T,
    private val putPrefValue: (
        sharedPreferences: SharedPreferences.Editor,
        prefKey: String,
        value: T
    ) -> SharedPreferences.Editor
) {
    private val mPrefKey: String by lazy { context.getString(prefKeyId) }
    private var mValue: T = defaultValue
    private val mListeners: MutableList<(T) -> Unit> = mutableListOf()

    fun getValue(): T {
        return mValue
    }

    fun setValue(sharedPreferences: SharedPreferences, value: T) {
        sharedPreferences.edit {
            putPrefValue.invoke(this, mPrefKey, value)
        }
    }

    fun addListener(listener: (T) -> Unit) {
        mListeners.add(listener)
    }

    fun getPrefKeyId(): Int {
        return prefKeyId
    }

    fun updateValue(sharedPref: SharedPreferences) {
        // Use the default, not the current value, so removing the key (or clearing all
        // preferences) resets to the default instead of retaining the stale value.
        mValue = getPrefValue(sharedPref, mPrefKey, defaultValue)
        mListeners.iterator().forEach { it(mValue) }
    }

    fun possiblyUpdateValue(sharedPref: SharedPreferences, prefKey: String) {
        if (prefKey == mPrefKey) {
            updateValue(sharedPref)
        }
    }
}
