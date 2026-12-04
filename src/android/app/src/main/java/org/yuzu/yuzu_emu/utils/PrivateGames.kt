// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * Private games: titles hidden from every normal view and surfaced only in the private shelf,
 * which is unlocked with the device's own screen-lock authentication (biometrics or credential)
 * and re-locks automatically whenever the library goes to the background.
 *
 * Pure UI state in the default SharedPreferences (same precedent as [UiLayout]); the unlock
 * state itself is deliberately in-memory only, so it never survives process death.
 */
object PrivateGames {
    private const val PREF_PRIVATE_GAMES = "PrivateGamesPaths"

    @Volatile
    private var unlocked = false

    private fun prefs(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    fun paths(context: Context): Set<String> =
        prefs(context).getStringSet(PREF_PRIVATE_GAMES, emptySet()) ?: emptySet()

    fun isPrivate(context: Context, path: String): Boolean = paths(context).contains(path)

    fun setPrivate(context: Context, path: String, private: Boolean) {
        val updated = paths(context).toMutableSet()
        if (private) updated.add(path) else updated.remove(path)
        prefs(context).edit { putStringSet(PREF_PRIVATE_GAMES, updated) }
    }

    fun isUnlocked(): Boolean = unlocked

    fun unlock() {
        unlocked = true
    }

    fun lock() {
        unlocked = false
    }
}
