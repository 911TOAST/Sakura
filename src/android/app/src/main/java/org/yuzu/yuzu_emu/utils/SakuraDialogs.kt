// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.yuzu.yuzu_emu.ui.theme.ThemeController

/**
 * Every dialog builder in the app goes through here.
 *
 * Material's builder validates the context theme in its constructor and throws
 * IllegalArgumentException ("requires your app theme to be Theme.AppCompat (or a descendant)")
 * whenever the surrounding theme lost its AppCompat markers: an activity recreated while a
 * theme/night-mode switch was pending, a dialog surviving activity recreation, or an overlay
 * applied at the wrong moment (crash report issue #8, setup wizard on MIUI).
 *
 * Fallback ladder, applied in order until one succeeds:
 *  1. the caller's context as-is (normal case, nothing changes visually),
 *  2. a wrapper context carrying the current theme's XML theme from [ThemeController],
 *  3. the plain framework-compatible androidx AlertDialog.Builder, which never validates the
 *     Material theme and can therefore never crash.
 *
 * Call sites pass any Context (activity, fragment.requireContext(), or an arbitrary context);
 * the explicit-theme wrappers are only used as fallbacks, so nothing changes visually in the
 * normal case. Every fallback is logged so OEM/theme-recreation edge cases are visible.
 */
object SakuraDialogs {
    fun builder(context: Context): AlertDialog.Builder {
        // Step 1: the caller's own context.
        try {
            return MaterialAlertDialogBuilder(context)
        } catch (t: Throwable) {
            Log.warning("SakuraDialogs: MaterialAlertDialogBuilder(context) failed: ${t.message}")
        }

        // Step 2: wrap the context in the current theme's XML theme.
        try {
            return MaterialAlertDialogBuilder(
                ContextThemeWrapper(context, ThemeController.current().xmlTheme())
            )
        } catch (t: Throwable) {
            Log.warning("SakuraDialogs: wrapped MaterialAlertDialogBuilder failed: ${t.message}")
        }

        // Step 3: plain AppCompat builder — no theme validation, cannot crash.
        Log.warning("SakuraDialogs: falling back to plain AlertDialog.Builder")
        return AlertDialog.Builder(context)
    }
}
