package com.pcvision.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.concurrent.Executors

class VisionActivity : AppCompatActivity() {

    private lateinit var visionView: VisionOverlayView
    private lateinit var btnMode: TextView
    private lateinit var btnCinema: TextView
    private lateinit var btnCamFlip: TextView
    private lateinit var btnLock: TextView
    private lateinit var btnPointer: TextView
    private lateinit var btnGlass: TextView

    private val state = VrControlState()
    private val camExecutor = Executors.newSingleThreadExecutor()

    private var streamClient: PcStreamClient? = null
    private var handTracker: HandTracker? = null
    private var headTracker: HeadTracker? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val tmpScreen = RectF()
    private val tmpMove = RectF()
    private val tmpResize = RectF()
    private val tmpViewPt = PointF()

    private var touchTarget: GestureTarget = GestureTarget.NONE
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchStartWinX = 0f
    private var touchStartWinY = 0f
    private var touchStartWinW = 0.66f

    private val dragLockThresholdMs = 300L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_vision)
        hideSystemBars()

        visionView = findViewById(R.id.visionView)
        btnMode = findViewById(R.id.btnMode)
        btnCinema = findViewById(R.id.btnCinema)
        btnCamFlip = findViewById(R.id.btnCamFlip)
        btnLock = findViewById(R.id.btnLock)
        btnPointer = findViewById(R.id.btnPointer)
        btnGlass = findViewById(R.id.btnGlass)

        val server = intent.getStringExtra("server") ?: "192.168.43.100:8765"
        state.vrStereoMode = intent.getBooleanExtra("vr_mode", false)
        state.useFrontCamera = intent.getBooleanExtra("front_cam", true)
        state.cinemaMode = intent.getBooleanExtra("cinema", false)
        val gyroEnabled = intent.getBooleanExtra("gyro_enabled", true)
        state.headLockEnabled = !gyroEnabled
        state.trackpadMode = intent.getBooleanExtra("trackpad_mode", true)
        visionView.state = state

        updateHudLabels()
        bindControls()

        headTracker = HeadTracker(this) { yaw, pitch ->
            if (!state.headLockEnabled) {
                state.headYawDeg = yaw
                state.headPitchDeg = pitch
                visionView.postInvalidate()
            }
        }

        handTracker = HandTracker(
            context = this,
            onResult = { snap ->
                state.hand = snap
                processHandGesture(snap)
                visionView.postInvalidate()
            },
            onStatus = { status ->
                state.handStatus = status
                visionView.postInvalidate()
            }
        )

        streamClient = PcStreamClient(
            serverAddress = server,
            onFrame = { bmp, fps ->
                state.pcFrame = bmp
                state.streamFps = fps
                visionView.postInvalidate()
            },
            onMeta = { w, h ->
                state.pcWidth = w
                state.pcHeight = h
                state.winAspect = (w.toFloat() / h.toFloat()).coerceIn(0.6f, 3.0f)
            },
            onStatus = { connected, text ->
                state.isConnected = connected
                state.connectionStatus = text
                visionView.postInvalidate()
            }
        )
        streamClient?.start()

        visionView.onScreenTouch = { action, nx, ny ->
            handleDirectTouch(action, nx, ny)
        }

        startCameraIfPermitted()
    }

    private fun bindControls() {
        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<TextView>(R.id.btnRecenter).setOnClickListener {
            headTracker?.recenter()
            state.recenterWindow()
            visionView.invalidate()
        }

        btnPointer.setOnClickListener {
            state.trackpadMode = !state.trackpadMode
            updateHudLabels()
            visionView.invalidate()
        }

        btnGlass.setOnClickListener {
            state.cycleOpacity()
            updateHudLabels()
            visionView.invalidate()
        }

        btnLock.setOnClickListener {
            state.headLockEnabled = !state.headLockEnabled
            if (state.headLockEnabled) {
                state.headYawDeg = 0f
                state.headPitchDeg = 0f
            } else {
                headTracker?.recenter()
            }
            updateHudLabels()
            visionView.invalidate()
        }

        btnMode.setOnClickListener {
            state.vrStereoMode = !state.vrStereoMode
            updateHudLabels()
            visionView.invalidate()
        }

        btnCinema.setOnClickListener {
            state.cinemaMode = !state.cinemaMode
            updateHudLabels()
            visionView.invalidate()
        }

        btnCamFlip.setOnClickListener {
            state.useFrontCamera = !state.useFrontCamera
            updateHudLabels()
            bindCamera()
        }

        findViewById<TextView>(R.id.btnSmaller).setOnClickListener {
            state.adjustWindowSize(-0.08f)
            visionView.invalidate()
        }

        findViewById<TextView>(R.id.btnBigger).setOnClickListener {
            state.adjustWindowSize(+0.08f)
            visionView.invalidate()
        }

        findViewById<TextView>(R.id.btnScrollUp).setOnClickListener {
            streamClient?.sendScroll(3f)
        }

        findViewById<TextView>(R.id.btnScrollDown).setOnClickListener {
            streamClient?.sendScroll(-3f)
        }
    }

    private fun updateHudLabels() {
        btnMode.text = if (state.vrStereoMode) "VR" else "AR"
        btnCinema.text = if (state.cinemaMode) "Cinema" else "Room"
        btnCamFlip.text = if (state.useFrontCamera) "Front" else "Back"
        btnGlass.text = "${(state.windowOpacity * 100).toInt()}%"
        if (state.trackpadMode) {
            btnPointer.text = "Track"
            btnPointer.setTextColor(Color.parseColor("#38BDF8"))
        } else {
            btnPointer.text = "Direct"
            btnPointer.setTextColor(Color.parseColor("#FBBF24"))
        }
        if (state.headLockEnabled) {
            btnLock.text = "Fixed"
            btnLock.setTextColor(Color.parseColor("#FBBF24"))
        } else {
            btnLock.text = "Smooth"
            btnLock.setTextColor(Color.parseColor("#22C55E"))
        }
    }

    private fun vibrateClick(strong: Boolean = false) {
        visionView.post {
            val flag = if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            visionView.performHapticFeedback(flag)
        }
    }

    private fun processHandGesture(snap: HandSnapshot) {
        if (!snap.detected) {
            if (state.isDraggingPc) {
                streamClient?.sendUp(0.5f, 0.5f)
            }
            state.wasPinching = false
            state.wasRightPinching = false
            state.isDraggingPc = false
            state.dragHoldProgress = 0f
            state.activeTarget = GestureTarget.NONE
            return
        }

        visionView.mapHandCursorToPointer(snap.cursorX, snap.cursorY, state, tmpViewPt)
        val cx = tmpViewPt.x
        val cy = tmpViewPt.y
        state.virtualCursorX = cx
        state.virtualCursorY = cy

        visionView.computeNormalizedWindowRect(state, tmpScreen, tmpMove, tmpResize)

        val moveHit = RectF(tmpMove).apply { inset(-0.04f, -0.05f) }
        val resizeHit = RectF(tmpResize).apply { inset(-0.05f, -0.05f) }

        // Peace sign air scroll
        if (snap.isScrollPose) {
            if (state.isDraggingPc) {
                streamClient?.sendUp(0.5f, 0.5f)
                state.isDraggingPc = false
            }
            if (kotlin.math.abs(snap.scrollDelta) > 0.08f) {
                streamClient?.sendScroll(snap.scrollDelta)
            }
            state.dragHoldProgress = 0f
            state.activeTarget = GestureTarget.NONE
            state.wasPinching = false
            state.wasRightPinching = false
            return
        }

        // Thumb + Middle pinch -> Right click
        if (snap.isRightPinching && !state.wasRightPinching) {
            if (tmpScreen.contains(cx, cy) && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                streamClient?.sendRightClick(px, py)
                state.triggerClickFlash(cx, cy, rightClick = true)
                vibrateClick(strong = true)
            }
            state.wasRightPinching = true
            return
        }
        state.wasRightPinching = snap.isRightPinching

        val now = SystemClock.elapsedRealtime()

        if (snap.isPinching && !state.wasPinching) {
            state.pinchStartTimeMs = now
            state.isDraggingPc = false
            state.dragHoldProgress = 0f
            state.dragStartCursorX = cx
            state.dragStartCursorY = cy
            state.dragStartWinX = state.winOffsetX
            state.dragStartWinY = state.winOffsetY
            state.dragStartWinW = state.winWidthFrac

            when {
                resizeHit.contains(cx, cy) -> state.activeTarget = GestureTarget.RESIZE_HANDLE
                moveHit.contains(cx, cy) -> state.activeTarget = GestureTarget.MOVE_BAR
                tmpScreen.contains(cx, cy) -> state.activeTarget = GestureTarget.PC_SCREEN
                else -> state.activeTarget = GestureTarget.NONE
            }
        } else if (snap.isPinching && state.wasPinching) {
            when (state.activeTarget) {
                GestureTarget.MOVE_BAR -> {
                    state.winOffsetX = (state.dragStartWinX + (cx - state.dragStartCursorX)).coerceIn(-0.45f, 0.45f)
                    state.winOffsetY = (state.dragStartWinY + (cy - state.dragStartCursorY)).coerceIn(-0.42f, 0.42f)
                }
                GestureTarget.RESIZE_HANDLE -> {
                    val deltaW = (cx - state.dragStartCursorX) * 1.55f
                    state.winWidthFrac = (state.dragStartWinW + deltaW).coerceIn(0.32f, 0.94f)
                }
                GestureTarget.PC_SCREEN -> {
                    if (tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                        val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                        val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                        val heldMs = now - state.pinchStartTimeMs
                        val moved = kotlin.math.hypot(
                            (cx - state.dragStartCursorX).toDouble(),
                            (cy - state.dragStartCursorY).toDouble()
                        )
                        if (!state.isDraggingPc) {
                            state.dragHoldProgress = (heldMs.toFloat() / dragLockThresholdMs.toFloat()).coerceIn(0f, 1f)
                            if (heldMs >= dragLockThresholdMs || moved > 0.035) {
                                state.isDraggingPc = true
                                state.dragHoldProgress = 1f
                                // Anchor drag start cleanly at original pinch point
                                val ax = ((state.dragStartCursorX - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                                val ay = ((state.dragStartCursorY - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                                streamClient?.sendDown(ax, ay)
                                vibrateClick(strong = true)
                            }
                        } else {
                            streamClient?.sendMove(px, py)
                        }
                    }
                }
                GestureTarget.NONE -> Unit
            }
        } else if (!snap.isPinching && state.wasPinching) {
            if (state.activeTarget == GestureTarget.PC_SCREEN && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                if (state.isDraggingPc) {
                    streamClient?.sendUp(px, py)
                } else {
                    val ax = ((state.dragStartCursorX - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val ay = ((state.dragStartCursorY - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendClick(ax, ay)
                    state.triggerClickFlash(state.dragStartCursorX, state.dragStartCursorY, rightClick = false)
                    vibrateClick(strong = false)
                }
            }
            state.isDraggingPc = false
            state.dragHoldProgress = 0f
            state.activeTarget = GestureTarget.NONE
        } else {
            state.dragHoldProgress = 0f
            if (tmpScreen.contains(cx, cy) && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                streamClient?.sendMove(px, py)
            }
        }

        state.wasPinching = snap.isPinching
    }

    private fun handleDirectTouch(action: Int, nx: Float, ny: Float) {
        visionView.computeNormalizedWindowRect(state, tmpScreen, tmpMove, tmpResize)
        val moveHit = RectF(tmpMove).apply { inset(-0.04f, -0.04f) }
        val resizeHit = RectF(tmpResize).apply { inset(-0.05f, -0.05f) }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = nx
                touchStartY = ny
                touchStartWinX = state.winOffsetX
                touchStartWinY = state.winOffsetY
                touchStartWinW = state.winWidthFrac

                touchTarget = when {
                    resizeHit.contains(nx, ny) -> GestureTarget.RESIZE_HANDLE
                    moveHit.contains(nx, ny) -> GestureTarget.MOVE_BAR
                    tmpScreen.contains(nx, ny) -> {
                        val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                        val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                        streamClient?.sendDown(px, py)
                        state.triggerClickFlash(nx, ny, rightClick = false)
                        GestureTarget.PC_SCREEN
                    }
                    else -> GestureTarget.NONE
                }
                state.activeTarget = touchTarget
                visionView.invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                when (touchTarget) {
                    GestureTarget.MOVE_BAR -> {
                        state.winOffsetX = (touchStartWinX + (nx - touchStartX)).coerceIn(-0.45f, 0.45f)
                        state.winOffsetY = (touchStartWinY + (ny - touchStartY)).coerceIn(-0.42f, 0.42f)
                        visionView.invalidate()
                    }
                    GestureTarget.RESIZE_HANDLE -> {
                        val deltaW = (nx - touchStartX) * 1.55f
                        state.winWidthFrac = (touchStartWinW + deltaW).coerceIn(0.32f, 0.94f)
                        visionView.invalidate()
                    }
                    GestureTarget.PC_SCREEN -> {
                        if (tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                            val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                            val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                            streamClient?.sendMove(px, py)
                        }
                    }
                    GestureTarget.NONE -> Unit
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (touchTarget == GestureTarget.PC_SCREEN && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                    val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendUp(px, py)
                }
                touchTarget = GestureTarget.NONE
                state.activeTarget = GestureTarget.NONE
                visionView.invalidate()
            }
        }
    }

    private fun startCameraIfPermitted() {
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            state.handStatus = "No camera permission"
            return
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCamera()
            } catch (t: Throwable) {
                Log.e("VisionActivity", "Camera init failed", t)
                state.handStatus = "Camera failed"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val selector = if (state.useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        val resSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(resSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        analysis.setAnalyzer(camExecutor) { proxy ->
            processCameraFrame(proxy)
        }

        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, selector, analysis)
        } catch (t: Throwable) {
            Log.e("VisionActivity", "Camera bind failed", t)
            state.handStatus = "Camera unavailable"
        }
    }

    private fun processCameraFrame(proxy: ImageProxy) {
        try {
            val rawBmp = proxy.toBitmap()
            val rot = proxy.imageInfo.rotationDegrees
            val matrix = Matrix().apply {
                if (rot != 0) postRotate(rot.toFloat())
                if (state.useFrontCamera) postScale(-1f, 1f)
            }
            val upright = Bitmap.createBitmap(
                rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, false
            )
            if (upright !== rawBmp) {
                rawBmp.recycle()
            }

            state.cameraFrame = upright
            handTracker?.processFrame(upright)
            visionView.postInvalidate()
        } catch (t: Throwable) {
            Log.e("VisionActivity", "Frame conversion error", t)
        } finally {
            proxy.close()
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        val displayRot = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            display?.rotation ?: android.view.Surface.ROTATION_90
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
        headTracker?.setDisplayRotation(displayRot)
        headTracker?.start()
    }

    override fun onPause() {
        headTracker?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        streamClient?.stop()
        handTracker?.close()
        cameraProvider?.unbindAll()
        camExecutor.shutdownNow()
        super.onDestroy()
    }
}
