package com.bodymotion.minecraft

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.DisplayMetrics
import android.view.WindowManager

class BodyControlService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun metrics(): DisplayMetrics {
        val result = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(result)
        return result
    }

    fun tapNormalized(x: Float, y: Float, duration: Long = 75L) {
        val m = metrics()
        val path = Path().apply { moveTo(m.widthPixels * x, m.heightPixels * y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // Short joystick drag. The next pose frame renews the drag while the body keeps moving.
    fun moveStick(dx: Float, dy: Float) {
        val m = metrics()
        val cx = m.widthPixels * 0.17f
        val cy = m.heightPixels * 0.81f
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + m.widthPixels * dx.coerceIn(-0.105f, 0.105f),
                cy + m.heightPixels * dy.coerceIn(-0.105f, 0.105f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun look(dx: Float, dy: Float) {
        val m = metrics()
        val cx = m.widthPixels * 0.72f
        val cy = m.heightPixels * 0.50f
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + m.widthPixels * dx.coerceIn(-0.12f, 0.12f),
                cy + m.heightPixels * dy.coerceIn(-0.10f, 0.10f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 180L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        @Volatile var instance: BodyControlService? = null
            private set
    }
}
