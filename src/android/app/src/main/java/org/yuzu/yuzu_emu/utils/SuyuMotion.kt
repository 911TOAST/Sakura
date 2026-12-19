// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import androidx.core.view.animation.PathInterpolatorCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.R
import com.google.android.material.motion.MotionUtils
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.features.settings.model.IntSetting

/**
 * Motion tokens, resolved from the theme exactly as Material components resolve them.
 *
 * The user can switch between three interface styles in Interface > Motion:
 * [STYLE_TWEEN] glides with fixed curves, [STYLE_KINETIC] uses spring physics, and
 * [STYLE_INSTANT] removes animation. All durations pass through [scaled], so the animation speed
 * slider applies to every screen that uses these tokens.
 */
object SuyuMotion {
    const val STYLE_TWEEN = 0
    const val STYLE_KINETIC = 1
    const val STYLE_INSTANT = 2

    /** Pending staggered spring entrances per view so a rebind cancels the pending start. */
    private val pendingEntrances: MutableMap<View, Runnable> = java.util.WeakHashMap()

    /** Live springs per view/property so a new gesture cancels the animation it replaces. */
    private val springAnimations:
        MutableMap<View, MutableMap<DynamicAnimation.ViewProperty, SpringAnimation>> =
        java.util.WeakHashMap()

    /** Current interface animation style. Falls back to tween if the setting is unavailable. */
    fun style(): Int = runCatching {
        IntSetting.UI_MOTION_STYLE.getInt()
    }.getOrDefault(STYLE_TWEEN).coerceIn(STYLE_TWEEN, STYLE_INSTANT)

    fun isKinetic(): Boolean = style() == STYLE_KINETIC

    fun isInstant(): Boolean = style() == STYLE_INSTANT

    /**
     * True only when the app's own style allows animation *and* the system's animator scale
     * is on. Previously only the app setting was consulted, so the OS "remove animations"
     * setting (animator scale 0) had no effect on any SuyuMotion tween or spring, and the
     * app speed slider compounded with the framework scale (200% x 2x = 4x).
     */
    fun animationsEnabled(): Boolean = !isInstant() && ValueAnimator.areAnimatorsEnabled()

    fun pressFeedbackEnabled(): Boolean = runCatching {
        BooleanSetting.UI_PRESS_FEEDBACK.getBoolean()
    }.getOrDefault(true)

    fun hapticFeedbackEnabled(): Boolean = runCatching {
        BooleanSetting.UI_HAPTIC_FEEDBACK.getBoolean()
    }.getOrDefault(true)

    fun soundFeedbackEnabled(): Boolean = runCatching {
        BooleanSetting.UI_SOUND_FEEDBACK.getBoolean()
    }.getOrDefault(false)

    fun entrancesEnabled(): Boolean = animationsEnabled()

    fun transitionsEnabled(): Boolean = animationsEnabled() && runCatching {
        BooleanSetting.UI_TRANSITION_ANIMATION.getBoolean()
    }.getOrDefault(true)

    /**
     * Optional springy game launch: the window cross-fades quickly while the emulation content
     * itself settles in with a real spring (bounce follows the UI motion bounce setting). Off
     * keeps the default tween fade-through zoom.
     */
    fun launchSpringEnabled(): Boolean = transitionsEnabled() && runCatching {
        BooleanSetting.UI_LAUNCH_SPRING.getBoolean()
    }.getOrDefault(false)

    private fun motionScale(): Float = runCatching {
        IntSetting.UI_MOTION_SCALE.getInt()
    }.getOrDefault(100).coerceIn(50, 200) / 100f

    private fun pressedScale(): Float = runCatching {
        IntSetting.UI_PRESS_SCALE.getInt()
    }.getOrDefault(97).coerceIn(90, 100) / 100f

    private fun springDamping(): Float = 1f - runCatching {
        IntSetting.UI_MOTION_BOUNCE.getInt()
    }.getOrDefault(22).coerceIn(0, 50) / 100f

    private fun scaled(context: Context, base: Long): Long {
        if (!animationsEnabled()) {
            return 0L
        }
        return (base * motionScale()).toLong().coerceAtLeast(1L)
    }

    // M3 durations (ms) with the spec defaults as fallbacks.
    fun durationShort2(context: Context): Long =
        scaled(
            context,
            MotionUtils.resolveThemeDuration(context, R.attr.motionDurationShort2, 100).toLong()
        )

    fun durationShort4(context: Context): Long =
        scaled(
            context,
            MotionUtils.resolveThemeDuration(context, R.attr.motionDurationShort4, 200).toLong()
        )

    fun durationMedium2(context: Context): Long =
        scaled(
            context,
            MotionUtils.resolveThemeDuration(context, R.attr.motionDurationMedium2, 300).toLong()
        )

    fun durationMedium4(context: Context): Long =
        scaled(
            context,
            MotionUtils.resolveThemeDuration(context, R.attr.motionDurationMedium4, 400).toLong()
        )

    fun durationLong2(context: Context): Long =
        scaled(
            context,
            MotionUtils.resolveThemeDuration(context, R.attr.motionDurationLong2, 500).toLong()
        )

    /** Stagger between successive list rows, in the user's animation speed. */
    fun staggerDelay(context: Context, position: Int): Long =
        scaled(context, (position.coerceAtMost(8) * 28).toLong())

    // M3 easings, with the Motion spec cubic paths as fallbacks.
    fun emphasized(context: Context): TimeInterpolator =
        resolveEasing(context, R.attr.motionEasingEmphasizedInterpolator, 0.2f, 0f, 0f, 1f)

    fun emphasizedAccelerate(context: Context): TimeInterpolator =
        resolveEasing(
            context,
            R.attr.motionEasingEmphasizedAccelerateInterpolator,
            0.3f, 0f, 0.8f, 0.15f
        )

    fun emphasizedDecelerate(context: Context): TimeInterpolator =
        resolveEasing(
            context,
            R.attr.motionEasingEmphasizedDecelerateInterpolator,
            0.05f, 0.7f, 0.1f, 1f
        )

    fun standard(context: Context): TimeInterpolator =
        resolveEasing(context, R.attr.motionEasingStandardInterpolator, 0.2f, 0f, 0f, 1f)

    /**
     * Press feedback: tween shrink in tween mode, spring to the configured press depth in kinetic
     * mode. Instant mode and the press-feedback switch both leave the view untouched.
     */
    fun pressDown(view: View) {
        if (!pressFeedbackEnabled() || isInstant()) {
            return
        }

        val target = pressedScale()
        if (isKinetic()) {
            animateSpring(
                view,
                DynamicAnimation.SCALE_X,
                target,
                SpringForce.STIFFNESS_MEDIUM
            )
            animateSpring(
                view,
                DynamicAnimation.SCALE_Y,
                target,
                SpringForce.STIFFNESS_MEDIUM
            )
            return
        }

        view.animate()
            .scaleX(target)
            .scaleY(target)
            .setDuration(durationShort2(view.context))
            .setInterpolator(emphasizedAccelerate(view.context))
            .start()
    }

    /**
     * Releases a pressed view back to rest, using the same style as [pressDown].
     */
    fun pressUp(view: View) {
        if (!pressFeedbackEnabled() || isInstant()) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }

        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.SCALE_X, 1f, SpringForce.STIFFNESS_LOW)
            animateSpring(view, DynamicAnimation.SCALE_Y, 1f, SpringForce.STIFFNESS_LOW)
            return
        }

        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(durationShort4(view.context))
            .setInterpolator(emphasizedDecelerate(view.context))
            .start()
    }

    /** Plays the configured UI haptic, if the user has enabled it. */
    fun performHaptic(view: View, requested: Boolean = true) {
        if (requested && hapticFeedbackEnabled()) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }

    /**
     * Attaches press-in/press-out feedback to any tappable surface. Returns false from the touch
     * listener so the view's own click and long-click handlers still run untouched.
     */
    fun installPressFeedback(view: View, haptic: Boolean = false) {
        if ((!pressFeedbackEnabled() || isInstant()) && !hapticFeedbackEnabled() &&
            !soundFeedbackEnabled()
        ) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }

        view.setOnTouchListener { touched, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    performHaptic(touched, haptic)
                    pressDown(touched)
                }
                MotionEvent.ACTION_UP -> {
                    val releasedInside = event.x >= 0 && event.x < touched.width &&
                        event.y >= 0 && event.y < touched.height
                    if (releasedInside && soundFeedbackEnabled()) {
                        ClickSound.play(touched.context)
                    }
                    pressUp(touched)
                }
                MotionEvent.ACTION_CANCEL -> pressUp(touched)
            }
            false
        }
    }

    /**
     * Emphasized fade-in used when content is swapped in place (search results, empty states,
     * dialogs and newly bound rows).
     */
    fun fadeIn(view: View, fromAlpha: Float = 0f) {
        view.animate().cancel()
        cancelSprings(view)
        view.alpha = fromAlpha
        if (isInstant()) {
            view.alpha = 1f
            return
        }
        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.ALPHA, 1f, SpringForce.STIFFNESS_LOW)
            return
        }
        view.animate()
            .alpha(1f)
            .setDuration(durationMedium2(view.context))
            .setInterpolator(emphasizedDecelerate(view.context))
            .start()
    }

    /**
     * Quick settle for content that is being re-filtered: the old frame stays visible, the new
     * one fades up on the emphasized curve instead of snapping.
     */
    fun settleIn(view: View) {
        view.animate().cancel()
        cancelSprings(view)
        view.alpha = 0.55f
        if (isInstant()) {
            view.alpha = 1f
            return
        }
        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.ALPHA, 1f, SpringForce.STIFFNESS_MEDIUM)
            return
        }
        view.animate()
            .alpha(1f)
            .setDuration(durationShort4(view.context))
            .setInterpolator(emphasizedDecelerate(view.context))
            .start()
    }

    /**
     * Expressive entrance for a surface that appears above a scene, e.g. the card shown while a
     * game boots. Callers keep ownership of visibility, so a card that was deliberately hidden
     * stays hidden.
     */
    fun springIn(view: View, fromScale: Float = 0.92f) {
        view.animate().cancel()
        cancelSprings(view)
        view.alpha = 0f
        view.scaleX = fromScale
        view.scaleY = fromScale

        if (isInstant()) {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }

        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.ALPHA, 1f, SpringForce.STIFFNESS_LOW)
            animateSpring(view, DynamicAnimation.SCALE_X, 1f, SpringForce.STIFFNESS_LOW)
            animateSpring(view, DynamicAnimation.SCALE_Y, 1f, SpringForce.STIFFNESS_LOW)
            return
        }

        view.animate()
            .alpha(1f)
            .setDuration(durationMedium2(view.context))
            .setInterpolator(emphasizedDecelerate(view.context))
            .start()
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(durationMedium4(view.context))
            .setInterpolator(OvershootInterpolator(0.7f))
            .start()
    }

    /**
     * Mirrors [springIn] with the accelerate curve: the surface shrinks away instead of popping
     * out of existence when the scene behind it is ready.
     */
    fun springOut(view: View, toScale: Float = 0.92f, onEnd: (() -> Unit)? = null) {
        view.animate().cancel()
        cancelSprings(view)

        if (isInstant()) {
            view.alpha = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            view.visibility = View.INVISIBLE
            onEnd?.invoke()
            return
        }

        view.animate()
            .alpha(0f)
            .scaleX(toScale)
            .scaleY(toScale)
            .setDuration(durationShort4(view.context))
            .setInterpolator(emphasizedAccelerate(view.context))
            .withEndAction {
                view.visibility = View.INVISIBLE
                view.scaleX = 1f
                view.scaleY = 1f
                onEnd?.invoke()
            }
            .start()
    }

    private fun cancelSprings(view: View) {
        pendingEntrances.remove(view)?.let { view.removeCallbacks(it) }
        springAnimations.remove(view)?.values?.forEach { it.cancel() }
    }

    // ---- Physics micro-interactions ----

    /**
     * Spring pulse for small icons: starts slightly small and overshoots past rest with a damped
     * spring before settling, the tactile "pop" a flagship UI gives buttons that toggle state.
     */
    fun pop(view: View, fromScale: Float = 0.82f) {
        view.animate().cancel()
        cancelSprings(view)
        if (!animationsEnabled()) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.scaleX = fromScale
        view.scaleY = fromScale
        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.SCALE_X, 1f, SpringForce.STIFFNESS_MEDIUM)
            animateSpring(view, DynamicAnimation.SCALE_Y, 1f, SpringForce.STIFFNESS_MEDIUM)
            return
        }
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(durationMedium2(view.context))
            .setInterpolator(OvershootInterpolator(1.8f))
            .start()
    }

    /**
     * Damped rotational spring: the view kicks to [degrees] and swings back through rest with
     * real physics. Used for playful acknowledgement (re-tapped items, cleared fields).
     */
    fun wobble(view: View, degrees: Float = 6f) {
        view.animate().cancel()
        cancelSprings(view)
        if (!animationsEnabled()) {
            view.rotation = 0f
            return
        }
        view.rotation = degrees
        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.ROTATION, 0f, SpringForce.STIFFNESS_LOW)
            return
        }
        view.animate()
            .rotation(0f)
            .setDuration(durationMedium2(view.context))
            .setInterpolator(OvershootInterpolator(0.6f))
            .start()
    }

    /**
     * Micro feedback for a flipped toggle: a quick pop on the control itself plus a haptic tick,
     * so a state change is acknowledged beyond the thumb slide. Used by settings switches.
     */
    fun toggleFeedback(view: View, haptic: Boolean = true) {
        performHaptic(view, haptic)
        pop(view, fromScale = 0.9f)
    }

    /**
     * Micro feedback for small icon buttons (clear, copy, refresh): a light wobble instead of a
     * scale pop, since scaling a small glyph reads as a layout shift.
     */
    fun iconTapFeedback(view: View, haptic: Boolean = true) {
        performHaptic(view, haptic)
        wobble(view, degrees = 5f)
    }

    /**
     * Press feedback with depth: like [installPressFeedback], but the card also tilts toward the
     * finger (ROTATION_X/ROTATION_Y springs following the touch point) and springs back flat on
     * release, giving grid cards the physical "pressed slab" feel of flagship launchers.
     */
    fun installTiltFeedback(view: View, haptic: Boolean = false, maxTiltDegrees: Float = 3.5f) {
        view.setOnTouchListener { touched, event ->
            val canTilt = pressFeedbackEnabled() && !isInstant() && touched.width > 0 &&
                touched.height > 0
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    performHaptic(touched, haptic)
                    pressDown(touched)
                }
                MotionEvent.ACTION_MOVE -> if (canTilt) {
                    val tiltY =
                        (event.x / touched.width * 2f - 1f) * maxTiltDegrees
                    val tiltX =
                        -(event.y / touched.height * 2f - 1f) * maxTiltDegrees
                    animateSpring(
                        touched,
                        DynamicAnimation.ROTATION_Y,
                        tiltY,
                        SpringForce.STIFFNESS_LOW
                    )
                    animateSpring(
                        touched,
                        DynamicAnimation.ROTATION_X,
                        tiltX,
                        SpringForce.STIFFNESS_LOW
                    )
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP &&
                        soundFeedbackEnabled() && event.x >= 0 &&
                        event.x < touched.width && event.y >= 0 && event.y < touched.height
                    ) {
                        ClickSound.play(touched.context)
                    }
                    pressUp(touched)
                    if (canTilt) {
                        animateSpring(
                            touched,
                            DynamicAnimation.ROTATION_X,
                            0f,
                            SpringForce.STIFFNESS_LOW
                        )
                        animateSpring(
                            touched,
                            DynamicAnimation.ROTATION_Y,
                            0f,
                            SpringForce.STIFFNESS_LOW
                        )
                    } else {
                        touched.rotationX = 0f
                        touched.rotationY = 0f
                    }
                }
            }
            false
        }
    }

    /**
     * Kinetic raise for floating surfaces (nav pill, snackbars): springs the view up from
     * [fromTranslationY] while fading in, instead of a fixed curve. Tween mode falls back to the
     * emphasized decelerate. Callers keep ownership of visibility.
     */
    fun springUp(view: View, fromTranslationY: Float, delayMs: Long = 0L) {
        view.animate().cancel()
        cancelSprings(view)
        if (!animationsEnabled() || isInstant()) {
            view.translationY = 0f
            view.alpha = 1f
            return
        }
        view.translationY = fromTranslationY
        view.alpha = 0f
        val start = Runnable {
            if (isKinetic()) {
                animateSpring(view, DynamicAnimation.ALPHA, 1f, SpringForce.STIFFNESS_MEDIUM)
                animateSpring(
                    view,
                    DynamicAnimation.TRANSLATION_Y,
                    0f,
                    SpringForce.STIFFNESS_LOW
                )
            } else {
                view.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(durationMedium4(view.context))
                    .setInterpolator(emphasizedDecelerate(view.context))
                    .start()
            }
        }
        if (delayMs > 0L) {
            pendingEntrances[view] = start
            view.postDelayed(start, delayMs)
        } else {
            start.run()
        }
    }

    /**
     * Token-driven dismissal for a transient floating surface (toast chip, snackbar pill): fades
     * out on the emphasized accelerate curve in tween mode, springs out in kinetic mode and cuts
     * straight to [onEnd] in instant mode or when animations are off. Callers remove the view.
     */
    fun dismissFloating(view: View, onEnd: (() -> Unit)? = null) {
        view.animate().cancel()
        cancelSprings(view)
        if (!animationsEnabled()) {
            onEnd?.invoke()
            return
        }
        if (isKinetic()) {
            val animation = SpringAnimation(view, DynamicAnimation.ALPHA, 0f).apply {
                spring = SpringForce(0f).apply {
                    stiffness = SpringForce.STIFFNESS_LOW
                    dampingRatio = springDamping()
                }
                addEndListener { _, _, _, _ -> onEnd?.invoke() }
            }
            animation.start()
            return
        }
        view.animate()
            .alpha(0f)
            .setDuration(durationShort2(view.context))
            .setInterpolator(emphasizedAccelerate(view.context))
            .withEndAction {
                view.alpha = 0f
                onEnd?.invoke()
            }
            .start()
    }

    /**
     * Search-surface focus micro-motion: the pill grows a touch when it takes focus and springs
     * back when it loses it, so the state change reads as pressure rather than a recolor.
     */
    fun focusExpand(view: View, focused: Boolean) {
        view.animate().cancel()
        cancelSprings(view)
        if (!animationsEnabled()) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val target = if (focused) 1.015f else 1f
        if (isKinetic()) {
            animateSpring(view, DynamicAnimation.SCALE_X, target, SpringForce.STIFFNESS_MEDIUM)
            animateSpring(view, DynamicAnimation.SCALE_Y, target, SpringForce.STIFFNESS_MEDIUM)
            return
        }
        view.animate()
            .scaleX(target)
            .scaleY(target)
            .setDuration(durationShort4(view.context))
            .setInterpolator(emphasizedDecelerate(view.context))
            .start()
    }

    /** In-flight height transition per view so a second tap cancels the first instead of fighting it. */
    private val expansionAnimators: MutableMap<View, ValueAnimator> = java.util.WeakHashMap()

    /**
     * Expands or collapses a child section in place by animating its real height, unlike the
     * common binary GONE/VISIBLE toggle that makes overlaid panels jump and drag their neighbours
     * with them. The wrap-content height is measured off-screen first, so sections of any content
     * (or any bottom padding) settle on the emphasized curve with a soft alpha leading the motion.
     */
    fun animateExpansion(target: View, expand: Boolean, onFinished: (() -> Unit)? = null) {
        val parent = target.parent as? ViewGroup
        val lp = target.layoutParams
        if (parent == null || lp == null) {
            target.visibility = if (expand) View.VISIBLE else View.GONE
            onFinished?.invoke()
            return
        }

        expansionAnimators.remove(target)?.cancel()

        val finish = {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            target.layoutParams = lp
            target.alpha = 1f
            onFinished?.invoke()
        }

        if (!animationsEnabled()) {
            lp.height = if (expand) ViewGroup.LayoutParams.WRAP_CONTENT else 0
            target.layoutParams = lp
            target.visibility = if (expand) View.VISIBLE else View.GONE
            target.alpha = 1f
            onFinished?.invoke()
            return
        }

        val widthSpec =
            View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY)
        target.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val full = target.measuredHeight.coerceAtLeast(1)

        if (expand) {
            target.visibility = View.VISIBLE
            lp.height = 0
            target.layoutParams = lp
            target.alpha = 0f
        } else {
            lp.height = full
            target.layoutParams = lp
            target.alpha = 1f
        }

        val animator = ValueAnimator.ofInt(if (expand) 0 else full, if (expand) full else 0).apply {
            duration = durationMedium2(target.context)
            interpolator = if (expand) {
                emphasizedDecelerate(target.context)
            } else {
                emphasizedAccelerate(target.context)
            }
            addUpdateListener { animation ->
                val fraction = animation.animatedFraction
                // Expanded content fades up slightly ahead of its height, collapsed content
                // fades out only in the second half so it never blanks to nothing first.
                val fadeStart = if (expand) 0f else 0.35f
                target.alpha =
                    ((fraction - fadeStart) / (1f - fadeStart)).coerceIn(0f, 1f).let {
                        if (expand) it else 1f - it
                    }
                lp.height = animation.animatedValue as Int
                target.layoutParams = lp
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    expansionAnimators.remove(target)
                    if (cancelled) {
                        return
                    }
                    if (!expand) {
                        target.visibility = View.GONE
                        lp.height = 0
                        target.layoutParams = lp
                        target.alpha = 1f
                    }
                    finish()
                }
            })
        }
        expansionAnimators[target] = animator
        animator.start()
    }

    private fun animateSpring(
        view: View,
        property: DynamicAnimation.ViewProperty,
        target: Float,
        stiffness: Float
    ) {
        val perView = springAnimations.getOrPut(view) { HashMap() }
        perView[property]?.cancel()

        val animation = SpringAnimation(view, property, target).apply {
            spring = SpringForce(target).apply {
                this.stiffness = stiffness
                dampingRatio = springDamping()
            }
        }
        perView[property] = animation
        animation.addEndListener { _, _, _, _ ->
            if (perView[property] === animation) {
                perView.remove(property)
            }
        }
        animation.start()
    }

    /**
     * Window transition for launching a game: the emulation window fades through from a slightly
     * smaller scale while the launcher it replaces pushes back. Activity-level rather than a
     * shared-element transition because the destination is a new activity whose surface is not
     * laid out yet.
     */
    fun applyEnterTransition(activity: Activity) {
        val enabled = transitionsEnabled()
        // Spring mode wants a bare cross-fade at the window level: the physics zoom comes from
        // springIn() on the emulation content in EmulationActivity, so a second window-scale
        // would compound with it.
        val enter = if (enabled) {
            if (launchSpringEnabled()) {
                org.yuzu.yuzu_emu.R.anim.launch_open_in_spring
            } else {
                org.yuzu.yuzu_emu.R.anim.launch_open_in
            }
        } else {
            org.yuzu.yuzu_emu.R.anim.sakura_no_animation
        }
        val exit = if (enabled) {
            if (launchSpringEnabled()) {
                org.yuzu.yuzu_emu.R.anim.launch_open_out_spring
            } else {
                org.yuzu.yuzu_emu.R.anim.launch_open_out
            }
        } else {
            org.yuzu.yuzu_emu.R.anim.sakura_no_animation
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_OPEN,
                enter,
                exit
            )
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_CLOSE,
                enter,
                exit
            )
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(enter, exit)
        }
    }

    private fun resolveEasing(
        context: Context,
        attrId: Int,
        a: Float,
        b: Float,
        c: Float,
        d: Float
    ): TimeInterpolator =
        MotionUtils.resolveThemeInterpolator(
            context,
            attrId,
            PathInterpolatorCompat.create(a, b, c, d)
        )
}
