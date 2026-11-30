package com.subha.gittrack

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

object NotificationsBottomSheet {

    fun show(
        context: Context,
        events: List<FriendFeedEvent>,
        noFriendsTracked: Boolean,
        onOpenSettings: () -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val sheetView = LayoutInflater.from(context)
            .inflate(R.layout.bottom_sheet_notifications, null)

        val tvSubtitle = sheetView.findViewById<TextView>(R.id.tvSheetSubtitle)
        val rvEvents = sheetView.findViewById<RecyclerView>(R.id.rvNotificationEvents)
        val tvEmpty = sheetView.findViewById<TextView>(R.id.tvSheetEmpty)
        val btnPrefs = sheetView.findViewById<View>(R.id.btnSheetAlertSettings)

        btnPrefs.setOnClickListener {
            dialog.dismiss()
            onOpenSettings()
        }

        if (events.isEmpty()) {
            rvEvents.visibility = View.GONE
            tvEmpty.visibility = View.VISIBLE
            tvSubtitle.text = "Friends circle feed"
            tvEmpty.text = if (noFriendsTracked) {
                "No developers tracked yet. Add GitHub handles in Manage to receive alerts."
            } else {
                "No recent public commits or PRs from your tracked friends."
            }
        } else {
            rvEvents.visibility = View.VISIBLE
            tvEmpty.visibility = View.GONE
            tvSubtitle.text = "${events.size} recent events • tap to open on GitHub"

            rvEvents.layoutManager = LinearLayoutManager(context)
            rvEvents.adapter = EventSheetAdapter(events) { event ->
                dialog.dismiss()
                GitHubUrlOpener.openUrl(context, event.targetUrl)
            }
        }

        dialog.setContentView(sheetView)
        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(
                com.google.android.material.R.id.design_bottom_sheet
            )
            bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
            bottomSheet?.let {
                BottomSheetBehavior.from(it).state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
        dialog.show()
    }

    private class EventSheetAdapter(
        private val items: List<FriendFeedEvent>,
        private val onClick: (FriendFeedEvent) -> Unit
    ) : RecyclerView.Adapter<EventSheetAdapter.EventViewHolder>() {

        class EventViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val root: View = view.findViewById(R.id.cardNotificationItem)
            val ivAvatar: ImageView = view.findViewById(R.id.ivNotifAvatar)
            val tvAction: TextView = view.findViewById(R.id.tvNotifAction)
            val tvRepo: TextView = view.findViewById(R.id.tvNotifRepo)
            val tvTime: TextView = view.findViewById(R.id.tvNotifTime)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EventViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notification_event, parent, false)
            return EventViewHolder(view)
        }

        override fun onBindViewHolder(holder: EventViewHolder, position: Int) {
            val event = items[position]
            holder.ivAvatar.load(event.avatarUrl) {
                crossfade(true)
                placeholder(R.drawable.avatar_2)
                error(R.drawable.avatar_2)
            }
            holder.tvAction.text = event.actionText
            holder.tvRepo.text = event.repoName
            holder.tvRepo.setTextColor(Color.parseColor(event.repoColorHex))
            holder.tvTime.text = event.timeAgo
            holder.root.setOnClickListener { onClick(event) }
        }

        override fun getItemCount(): Int = items.size
    }
}