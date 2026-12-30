package com.example

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.db.DosDao
import com.example.data.db.DosProfileEntity
import com.example.ui.main.MainActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DosProfilePersistenceAndHomeTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: DosDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.dosDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `room entity and dao persist update favourite and delete dos profiles`() = runBlocking {
        val insertedId = dao.insertProfile(
            DosProfileEntity(
                name = "MS-DOS 6.22 Test",
                badgeLabel = "DOS",
                machine = "svga_s3",
                cpuType = "486",
                cpuCore = "normal",
                memoryMb = 16
            )
        )
        assertTrue(insertedId > 0)

        val loaded = dao.getProfileById(insertedId)
        assertNotNull(loaded)
        assertEquals("MS-DOS 6.22 Test", loaded!!.name)
        assertEquals(16, loaded.memoryMb)

        dao.setFavourite(insertedId, true)
        val favs = dao.observeFavouriteProfiles().first()
        assertEquals(1, favs.size)
        assertEquals(insertedId, favs.first().id)

        dao.updateRunStats(insertedId, lastRunAt = 1_700_000_000_000L, durationMs = 45_000L)
        val updated = dao.getProfileById(insertedId)!!
        assertEquals(1_700_000_000_000L, updated.lastRunAt)
        assertEquals(45_000L, updated.lastSessionDurationMs)

        dao.deleteProfile(updated)
        assertEquals(0, dao.countProfiles())
    }

    @Test
    fun `home screen renders toolbar profile list and new profile fab`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        (context as MXDosBoxApplication).container.preferences.firstRunCompleted = true

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val toolbar = activity.findViewById<MaterialToolbar>(R.id.toolbar)
        val recycler = activity.findViewById<RecyclerView>(R.id.rv_profiles)
        val fab = activity.findViewById<FloatingActionButton>(R.id.fab_new_profile)

        assertNotNull(toolbar)
        assertEquals(activity.getString(R.string.title_dos_manager), toolbar.title.toString())
        assertNotNull(recycler)
        assertNotNull(fab)
        assertEquals(View.VISIBLE, fab.visibility)
    }
}
