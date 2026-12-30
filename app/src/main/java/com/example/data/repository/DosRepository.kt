package com.example.data.repository

import com.example.data.config.DosBoxConfig
import com.example.data.db.DosDao
import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.RecentEntryEntity
import com.example.data.saf.SafStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

class DosRepository(
    private val dao: DosDao,
    val storage: SafStorageManager
) {
    val allProfiles: Flow<List<DosProfileEntity>> = dao.observeAllProfiles()
    val favouriteProfiles: Flow<List<DosProfileEntity>> = dao.observeFavouriteProfiles()
    val allDrives: Flow<List<DriveMappingEntity>> = dao.observeAllDrives()

    fun observeRecent(limit: Int): Flow<List<RecentEntryEntity>> = dao.observeRecent(limit)

    fun observeProfile(id: Long): Flow<DosProfileEntity?> = dao.observeProfileById(id)

    fun observeDrives(profileId: Long): Flow<List<DriveMappingEntity>> =
        dao.observeDrivesForProfile(profileId)

    suspend fun getProfile(id: Long): DosProfileEntity? = withContext(Dispatchers.IO) {
        dao.getProfileById(id)
    }

    suspend fun getDrives(profileId: Long): List<DriveMappingEntity> = withContext(Dispatchers.IO) {
        dao.getDrivesForProfile(profileId)
    }

    suspend fun countProfiles(): Int = withContext(Dispatchers.IO) { dao.countProfiles() }

    suspend fun createProfile(profile: DosProfileEntity): Long = withContext(Dispatchers.IO) {
        val insertedId = dao.insertProfile(profile)
        val fileName = "profile_${insertedId}.conf"
        val updated = profile.copy(id = insertedId, configFileName = fileName)
        dao.updateProfile(updated)
        val cfg = DosBoxConfig.createDefault(updated)
        storage.writeTextAtomically(configFileFor(fileName), cfg.serialize())
        recordRecent("profile", updated.name, "${updated.machine} • ${updated.memoryMb} MB", insertedId.toString())
        insertedId
    }

    suspend fun updateProfile(profile: DosProfileEntity) = withContext(Dispatchers.IO) {
        dao.updateProfile(profile)
        val file = configFileFor(profile.configFileName.ifBlank { "profile_${profile.id}.conf" })
        val cfg = loadConfig(profile)
        cfg.applyProfileMetadata(profile)
        storage.writeTextAtomically(file, cfg.serialize())
    }

    suspend fun duplicateProfile(source: DosProfileEntity, newName: String): Long =
        withContext(Dispatchers.IO) {
            val copyEntity = source.copy(
                id = 0,
                name = newName,
                createdAt = System.currentTimeMillis(),
                lastRunAt = 0L,
                lastSessionDurationMs = 0L,
                configFileName = ""
            )
            val newId = dao.insertProfile(copyEntity)
            val newFileName = "profile_${newId}.conf"
            dao.updateProfile(copyEntity.copy(id = newId, configFileName = newFileName))
            val srcConf = loadRawConfig(source)
            storage.writeTextAtomically(configFileFor(newFileName), srcConf)
            recordRecent("profile", newName, "Duplicated from ${source.name}", newId.toString())
            newId
        }

    suspend fun renameProfile(profile: DosProfileEntity, newName: String) =
        withContext(Dispatchers.IO) {
            dao.updateProfile(profile.copy(name = newName.trim()))
        }

    suspend fun deleteProfile(profile: DosProfileEntity) = withContext(Dispatchers.IO) {
        dao.deleteProfile(profile)
        if (profile.configFileName.isNotBlank()) {
            configFileFor(profile.configFileName).delete()
            backupFileFor(profile.configFileName).delete()
        }
        dao.deleteRecentByTarget("profile", profile.id.toString())
    }

    suspend fun setFavourite(id: Long, fav: Boolean) = withContext(Dispatchers.IO) {
        dao.setFavourite(id, fav)
    }

    suspend fun recordRun(id: Long, durationMs: Long) = withContext(Dispatchers.IO) {
        val profile = dao.getProfileById(id) ?: return@withContext
        dao.updateRunStats(id, System.currentTimeMillis(), durationMs)
        recordRecent("profile", profile.name, "${profile.machine} • ${profile.cpuCycles}", id.toString())
    }

    suspend fun addDrive(drive: DriveMappingEntity): Long = withContext(Dispatchers.IO) {
        val id = dao.insertDrive(drive)
        syncDrivesToAutoexec(drive.profileId)
        recordRecent("drive", "${drive.driveLetter.uppercase()}: ${drive.displayName}", drive.mediaType, id.toString())
        id
    }

    suspend fun updateDrive(drive: DriveMappingEntity) = withContext(Dispatchers.IO) {
        dao.updateDrive(drive)
        syncDrivesToAutoexec(drive.profileId)
    }

    suspend fun deleteDrive(drive: DriveMappingEntity) = withContext(Dispatchers.IO) {
        dao.deleteDrive(drive)
        syncDrivesToAutoexec(drive.profileId)
    }

    private suspend fun syncDrivesToAutoexec(profileId: Long) {
        val profile = dao.getProfileById(profileId) ?: return
        val drives = dao.getDrivesForProfile(profileId)
        val cfg = loadConfig(profile)
        // Preserve custom non-mount user lines in autoexec while updating managed mount lines
        val customLines = cfg.autoexecLines.filterNot {
            val t = it.trim().lowercase()
            t.startsWith("mount ") || t.startsWith("imgmount ") || t.matches(Regex("^[a-z]:$"))
        }.filterNot { it.trim().startsWith("# Lines in this section") }
        val newAuto = DosBoxConfig.buildAutoexecForDrives(drives).toMutableList()
        newAuto.addAll(customLines)
        cfg.autoexecLines = newAuto
        saveConfig(profile, cfg)
    }

    fun configFileFor(fileName: String): File {
        val safe = storage.sanitizeFileName(fileName)
        return File(storage.profilesDir, safe)
    }

    fun backupFileFor(fileName: String): File {
        val safe = storage.sanitizeFileName(fileName)
        return File(storage.backupsDir, "$safe.bak")
    }

    suspend fun loadRawConfig(profile: DosProfileEntity): String = withContext(Dispatchers.IO) {
        val fileName = profile.configFileName.ifBlank { "profile_${profile.id}.conf" }
        val file = configFileFor(fileName)
        if (file.exists()) {
            file.readText(Charsets.UTF_8)
        } else {
            val drives = dao.getDrivesForProfile(profile.id)
            val generated = DosBoxConfig.createDefault(profile, drives).serialize()
            storage.writeTextAtomically(file, generated)
            generated
        }
    }

    suspend fun loadConfig(profile: DosProfileEntity): DosBoxConfig = withContext(Dispatchers.IO) {
        DosBoxConfig.parse(loadRawConfig(profile))
    }

    suspend fun saveConfig(profile: DosProfileEntity, config: DosBoxConfig): Result<Unit> =
        withContext(Dispatchers.IO) {
            val fileName = profile.configFileName.ifBlank { "profile_${profile.id}.conf" }
            val result = storage.writeTextAtomically(configFileFor(fileName), config.serialize())
            if (result.isSuccess) {
                val updated = profile.copy(
                    machine = config.get("dosbox", "machine", profile.machine),
                    memoryMb = config.get("dosbox", "memsize", profile.memoryMb.toString()).toIntOrNull() ?: profile.memoryMb,
                    secureMode = config.get("dosbox", "securemode", profile.secureMode.toString()).toBoolean(),
                    cpuCore = config.get("cpu", "core", profile.cpuCore),
                    cpuType = config.get("cpu", "cputype", profile.cpuType),
                    cpuCycles = config.get("cpu", "cycles", profile.cpuCycles),
                    scaler = config.get("render", "scaler", profile.scaler),
                    soundDevice = config.get("sblaster", "sbtype", profile.soundDevice),
                    midiDevice = config.get("midi", "mididevice", profile.midiDevice),
                    keyboardLayout = config.get("dos", "keyboardlayout", profile.keyboardLayout),
                    videoAdapter = config.get("dosbox", "machine", profile.videoAdapter),
                    configFileName = fileName
                )
                dao.updateProfile(updated)
            }
            result
        }

    suspend fun saveRawConfig(profile: DosProfileEntity, rawText: String): Result<DosBoxConfig> =
        withContext(Dispatchers.IO) {
            val parsed = DosBoxConfig.parse(rawText)
            val fileName = profile.configFileName.ifBlank { "profile_${profile.id}.conf" }
            val writeRes = storage.writeTextAtomically(configFileFor(fileName), rawText)
            if (writeRes.isFailure) return@withContext Result.failure(writeRes.exceptionOrNull()!!)
            val updated = profile.copy(
                machine = parsed.get("dosbox", "machine", profile.machine),
                memoryMb = parsed.get("dosbox", "memsize", profile.memoryMb.toString()).toIntOrNull() ?: profile.memoryMb,
                secureMode = parsed.get("dosbox", "securemode", profile.secureMode.toString()).toBoolean(),
                cpuCore = parsed.get("cpu", "core", profile.cpuCore),
                cpuType = parsed.get("cpu", "cputype", profile.cpuType),
                cpuCycles = parsed.get("cpu", "cycles", profile.cpuCycles),
                scaler = parsed.get("render", "scaler", profile.scaler),
                soundDevice = parsed.get("sblaster", "sbtype", profile.soundDevice),
                midiDevice = parsed.get("midi", "mididevice", profile.midiDevice),
                keyboardLayout = parsed.get("dos", "keyboardlayout", profile.keyboardLayout),
                configFileName = fileName
            )
            dao.updateProfile(updated)
            Result.success(parsed)
        }

    suspend fun backupConfig(profile: DosProfileEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val raw = loadRawConfig(profile)
        val fileName = profile.configFileName.ifBlank { "profile_${profile.id}.conf" }
        storage.writeTextAtomically(backupFileFor(fileName), raw)
    }

    suspend fun restoreBackup(profile: DosProfileEntity): Result<Boolean> = withContext(Dispatchers.IO) {
        val fileName = profile.configFileName.ifBlank { "profile_${profile.id}.conf" }
        val bak = backupFileFor(fileName)
        if (!bak.exists()) return@withContext Result.success(false)
        val text = bak.readText(Charsets.UTF_8)
        saveRawConfig(profile, text).map { true }
    }

    suspend fun importConfigAsProfile(name: String, rawText: String): Long =
        withContext(Dispatchers.IO) {
            val parsed = DosBoxConfig.parse(rawText)
            val entity = DosProfileEntity(
                name = name.trim().ifBlank { "Imported Profile" },
                badgeLabel = "IMP",
                badgeColorHex = "#38BDF8",
                groupName = "General",
                machine = parsed.get("dosbox", "machine", "svga_s3"),
                memoryMb = parsed.get("dosbox", "memsize", "16").toIntOrNull() ?: 16,
                secureMode = parsed.get("dosbox", "securemode", "true").toBoolean(),
                cpuCore = parsed.get("cpu", "core", "auto"),
                cpuType = parsed.get("cpu", "cputype", "auto"),
                cpuCycles = parsed.get("cpu", "cycles", "auto"),
                scaler = parsed.get("render", "scaler", "normal2x"),
                soundDevice = parsed.get("sblaster", "sbtype", "sb16"),
                midiDevice = parsed.get("midi", "mididevice", "none"),
                keyboardLayout = parsed.get("dos", "keyboardlayout", "auto")
            )
            val id = dao.insertProfile(entity)
            val fileName = "profile_${id}.conf"
            dao.updateProfile(entity.copy(id = id, configFileName = fileName))
            storage.writeTextAtomically(configFileFor(fileName), rawText)
            recordRecent("config", entity.name, "Imported dosbox-x.conf", id.toString())
            id
        }

    suspend fun recordRecent(type: String, title: String, subtitle: String, targetId: String) =
        withContext(Dispatchers.IO) {
            dao.deleteRecentByTarget(type, targetId)
            dao.insertRecent(
                RecentEntryEntity(
                    entryType = type,
                    title = title,
                    subtitle = subtitle,
                    targetId = targetId,
                    timestamp = System.currentTimeMillis()
                )
            )
        }

    suspend fun clearRecent() = withContext(Dispatchers.IO) { dao.clearRecent() }
}
