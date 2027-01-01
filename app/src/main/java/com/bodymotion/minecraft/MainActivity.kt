package com.bodymotion.minecraft

import android.Manifest
import android.content.Intent
import android.provider.Settings
import android.os.SystemClock
import androidx.activity.ComponentActivity
import android.app.AlertDialog
import android.widget.SeekBar
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.MediaImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: PoseOverlay
    private lateinit var status: TextView
    private lateinit var pauseButton: Button
    private var controlsPaused = false
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private var landmarker: PoseLandmarker? = null
    private var lastJumpAt = 0L
    private var lastAttackAt = 0L
    private var lastMoveAt = 0L
    private var lastLookAt = 0L
    private var lastPlaceAt = 0L
    private var lastCrouchAt = 0L
    private var crouchActive = false
    private var crouchInitialized = false
    private var previousRightHandLowered: Boolean? = null
    private var neutralNoseX = Float.NaN
    private var neutralNoseY = Float.NaN
    private var lastVerticalLookAt = 0L
    private var lastActionText = ""

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Camera permission is required."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        overlay = PoseOverlay(this)
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(0xB9000000.toInt())
        }
        status = TextView(this).apply {
            text = "Starting offline pose tracking…"
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        val pip = Button(this).apply {
            text = "Float over Minecraft"
            setOnClickListener { enterFloatingMode() }
        }
        val enableControl = Button(this).apply {
            text = "Enable Minecraft touch control"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val calibrate = Button(this).apply {
            text = "Calibrate Minecraft buttons"
            setOnClickListener { showCalibrationMenu() }
        }
        pauseButton = Button(this).apply {
            text = "Pause body controls"
            setOnClickListener {
                controlsPaused = !controlsPaused
                if (controlsPaused) BodyControlService.instance?.clearPendingGestures()
                text = if (controlsPaused) "Resume body controls" else "Pause body controls"
                status.text = if (controlsPaused) "Controls paused manually" else "Body controls resumed"
            }
        }
        panel.addView(status)
        panel.addView(pip)
        panel.addView(enableControl)
        panel.addView(calibrate)
        panel.addView(pauseButton)
        val params = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        root.addView(panel, params)
        setContentView(root)
    }


    private fun showCalibrationMenu() {
        val names = arrayOf("Jump button", "Attack / mine button", "Place / use button", "Sneak button", "Movement joystick", "Camera swipe area")
        val keys = arrayOf("jump", "attack", "use", "sneak", "joystick", "look")
        AlertDialog.Builder(this)
            .setTitle("Minecraft HUD calibration")
            .setItems(names) { _, which -> showCoordinateEditor(keys[which], names[which]) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showCoordinateEditor(key: String, title: String) {
        val defaults = when (key) {
            "jump" -> 925 to 380
            "attack" -> 820 to 610
            "use" -> 820 to 740
            "sneak" -> 730 to 840
            "look" -> 720 to 500
            else -> 170 to 810
        }
        val prefs = getSharedPreferences("body_controls", MODE_PRIVATE)
        val xKey = "${key}_x"
        val yKey = "${key}_y"
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 12, 28, 8)
        }
        val xLabel = TextView(this)
        val xSlider = SeekBar(this).apply {
            max = 950
            progress = prefs.getInt(xKey, defaults.first)
        }
        val yLabel = TextView(this)
        val ySlider = SeekBar(this).apply {
            max = 950
            progress = prefs.getInt(yKey, defaults.second)
        }
        fun refreshLabels() {
            xLabel.text = "Horizontal position: ${xSlider.progress / 10.0}%"
            yLabel.text = "Vertical position: ${ySlider.progress / 10.0}%"
        }
        xSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = refreshLabels()
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        ySlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = refreshLabels()
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        refreshLabels()
        content.addView(xLabel)
        content.addView(xSlider)
        content.addView(yLabel)
        content.addView(ySlider)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("Set the touch point as a percentage of the full screen. Reopen Minecraft in the same screen orientation after saving.")
            .setView(content)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putInt(xKey, xSlider.progress).putInt(yKey, ySlider.progress).apply()
                status.text = "$title position saved"
            }
            .setNeutralButton("Reset") { _, _ ->
                prefs.edit().remove(xKey).remove(yKey).apply()
                status.text = "$title reset to default"
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startCamera() {
        try {
            val base = BaseOptions.builder().setModelAssetPath("pose_landmarker_lite.task").build()
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumPoses(1)
                .build()
            landmarker = PoseLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            status.text = "Pose model unavailable: ${e.message}"
            return
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val cameraPreview = Preview.Builder().build().also {
                    it.setSurfaceProvider(preview.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image ->
                    if (!busy.compareAndSet(false, true)) {
                        image.close()
                        return@setAnalyzer
                    }
                    try {
                        val mediaImage = image.image
                        if (mediaImage != null) {
                            val mpImage = MediaImageBuilder(mediaImage).build()
                            val processing = ImageProcessingOptions.builder()
                                .setRotationDegrees(image.imageInfo.rotationDegrees)
                                .build()
                            val result = landmarker?.detectForVideo(mpImage, processing, System.currentTimeMillis())
                            if (result != null) runOnUiThread {
                                overlay.setResult(result)
                                val landmarks = result.landmarks().firstOrNull()
                                if (landmarks != null) {
                                    status.text = "Body detected • Offline tracking active" +
                                        if (BodyControlService.instance == null) " • Enable touch control in Accessibility" else " • Gesture control ready"
                                    val now = SystemClock.elapsedRealtime()
                                    val control = BodyControlService.instance
                                    val leftRaised = landmarks[15].y() < landmarks[11].y() - 0.08f
                                    val rightRaised = landmarks[16].y() < landmarks[12].y() - 0.08f
                                    val hipY = (landmarks[23].y() + landmarks[24].y()) / 2f
                                    val kneeY = (landmarks[25].y() + landmarks[26].y()) / 2f
                                    val ankleY = (landmarks[27].y() + landmarks[28].y()) / 2f
                                    val shoulderX = (landmarks[11].x() + landmarks[12].x()) / 2f
                                    val hipX = (landmarks[23].x() + landmarks[24].x()) / 2f
                                    val shoulderY = (landmarks[11].y() + landmarks[12].y()) / 2f
                                    // Measure head motion relative to the shoulders to reduce false turns from whole-body sway.
                                    val noseX = landmarks[0].x() - shoulderX
                                    val noseY = landmarks[0].y() - shoulderY

                                    // Crossed wrists at chest height act as an emergency pause gesture.
                                    val leftWristX = landmarks[15].x()
                                    val rightWristX = landmarks[16].x()
                                    val wristsAtChest = landmarks[15].y() > shoulderY && landmarks[15].y() < hipY &&
                                        landmarks[16].y() > shoulderY && landmarks[16].y() < hipY
                                    val armsCrossed = wristsAtChest &&
                                        ((leftWristX < rightWristX && landmarks[13].x() > landmarks[14].x()) ||
                                         (leftWristX > rightWristX && landmarks[13].x() < landmarks[14].x()))
                                    if (armsCrossed) {
                                        controlsPaused = true
                                        control?.clearPendingGestures()
                                        pauseButton.text = "Resume body controls"
                                        lastActionText = "PAUSED - uncross arms to resume"
                                        status.text = "Emergency pause • no gesture commands sent"
                                        return@runOnUiThread
                                    }

                                    if (controlsPaused) {
                                        status.text = "Body controls paused • tap Resume body controls"
                                        return@runOnUiThread
                                    }

                                    // Step in place / lift either knee => walk forward with the left joystick.
                                    val leftKneeLift = landmarks[25].y() < landmarks[23].y() + 0.12f
                                    val rightKneeLift = landmarks[26].y() < landmarks[24].y() + 0.12f
                                    val stepping = (leftKneeLift || rightKneeLift) &&
                                        kotlin.math.abs(landmarks[25].y() - landmarks[26].y()) > 0.045f
                                    // Leaning sideways steers left/right; a deeper lean gives a stronger stick offset.
                                    val leanX = (shoulderX - hipX).coerceIn(-0.18f, 0.18f)
                                    if (now - lastMoveAt > 360L && (stepping || kotlin.math.abs(leanX) > 0.055f)) {
                                        val dx = (leanX * 0.55f).coerceIn(-0.09f, 0.09f)
                                        val dy = if (stepping) -0.085f else 0.0f
                                        control?.moveStick(dx, dy)
                                        lastMoveAt = now
                                        lastActionText = if (stepping) "Walking" else "Strafing"
                                    }

                                    // Turn the head to steer the view after a short neutral calibration.
                                    if (neutralNoseX.isNaN()) neutralNoseX = noseX
                                    val headTurn = noseX - neutralNoseX
                                    if (now - lastLookAt > 420L && kotlin.math.abs(headTurn) > 0.075f) {
                                        control?.look((-headTurn * 0.55f).coerceIn(-0.10f, 0.10f), 0f)
                                        lastLookAt = now
                                        lastActionText = "Turning"
                                    } else if (kotlin.math.abs(headTurn) < 0.035f) {
                                        neutralNoseX = neutralNoseX * 0.96f + noseX * 0.04f
                                    }

                                    // Nod/tilt head vertically to aim the camera up or down.
                                    if (neutralNoseY.isNaN()) neutralNoseY = noseY
                                    val headPitch = noseY - neutralNoseY
                                    if (now - lastVerticalLookAt > 440L && kotlin.math.abs(headPitch) > 0.055f) {
                                        control?.look(0f, (headPitch * 0.65f).coerceIn(-0.09f, 0.09f))
                                        lastVerticalLookAt = now
                                        lastActionText = "Aiming up / down"
                                    } else if (kotlin.math.abs(headPitch) < 0.025f) {
                                        neutralNoseY = neutralNoseY * 0.96f + noseY * 0.04f
                                    }

                                    // Both hands overhead is reserved as a swim/forward-propel gesture.
                                    // It takes priority over single-arm jump and mine gestures.
                                    val bothHandsOverhead = rightRaised && leftRaised
                                    if (bothHandsOverhead && now - lastMoveAt > 380L) {
                                        control?.moveStick(0f, -0.095f)
                                        lastMoveAt = now
                                        lastActionText = "Swim / move forward"
                                    }

                                    // Single raised right hand => jump; single raised left hand => attack / mine.
                                    if (!bothHandsOverhead && rightRaised && now - lastJumpAt > 850L) {
                                        control?.tapControl("jump")
                                        lastJumpAt = now
                                        lastActionText = "Jump"
                                    }
                                    if (!bothHandsOverhead && leftRaised && now - lastAttackAt > 520L) {
                                        control?.tapControl("attack")
                                        lastAttackAt = now
                                        lastActionText = "Attack / mine"
                                    }

                                    // Right hand lowered across the waist => place/use selected block or item.
                                    val rightHandLowered = landmarks[16].y() > hipY + 0.08f
                                    // Place/use only on a deliberate high-to-low hand transition.
                                    // Starting with the hand already down must never trigger an accidental placement.
                                    val previousLowered = previousRightHandLowered
                                    if (previousLowered == null) {
                                        previousRightHandLowered = rightHandLowered
                                    } else {
                                        if (!previousLowered && rightHandLowered && now - lastPlaceAt > 850L) {
                                            control?.tapControl("use")
                                            lastPlaceAt = now
                                            lastActionText = "Place / use"
                                        }
                                        previousRightHandLowered = rightHandLowered
                                    }

                                    // Establish the initial crouch state without toggling sneak on app startup.
                                    val crouching = hipY > 0.53f && (kneeY - hipY) < 0.20f
                                    if (!crouchInitialized) {
                                        crouchActive = crouching
                                        crouchInitialized = true
                                    } else if (crouching != crouchActive && now - lastCrouchAt > 450L) {
                                        control?.tapControl("sneak")
                                        crouchActive = crouching
                                        lastCrouchAt = now
                                        lastActionText = if (crouching) "Sneak on" else "Sneak off"
                                    }
                                    status.text = "Body control • $lastActionText • raise right=jump, left=mine";
                                } else {
                                    // Clear calibration and edge states when tracking is lost, so reacquisition is safe.
                                    neutralNoseX = Float.NaN
                                    neutralNoseY = Float.NaN
                                    previousRightHandLowered = null
                                    crouchInitialized = false
                                    status.text = "Show your full body to the camera • controls paused"
                                }
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { status.text = "Tracking: ${e.message ?: "waiting"}" }
                    } finally {
                        image.close()
                        busy.set(false)
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, cameraPreview, analysis)
            } catch (e: Exception) {
                status.text = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun enterFloatingMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(Rational(9, 16)).build()
                )
            } catch (_: Exception) {
                status.text = "Floating mode is not available on this device."
            }
        } else {
            status.text = "Picture-in-picture requires Android 8 or newer."
        }
    }

    override fun onDestroy() {
        landmarker?.close()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
    }
}

private class PoseOverlay(context: android.content.Context) : View(context) {
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN; style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        strokeWidth = 5f
        style = Paint.Style.STROKE
    }
    @Volatile private var points: List<Pair<Float, Float>> = emptyList()
    private val connections = listOf(
        11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16,
        11 to 23, 12 to 24, 23 to 24, 23 to 25, 25 to 27,
        24 to 26, 26 to 28, 27 to 29, 29 to 31, 28 to 30, 30 to 32
    )

    fun setResult(result: PoseLandmarkerResult) {
        val landmarks = result.landmarks().firstOrNull()
        points = if (landmarks == null) emptyList() else landmarks.map { Pair(1f - it.x(), it.y()) }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val snapshot = points
        if (snapshot.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        for ((a, b) in connections) {
            if (a < snapshot.size && b < snapshot.size) {
                canvas.drawLine(snapshot[a].first * w, snapshot[a].second * h,
                    snapshot[b].first * w, snapshot[b].second * h, line)
            }
        }
        snapshot.forEach { canvas.drawCircle(it.first * w, it.second * h, 5f, dot) }
    }
}
