// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * User customizations for the game library screen, editable from
 * Settings > Library customization / Carousel tuning.
 *
 * Everything here is pure UI state stored in the default SharedPreferences (the same precedent as
 * [UiLayout]): no core config key is involved and nothing needs to reach the emulator thread.
 */
object LibraryAppearance {
    /** Corner radius override in dp; 0 follows the active UiLayout preset. */
    const val PREF_CARD_CORNER_DP = "LibraryCardCornerDp"

    /** 0 = per-view default, 1 = square, 2 = landscape 3:2, 3 = poster 2:3. */
    const val PREF_ARTWORK_ASPECT = "LibraryArtworkAspect"

    const val PREF_FAVORITES_FIRST = "LibraryFavoritesFirst"
    const val PREF_HIDE_PLAYED = "LibraryHidePlayed"

    /** Bumped whenever any library-appearance preference changes, so open screens can re-filter. */
    const val PREF_LIBRARY_EPOCH = "LibraryAppearanceEpoch"

    /** Bumped whenever a carousel tuning preference changes, so the carousel re-measures. */
    const val PREF_CAROUSEL_EPOCH = "CarouselTuningEpoch"

    /** 0 off, 1 shimmer, 2 breathe, 3 pulse, 4 sway, 5 shimmer + breathe. */
    const val PREF_LOGO_STYLE = "LogoAnimationStyle"

    /** Speed multiplier in percent; 100 = built-in default durations. */
    const val PREF_LOGO_SPEED = "LogoAnimationSpeed"

    /** Amplitude multiplier in percent; 100 = built-in default amplitudes. */
    const val PREF_LOGO_INTENSITY = "LogoAnimationIntensity"

    const val LOGO_OFF = 0
    const val LOGO_SHIMMER = 1
    const val LOGO_BREATHE = 2
    const val LOGO_PULSE = 3
    const val LOGO_SWAY = 4
    const val LOGO_COMBO = 5

    private fun prefs(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    fun cardCornerDp(context: Context): Int = prefs(context).getInt(PREF_CARD_CORNER_DP, 0)

    fun artworkAspect(context: Context): Int = prefs(context).getInt(PREF_ARTWORK_ASPECT, 0)

    fun favoritesFirst(context: Context): Boolean = prefs(context).getBoolean(PREF_FAVORITES_FIRST, false)

    fun hidePlayed(context: Context): Boolean = prefs(context).getBoolean(PREF_HIDE_PLAYED, false)

    fun libraryEpoch(context: Context): Int = prefs(context).getInt(PREF_LIBRARY_EPOCH, 0)

    fun carouselEpoch(context: Context): Int = prefs(context).getInt(PREF_CAROUSEL_EPOCH, 0)

    fun logoStyle(context: Context): Int = prefs(context).getInt(PREF_LOGO_STYLE, LOGO_SHIMMER)

    /** 0.5f..2f; divides animator durations. */
    fun logoSpeed(context: Context): Float =
        prefs(context).getInt(PREF_LOGO_SPEED, 100).coerceIn(50, 200) / 100f

    /** 0.5f..1.5f; scales animation amplitudes. */
    fun logoIntensity(context: Context): Float =
        prefs(context).getInt(PREF_LOGO_INTENSITY, 100).coerceIn(10, 150) / 100f

    fun bumpLibraryEpoch(context: Context) {
        prefs(context).edit { putInt(PREF_LIBRARY_EPOCH, libraryEpoch(context) + 1) }
    }

    fun bumpCarouselEpoch(context: Context) {
        prefs(context).edit { putInt(PREF_CAROUSEL_EPOCH, carouselEpoch(context) + 1) }
    }
}
