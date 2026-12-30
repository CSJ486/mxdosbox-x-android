package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Privacy-safe log of MGC import, export, and validation operations.
 * Stores display filename and profile name only — never full host paths, content:// URIs, or file contents.
 */
@Entity(tableName = "mgc_history")
data class MgcHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val operation: String,
    val displayFilename: String,
    val profileName: String,
    val timestamp: Long = System.currentTimeMillis(),
    val success: Boolean,
    val detail: String = ""
)
