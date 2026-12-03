package com.subha.gittrack

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.snackbar.BaseTransientBottomBar
import com.google.android.material.snackbar.Snackbar

object GitTrackSnackbar {

    enum class Type(val accentHex: String) {
        SUCCESS("#39FF88"),
        INFO("#58A6FF"),
        ERROR("#F87171")
    }

    fun show(
        activity: Activity,
        message: String,
        type: Type = Type.INFO,
        actionLabel: String? = null,
        duration: Int = if (actionLabel != null) Snackbar.LENGTH_LONG else Snackbar.LENGTH_SHORT,
        onDismissedWithoutAction: (() -> Unit)? = null,
        onAction: (() -> Unit)? = null
    ) {
        val rootView = activity.findViewById<View>(android.R.id.content) ?: return
        val snackbar = Snackbar.make(rootView, "", duration)

        val dock = activity.findViewById<View>(R.id.bottomNavContainer)
        if (dock != null && dock.visibility == View.VISIBLE) {
            snackbar.anchorView = dock
        }

        val snackView = snackbar.view
        val existingSideMargin = (snackView.layoutParams as? ViewGroup.MarginLayoutParams)?.leftMargin ?: 0
        val targetSideInset = dpToPx(activity, 16)
        val extraSidePad = (targetSideInset - existingSideMargin).coerceAtLeast(0)
        val bottomPad = dpToPx(activity, 8)

        snackView.setBackgroundColor(Color.TRANSPARENT)
        snackView.setPadding(extraSidePad, 0, extraSidePad, bottomPad)
        snackView.elevation = 0f

        val container = snackView as? ViewGroup ?: return
        container.clipChildren = false
        container.clipToPadding = false
        container.removeAllViews()

        val customView = LayoutInflater.from(activity)
            .inflate(R.layout.layout_gittrack_snackbar, container, false)

        val accentColor = Color.parseColor(type.accentHex)
        customView.findViewById<View>(R.id.viewSnackDot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
        }

        customView.findViewById<TextView>(R.id.tvSnackMessage).text = message

        var actionClicked = false
        val btnAction = customView.findViewById<TextView>(R.id.btnSnackAction)
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            btnAction.visibility = View.VISIBLE
            btnAction.text = actionLabel.uppercase()
            btnAction.setTextColor(accentColor)
            btnAction.setOnClickListener {
                actionClicked = true
                snackbar.dismiss()
                onAction()
            }
        } else {
            btnAction.visibility = View.GONE
        }

        if (onDismissedWithoutAction != null) {
            snackbar.addCallback(object : BaseTransientBottomBar.BaseCallback<Snackbar>() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    if (!actionClicked) {
                        onDismissedWithoutAction()
                    }
                }
            })
        }

        container.addView(customView)
        snackbar.show()
    }

    private fun dpToPx(context: Context, dp: Int): Int =
        (dp * context.resources.displayMetrics.density).toInt()
}