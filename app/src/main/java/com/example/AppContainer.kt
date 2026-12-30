package com.example.data

import android.content.Context
import com.example.data.db.AppDatabase
import com.example.data.mgc.ProfileImportExportRepository
import com.example.data.prefs.AppPreferences
import com.example.data.repository.DosRepository
import com.example.data.saf.SafStorageManager

class AppContainer(context: Context) {
    val preferences = AppPreferences(context)
    val database = AppDatabase.getInstance(context)
    val storageManager = SafStorageManager(context)
    val repository = DosRepository(database.dosDao(), storageManager)
    val mgcRepository = ProfileImportExportRepository(
        context = context.applicationContext,
        database = database,
        repository = repository,
        storage = storageManager,
        prefs = preferences
    )
}
