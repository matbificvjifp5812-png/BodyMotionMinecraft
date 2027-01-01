package com.bodymotion.minecraft

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.DisplayMetrics
import android.view.WindowManager

class BodyControlService : AccessibilityService() {
    private data class QueuedGesture(val type: GestureType, val gesture: GestureDescription)
    private enum class GestureType { TAP, MOVE, LOOK }

    private val gestureQueue = ArrayDeque<QueuedGesture>()
    private var gestureRunning = false
    @Volatile var lastGestureStatus: String = "Waiting for touch command"
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        gestureQueue.clear()
        gestureRunning = false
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
        enqueueGesture(GestureType.TAP, gesture)
    }

    fun tapControl(name: String) {
        val defaults = when (name) {
            "jump" -> 925 to 380
            "attack" -> 820 to 610
            "use" -> 820 to 740
            "sneak" -> 730 to 840
            else -> 925 to 380
        }
        val prefs = getSharedPreferences("body_controls", MODE_PRIVATE)
        tapNormalized(prefs.getInt("${name}_x", defaults.first) / 1000f,
            prefs.getInt("${name}_y", defaults.second) / 1000f)
    }

    // Continuous controls keep only their newest pending movement to avoid stale drags.
    fun moveStick(dx: Float, dy: Float) {
        val m = metrics()
        val prefs = getSharedPreferences("body_controls", MODE_PRIVATE)
        val cx = m.widthPixels * (prefs.getInt("joystick_x", 170) / 1000f)
        val cy = m.heightPixels * (prefs.getInt("joystick_y", 810) / 1000f)
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + m.widthPixels * dx.coerceIn(-0.105f, 0.105f),
                cy + m.heightPixels * dy.coerceIn(-0.105f, 0.105f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260L))
            .build()
        enqueueGesture(GestureType.MOVE, gesture)
    }

    fun look(dx: Float, dy: Float) {
        val m = metrics()
        val prefs = getSharedPreferences("body_controls", MODE_PRIVATE)
        val cx = m.widthPixels * (prefs.getInt("look_x", 720) / 1000f)
        val cy = m.heightPixels * (prefs.getInt("look_y", 500) / 1000f)
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + m.widthPixels * dx.coerceIn(-0.12f, 0.12f),
                cy + m.heightPixels * dy.coerceIn(-0.10f, 0.10f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 180L))
            .build()
        enqueueGesture(GestureType.LOOK, gesture)
    }

    private fun enqueueGesture(type: GestureType, gesture: GestureDescription) {
        if (type == GestureType.TAP) {
            // Keep at most one pending tap. Repeated pose frames must not create
            // a backlog that continues attacking after the arm is lowered.
            val iterator = gestureQueue.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().type != GestureType.TAP) iterator.remove()
            }
            if (gestureQueue.none { it.type == GestureType.TAP }) {
                gestureQueue.addLast(QueuedGesture(type, gesture))
                lastGestureStatus = "Attack tap queued"
            }
        } else {
            // Replace older pending movement/look commands with the newest one.
            val iterator = gestureQueue.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().type == type) iterator.remove()
            }
            // Do not let continuous controls build up behind attack taps.
            if (gestureQueue.size >= 4) return
            gestureQueue.addLast(QueuedGesture(type, gesture))
        }
        dispatchNextGesture()
    }

    // Drop commands that have not started when the user pauses or tracking is lost.
    fun clearPendingGestures() {
        gestureQueue.clear()
    }

    // When the right arm is lowered, discard attack taps that have not started.
    fun clearPendingAttackTaps() {
        val iterator = gestureQueue.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().type == GestureType.TAP) iterator.remove()
        }
    }

    private fun dispatchNextGesture() {
        if (gestureRunning || gestureQueue.isEmpty()) return
        val next = gestureQueue.removeFirst()
        gestureRunning = true
        if (next.type == GestureType.TAP) lastGestureStatus = "Android is sending attack tap"
        val accepted = dispatchGesture(next.gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (next.type == GestureType.TAP) lastGestureStatus = "Attack tap completed"
                gestureRunning = false
                dispatchNextGesture()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (next.type == GestureType.TAP) lastGestureStatus = "Attack tap cancelled"
                gestureRunning = false
                dispatchNextGesture()
            }
        }, null)

        if (!accepted) {
            if (next.type == GestureType.TAP) lastGestureStatus = "Android rejected attack tap"
            gestureRunning = false
            dispatchNextGesture()
        }
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        @Volatile var instance: BodyControlService? = null
            private set
    }
}
