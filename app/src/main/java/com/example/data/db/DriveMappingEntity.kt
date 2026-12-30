package com.example.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class DriveMediaType(val label: String, val mountCommand: String) {
    FOLDER("Folder (Directory)", "mount"),
    FLOPPY_IMG("Floppy Image (.img/.ima)", "imgmount -t floppy"),
    HDD_IMG("HDD Image (.img/.vhd)", "imgmount -t hdd"),
    CD_ISO("CD-ROM ISO (.iso)", "imgmount -t iso"),
    CD_CUE("CD-ROM CUE (.cue)", "imgmount -t iso")
}

@Entity(
    tableName = "drive_mappings",
    foreignKeys = [
        ForeignKey(
            entity = DosProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("profileId")]
)
data class DriveMappingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val driveLetter: String,
    val mediaType: String = DriveMediaType.FOLDER.name,
    val sourceUri: String,
    val stagedPath: String = "",
    val displayName: String = "",
    val volumeLabel: String = "",
    val readOnly: Boolean = false,
    val isMounted: Boolean = true,
    val isSafUri: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val relinkRequired: Boolean = false,
    val addedAt: Long = System.currentTimeMillis()
)
