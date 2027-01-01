package com.example.ui.common

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.max

/**
 * Applies explicit system-bar and display-cutout safe padding with solid black backdrop
 * around status bar, display cutouts, and 3-button / gesture navigation bars so toolbars,
 * tabs, DOSBox-X menus, and virtual controls are never covered or untouchable on API 35+.
 */
object SystemBarInsetsHelper {

    fun applyBlackSystemBarInsets(
        activity: Activity,
        rootView: View,
        includeImeBottom: Boolean = true,
        paintRootBlack: Boolean = false
    ) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.BLACK
        window.decorView.setBackgroundColor(Color.BLACK)

        val innerBg: Drawable = if (paintRootBlack) {
            ColorDrawable(Color.BLACK)
        } else {
            rootView.background ?: ColorDrawable(Color.BLACK)
        }
        val backdrop = SafeAreaBackdropDrawable(Color.BLACK, innerBg)
        rootView.background = backdrop

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val imeBottom = if (includeImeBottom) {
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            } else {
                0
            }
            val bottom = max(safe.bottom, imeBottom)
            backdrop.updateInsets(safe.left, safe.top, safe.right, bottom)
            view.setPadding(safe.left, safe.top, safe.right, bottom)
            view.invalidate()
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    private class SafeAreaBackdropDrawable(
        safeAreaColor: Int,
        private val contentBackground: Drawable
    ) : Drawable() {
        private var insetLeft = 0
        private var insetTop = 0
        private var insetRight = 0
        private var insetBottom = 0
        private val safePaint = Paint().apply {
            style = Paint.Style.FILL
            color = safeAreaColor
        }

        fun updateInsets(left: Int, top: Int, right: Int, bottom: Int) {
            insetLeft = left
            insetTop = top
            insetRight = right
            insetBottom = bottom
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            canvas.drawRect(b, safePaint)
            val l = b.left + insetLeft
            val t = b.top + insetTop
            val r = (b.right - insetRight).coerceAtLeast(l)
            val bt = (b.bottom - insetBottom).coerceAtLeast(t)
            contentBackground.setBounds(l, t, r, bt)
            contentBackground.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            safePaint.alpha = alpha
            contentBackground.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            safePaint.colorFilter = colorFilter
            contentBackground.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }
}
