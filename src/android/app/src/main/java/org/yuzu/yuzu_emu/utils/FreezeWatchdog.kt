// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.yuzu.yuzu_emu.NativeLibrary

/**
 * Smart emulation freeze detector.
 *
 * Every [TICK_MS] it classifies the emulator's health immediately (the first tick after start
 * already checks whether everything is OK) instead of waiting on a long fps==0 window:
 *
 * - **Healthy**: the frametime ring is receiving new frames, or the live emulation speed is
 *   positive. Any healthy tick re-arms the detector and cancels a pending freeze.
 * - **Benign stall**: emulation paused/stopping, or shaders compiling — a zero-fps stretch with
 *   these is expected and never triggers.
 * - **Unknown**: the game has not rendered a single frame yet (boot, heavy loading). Reported as
 *   quiet "no baseline" — it can only become a freeze once the game has proven it can draw.
 * - **Freeze**: the game previously produced frames and has now made zero progress for
 *   [STALL_TICKS] consecutive ticks with no benign excuse. This catches a game that hard-hangs
 *   mid-play in about [STALL_TICKS] * [TICK_MS] milliseconds, while boot-time stalls, shader
 *   compilation and loading screens pass through untouched.
 *
 * All native reads happen off the main thread; callbacks are marshalled by the caller.
 */
class FreezeWatchdog(
    private val onFreeze: () -> Unit,
    private val onRecover: () -> Unit
) {
    private var job: Job? = null

    /** True once the game has shown at least one new frame — the freeze baseline. */
    private var hasBaseline = false

    /** Consecutive ticks without progress, excluding benign stalls. */
    private var stalledTicks = 0

    /** Signature of the last frametime sample, to detect frame progress. */
    private var lastFrametimeSignature = ""

    /** Whether the freeze state is currently active (callback fired, not yet recovered). */
    private var freezeActive = false

    /**
     * Latest classification, for the freeze report: "healthy", "benign", "baseline",
     * "stalled Ns" or "freeze".
     */
    @Volatile
    var lastStatus: String = "idle"
        private set

    fun start(scope: CoroutineScope) {
        stop()
        reset()
        job = scope.launch {
            while (isActive) {
                tick()
                delay(TICK_MS)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        reset()
    }

    private fun reset() {
        hasBaseline = false
        stalledTicks = 0
        lastFrametimeSignature = ""
        freezeActive = false
        lastStatus = "idle"
    }

    private fun tick() {
        try {
            if (!NativeLibrary.isRunning() || NativeLibrary.isPaused()) {
                // Paused or tearing down: expected silence.
                lastStatus = "benign"
                clearStall()
                return
            }

            val peek = NativeLibrary.peekPerfStats()
            val shadersBuilding = peek.getOrElse(2) { 0.0 }.toInt()
            if (shadersBuilding > 0) {
                // Shader compilation regularly blocks the GPU thread; not a freeze.
                lastStatus = "benign"
                clearStall()
                return
            }

            val history = NativeLibrary.getFrametimeHistory(SIGNATURE_SAMPLES)
            val signature = history.joinToString(",") { "${(it * 1000).toLong()}" }
            val speed = peek.getOrElse(1) { 0.0 }
            val progressing = history.isNotEmpty() &&
                (signature != lastFrametimeSignature || speed > 0.0)
            lastFrametimeSignature = signature

            if (progressing) {
                hasBaseline = true
                lastStatus = "healthy"
                clearStall()
                return
            }

            if (!hasBaseline) {
                // No frame ever arrived: boot or first-load. Re-check every tick, stay quiet.
                lastStatus = "baseline"
                return
            }

            stalledTicks++
            lastStatus = "stalled ${stalledTicks * TICK_MS / 1000}s"
            if (stalledTicks >= STALL_TICKS && !freezeActive) {
                freezeActive = true
                lastStatus = "freeze"
                onFreeze()
            }
        } catch (_: Exception) {
            // A failed native read (teardown, surface loss) must never crash the watchdog.
            lastStatus = "benign"
            clearStall()
        }
    }

    private fun clearStall() {
        stalledTicks = 0
        if (freezeActive) {
            freezeActive = false
            onRecover()
        }
    }

    companion object {
        private const val TICK_MS = 250L

        /** ~3 s of zero progress after the game had been running counts as a freeze. */
        private const val STALL_TICKS = 12

        private const val SIGNATURE_SAMPLES = 8
    }
}
