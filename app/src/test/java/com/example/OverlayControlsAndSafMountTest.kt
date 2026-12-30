package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.config.DosBoxConfig
import com.example.data.db.AppDatabase
import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.DriveMediaType
import com.example.data.prefs.AppPreferences
import com.example.data.repository.DosRepository
import com.example.data.saf.SafStorageManager
import com.example.ui.drives.DriveManagerActivity
import com.example.ui.emulator.ButtonShape
import com.example.ui.emulator.EmulatorActivity
import com.example.ui.emulator.OverlayButtonConfig
import com.example.ui.emulator.OverlayJoystickConfig
import com.example.ui.emulator.OverlayLayoutConfig
import com.example.ui.emulator.OverlayPreset
import com.example.ui.emulator.VirtualJoystickOverlayView
import com.example.ui.emulator.VirtualKeyboardView
import com.example.ui.settings.SettingsActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OverlayControlsAndSafMountTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var storage: SafStorageManager
    private lateinit var repo: DosRepository
    private lateinit var safRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        storage = SafStorageManager(context)
        repo = DosRepository(db.dosDao(), storage)

        safRoot = File(context.cacheDir, "saf_tree_provider_root").apply {
            deleteRecursively()
            mkdirs()
        }
        SafTreeTestProvider.rootDir = safRoot
        val info = ProviderInfo().apply { authority = SafTreeTestProvider.AUTHORITY }
        Robolectric.buildContentProvider(SafTreeTestProvider::class.java).create(info)
    }

    @After
    fun tearDown() {
        db.close()
        safRoot.deleteRecursively()
        storage.safMountsDir.deleteRecursively()
    }

    @Test
    fun `overlay layout config serializes and parses presets and custom buttons`() {
        val defaultFromEmpty = OverlayLayoutConfig.fromJson("{}")
        assertEquals(OverlayPreset.ARCADE_PLATFORMER, defaultFromEmpty.preset)
        assertTrue(defaultFromEmpty.buttons.isNotEmpty())

        val custom = OverlayLayoutConfig(
            preset = OverlayPreset.CUSTOM,
            opacityPercent = 65,
            snapToGrid = false,
            joystick = OverlayJoystickConfig(
                enabled = true,
                xFraction = 0.20f,
                yFraction = 0.55f,
                radiusDp = 70f,
                deadZone = 0.18f,
                is8Way = false,
                upKeyCode = KeyEvent.KEYCODE_W,
                downKeyCode = KeyEvent.KEYCODE_S,
                leftKeyCode = KeyEvent.KEYCODE_A,
                rightKeyCode = KeyEvent.KEYCODE_D
            ),
            buttons = listOf(
                OverlayButtonConfig(
                    id = "fire",
                    label = "FIRE",
                    xFraction = 0.85f,
                    yFraction = 0.65f,
                    sizeDp = 64f,
                    shape = ButtonShape.PILL,
                    mouseButton = 1,
                    isToggle = true,
                    colorHex = "#38BDF8"
                )
            )
        )

        val decoded = OverlayLayoutConfig.fromJson(custom.toJson())
        assertEquals(OverlayPreset.CUSTOM, decoded.preset)
        assertEquals(65, decoded.opacityPercent)
        assertFalse(decoded.snapToGrid)
        assertFalse(decoded.joystick.is8Way)
        assertEquals(KeyEvent.KEYCODE_W, decoded.joystick.upKeyCode)
        assertEquals(1, decoded.buttons.size)
        assertEquals("FIRE", decoded.buttons[0].label)
        assertEquals(ButtonShape.PILL, decoded.buttons[0].shape)
        assertEquals(1, decoded.buttons[0].mouseButton)
        assertTrue(decoded.buttons[0].isToggle)
    }

    @Test
    fun `joystick direction solver handles deadzone 4way and 8way diagonals accurately`() {
        assertTrue(
            VirtualJoystickOverlayView.computeDirections(10f, 0f, 0.1f, 0.22f, is8Way = true).isEmpty()
        )
        assertEquals(
            setOf(VirtualJoystickOverlayView.Direction.UP, VirtualJoystickOverlayView.Direction.RIGHT),
            VirtualJoystickOverlayView.computeDirections(50f, -50f, 0.8f, 0.22f, is8Way = true)
        )
        assertEquals(
            setOf(VirtualJoystickOverlayView.Direction.RIGHT),
            VirtualJoystickOverlayView.computeDirections(50f, -20f, 0.8f, 0.22f, is8Way = false)
        )
    }

    @Test
    fun `virtual joystick overlay dispatches key mouse events edit drags and passes through background touches`() {
        val overlay = VirtualJoystickOverlayView(context).apply {
            hapticEnabled = true
            hapticStrength = "strong"
            layout(0, 0, 1000, 600)
        }

        val capturedKeys = mutableListOf<Triple<Int, Boolean, String>>()
        val capturedMouse = mutableListOf<Pair<Int, Boolean>>()
        var lastEditedLayout: OverlayLayoutConfig? = null
        var tappedButtonId: String? = null

        overlay.listener = object : VirtualJoystickOverlayView.Listener {
            override fun onOverlayKeyEvent(
                label: String,
                androidKeyCode: Int,
                unicodeChar: Int,
                isDown: Boolean,
                shift: Boolean,
                ctrl: Boolean,
                alt: Boolean
            ) {
                capturedKeys.add(Triple(androidKeyCode, isDown, label))
            }

            override fun onOverlayMouseButton(button: Int, isDown: Boolean) {
                capturedMouse.add(button to isDown)
            }

            override fun onLayoutChanged(layout: OverlayLayoutConfig) {
                lastEditedLayout = layout
            }

            override fun onEditElementTapped(isJoystick: Boolean, buttonId: String?) {
                tappedButtonId = buttonId
            }
        }

        // Background tap at center should NOT be consumed (returns false for SDL mouse surface)
        val now = SystemClock.uptimeMillis()
        val bgDown = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 500f, 150f, 0)
        assertFalse(overlay.onTouchEvent(bgDown))
        bgDown.recycle()

        // Touch joystick and push UP
        val joyX = 1000f * overlay.layoutConfig.joystick.xFraction
        val joyY = 600f * overlay.layoutConfig.joystick.yFraction
        val jDown = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, joyX, joyY, 0)
        assertTrue(overlay.onTouchEvent(jDown))
        val jMoveUp = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_MOVE, joyX, joyY - 80f, 0)
        assertTrue(overlay.onTouchEvent(jMoveUp))
        val jUp = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, joyX, joyY - 80f, 0)
        assertTrue(overlay.onTouchEvent(jUp))
        jDown.recycle(); jMoveUp.recycle(); jUp.recycle()

        assertTrue(capturedKeys.any { it.first == KeyEvent.KEYCODE_DPAD_UP && it.second })
        assertTrue(capturedKeys.any { it.first == KeyEvent.KEYCODE_DPAD_UP && !it.second })

        // Edit mode drag of first button updates coordinates and emits onLayoutChanged
        val firstBtn = overlay.layoutConfig.buttons.first()
        val bx = 1000f * firstBtn.xFraction
        val by = 600f * firstBtn.yFraction
        overlay.editMode = true
        val eDown = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_DOWN, bx, by, 0)
        val eMove = MotionEvent.obtain(now, now + 70, MotionEvent.ACTION_MOVE, 600f, 300f, 0)
        val eUp = MotionEvent.obtain(now, now + 90, MotionEvent.ACTION_UP, 600f, 300f, 0)
        assertTrue(overlay.onTouchEvent(eDown))
        assertTrue(overlay.onTouchEvent(eMove))
        assertTrue(overlay.onTouchEvent(eUp))
        eDown.recycle(); eMove.recycle(); eUp.recycle()

        assertNotNull(lastEditedLayout)
        val movedBtn = lastEditedLayout!!.buttons.first { it.id == firstBtn.id }
        assertEquals(0.60f, movedBtn.xFraction, 0.03f)
        assertEquals(0.50f, movedBtn.yFraction, 0.03f)

        // Tap without dragging selects element
        val tapX = 1000f * movedBtn.xFraction
        val tapY = 600f * movedBtn.yFraction
        val tDown = MotionEvent.obtain(now, now + 110, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
        val tUp = MotionEvent.obtain(now, now + 120, MotionEvent.ACTION_UP, tapX, tapY, 0)
        assertTrue(overlay.onTouchEvent(tDown))
        assertTrue(overlay.onTouchEvent(tUp))
        tDown.recycle(); tUp.recycle()
        assertEquals(firstBtn.id, tappedButtonId)
    }

    @Test
    fun `virtual keyboard exposes custom keys and haptic properties`() {
        val vkbd = VirtualKeyboardView(context)
        vkbd.hapticEnabled = true
        vkbd.hapticStrength = "medium"
        vkbd.customKeys = OverlayLayoutConfig.presetLayout(OverlayPreset.FPS_CLASSIC).buttons
        assertEquals(6, vkbd.customKeys.size)
        assertTrue(vkbd.childCount >= 4)
    }

    @Test
    fun `saf storage stages directory tree cleanly blocks path traversal and syncs changes back`() = runBlocking {
        // Build mock SAF directory tree: root/GAME.EXE and root/SAVE/SLOT1.SAV
        val subDir = File(safRoot, "SAVE").apply { mkdirs() }
        File(safRoot, "GAME.EXE").writeText("MZ_DOS_BINARY")
        File(subDir, "SLOT1.SAV").writeText("LEVEL=1")

        val treeUri = SafTreeTestProvider.treeUri()
        context.contentResolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )

        val mountDir = storage.safMountDirFor(profileId = 42L, driveLetter = "C")
        val stageRes = storage.stageSafTreeToDirectory(treeUri, mountDir, cleanFirst = true)
        assertTrue(stageRes.exceptionOrNull()?.message ?: "", stageRes.isSuccess)
        val summary = stageRes.getOrThrow()
        assertEquals(2, summary.fileCount)
        assertEquals(1, summary.dirCount)
        assertTrue(File(mountDir, "GAME.EXE").exists())
        assertEquals("LEVEL=1", File(mountDir, "SAVE/SLOT1.SAV").readText())

        // Config builder uses stagedPath for FOLDER mounts
        val driveEntity = DriveMappingEntity(
            profileId = 42L,
            driveLetter = "C",
            mediaType = DriveMediaType.FOLDER.name,
            sourceUri = treeUri.toString(),
            stagedPath = mountDir.absolutePath,
            displayName = summary.displayName,
            volumeLabel = "DOSGAME",
            isSafUri = true,
            isMounted = true
        )
        val autoexec = DosBoxConfig.buildAutoexecForDrives(listOf(driveEntity))
        assertTrue(autoexec.any { it.contains("mount C \"${mountDir.absolutePath}\" -label DOSGAME") })

        // Simulate DOS game saving a new file inside mountDir and syncing back to SAF
        File(mountDir, "SAVE/SLOT2.SAV").writeText("LEVEL=2")
        val syncRes = storage.syncDirectoryBackToSaf(mountDir, treeUri)
        assertTrue(syncRes.exceptionOrNull()?.message ?: "", syncRes.isSuccess)
        assertEquals("LEVEL=2", File(safRoot, "SAVE/SLOT2.SAV").readText())

        // Sanitized segments prevent directory escape
        val resolved = storage.resolveSafeRelativeChild(mountDir, listOf("..", "..", "etc", "passwd"))
        assertTrue(resolved.canonicalPath.startsWith(mountDir.canonicalPath))
    }

    @Test
    fun `emulator settings and drive manager activities wire new overlay and saf controls`() {
        val app = context as MXDosBoxApplication
        app.container.preferences.firstRunCompleted = true

        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertNotNull(settings.findViewById<View>(R.id.sw_set_gamepad_overlay))
        assertNotNull(settings.findViewById<View>(R.id.sw_set_haptic_enabled))
        assertNotNull(settings.findViewById<View>(R.id.sp_set_haptic_strength))
        assertNotNull(settings.findViewById<View>(R.id.btn_set_default_folder))

        val driveMgr = Robolectric.buildActivity(DriveManagerActivity::class.java).setup().get()
        assertNotNull(driveMgr.findViewById<View>(R.id.btn_pick_folder))

        val profileId = runBlocking {
            app.container.repository.createProfile(DosProfileEntity(name = "OverlayTest"))
        }
        val emuIntent = Intent(context, EmulatorActivity::class.java)
            .putExtra(EmulatorActivity.EXTRA_PROFILE_ID, profileId)
        val emu = Robolectric.buildActivity(EmulatorActivity::class.java, emuIntent).setup().get()
        assertNotNull(emu.findViewById<VirtualJoystickOverlayView>(R.id.virtual_joystick_overlay))
        assertNotNull(emu.findViewById<View>(R.id.btn_emu_gamepad))
        assertNotNull(emu.findViewById<View>(R.id.btn_emu_customize))
    }

    class SafTreeTestProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            val cursor = MatrixCursor(cols)
            val pathStr = uri.path.orEmpty()
            if (pathStr.endsWith("/children")) {
                val parentId = DocumentsContract.getDocumentId(uri)
                val dir = resolveDocFile(parentId)
                dir.listFiles()?.sortedBy { it.name }?.forEach { child ->
                    val childRel = if (parentId == ROOT_DOC_ID) child.name else "$parentId/${child.name}"
                    val mime = if (child.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                    cursor.addRow(arrayOf<Any>(childRel, child.name, mime, if (child.isDirectory) 0L else child.length()))
                }
            } else {
                val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrDefault(ROOT_DOC_ID)
                val f = resolveDocFile(docId)
                val mime = if (f.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                val name = if (docId == ROOT_DOC_ID) "DosGames" else f.name
                cursor.addRow(arrayOf<Any>(docId, name, mime, if (f.isDirectory) 0L else f.length()))
            }
            return cursor
        }

        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            if (method == "android:createDocument" && extras != null) {
                @Suppress("DEPRECATION")
                val parentUri = extras.getParcelable<Uri>("uri") ?: return null
                val mime = extras.getString(DocumentsContract.Document.COLUMN_MIME_TYPE) ?: "application/octet-stream"
                val displayName = extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME) ?: "file"
                val parentId = DocumentsContract.getDocumentId(parentUri)
                val parentFile = resolveDocFile(parentId)
                val target = File(parentFile, displayName)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.createNewFile()
                }
                val newId = if (parentId == ROOT_DOC_ID) displayName else "$parentId/$displayName"
                val createdUri = DocumentsContract.buildDocumentUriUsingTree(treeUri(), newId)
                return android.os.Bundle().apply {
                    putParcelable("uri", createdUri)
                }
            }
            return super.call(method, arg, extras)
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val docId = DocumentsContract.getDocumentId(uri)
            val file = resolveDocFile(docId)
            return if (mode.contains("w")) {
                file.parentFile?.mkdirs()
                ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY
                )
            } else {
                if (!file.exists()) throw FileNotFoundException("Missing $docId")
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }

        override fun getType(uri: Uri): String = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        private fun resolveDocFile(docId: String): File {
            return if (docId == ROOT_DOC_ID || docId.isBlank()) rootDir else File(rootDir, docId)
        }

        companion object {
            const val AUTHORITY = "com.example.test.saftree"
            const val ROOT_DOC_ID = "primary:DosGames"
            lateinit var rootDir: File

            fun treeUri(): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_DOC_ID)
        }
    }
}
