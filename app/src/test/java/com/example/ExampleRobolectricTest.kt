package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.saf.SafStorageManager
import com.example.nativebridge.EngineState
import com.example.nativebridge.NativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("MXDosBox-X", appName)
    }

    @Test
    fun `saf storage manager sanitizes unsafe filenames and writes atomically`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mgr = SafStorageManager(context)
        val sanitized = mgr.sanitizeFileName("../evil:name?.conf")
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains(":"))
        assertFalse(sanitized.contains("?"))

        val target = java.io.File(mgr.profilesDir, "test_atomic.conf")
        val res = mgr.writeTextAtomically(target, "[dosbox]\nmemsize=16\n")
        assertTrue(res.isSuccess)
        assertTrue(target.exists())
        target.delete()
    }

    @Test
    fun `native bridge honestly reports missing core without faking running state`() {
        val caps = NativeBridge.getCapabilities()
        assertFalse(caps.coreLoaded)
        assertEquals(EngineState.ERROR_NATIVE_MISSING, NativeBridge.engineState.value)
        assertEquals(3, caps.libraryStatuses.size)
    }
}
