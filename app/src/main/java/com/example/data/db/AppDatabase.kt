package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DosProfileEntity::class,
        DriveMappingEntity::class,
        RecentEntryEntity::class,
        MgcHistoryEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dosDao(): DosDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dos_profiles ADD COLUMN importedFromProfileId INTEGER")
                db.execSQL("ALTER TABLE dos_profiles ADD COLUMN importedSourceVersion TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE drive_mappings ADD COLUMN relinkRequired INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mgc_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `operation` TEXT NOT NULL,
                        `displayFilename` TEXT NOT NULL,
                        `profileName` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `success` INTEGER NOT NULL,
                        `detail` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "mxdosboxx.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
