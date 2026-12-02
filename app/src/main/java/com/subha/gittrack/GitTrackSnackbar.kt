package com.subha.gittrack

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
        duration: Int = Snackbar.LENGTH_SHORT,
        onAction: (() -> Unit)? = null
    ) {
        val rootView = activity.findViewById<View>(android.R.id.content) ?: return
        val snackbar = Snackbar.make(rootView, "", duration)

        // Anchor directly above the floating dark-glass dock whenever visible
        val dock = activity.findViewById<View>(R.id.bottomNavContainer)
        if (dock != null && dock.visibility == View.VISIBLE) {
            snackbar.anchorView = dock
        }

        val snackView = snackbar.view
        snackView.setBackgroundColor(Color.TRANSPARENT)
        snackView.setPadding(0, 0, 0, 0)
        snackView.elevation = 0f

        val container = snackView as? ViewGroup ?: return
        container.removeAllViews()

        val customView = LayoutInflater.from(activity)
            .inflate(R.layout.layout_gittrack_snackbar, container, false)

        val accentColor = Color.parseColor(type.accentHex)
        val dotView = customView.findViewById<View>(R.id.viewSnackDot)
        dotView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
        }

        customView.findViewById<TextView>(R.id.tvSnackMessage).text = message

        val btnAction = customView.findViewById<TextView>(R.id.btnSnackAction)
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            btnAction.visibility = View.VISIBLE
            btnAction.text = actionLabel.uppercase()
            btnAction.setTextColor(accentColor)
            btnAction.setOnClickListener {
                snackbar.dismiss()
                onAction()
            }
        } else {
            btnAction.visibility = View.GONE
        }

        container.addView(customView)
        snackbar.show()
    }
}