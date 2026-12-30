package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "recent_entries")
data class RecentEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val entryType: String, // "profile", "config", "file", "drive"
    val title: String,
    val subtitle: String,
    val targetId: String,
    val timestamp: Long = System.currentTimeMillis()
)
