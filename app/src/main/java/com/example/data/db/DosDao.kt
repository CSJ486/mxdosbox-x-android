package com.example.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DosDao {
    @Query("SELECT * FROM dos_profiles ORDER BY name COLLATE NOCASE ASC")
    fun observeAllProfiles(): Flow<List<DosProfileEntity>>

    @Query("SELECT * FROM dos_profiles WHERE isFavourite = 1 ORDER BY name COLLATE NOCASE ASC")
    fun observeFavouriteProfiles(): Flow<List<DosProfileEntity>>

    @Query("SELECT * FROM dos_profiles WHERE id = :id LIMIT 1")
    suspend fun getProfileById(id: Long): DosProfileEntity?

    @Query("SELECT * FROM dos_profiles WHERE id = :id LIMIT 1")
    fun observeProfileById(id: Long): Flow<DosProfileEntity?>

    @Query("SELECT COUNT(*) FROM dos_profiles")
    suspend fun countProfiles(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProfile(profile: DosProfileEntity): Long

    @Update
    suspend fun updateProfile(profile: DosProfileEntity)

    @Delete
    suspend fun deleteProfile(profile: DosProfileEntity)

    @Query("UPDATE dos_profiles SET isFavourite = :fav WHERE id = :id")
    suspend fun setFavourite(id: Long, fav: Boolean)

    @Query("UPDATE dos_profiles SET lastRunAt = :lastRunAt, lastSessionDurationMs = :durationMs WHERE id = :id")
    suspend fun updateRunStats(id: Long, lastRunAt: Long, durationMs: Long)

    // Drives
    @Query("SELECT * FROM drive_mappings WHERE profileId = :profileId ORDER BY driveLetter ASC")
    fun observeDrivesForProfile(profileId: Long): Flow<List<DriveMappingEntity>>

    @Query("SELECT * FROM drive_mappings WHERE profileId = :profileId ORDER BY driveLetter ASC")
    suspend fun getDrivesForProfile(profileId: Long): List<DriveMappingEntity>

    @Query("SELECT * FROM drive_mappings ORDER BY addedAt DESC")
    fun observeAllDrives(): Flow<List<DriveMappingEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDrive(drive: DriveMappingEntity): Long

    @Update
    suspend fun updateDrive(drive: DriveMappingEntity)

    @Delete
    suspend fun deleteDrive(drive: DriveMappingEntity)

    @Query("SELECT * FROM dos_profiles ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAllProfilesOnce(): List<DosProfileEntity>

    @Query("SELECT * FROM dos_profiles WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findProfileByNameIgnoreCase(name: String): DosProfileEntity?

    @Query("DELETE FROM drive_mappings WHERE profileId = :profileId")
    suspend fun deleteDrivesForProfile(profileId: Long)

    // Recent entries
    @Query("SELECT * FROM recent_entries ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<RecentEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecent(entry: RecentEntryEntity)

    @Query("DELETE FROM recent_entries WHERE entryType = :type AND targetId = :targetId")
    suspend fun deleteRecentByTarget(type: String, targetId: String)

    @Query("DELETE FROM recent_entries")
    suspend fun clearRecent()

    // MGC privacy-safe history
    @Query("SELECT * FROM mgc_history ORDER BY timestamp DESC LIMIT :limit")
    fun observeMgcHistory(limit: Int): Flow<List<MgcHistoryEntity>>

    @Query("SELECT * FROM mgc_history ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getMgcHistoryOnce(limit: Int): List<MgcHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMgcHistory(entry: MgcHistoryEntity): Long

    @Query("DELETE FROM mgc_history")
    suspend fun clearMgcHistory()
}
