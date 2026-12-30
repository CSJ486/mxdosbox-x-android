package com.example.ui.main

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.db.RecentEntryEntity
import com.example.databinding.ItemRecentEntryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecentAdapter(
    private val onClick: (RecentEntryEntity) -> Unit
) : ListAdapter<RecentEntryEntity, RecentAdapter.ViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(
            ItemRecentEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(getItem(position))

    inner class ViewHolder(private val b: ItemRecentEntryBinding) :
        RecyclerView.ViewHolder(b.root) {
        fun bind(item: RecentEntryEntity) {
            b.tvRecentTitle.text = item.title
            b.tvRecentSub.text = "${item.entryType.uppercase()} • ${item.subtitle}"
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)
            b.tvRecentTime.text = fmt.format(Date(item.timestamp))
            val iconRes = when (item.entryType) {
                "profile" -> R.drawable.ic_computer
                "drive" -> R.drawable.ic_storage
                "config" -> R.drawable.ic_tune
                else -> R.drawable.ic_history
            }
            b.ivRecentIcon.setImageResource(iconRes)
            b.root.setOnClickListener { onClick(item) }
        }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<RecentEntryEntity>() {
            override fun areItemsTheSame(a: RecentEntryEntity, b: RecentEntryEntity) = a.id == b.id
            override fun areContentsTheSame(a: RecentEntryEntity, b: RecentEntryEntity) = a == b
        }
    }
}
