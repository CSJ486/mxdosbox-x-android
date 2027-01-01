package com.example.ui.emulator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

enum class VirtualMouseMode(val prefValue: String, val shortLabel: String, val displayName: String) {
    ABSOLUTE("absolute", "ABS", "Absolute (1-Finger)"),
    RELATIVE("relative", "REL", "Relative (1-Finger)"),
    HYBRID("hybrid", "HYB", "Hybrid Mouse");

    fun next(): VirtualMouseMode = when (this) {
        ABSOLUTE -> RELATIVE
        RELATIVE -> HYBRID
        HYBRID -> ABSOLUTE
    }

    companion object {
        fun fromPref(value: String?): VirtualMouseMode = when (value?.lowercase()) {
            "relative" -> RELATIVE
            "hybrid" -> HYBRID
            else -> ABSOLUTE
        }
    }
}

enum class VirtualMouseButton(
    val prefValue: String,
    val shortLabel: String,
    val displayName: String,
    val androidMask: Int,
    val bridgeButtonId: Int
) {
    LEFT("left", "L", "Left", MotionEvent.BUTTON_PRIMARY, 1),
    MIDDLE("middle", "M", "Middle", MotionEvent.BUTTON_TERTIARY, 3),
    RIGHT("right", "R", "Right", MotionEvent.BUTTON_SECONDARY, 2);

    companion object {
        fun fromPref(value: String?): VirtualMouseButton = when (value?.lowercase()) {
            "middle" -> MIDDLE
            "right" -> RIGHT
            else -> LEFT
        }
    }
}

/**
 * One-finger Virtual Mouse overlay supporting:
 * - Absolute (1:1 touch positioning + sensitivity X/Y)
 * - Relative (trackpad delta motion scaled by sensitivity X/Y with sub-pixel accumulation)
 * - Hybrid Mouse (quick tap clicks at tapped coordinate; 1-finger drag moves cursor relatively)
 * - Default button on start & live currently-set button (Left, Middle, Right)
 * - Double-tap & hold to drag-and-drop; optional two-finger tap right-click
 */
class VirtualMouseOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onVirtualMouseMotion(
            activeButtonMask: Int,
            action: Int,
            xOrDx: Float,
            yOrDy: Float,
            relative: Boolean
        )

        fun onVirtualMouseButton(
            button: VirtualMouseButton,
            isDown: Boolean,
            activeButtonMask: Int,
            cursorX: Float,
            cursorY: Float
        )
    }

    var listener: Listener? = null
    var mouseMode: VirtualMouseMode = VirtualMouseMode.ABSOLUTE
        set(value) {
            field = value
            invalidate()
        }
    var currentButton: VirtualMouseButton = VirtualMouseButton.LEFT
        set(value) {
            field = value
            invalidate()
        }
    var sensitivityXPercent: Int = 100
        set(value) {
            field = value.coerceIn(20, 300)
        }
    var sensitivityYPercent: Int = 100
        set(value) {
            field = value.coerceIn(20, 300)
        }
    var showCursorIndicator: Boolean = true
        set(value) {
            field = value
            invalidate()
        }
    var doubleTapDragEnabled: Boolean = true
    var twoFingerRightClickEnabled: Boolean = true
    var hapticEnabled: Boolean = true
    var hapticStrength: String = "medium"

    private var cursorX: Float = -1f
    private var cursorY: Float = -1f
    private var activeButtonMask: Int = 0
    private var lockedHoldButton: VirtualMouseButton? = null

    // One-finger gesture tracking
    private var primaryPointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var movedPastSlop = false
    private var twoFingerHandled = false
    private var dragHoldActive = false
    private var lastTapUpTimeMs = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f
    private var accumDx = 0f
    private var accumDy = 0f

    private var clickFlashAlpha = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clearFlashRunnable = Runnable {
        clickFlashAlpha = 0
        invalidate()
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val doubleTapSlopPx = dp(36f)

    private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(225, 255, 179, 0)
    }
    private val cursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.BLACK
    }
    private val clickFlashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.parseColor("#38BDF8")
    }
    private val cursorPath = Path()

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    fun setHoldButtonLocked(button: VirtualMouseButton, locked: Boolean) {
        ensureCursorInitialized()
        if (locked) {
            if (lockedHoldButton != null && lockedHoldButton != button) {
                releaseLockedHoldButton()
            }
            lockedHoldButton = button
            activeButtonMask = activeButtonMask or button.androidMask
            listener?.onVirtualMouseButton(button, true, activeButtonMask, cursorX, cursorY)
        } else {
            if (lockedHoldButton == button) {
                lockedHoldButton = null
            }
            activeButtonMask = activeButtonMask and button.androidMask.inv()
            listener?.onVirtualMouseButton(button, false, activeButtonMask, cursorX, cursorY)
        }
        invalidate()
    }

    fun releaseLockedHoldButton() {
        val held = lockedHoldButton ?: return
        lockedHoldButton = null
        activeButtonMask = activeButtonMask and held.androidMask.inv()
        listener?.onVirtualMouseButton(held, false, activeButtonMask, cursorX, cursorY)
        invalidate()
    }

    fun triggerClick(button: VirtualMouseButton) {
        ensureCursorInitialized()
        val downMask = activeButtonMask or button.androidMask
        listener?.onVirtualMouseButton(button, true, downMask, cursorX, cursorY)
        listener?.onVirtualMouseButton(button, false, activeButtonMask, cursorX, cursorY)
        flashClick()
    }

    fun dispatchExternalButton(button: VirtualMouseButton, isDown: Boolean) {
        ensureCursorInitialized()
        activeButtonMask = if (isDown) {
            activeButtonMask or button.androidMask
        } else {
            val lockedMask = lockedHoldButton?.androidMask ?: 0
            (activeButtonMask and button.androidMask.inv()) or lockedMask
        }
        listener?.onVirtualMouseButton(button, isDown, activeButtonMask, cursorX, cursorY)
        invalidate()
    }

    private fun ensureCursorInitialized() {
        if (width > 0 && height > 0 && (cursorX < 0f || cursorY < 0f)) {
            cursorX = width / 2f
            cursorY = height / 2f
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            if (cursorX < 0f || cursorY < 0f) {
                cursorX = w / 2f
                cursorY = h / 2f
            } else {
                cursorX = cursorX.coerceIn(0f, w.toFloat())
                cursorY = cursorY.coerceIn(0f, h.toFloat())
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showCursorIndicator || width <= 0 || height <= 0) return
        ensureCursorInitialized()

        val shouldDrawPointer = mouseMode != VirtualMouseMode.ABSOLUTE || clickFlashAlpha > 0
        if (!shouldDrawPointer) return

        val x = cursorX
        val y = cursorY

        if (clickFlashAlpha > 0) {
            clickFlashPaint.alpha = clickFlashAlpha
            canvas.drawCircle(x, y, dp(14f), clickFlashPaint)
        }

        // Crisp DOS-style arrow pointer so 1-finger Relative & Hybrid targeting is unmistakable
        val s = dp(1f)
        cursorPath.reset()
        cursorPath.moveTo(x, y)
        cursorPath.lineTo(x, y + 16f * s)
        cursorPath.lineTo(x + 4.5f * s, y + 12f * s)
        cursorPath.lineTo(x + 8f * s, y + 18f * s)
        cursorPath.lineTo(x + 10.5f * s, y + 16.5f * s)
        cursorPath.lineTo(x + 7f * s, y + 10.5f * s)
        cursorPath.lineTo(x + 12f * s, y + 10.5f * s)
        cursorPath.close()

        cursorFillPaint.color = when {
            dragHoldActive || lockedHoldButton != null -> Color.argb(240, 56, 189, 248)
            else -> Color.argb(225, 255, 179, 0)
        }
        canvas.drawPath(cursorPath, cursorFillPaint)
        canvas.drawPath(cursorPath, cursorStrokePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        // Let physical mouse hardware events fall through to SDLSurface native mouse listener
        if ((event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE &&
            event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        ) {
            return false
        }

        ensureCursorInitialized()
        val action = event.actionMasked

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                primaryPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                lastX = downX
                lastY = downY
                movedPastSlop = false
                twoFingerHandled = false
                accumDx = 0f
                accumDy = 0f

                val now = event.eventTime
                val isDoubleTapHold = doubleTapDragEnabled &&
                    (now - lastTapUpTimeMs) <= doubleTapTimeoutMs &&
                    hypot(downX - lastTapUpX, downY - lastTapUpY) <= doubleTapSlopPx

                if (mouseMode == VirtualMouseMode.ABSOLUTE) {
                    val mapped = mapAbsolute(downX, downY)
                    cursorX = mapped.first
                    cursorY = mapped.second
                    sendAbsolutePosition(MotionEvent.ACTION_HOVER_MOVE)
                }

                if (isDoubleTapHold) {
                    dragHoldActive = true
                    activeButtonMask = activeButtonMask or currentButton.androidMask
                    listener?.onVirtualMouseButton(currentButton, true, activeButtonMask, cursorX, cursorY)
                    OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (twoFingerRightClickEnabled && event.pointerCount == 2 && !twoFingerHandled) {
                    twoFingerHandled = true
                    OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                    triggerClick(VirtualMouseButton.RIGHT)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(primaryPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!movedPastSlop && hypot(x - downX, y - downY) > touchSlop) {
                    movedPastSlop = true
                }
                val rawDx = x - lastX
                val rawDy = y - lastY
                lastX = x
                lastY = y

                if (twoFingerHandled) return true

                when (mouseMode) {
                    VirtualMouseMode.ABSOLUTE -> {
                        val mapped = mapAbsolute(x, y)
                        cursorX = mapped.first
                        cursorY = mapped.second
                        sendAbsolutePosition(
                            if (activeButtonMask != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE
                        )
                    }
                    VirtualMouseMode.RELATIVE -> {
                        applyRelativeMove(rawDx, rawDy)
                    }
                    VirtualMouseMode.HYBRID -> {
                        if (movedPastSlop) {
                            applyRelativeMove(rawDx, rawDy)
                        }
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                val upX = event.x
                val upY = event.y
                if (dragHoldActive) {
                    dragHoldActive = false
                    activeButtonMask = activeButtonMask and currentButton.androidMask.inv()
                    if (lockedHoldButton == currentButton) {
                        lockedHoldButton = null
                    }
                    listener?.onVirtualMouseButton(currentButton, false, activeButtonMask, cursorX, cursorY)
                    lastTapUpTimeMs = 0L
                } else if (!twoFingerHandled && !movedPastSlop) {
                    if (mouseMode == VirtualMouseMode.ABSOLUTE) {
                        val mapped = mapAbsolute(upX, upY)
                        cursorX = mapped.first
                        cursorY = mapped.second
                        sendAbsolutePosition(MotionEvent.ACTION_HOVER_MOVE)
                    } else if (mouseMode == VirtualMouseMode.HYBRID) {
                        cursorX = upX.coerceIn(0f, width.toFloat())
                        cursorY = upY.coerceIn(0f, height.toFloat())
                        sendAbsolutePosition(MotionEvent.ACTION_HOVER_MOVE)
                    }
                    OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                    triggerClick(currentButton)
                    lastTapUpTimeMs = event.eventTime
                    lastTapUpX = upX
                    lastTapUpY = upY
                } else {
                    lastTapUpTimeMs = 0L
                }
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragHoldActive) {
                    dragHoldActive = false
                    activeButtonMask = activeButtonMask and currentButton.androidMask.inv()
                    listener?.onVirtualMouseButton(currentButton, false, activeButtonMask, cursorX, cursorY)
                }
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun mapAbsolute(rawX: Float, rawY: Float): Pair<Float, Float> {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val sx = sensitivityXPercent / 100f
        val sy = sensitivityYPercent / 100f
        val mx = ((rawX - w / 2f) * sx + w / 2f).coerceIn(0f, w)
        val my = ((rawY - h / 2f) * sy + h / 2f).coerceIn(0f, h)
        return mx to my
    }

    private fun applyRelativeMove(rawDx: Float, rawDy: Float) {
        val sx = sensitivityXPercent / 100f
        val sy = sensitivityYPercent / 100f
        accumDx += rawDx * sx
        accumDy += rawDy * sy
        val stepX = accumDx.toInt()
        val stepY = accumDy.toInt()
        accumDx -= stepX
        accumDy -= stepY
        if (stepX == 0 && stepY == 0) return

        cursorX = (cursorX + stepX).coerceIn(0f, width.toFloat())
        cursorY = (cursorY + stepY).coerceIn(0f, height.toFloat())

        val motionAction = if (activeButtonMask != 0) {
            MotionEvent.ACTION_MOVE
        } else {
            MotionEvent.ACTION_HOVER_MOVE
        }
        listener?.onVirtualMouseMotion(
            activeButtonMask = activeButtonMask,
            action = motionAction,
            xOrDx = stepX.toFloat(),
            yOrDy = stepY.toFloat(),
            relative = true
        )
    }

    private fun sendAbsolutePosition(action: Int) {
        listener?.onVirtualMouseMotion(
            activeButtonMask = activeButtonMask,
            action = action,
            xOrDx = cursorX,
            yOrDy = cursorY,
            relative = false
        )
    }

    private fun flashClick() {
        clickFlashAlpha = 230
        mainHandler.removeCallbacks(clearFlashRunnable)
        mainHandler.postDelayed(clearFlashRunnable, 220L)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(clearFlashRunnable)
        releaseLockedHoldButton()
        super.onDetachedFromWindow()
    }
}
