package com.example.ui.emulator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/**
 * Multi-touch transparent overlay rendering a customizable virtual analog/D-pad joystick
 * and customizable DOS action buttons.
 *
 * - Play mode: Passes non-control touches through to the underlying SDL/touch surface.
 *   Dispatches edge-triggered key & mouse events when directions or buttons change, with haptics.
 * - Edit mode: Allows dragging the joystick and any button directly on screen (with optional snap grid),
 *   selecting elements to resize/rebind/recolor/delete, and emitting layout updates for persistence.
 */
class VirtualJoystickOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Direction { UP, DOWN, LEFT, RIGHT }

    interface Listener {
        fun onOverlayKeyEvent(
            label: String,
            androidKeyCode: Int,
            unicodeChar: Int,
            isDown: Boolean,
            shift: Boolean,
            ctrl: Boolean,
            alt: Boolean
        )

        fun onOverlayMouseButton(button: Int, isDown: Boolean)
        fun onLayoutChanged(layout: OverlayLayoutConfig)
        fun onEditElementTapped(isJoystick: Boolean, buttonId: String?)
    }

    var listener: Listener? = null
    var hapticEnabled: Boolean = true
    var hapticStrength: String = "medium"

    var layoutConfig: OverlayLayoutConfig = OverlayLayoutConfig.presetLayout(OverlayPreset.ARCADE_PLATFORMER)
        set(value) {
            if (field != value) {
                releaseAllInputs()
            }
            field = value
            alpha = value.opacityPercent.coerceIn(25, 100) / 100f
            invalidate()
        }

    var editMode: Boolean = false
        set(value) {
            if (field != value) {
                releaseAllInputs()
            }
            field = value
            if (!value) {
                draggingJoystick = false
                draggingButtonId = null
                selectedJoystick = false
                selectedButtonId = null
            }
            invalidate()
        }

    private var selectedJoystick: Boolean = false
    private var selectedButtonId: String? = null

    // Play mode multi-touch tracking
    private var joystickPointerId = MotionEvent.INVALID_POINTER_ID
    private var thumbOffsetX = 0f
    private var thumbOffsetY = 0f
    private var activeDirections: Set<Direction> = emptySet()

    private val buttonPointerMap = mutableMapOf<Int, String>() // pointerId -> buttonId
    private val activeButtonIds = mutableSetOf<String>()
    private val latchedToggleIds = mutableSetOf<String>()

    // Edit mode drag tracking
    private var editPointerId = MotionEvent.INVALID_POINTER_ID
    private var draggingJoystick = false
    private var draggingButtonId: String? = null
    private var editDownX = 0f
    private var editDownY = 0f
    private var editDragMoved = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // Paints
    private val baseCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(120, 20, 26, 32)
    }
    private val baseStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.argb(190, 255, 179, 0)
    }
    private val deadZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(90, 230, 237, 243)
    }
    private val sectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(100, 255, 179, 0)
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(215, 255, 179, 0)
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.argb(230, 255, 255, 255)
    }
    private val dirLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(11f)
        color = Color.argb(190, 230, 237, 243)
        isFakeBoldText = true
    }
    private val buttonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val buttonStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val buttonTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(45, 56, 189, 248)
    }
    private val editOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.parseColor("#38BDF8")
        pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
    }
    private val editBannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 15, 23, 42)
    }
    private val editBannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(12f)
        color = Color.parseColor("#38BDF8")
        isFakeBoldText = true
    }

    private val rectBuffer = RectF()
    private val pillBuffer = RectF()

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    fun setOpacityPercent(percent: Int) {
        layoutConfig = layoutConfig.copy(opacityPercent = percent.coerceIn(25, 100))
    }

    fun selectElement(isJoystick: Boolean, buttonId: String?) {
        selectedJoystick = isJoystick
        selectedButtonId = buttonId
        invalidate()
    }

    fun releaseAllInputs() {
        if (activeDirections.isNotEmpty()) {
            activeDirections.forEach { dir ->
                dispatchDirectionKey(dir, isDown = false)
            }
            activeDirections = emptySet()
        }
        joystickPointerId = MotionEvent.INVALID_POINTER_ID
        thumbOffsetX = 0f
        thumbOffsetY = 0f

        val toRelease = activeButtonIds.toList()
        activeButtonIds.clear()
        buttonPointerMap.clear()
        toRelease.forEach { id ->
            layoutConfig.buttons.firstOrNull { it.id == id }?.let { btn ->
                dispatchButtonEvent(btn, isDown = false)
            }
        }
        val latched = latchedToggleIds.toList()
        latchedToggleIds.clear()
        latched.forEach { id ->
            layoutConfig.buttons.firstOrNull { it.id == id }?.let { btn ->
                dispatchButtonEvent(btn, isDown = false)
            }
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        releaseAllInputs()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        if (editMode) {
            drawEditGrid(canvas)
        }

        if (layoutConfig.joystick.enabled) {
            drawJoystick(canvas, layoutConfig.joystick)
        }

        for (btn in layoutConfig.buttons) {
            drawOverlayButton(canvas, btn)
        }

        if (editMode) {
            val bannerW = min(width * 0.85f, dp(320f))
            val bannerH = dp(28f)
            val left = (width - bannerW) / 2f
            val top = dp(64f)
            rectBuffer.set(left, top, left + bannerW, top + bannerH)
            canvas.drawRoundRect(rectBuffer, dp(14f), dp(14f), editBannerPaint)
            val textY = top + bannerH / 2f - (editBannerTextPaint.descent() + editBannerTextPaint.ascent()) / 2f
            canvas.drawText("EDIT MODE: Drag controls • Tap to customize", width / 2f, textY, editBannerTextPaint)
        }
    }

    private fun drawEditGrid(canvas: Canvas) {
        val cols = 10
        val rows = 8
        for (i in 1 until cols) {
            val x = width * (i / cols.toFloat())
            canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
        }
        for (j in 1 until rows) {
            val y = height * (j / rows.toFloat())
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
        }
    }

    private fun drawJoystick(canvas: Canvas, joy: OverlayJoystickConfig) {
        val cx = width * joy.xFraction
        val cy = height * joy.yFraction
        val r = dp(joy.radiusDp)

        canvas.drawCircle(cx, cy, r, baseCirclePaint)
        canvas.drawCircle(cx, cy, r, baseStrokePaint)
        canvas.drawCircle(cx, cy, r * joy.deadZone, deadZonePaint)

        // Highlight active directional wedges
        rectBuffer.set(cx - r, cy - r, cx + r, cy + r)
        if (Direction.RIGHT in activeDirections) canvas.drawArc(rectBuffer, -35f, 70f, true, sectorPaint)
        if (Direction.DOWN in activeDirections) canvas.drawArc(rectBuffer, 55f, 70f, true, sectorPaint)
        if (Direction.LEFT in activeDirections) canvas.drawArc(rectBuffer, 145f, 70f, true, sectorPaint)
        if (Direction.UP in activeDirections) canvas.drawArc(rectBuffer, 235f, 70f, true, sectorPaint)

        // Direction cardinal hints
        val labelOffset = r * 0.72f
        val textHalf = -(dirLabelPaint.descent() + dirLabelPaint.ascent()) / 2f
        canvas.drawText("▲", cx, cy - labelOffset + textHalf, dirLabelPaint)
        canvas.drawText("▼", cx, cy + labelOffset + textHalf, dirLabelPaint)
        canvas.drawText("◀", cx - labelOffset, cy + textHalf, dirLabelPaint)
        canvas.drawText("▶", cx + labelOffset, cy + textHalf, dirLabelPaint)

        // Draggable thumb knob
        val knobX = cx + thumbOffsetX
        val knobY = cy + thumbOffsetY
        val knobR = r * 0.36f
        canvas.drawCircle(knobX, knobY, knobR, thumbPaint)
        canvas.drawCircle(knobX, knobY, knobR, thumbStrokePaint)

        if (editMode) {
            val outlineR = r + dp(6f)
            editOutlinePaint.color = if (selectedJoystick) Color.parseColor("#FFB300") else Color.parseColor("#38BDF8")
            canvas.drawCircle(cx, cy, outlineR, editOutlinePaint)
        }
    }

    private fun drawOverlayButton(canvas: Canvas, btn: OverlayButtonConfig) {
        val cx = width * btn.xFraction
        val cy = height * btn.yFraction
        val sizePx = dp(max(btn.sizeDp, 48f))
        val isPressed = btn.id in activeButtonIds || btn.id in latchedToggleIds
        val baseColor = parseColorSafe(btn.colorHex)

        buttonFillPaint.color = if (isPressed) {
            Color.argb(230, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
        } else {
            Color.argb(135, 22, 29, 37)
        }
        buttonStrokePaint.color = if (isPressed) Color.WHITE else baseColor
        buttonTextPaint.color = if (isPressed) Color.parseColor("#12171B") else baseColor
        buttonTextPaint.textSize = sp(if (btn.label.length >= 4) 11f else 13f)

        val w = if (btn.shape == ButtonShape.PILL) sizePx * 1.35f else sizePx
        val h = if (btn.shape == ButtonShape.PILL) sizePx * 0.78f else sizePx
        pillBuffer.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)

        when (btn.shape) {
            ButtonShape.CIRCLE -> {
                canvas.drawCircle(cx, cy, sizePx / 2f, buttonFillPaint)
                canvas.drawCircle(cx, cy, sizePx / 2f, buttonStrokePaint)
            }
            ButtonShape.PILL -> {
                val corner = h / 2f
                canvas.drawRoundRect(pillBuffer, corner, corner, buttonFillPaint)
                canvas.drawRoundRect(pillBuffer, corner, corner, buttonStrokePaint)
            }
            ButtonShape.SQUARE -> {
                val corner = dp(10f)
                canvas.drawRoundRect(pillBuffer, corner, corner, buttonFillPaint)
                canvas.drawRoundRect(pillBuffer, corner, corner, buttonStrokePaint)
            }
        }

        val labelY = cy - (buttonTextPaint.descent() + buttonTextPaint.ascent()) / 2f
        val displayLabel = if (btn.isToggle && btn.id in latchedToggleIds) "${btn.label}•" else btn.label
        canvas.drawText(displayLabel, cx, labelY, buttonTextPaint)

        if (editMode) {
            val pad = dp(5f)
            rectBuffer.set(pillBuffer.left - pad, pillBuffer.top - pad, pillBuffer.right + pad, pillBuffer.bottom + pad)
            editOutlinePaint.color = if (selectedButtonId == btn.id) Color.parseColor("#FFB300") else Color.parseColor("#38BDF8")
            if (btn.shape == ButtonShape.CIRCLE) {
                canvas.drawCircle(cx, cy, sizePx / 2f + pad, editOutlinePaint)
            } else {
                canvas.drawRoundRect(rectBuffer, dp(12f), dp(12f), editOutlinePaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        return if (editMode) handleEditTouch(event) else handlePlayTouch(event)
    }

    private fun handleEditTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y
                val hitBtn = findButtonAt(x, y)
                val hitJoy = hitBtn == null && isInsideJoystick(x, y, expandDp = 12f)
                if (hitBtn == null && !hitJoy) {
                    selectedButtonId = null
                    selectedJoystick = false
                    invalidate()
                    return false
                }
                editPointerId = event.getPointerId(0)
                editDownX = x
                editDownY = y
                editDragMoved = false
                if (hitBtn != null) {
                    draggingButtonId = hitBtn.id
                    draggingJoystick = false
                    selectedButtonId = hitBtn.id
                    selectedJoystick = false
                } else {
                    draggingJoystick = true
                    draggingButtonId = null
                    selectedJoystick = true
                    selectedButtonId = null
                }
                OverlayHapticFeedback.perform(this, hapticEnabled, "light")
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(editPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!editDragMoved && hypot(x - editDownX, y - editDownY) > touchSlop) {
                    editDragMoved = true
                }
                if (editDragMoved) {
                    var fx = (x / width).coerceIn(0.06f, 0.94f)
                    var fy = (y / height).coerceIn(0.10f, 0.90f)
                    if (layoutConfig.snapToGrid) {
                        fx = (round(fx * 50f) / 50f).coerceIn(0.06f, 0.94f)
                        fy = (round(fy * 50f) / 50f).coerceIn(0.10f, 0.90f)
                    }
                    if (draggingJoystick) {
                        layoutConfig = layoutConfig.copy(
                            preset = OverlayPreset.CUSTOM,
                            joystick = layoutConfig.joystick.copy(xFraction = fx, yFraction = fy)
                        )
                    } else if (draggingButtonId != null) {
                        val updated = layoutConfig.buttons.map { btn ->
                            if (btn.id == draggingButtonId) btn.copy(xFraction = fx, yFraction = fy) else btn
                        }
                        layoutConfig = layoutConfig.copy(
                            preset = OverlayPreset.CUSTOM,
                            buttons = updated
                        )
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (editDragMoved) {
                    listener?.onLayoutChanged(layoutConfig)
                } else {
                    listener?.onEditElementTapped(draggingJoystick, draggingButtonId)
                }
                editPointerId = MotionEvent.INVALID_POINTER_ID
                draggingJoystick = false
                draggingButtonId = null
                return true
            }
        }
        return true
    }

    private fun handlePlayTouch(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val x = event.getX(actionIndex)
                val y = event.getY(actionIndex)

                val hitButton = findButtonAt(x, y)
                if (hitButton != null) {
                    buttonPointerMap[pointerId] = hitButton.id
                    if (hitButton.isToggle) {
                        if (hitButton.id in latchedToggleIds) {
                            latchedToggleIds.remove(hitButton.id)
                            activeButtonIds.remove(hitButton.id)
                            dispatchButtonEvent(hitButton, isDown = false)
                        } else {
                            latchedToggleIds.add(hitButton.id)
                            activeButtonIds.add(hitButton.id)
                            dispatchButtonEvent(hitButton, isDown = true)
                        }
                        OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                    } else if (activeButtonIds.add(hitButton.id)) {
                        dispatchButtonEvent(hitButton, isDown = true)
                        OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                    }
                    invalidate()
                    return true
                }

                if (layoutConfig.joystick.enabled &&
                    joystickPointerId == MotionEvent.INVALID_POINTER_ID &&
                    isInsideJoystick(x, y, expandDp = 16f)
                ) {
                    joystickPointerId = pointerId
                    updateJoystickFromTouch(x, y)
                    return true
                }

                // Not hitting any overlay control: return false on primary DOWN so underlying SDL/mouse gets it
                return event.actionMasked != MotionEvent.ACTION_DOWN
            }

            MotionEvent.ACTION_MOVE -> {
                if (joystickPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val idx = event.findPointerIndex(joystickPointerId)
                    if (idx >= 0) {
                        updateJoystickFromTouch(event.getX(idx), event.getY(idx))
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                handlePointerUp(pointerId)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                releaseAllInputs()
                return true
            }
        }
        return false
    }

    private fun handlePointerUp(pointerId: Int) {
        if (pointerId == joystickPointerId) {
            joystickPointerId = MotionEvent.INVALID_POINTER_ID
            thumbOffsetX = 0f
            thumbOffsetY = 0f
            applyJoystickDirections(emptySet())
            invalidate()
            return
        }

        val btnId = buttonPointerMap.remove(pointerId) ?: return
        val stillHeldByAnotherPointer = buttonPointerMap.values.any { it == btnId }
        val btn = layoutConfig.buttons.firstOrNull { it.id == btnId }
        if (!stillHeldByAnotherPointer && btn != null && !btn.isToggle) {
            if (activeButtonIds.remove(btnId)) {
                dispatchButtonEvent(btn, isDown = false)
            }
        }
        invalidate()
    }

    private fun isInsideJoystick(x: Float, y: Float, expandDp: Float): Boolean {
        val joy = layoutConfig.joystick
        if (!joy.enabled) return false
        val cx = width * joy.xFraction
        val cy = height * joy.yFraction
        val r = dp(joy.radiusDp + expandDp)
        return hypot(x - cx, y - cy) <= r
    }

    private fun findButtonAt(x: Float, y: Float): OverlayButtonConfig? {
        for (btn in layoutConfig.buttons.asReversed()) {
            val cx = width * btn.xFraction
            val cy = height * btn.yFraction
            val sizePx = dp(max(btn.sizeDp, 48f))
            val halfW = if (btn.shape == ButtonShape.PILL) sizePx * 1.35f / 2f else sizePx / 2f
            val halfH = if (btn.shape == ButtonShape.PILL) sizePx * 0.78f / 2f else sizePx / 2f
            val touchPad = dp(4f)
            if (btn.shape == ButtonShape.CIRCLE) {
                if (hypot(x - cx, y - cy) <= halfW + touchPad) return btn
            } else {
                if (abs(x - cx) <= max(halfW + touchPad, dp(24f)) &&
                    abs(y - cy) <= max(halfH + touchPad, dp(24f))
                ) {
                    return btn
                }
            }
        }
        return null
    }

    private fun updateJoystickFromTouch(x: Float, y: Float) {
        val joy = layoutConfig.joystick
        val cx = width * joy.xFraction
        val cy = height * joy.yFraction
        val maxR = dp(joy.radiusDp)
        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx, dy)

        if (dist > maxR && dist > 0f) {
            val scale = maxR / dist
            thumbOffsetX = dx * scale
            thumbOffsetY = dy * scale
        } else {
            thumbOffsetX = dx
            thumbOffsetY = dy
        }

        val normalizedMag = (dist / maxR).coerceIn(0f, 1f)
        val nextDirs = computeDirections(dx, dy, normalizedMag, joy.deadZone, joy.is8Way)
        applyJoystickDirections(nextDirs)
        invalidate()
    }

    private fun applyJoystickDirections(nextDirs: Set<Direction>) {
        if (nextDirs == activeDirections) return
        val released = activeDirections - nextDirs
        val pressed = nextDirs - activeDirections
        released.forEach { dispatchDirectionKey(it, isDown = false) }
        pressed.forEach { dispatchDirectionKey(it, isDown = true) }
        if (pressed.isNotEmpty()) {
            OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
        }
        activeDirections = nextDirs
    }

    private fun dispatchDirectionKey(dir: Direction, isDown: Boolean) {
        val joy = layoutConfig.joystick
        val keyCode = when (dir) {
            Direction.UP -> joy.upKeyCode
            Direction.DOWN -> joy.downKeyCode
            Direction.LEFT -> joy.leftKeyCode
            Direction.RIGHT -> joy.rightKeyCode
        }
        val uni = OverlayLayoutConfig.unicodeForKeyCode(keyCode)
        val label = OverlayLayoutConfig.keyLabelForKeyCode(keyCode)
        listener?.onOverlayKeyEvent(label, keyCode, uni, isDown, shift = false, ctrl = false, alt = false)
    }

    private fun dispatchButtonEvent(btn: OverlayButtonConfig, isDown: Boolean) {
        if (btn.mouseButton > 0) {
            listener?.onOverlayMouseButton(btn.mouseButton, isDown)
        } else {
            listener?.onOverlayKeyEvent(
                label = btn.label,
                androidKeyCode = btn.keyCode,
                unicodeChar = btn.unicodeChar,
                isDown = isDown,
                shift = btn.shift,
                ctrl = btn.ctrl,
                alt = btn.alt
            )
        }
    }

    private fun parseColorSafe(hex: String): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            Color.parseColor("#FFB300")
        }
    }

    companion object {
        fun computeDirections(
            dx: Float,
            dy: Float,
            normalizedMag: Float,
            deadZone: Float,
            is8Way: Boolean
        ): Set<Direction> {
            if (normalizedMag < deadZone || (dx == 0f && dy == 0f)) {
                return emptySet()
            }
            val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
            return if (!is8Way) {
                when {
                    deg >= -45.0 && deg < 45.0 -> setOf(Direction.RIGHT)
                    deg >= 45.0 && deg < 135.0 -> setOf(Direction.DOWN)
                    deg >= -135.0 && deg < -45.0 -> setOf(Direction.UP)
                    else -> setOf(Direction.LEFT)
                }
            } else {
                when {
                    deg >= -22.5 && deg < 22.5 -> setOf(Direction.RIGHT)
                    deg >= 22.5 && deg < 67.5 -> setOf(Direction.RIGHT, Direction.DOWN)
                    deg >= 67.5 && deg < 112.5 -> setOf(Direction.DOWN)
                    deg >= 112.5 && deg < 157.5 -> setOf(Direction.LEFT, Direction.DOWN)
                    deg >= -67.5 && deg < -22.5 -> setOf(Direction.RIGHT, Direction.UP)
                    deg >= -112.5 && deg < -67.5 -> setOf(Direction.UP)
                    deg >= -157.5 && deg < -112.5 -> setOf(Direction.LEFT, Direction.UP)
                    else -> setOf(Direction.LEFT)
                }
            }
        }
    }
}
