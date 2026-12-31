package com.pcvision.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Bundle
import android.util.Log
import android.util.Size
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

    private val state = VrControlState()
    private val camExecutor = Executors.newSingleThreadExecutor()

    private var streamClient: PcStreamClient? = null
    private var handTracker: HandTracker? = null
    private var headTracker: HeadTracker? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val tmpScreen = RectF()
    private val tmpMove = RectF()
    private val tmpResize = RectF()
    private var lastTouchOnPc = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_vision)
        hideSystemBars()

        visionView = findViewById(R.id.visionView)
        btnMode = findViewById(R.id.btnMode)
        btnCinema = findViewById(R.id.btnCinema)
        btnCamFlip = findViewById(R.id.btnCamFlip)

        val server = intent.getStringExtra("server") ?: "192.168.1.5:8765"
        state.vrStereoMode = intent.getBooleanExtra("vr_mode", false)
        state.useFrontCamera = intent.getBooleanExtra("front_cam", true)
        state.cinemaMode = intent.getBooleanExtra("cinema", false)
        visionView.state = state

        updateHudLabels()
        bindControls()

        // Head tracking (virtual gyro safe)
        headTracker = HeadTracker(this) { yaw, pitch ->
            state.headYawDeg = yaw
            state.headPitchDeg = pitch
            visionView.postInvalidate()
        }
        if (headTracker?.hasSensor == false) {
            state.headYawDeg = 0f
            state.headPitchDeg = 0f
        }

        // MediaPipe Hand Tracking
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

        // WebSocket PC Screen Stream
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

        // Direct touch fallback (lets you test clicking PC even without hand in frame)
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

        findViewById<TextView>(R.id.btnScrollUp).setOnClickListener {
            streamClient?.sendScroll(3)
        }

        findViewById<TextView>(R.id.btnScrollDown).setOnClickListener {
            streamClient?.sendScroll(-3)
        }
    }

    private fun updateHudLabels() {
        btnMode.text = if (state.vrStereoMode) "VR" else "AR"
        btnCinema.text = if (state.cinemaMode) "Cinema" else "Room"
        btnCamFlip.text = if (state.useFrontCamera) "Front" else "Back"
    }

    private fun processHandGesture(snap: HandSnapshot) {
        if (!snap.detected) {
            if (state.wasPinching && state.activeTarget == GestureTarget.PC_SCREEN) {
                streamClient?.sendUp(0.5f, 0.5f)
            }
            state.wasPinching = false
            state.activeTarget = GestureTarget.NONE
            return
        }

        visionView.computeNormalizedWindowRect(state, tmpScreen, tmpMove, tmpResize)
        val cx = snap.cursorX
        val cy = snap.cursorY

        // Pad hit boxes slightly for comfortable hand interaction
        val moveHit = RectF(tmpMove).apply { inset(-0.03f, -0.04f) }
        val resizeHit = RectF(tmpResize).apply { inset(-0.04f, -0.04f) }

        if (snap.isPinching && !state.wasPinching) {
            // Pinch just started
            state.dragStartCursorX = cx
            state.dragStartCursorY = cy
            state.dragStartWinX = state.winOffsetX
            state.dragStartWinY = state.winOffsetY
            state.dragStartWinW = state.winWidthFrac

            when {
                resizeHit.contains(cx, cy) -> state.activeTarget = GestureTarget.RESIZE_HANDLE
                moveHit.contains(cx, cy) -> state.activeTarget = GestureTarget.MOVE_BAR
                tmpScreen.contains(cx, cy) -> {
                    state.activeTarget = GestureTarget.PC_SCREEN
                    val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendDown(px, py)
                }
                else -> state.activeTarget = GestureTarget.NONE
            }
        } else if (snap.isPinching && state.wasPinching) {
            // Holding pinch
            when (state.activeTarget) {
                GestureTarget.MOVE_BAR -> {
                    state.winOffsetX = (state.dragStartWinX + (cx - state.dragStartCursorX)).coerceIn(-0.45f, 0.45f)
                    state.winOffsetY = (state.dragStartWinY + (cy - state.dragStartCursorY)).coerceIn(-0.40f, 0.40f)
                }
                GestureTarget.RESIZE_HANDLE -> {
                    val deltaW = (cx - state.dragStartCursorX) * 1.6f
                    state.winWidthFrac = (state.dragStartWinW + deltaW).coerceIn(0.32f, 0.92f)
                }
                GestureTarget.PC_SCREEN -> {
                    if (tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                        val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                        val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                        streamClient?.sendMove(px, py)
                    }
                }
                GestureTarget.NONE -> Unit
            }
        } else if (!snap.isPinching && state.wasPinching) {
            // Pinch released
            if (state.activeTarget == GestureTarget.PC_SCREEN && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                streamClient?.sendUp(px, py)
            }
            state.activeTarget = GestureTarget.NONE
        } else {
            // Hovering PC screen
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
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (tmpScreen.contains(nx, ny) && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                    lastTouchOnPc = true
                    val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendDown(px, py)
                } else {
                    lastTouchOnPc = false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (lastTouchOnPc && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                    val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendMove(px, py)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (lastTouchOnPc && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                    val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendUp(px, py)
                }
                lastTouchOnPc = false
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
