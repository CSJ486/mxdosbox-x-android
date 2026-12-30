package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "dos_profiles")
data class DosProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val badgeLabel: String = "DOS",
    val badgeColorHex: String = "#FFB300",
    val groupName: String = "General",
    val description: String = "",
    val isFavourite: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastRunAt: Long = 0L,
    val lastSessionDurationMs: Long = 0L,
    val machine: String = "svga_s3",
    val cpuType: String = "auto",
    val cpuCore: String = "auto",
    val cpuCycles: String = "auto",
    val memoryMb: Int = 16,
    val videoAdapter: String = "svga_s3",
    val soundDevice: String = "sb16",
    val midiDevice: String = "none",
    val keyboardLayout: String = "auto",
    val scaler: String = "normal2x",
    val secureMode: Boolean = true,
    val configFileName: String = "",
    val keyboardVisible: Boolean = true,
    val keyboardStyle: String = "full",
    val keyboardOpacity: Int = 90,
    val keyboardHeightPercent: Int = 36,
    val mouseMode: String = "absolute",
    val mouseSensitivity: Int = 100,
    val controllerMapJson: String = "{}",
    val importedFromProfileId: Long? = null,
    val importedSourceVersion: String = ""
)
