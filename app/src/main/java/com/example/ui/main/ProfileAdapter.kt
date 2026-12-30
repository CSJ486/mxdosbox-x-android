package com.example.ui.main

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.db.DosProfileEntity
import com.example.databinding.ItemDosProfileBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProfileAdapter(
    private val onStart: (DosProfileEntity) -> Unit,
    private val onConfigure: (DosProfileEntity) -> Unit,
    private val onDrives: (DosProfileEntity) -> Unit,
    private val onToggleFavourite: (DosProfileEntity) -> Unit,
    private val onMenuAction: (DosProfileEntity, Int) -> Unit
) : ListAdapter<DosProfileEntity, ProfileAdapter.ViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemDosProfileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(private val b: ItemDosProfileBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(item: DosProfileEntity) {
            val ctx = b.root.context
            b.tvBadge.text = item.badgeLabel.ifBlank { "DOS" }.take(4).uppercase()
            val color = runCatching { Color.parseColor(item.badgeColorHex) }
                .getOrDefault(Color.parseColor("#FFB300"))
            b.tvBadge.setBackgroundColor(color)

            b.tvProfileName.text = item.name
            b.tvProfileMeta.text =
                "${item.machine} • ${item.cpuType}/${item.cpuCore} • ${item.memoryMb} MB • ${item.soundDevice}"

            val lastRunText = if (item.lastRunAt > 0L) {
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                "Last run: ${fmt.format(Date(item.lastRunAt))}"
            } else {
                ctx.getString(R.string.status_never_run)
            }
            val secTag = if (item.secureMode) "Secure" else "Standard"
            b.tvProfileSub.text = "${item.groupName} • $secTag • $lastRunText"

            b.btnFavourite.setImageResource(
                if (item.isFavourite) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            )
            b.btnFavourite.setOnClickListener { onToggleFavourite(item) }
            b.btnStart.setOnClickListener { onStart(item) }
            b.btnConfigure.setOnClickListener { onConfigure(item) }
            b.btnDrives.setOnClickListener { onDrives(item) }
            b.root.setOnClickListener { onStart(item) }

            b.btnMore.setOnClickListener { view ->
                PopupMenu(ctx, view).apply {
                    inflate(R.menu.profile_item_menu)
                    setOnMenuItemClickListener { menuItem ->
                        onMenuAction(item, menuItem.itemId)
                        true
                    }
                    show()
                }
            }
        }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<DosProfileEntity>() {
            override fun areItemsTheSame(a: DosProfileEntity, b: DosProfileEntity) = a.id == b.id
            override fun areContentsTheSame(a: DosProfileEntity, b: DosProfileEntity) = a == b
        }
    }
}
