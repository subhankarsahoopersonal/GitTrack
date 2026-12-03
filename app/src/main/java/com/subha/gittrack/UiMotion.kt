package com.subha.gittrack

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ProgressBar
import android.widget.TextView
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import java.text.NumberFormat
import java.util.Locale
import java.util.WeakHashMap

object UiMotion {

    private val textAnimators = WeakHashMap<TextView, ValueAnimator>()
    private val lastNumericValues = WeakHashMap<TextView, Int>()
    private val progressAnimators = WeakHashMap<ProgressBar, ObjectAnimator>()

    /**
     * Attaches tactile spring press physics (scale down on press, subtle spring release)
     * without interfering with click listeners or touch ripples.
     */
    fun View.applySpringPress(pressedScale: Float = 0.965f) {
        val pressedSet = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(this@applySpringPress, View.SCALE_X, pressedScale),
                ObjectAnimator.ofFloat(this@applySpringPress, View.SCALE_Y, pressedScale)
            )
            duration = 80L
            interpolator = DecelerateInterpolator()
        }

        val releasedSet = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(this@applySpringPress, View.SCALE_X, 1f),
                ObjectAnimator.ofFloat(this@applySpringPress, View.SCALE_Y, 1f)
            )
            duration = 190L
            interpolator = OvershootInterpolator(1.6f)
        }

        stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedSet)
            addState(intArrayOf(), releasedSet)
        }
    }

    /**
     * Smoothly rolls a TextView from its previous integer value to [target].
     */
    fun TextView.animateCountTo(
        target: Int,
        durationMs: Long = 320L,
        formatter: (Int) -> String = { NumberFormat.getIntegerInstance(Locale.US).format(it) }
    ) {
        textAnimators.remove(this)?.cancel()

        val previous = lastNumericValues[this]
        lastNumericValues[this] = target

        if (previous == target) {
            text = formatter(target)
            return
        }

        val start = previous ?: 0
        if (start == target) {
            text = formatter(target)
            return
        }

        val animator = ValueAnimator.ofInt(start, target).apply {
            duration = durationMs
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                text = formatter(anim.animatedValue as Int)
            }
        }
        textAnimators[this] = animator
        animator.start()
    }

    /**
     * Animates a horizontal ProgressBar at 60fps by scaling internal precision x100,
     * preventing jerky jumps on small targets like 7 or 14 days.
     */
    fun ProgressBar.animateProgressSmooth(current: Int, maxValue: Int, durationMs: Long = 480L) {
        progressAnimators.remove(this)?.cancel()

        val safeMax = maxValue.coerceAtLeast(1)
        val scaledMax = safeMax * 100
        val targetScaled = current.coerceIn(0, safeMax) * 100

        if (max != scaledMax) {
            max = scaledMax
        }

        val startScaled = if (progress in 0..scaledMax) progress else 0
        val animator = ObjectAnimator.ofInt(this, "progress", startScaled, targetScaled).apply {
            duration = durationMs
            interpolator = FastOutSlowInInterpolator()
        }
        progressAnimators[this] = animator
        animator.start()
    }

    /**
     * Crisp 25ms staggered fade + subtle upward settle for list items.
     */
    fun View.animateStaggeredEntry(position: Int) {
        val offsetPx = 12f * resources.displayMetrics.density
        animate().cancel()
        alpha = 0f
        translationY = offsetPx
        animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay((position.coerceAtMost(8) * 25L))
            .setDuration(200L)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()
    }

    fun View.applyTopStatusBarInset() {
        val initialTop = paddingTop
        if (this is android.view.ViewGroup) {
            clipToPadding = false
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val statusTop = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.statusBars()
            ).top
            v.setPadding(v.paddingLeft, initialTop + statusTop, v.paddingRight, v.paddingBottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(this)
    }
}