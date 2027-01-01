package com.example

import android.content.Context
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.AppPreferences
import com.example.ui.emulator.VirtualMouseButton
import com.example.ui.emulator.VirtualMouseMode
import com.example.ui.emulator.VirtualMouseOverlayView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VirtualMouseTest {

    @Test
    fun `mouse modes and buttons parse and map correctly`() {
        assertEquals(VirtualMouseMode.ABSOLUTE, VirtualMouseMode.fromPref("absolute"))
        assertEquals(VirtualMouseMode.RELATIVE, VirtualMouseMode.fromPref("relative"))
        assertEquals(VirtualMouseMode.HYBRID, VirtualMouseMode.fromPref("hybrid"))
        assertEquals(VirtualMouseMode.RELATIVE, VirtualMouseMode.ABSOLUTE.next())
        assertEquals(VirtualMouseMode.HYBRID, VirtualMouseMode.RELATIVE.next())
        assertEquals(VirtualMouseMode.ABSOLUTE, VirtualMouseMode.HYBRID.next())

        assertEquals(VirtualMouseButton.LEFT, VirtualMouseButton.fromPref("left"))
        assertEquals(VirtualMouseButton.MIDDLE, VirtualMouseButton.fromPref("middle"))
        assertEquals(VirtualMouseButton.RIGHT, VirtualMouseButton.fromPref("right"))
        assertEquals(MotionEvent.BUTTON_TERTIARY, VirtualMouseButton.MIDDLE.androidMask)
        assertEquals(3, VirtualMouseButton.MIDDLE.bridgeButtonId)
    }

    @Test
    fun `preferences persist and clamp independent X and Y mouse sensitivities and default button`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        prefs.mouseMode = "hybrid"
        prefs.defaultMouseButton = "middle"
        prefs.mouseSensitivityX = 240
        prefs.mouseSensitivityY = 60

        assertEquals("hybrid", prefs.mouseMode)
        assertEquals("middle", prefs.defaultMouseButton)
        assertEquals(240, prefs.mouseSensitivityX)
        assertEquals(60, prefs.mouseSensitivityY)

        prefs.mouseSensitivityX = 999
        prefs.mouseSensitivityY = 5
        assertEquals(300, prefs.mouseSensitivityX)
        assertEquals(20, prefs.mouseSensitivityY)
    }

    @Test
    fun `virtual mouse overlay supports hybrid one-finger tap vs relative scaled drag and current button`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = VirtualMouseOverlayView(context).apply {
            layout(0, 0, 1000, 500)
            mouseMode = VirtualMouseMode.HYBRID
            currentButton = VirtualMouseButton.MIDDLE
            sensitivityXPercent = 200
            sensitivityYPercent = 50
            hapticEnabled = false
        }

        val motions = mutableListOf<Triple<Boolean, Float, Float>>()
        val clicks = mutableListOf<Pair<VirtualMouseButton, Boolean>>()
        view.listener = object : VirtualMouseOverlayView.Listener {
            override fun onVirtualMouseMotion(
                activeButtonMask: Int,
                action: Int,
                xOrDx: Float,
                yOrDy: Float,
                relative: Boolean
            ) {
                motions.add(Triple(relative, xOrDx, yOrDy))
            }

            override fun onVirtualMouseButton(
                button: VirtualMouseButton,
                isDown: Boolean,
                activeButtonMask: Int,
                cursorX: Float,
                cursorY: Float
            ) {
                clicks.add(button to isDown)
            }
        }

        // Quick 1-finger tap should send absolute target + MIDDLE click
        val tapDown = MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, 250f, 120f, 0)
        val tapUp = MotionEvent.obtain(10L, 40L, MotionEvent.ACTION_UP, 250f, 120f, 0)
        assertTrue(view.onTouchEvent(tapDown))
        assertTrue(view.onTouchEvent(tapUp))
        tapDown.recycle()
        tapUp.recycle()

        assertEquals(
            listOf(VirtualMouseButton.MIDDLE to true, VirtualMouseButton.MIDDLE to false),
            clicks
        )
        assertTrue(motions.any { !it.first && it.second == 250f && it.third == 120f })

        // Dragging past touch slop in Hybrid mode emits scaled relative deltas (X=200%, Y=50%)
        motions.clear()
        clicks.clear()
        val dragDown = MotionEvent.obtain(500L, 500L, MotionEvent.ACTION_DOWN, 300f, 200f, 0)
        val dragMove = MotionEvent.obtain(500L, 520L, MotionEvent.ACTION_MOVE, 350f, 240f, 0)
        val dragUp = MotionEvent.obtain(500L, 540L, MotionEvent.ACTION_UP, 350f, 240f, 0)
        assertTrue(view.onTouchEvent(dragDown))
        assertTrue(view.onTouchEvent(dragMove))
        assertTrue(view.onTouchEvent(dragUp))
        dragDown.recycle()
        dragMove.recycle()
        dragUp.recycle()

        assertTrue(clicks.isEmpty())
        val relMove = motions.firstOrNull { it.first }
        assertTrue(relMove != null)
        assertEquals(100f, relMove!!.second, 0.01f)
        assertEquals(20f, relMove.third, 0.01f)
    }
}
