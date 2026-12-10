// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.content.Context
import org.yuzu.yuzu_emu.YuzuApplication

/**
 * Tracks the "driver under test" state behind the Test & Keep / Auto-Revert flow.
 *
 * Whenever a custom driver is activated (globally), its previous driver path is remembered here.
 * On the next app start, [DriverViewModel] checks whether a crash report newer than this record
 * exists: if so, the driver is reverted and a banner is shown in the driver manager. If the app
 * survived a full launch with the driver, the record is cleared and the driver is kept.
 *
 * Plain [android.content.SharedPreferences] on purpose: this state must survive the process being
 * killed by a native crash inside the emulator core.
 */
object DriverTestMode {
    private const val PREFS_FILE = "driver_test_mode"

    private const val KEY_PATH = "test_driver_path"
    private const val KEY_NAME = "test_driver_name"
    private const val KEY_PREVIOUS_PATH = "previous_driver_path"
    private const val KEY_SINCE_MS = "test_since_ms"
    private const val KEY_LAUNCHED = "launched_since_test"

    data class PendingTestDriver(
        val path: String,
        val name: String,
        val previousPath: String,
        val sinceMs: Long,
        val launchedSinceTest: Boolean
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    /**
     * Records [path] (a custom driver about to become active) as being under test, remembering
     * [previousPath] (empty string = the stock system driver) for auto-revert.
     */
    fun record(path: String, name: String, previousPath: String) {
        val context = YuzuApplication.appContext
        prefs(context).edit()
            .putString(KEY_PATH, path)
            .putString(KEY_NAME, name)
            .putString(KEY_PREVIOUS_PATH, previousPath)
            .putLong(KEY_SINCE_MS, System.currentTimeMillis())
            .putBoolean(KEY_LAUNCHED, false)
            .apply()
    }

    fun markLaunched(path: String) {
        val prefs = prefs(YuzuApplication.appContext)
        if (prefs.getString(KEY_PATH, null) == path) {
            prefs.edit().putBoolean(KEY_LAUNCHED, true).apply()
        }
    }

    fun pending(): PendingTestDriver? {
        val prefs = prefs(YuzuApplication.appContext)
        val path = prefs.getString(KEY_PATH, null) ?: return null
        return PendingTestDriver(
            path = path,
            name = prefs.getString(KEY_NAME, "") ?: "",
            previousPath = prefs.getString(KEY_PREVIOUS_PATH, "") ?: "",
            sinceMs = prefs.getLong(KEY_SINCE_MS, 0L),
            launchedSinceTest = prefs.getBoolean(KEY_LAUNCHED, false)
        )
    }

    fun clear() {
        prefs(YuzuApplication.appContext).edit().clear().apply()
    }
}
