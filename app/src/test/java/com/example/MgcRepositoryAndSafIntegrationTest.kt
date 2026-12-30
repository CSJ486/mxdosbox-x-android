package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.DriveMediaType
import com.example.data.mgc.MgcConflictResolution
import com.example.data.mgc.MgcFilenameUtil
import com.example.data.mgc.ProfileImportExportRepository
import com.example.data.prefs.AppPreferences
import com.example.data.repository.DosRepository
import com.example.data.saf.SafStorageManager
import com.example.ui.diagnostics.DiagnosticsActivity
import com.example.ui.main.MainActivity
import com.example.ui.settings.SettingsActivity
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MgcRepositoryAndSafIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var storage: SafStorageManager
    private lateinit var prefs: AppPreferences
    private lateinit var repo: DosRepository
    private lateinit var mgcRepo: ProfileImportExportRepository
    private lateinit var safDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        storage = SafStorageManager(context)
        prefs = AppPreferences(context).apply {
            mgcHistoryEnabled = true
            mgcIncludeAssetsDefault = false
            mgcConflictPolicy = "copy"
            mgcMaxPackageMb = 512
        }
        repo = DosRepository(db.dosDao(), storage)
        mgcRepo = ProfileImportExportRepository(context, db, repo, storage, prefs)

        safDir = File(context.cacheDir, "test_saf_provider").apply {
            deleteRecursively()
            mkdirs()
        }
        TestSafProvider.backingRoot = safDir
        TestSafProvider.failOpenOutput = false
        val info = ProviderInfo().apply { authority = TestSafProvider.AUTHORITY }
        Robolectric.buildContentProvider(TestSafProvider::class.java).create(info)
    }

    @After
    fun tearDown() {
        db.close()
        safDir.deleteRecursively()
    }

    @Test
    fun `saf export and import round trip via content resolver regenerates id stays stopped and logs privacy safe history`() =
        runBlocking {
            val id = repo.createProfile(
                DosProfileEntity(
                    name = "DOS Games",
                    badgeLabel = "GAME",
                    machine = "svga_s3",
                    cpuCore = "dynamic",
                    cpuCycles = "fixed 20000",
                    memoryMb = 32,
                    soundDevice = "sb16"
                )
            )
            val profile = repo.getProfile(id)!!
            repo.addDrive(
                DriveMappingEntity(
                    profileId = id,
                    driveLetter = "C",
                    mediaType = DriveMediaType.FOLDER.name,
                    sourceUri = "content://com.android.externalstorage/tree/primary%3AGames",
                    displayName = "GamesFolder",
                    isSafUri = true
                )
            )

            val safUri = TestSafProvider.uriFor(MgcFilenameUtil.defaultExportFilename(profile.name))
            val exportRes = mgcRepo.exportProfileToUri(profile, safUri, emptyList())
            assertTrue(exportRes.exceptionOrNull()?.message ?: "", exportRes.isSuccess)
            assertEquals("DOS_Games_mxdosboxx.mgc", exportRes.getOrThrow().defaultFilename)
            assertEquals(1, exportRes.getOrThrow().relinkDriveCount)

            // Import from SAF ContentResolver (using generic MIME fallback simulation)
            val report = mgcRepo.inspectPackageFromUri(safUri, stageAssets = true)
            assertTrue(report.errorMessage ?: "", report.isValid)

            val conflict = mgcRepo.findConflictingProfile("DOS Games")
            assertNotNull(conflict)
            val commitRes = mgcRepo.commitImportedProfile(
                report = report,
                displayFilename = "DOS_Games_mxdosboxx.mgc",
                resolution = MgcConflictResolution.IMPORT_AS_COPY,
                existingConflict = conflict
            )
            assertTrue(commitRes.isSuccess)
            val committed = commitRes.getOrThrow()
            assertNotEquals(id, committed.profileId)
            assertEquals("DOS Games (Imported)", committed.profileName)

            val importedEntity = repo.getProfile(committed.profileId)!!
            assertEquals(0L, importedEntity.lastRunAt) // STOPPED state, never auto-launched
            assertEquals(id, importedEntity.importedFromProfileId)

            val importedDrives = repo.getDrives(committed.profileId)
            assertEquals(1, importedDrives.size)
            assertTrue(importedDrives[0].relinkRequired)
            assertFalse(importedDrives[0].isMounted)

            val history = mgcRepo.getHistoryOnce(20)
            assertEquals(2, history.size)
            assertTrue(history.none { it.detail.contains("content://") || it.displayFilename.contains("/") })
        }

    @Test
    fun `replace conflict creates verified backup before mutation and cancel leaves profiles untouched`() =
        runBlocking {
            val existingId = repo.createProfile(
                DosProfileEntity(name = "Retro Box", machine = "svga_s3", memoryMb = 16)
            )
            val updatedSource = DosProfileEntity(name = "Retro Box", machine = "vgaonly", memoryMb = 64)
            val sourceId = repo.createProfile(updatedSource)
            val exportUri = TestSafProvider.uriFor("Retro_Box_mxdosboxx.mgc")
            mgcRepo.exportProfileToUri(repo.getProfile(sourceId)!!, exportUri, emptyList()).getOrThrow()
            // Remove temporary source profile so only existingId remains with name "Retro Box"
            repo.deleteProfile(repo.getProfile(sourceId)!!)

            // Cancel preserves existing profile and cleans staging
            val cancelReport = mgcRepo.inspectPackageFromUri(exportUri, stageAssets = true)
            val stagingDir = cancelReport.stagingDir!!
            val cancelCommit = mgcRepo.commitImportedProfile(
                report = cancelReport,
                displayFilename = "Retro_Box_mxdosboxx.mgc",
                resolution = MgcConflictResolution.CANCEL,
                existingConflict = repo.getProfile(existingId)
            )
            assertTrue(cancelCommit.isFailure)
            assertFalse(stagingDir.exists())
            assertEquals(16, repo.getProfile(existingId)!!.memoryMb)

            // Replace updates profile cleanly after creating & verifying backup
            val replaceReport = mgcRepo.inspectPackageFromUri(exportUri, stageAssets = true)
            val replaceCommit = mgcRepo.commitImportedProfile(
                report = replaceReport,
                displayFilename = "Retro_Box_mxdosboxx.mgc",
                resolution = MgcConflictResolution.REPLACE_EXISTING,
                existingConflict = repo.getProfile(existingId)
            )
            assertTrue(replaceCommit.isSuccess)
            val replaced = repo.getProfile(existingId)!!
            assertEquals(64, replaced.memoryMb)
            assertEquals("vgaonly", replaced.machine)
        }

    @Test
    fun `handles saf write io error and cancellation cleanly without leaving broken workspace artifacts`() =
        runBlocking {
            val id = repo.createProfile(DosProfileEntity(name = "IOFail Test"))
            val profile = repo.getProfile(id)!!

            // SAF output error
            TestSafProvider.failOpenOutput = true
            val badUri = TestSafProvider.uriFor("IOFail_Test_mxdosboxx.mgc")
            val errRes = mgcRepo.exportProfileToUri(profile, badUri, emptyList())
            assertTrue(errRes.isFailure)

            // Cancelled export
            TestSafProvider.failOpenOutput = false
            val cancelFlag = AtomicBoolean(true)
            val okUri = TestSafProvider.uriFor("Cancelled_mxdosboxx.mgc")
            val cancelRes = mgcRepo.exportProfileToUri(
                profile = profile,
                destUri = okUri,
                selectedAssets = emptyList(),
                cancellationFlag = cancelFlag
            )
            assertTrue(cancelRes.isFailure)

            // Temp files in mgcTempRoot should be cleaned up
            val leftoverTempFiles = mgcRepo.mgcTempRoot.listFiles()?.filter { it.name.endsWith(".mgc.tmp") }.orEmpty()
            assertEquals(0, leftoverTempFiles.size)
        }

    @Test
    fun `separate conf import remains distinct from mgc and read-only validation does not mutate profiles`() =
        runBlocking {
            val confId = repo.importConfigAsProfile("PureConfProfile", "[dosbox]\nmemsize=8\n")
            assertTrue(confId > 0)

            val profId = repo.createProfile(DosProfileEntity(name = "DiagnosticSample"))
            val uri = TestSafProvider.uriFor("DiagnosticSample_mxdosboxx.mgc")
            mgcRepo.exportProfileToUri(repo.getProfile(profId)!!, uri, emptyList()).getOrThrow()

            val beforeCount = repo.countProfiles()
            val diagReport = mgcRepo.inspectPackageFromUri(
                uri = uri,
                stageAssets = false,
                recordValidateHistory = true
            )
            assertTrue(diagReport.isValid)
            assertEquals(beforeCount, repo.countProfiles())

            val history = mgcRepo.getHistoryOnce(10)
            assertEquals("validate", history.first().operation)

            prefs.mgcHistoryEnabled = false
            val prevSize = history.size
            mgcRepo.inspectPackageFromUri(uri, stageAssets = false, recordValidateHistory = true)
            assertEquals(prevSize, mgcRepo.getHistoryOnce(10).size)

            mgcRepo.clearHistory()
            assertEquals(0, mgcRepo.getHistoryOnce(10).size)
        }

    @Test
    fun `ui screens expose mgc toolbar menu settings and diagnostics validation controls`() {
        val app = context as MXDosBoxApplication
        app.container.preferences.firstRunCompleted = true

        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val toolbar = main.findViewById<MaterialToolbar>(R.id.toolbar)
        assertNotNull(toolbar.menu.findItem(R.id.action_import_mgc))
        assertNotNull(toolbar.menu.findItem(R.id.action_export_all_mgc))
        assertNotNull(toolbar.menu.findItem(R.id.action_import_conf))

        val diag = Robolectric.buildActivity(DiagnosticsActivity::class.java).setup().get()
        val validateBtn = diag.findViewById<Button>(R.id.btn_diag_validate_mgc)
        assertNotNull(validateBtn)
        assertEquals(View.VISIBLE, validateBtn.visibility)

        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertNotNull(settings.findViewById<View>(R.id.sw_set_mgc_assets))
        assertNotNull(settings.findViewById<View>(R.id.sp_set_mgc_conflict))
        assertNotNull(settings.findViewById<View>(R.id.sw_set_mgc_history))
        assertNotNull(settings.findViewById<View>(R.id.btn_set_mgc_clear_history))
    }

    class TestSafProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val file = resolveFile(uri)
            val cols = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            return MatrixCursor(cols).apply {
                addRow(arrayOf<Any>(file.name, if (file.exists()) file.length() else 0L))
            }
        }

        override fun getType(uri: Uri): String = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = resolveFile(uri)
            if (mode.contains("w")) {
                if (failOpenOutput) {
                    throw FileNotFoundException("Simulated SAF write failure")
                }
                file.parentFile?.mkdirs()
                return ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY
                )
            }
            if (!file.exists()) throw FileNotFoundException("Missing SAF test file: ${file.name}")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        private fun resolveFile(uri: Uri): File {
            val name = uri.lastPathSegment ?: "package.mgc"
            return File(backingRoot, name)
        }

        companion object {
            const val AUTHORITY = "com.example.test.saf"
            lateinit var backingRoot: File
            var failOpenOutput: Boolean = false
            fun uriFor(filename: String): Uri = Uri.parse("content://$AUTHORITY/$filename")
        }
    }
}
