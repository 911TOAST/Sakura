// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.app.Activity
import android.content.Context
import android.content.ContextThemeWrapper
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MaterialR

/**
 * Transient feedback for the app, driven by the same motion tokens as every other surface.
 *
 * Platform toasts cannot carry this app's motion language: text toasts are rendered by SystemUI
 * since API 31, custom toast views are deprecated since API 30, and neither honours
 * Interface > Motion. So whenever the message can be anchored inside the app it is shown as a
 * small brand chip that enters with [SuyuMotion.springUp] and leaves with
 * [SuyuMotion.dismissFloating] - emphasized curves in Tween mode, spring physics in Kinetic
 * mode, cut straight in Instant mode, every duration scaled by the animation speed slider.
 *
 * Contexts without an activity window (services, background work) fall back to the platform text
 * toast so no message is ever lost.
 */
object SakuraToast {
    private const val DURATION_SHORT_MS = 2000L
    private const val DURATION_LONG_MS = 3500L

    private val chips = java.util.WeakHashMap<Activity, View>()
    private val dismissRunnables = java.util.WeakHashMap<View, Runnable>()

    fun show(context: Context, message: CharSequence, duration: Int = Toast.LENGTH_SHORT) {
        show(context, message.toString(), duration)
    }

    fun show(context: Context, resId: Int, duration: Int = Toast.LENGTH_SHORT) {
        if (resId == 0) return
        show(context, context.getString(resId), duration)
    }

    private fun show(context: Context, message: String, duration: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { show(context, message, duration) }
            return
        }
        val activity = activityOf(context)
        val host = activity?.window?.decorView as? ViewGroup
        if (activity == null || host == null || !host.isAttachedToWindow) {
            Toast.makeText(context, message, toastPlatformDuration(duration)).show()
            return
        }

        chips.remove(activity)?.let { dismissChip(it) }

        val chip = TextView(activity).apply {
            text = message
            val density = resources.displayMetrics.density
            background = GradientDrawable().apply {
                cornerRadius = 999f * density
                setColor(MaterialColors.getColor(activity, MaterialR.attr.colorPrimary))
            }
            setTextColor(MaterialColors.getColor(activity, MaterialR.attr.colorOnPrimary))
            setPadding(
                (16 * density).toInt(), (10 * density).toInt(),
                (16 * density).toInt(), (10 * density).toInt()
            )
            textSize = 14f
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = (64 * resources.displayMetrics.density).toInt()
        }
        host.addView(chip, params)
        chips[activity] = chip

        SuyuMotion.springUp(chip, fromTranslationY = 96 * chip.resources.displayMetrics.density)

        val ms = if (duration == Toast.LENGTH_LONG) DURATION_LONG_MS else DURATION_SHORT_MS
        val dismiss = Runnable { dismissChip(chip) }
        dismissRunnables[chip] = dismiss
        chip.postDelayed(dismiss, ms)
    }

    private fun dismissChip(chip: View) {
        dismissRunnables.remove(chip)?.let { chip.removeCallbacks(it) }
        SuyuMotion.dismissFloating(chip) {
            (chip.parent as? ViewGroup)?.removeView(chip)
            chips.values.remove(chip)
        }
    }

    private fun toastPlatformDuration(duration: Int): Int =
        if (duration == Toast.LENGTH_LONG) Toast.LENGTH_LONG else Toast.LENGTH_SHORT

    private fun activityOf(context: Context): Activity? {
        var current: Context? = context
        while (current != null) {
            val activity = current as? Activity
            if (activity != null) return activity
            current = if (current is ContextThemeWrapper) current.baseContext else null
        }
        return null
    }
}
