package com.subha.gittrack

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import java.util.WeakHashMap

object SkeletonShimmer {

    private val COLOR_BASE = Color.parseColor("#161B22")
    private val COLOR_HIGHLIGHT = Color.parseColor("#1F2633")

    private val activeAnimators = WeakHashMap<View, ValueAnimator>()
    private val originalMinSizes = WeakHashMap<TextView, Pair<Int, Int>>()

    fun TextView.showSkeleton(widthDp: Int, heightDp: Int, radiusDp: Int = 6) {
        stopSkeleton()

        if (!originalMinSizes.containsKey(this)) {
            originalMinSizes[this] = minWidth to minHeight
        }

        val wPx = dpToPx(context, widthDp)
        val hPx = dpToPx(context, heightDp)
        val rPx = dpToPx(context, radiusDp).toFloat()

        text = ""
        minWidth = wPx
        minHeight = hPx

        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = rPx
            setColor(COLOR_BASE)
            setSize(wPx, hPx)
        }
        background = pill
        startPulse(this, pill)
    }

    fun TextView.hideSkeleton() {
        stopSkeleton()
        background = null
        originalMinSizes.remove(this)?.let { (origW, origH) ->
            minWidth = origW
            minHeight = origH
        }
    }

    fun View.stopSkeleton() {
        activeAnimators.remove(this)?.cancel()
    }

    fun stopAllInside(container: LinearLayout) {
        for (i in 0 until container.childCount) {
            stopRecursively(container.getChildAt(i))
        }
    }

    private fun stopRecursively(view: View) {
        activeAnimators.remove(view)?.cancel()
        if (view is LinearLayout) {
            for (i in 0 until view.childCount) {
                stopRecursively(view.getChildAt(i))
            }
        }
    }

    fun renderWeekStripSkeleton(container: LinearLayout) {
        stopAllInside(container)
        container.removeAllViews()
        val ctx = container.context
        val boxSize = dpToPx(ctx, 28)
        val topMargin = dpToPx(ctx, 6)

        repeat(7) { idx ->
            val col = LinearLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                gravity = Gravity.CENTER
                orientation = LinearLayout.VERTICAL
            }

            val labelBar = createSkeletonBox(ctx, dpToPx(ctx, 12), dpToPx(ctx, 10), dpToPx(ctx, 4).toFloat(), idx * 60L)
            val square = createSkeletonBox(ctx, boxSize, boxSize, dpToPx(ctx, 8).toFloat(), idx * 60L).apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = topMargin
            }

            col.addView(labelBar)
            col.addView(square)
            container.addView(col)
        }
    }

    fun renderFeedSkeleton(container: LinearLayout, rowCount: Int = 3) {
        stopAllInside(container)
        container.removeAllViews()
        val ctx = container.context

        repeat(rowCount) { index ->
            val delay = index * 90L
            val row = LinearLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                gravity = Gravity.CENTER_VERTICAL
                orientation = LinearLayout.HORIZONTAL
            }

            val avatarBox = createSkeletonBox(
                ctx,
                dpToPx(ctx, 44),
                dpToPx(ctx, 44),
                dpToPx(ctx, 12).toFloat(),
                delay
            )
            row.addView(avatarBox)

            val textCol = LinearLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dpToPx(ctx, 14)
                    marginEnd = dpToPx(ctx, 12)
                }
                orientation = LinearLayout.VERTICAL
            }

            val line1 = createSkeletonBox(
                ctx,
                dpToPx(ctx, if (index % 2 == 0) 168 else 142),
                dpToPx(ctx, 13),
                dpToPx(ctx, 5).toFloat(),
                delay + 40L
            )
            val line2 = createSkeletonBox(
                ctx,
                dpToPx(ctx, if (index % 2 == 0) 104 else 124),
                dpToPx(ctx, 11),
                dpToPx(ctx, 5).toFloat(),
                delay + 80L
            ).apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = dpToPx(ctx, 8)
            }

            textCol.addView(line1)
            textCol.addView(line2)
            row.addView(textCol)

            val timePill = createSkeletonBox(
                ctx,
                dpToPx(ctx, 26),
                dpToPx(ctx, 11),
                dpToPx(ctx, 5).toFloat(),
                delay + 100L
            )
            row.addView(timePill)

            container.addView(row)

            if (index < rowCount - 1) {
                val divider = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dpToPx(ctx, 1)
                    ).apply {
                        topMargin = dpToPx(ctx, 16)
                        bottomMargin = dpToPx(ctx, 16)
                    }
                    setBackgroundColor(Color.parseColor("#0FFFFFFF"))
                }
                container.addView(divider)
            }
        }
    }

    private fun createSkeletonBox(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        radiusPx: Float,
        startDelayMs: Long
    ): View {
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(COLOR_BASE)
        }
        return View(context).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx)
            background = drawable
            startPulse(this, drawable, startDelayMs)
        }
    }

    private fun startPulse(target: View, drawable: GradientDrawable, startDelayMs: Long = 0L) {
        val anim = ValueAnimator.ofObject(ArgbEvaluator(), COLOR_BASE, COLOR_HIGHLIGHT).apply {
            duration = 750L
            startDelay = startDelayMs
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { animator ->
                drawable.setColor(animator.animatedValue as Int)
            }
        }
        activeAnimators[target] = anim
        anim.start()
    }

    private fun dpToPx(context: Context, dp: Int): Int =
        (dp * context.resources.displayMetrics.density).toInt()
}