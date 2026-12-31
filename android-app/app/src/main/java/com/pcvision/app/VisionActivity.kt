package com.pcvision.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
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
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

class VisionActivity : AppCompatActivity() {

    private lateinit var visionView: VisionOverlayView
    private lateinit var tvTopPill: TextView
    private lateinit var panelEnvs: View
    private lateinit var panelSettings: View
    private lateinit var panelShortcuts: View
    private lateinit var dockShortcuts: TextView
    private lateinit var dockEnvs: TextView
    private lateinit var dockSettings: TextView
    private lateinit var tvBlendVal: TextView
    private lateinit var tvOpacityVal: TextView

    private val state = VrControlState()
    private val camExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

    private var streamClient: PcStreamClient? = null
    private var handTracker: HandTracker? = null
    private var headTracker: HeadTracker? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val tmpScreen = RectF()
    private val tmpViewPt = PointF()

    private var touchAction: WindowBarAction = WindowBarAction.NONE
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchStartWinX = 0.03f
    private var touchStartWinY = -0.02f
    private var touchStartWinW = 0.68f

    private var lastHandAction: WindowBarAction = WindowBarAction.NONE
    private val dragLockThresholdMs = 320L
    private val dwellClickThresholdMs = 800L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) {
                state.batteryPercent = (level * 100) / scale
            }
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 320)
            state.tempCelsius = tempTenths / 10f
            updateTopPill()
        }
    }

    private val statusTick = object : Runnable {
        override fun run() {
            state.timeText = clockFormat.format(Date())
            updateTopPill()
            processGazeDwell()
            mainHandler.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_vision)
        hideSystemBars()

        visionView = findViewById(R.id.visionView)
        tvTopPill = findViewById(R.id.tvTopPill)
        panelEnvs = findViewById(R.id.panelEnvs)
        panelSettings = findViewById(R.id.panelSettings)
        panelShortcuts = findViewById(R.id.panelShortcuts)
        dockShortcuts = findViewById(R.id.dockShortcuts)
        dockEnvs = findViewById(R.id.dockEnvs)
        dockSettings = findViewById(R.id.dockSettings)
        tvBlendVal = findViewById(R.id.tvBlendVal)
        tvOpacityVal = findViewById(R.id.tvOpacityVal)

        val server = intent.getStringExtra("server") ?: "192.168.43.100:8765"
        state.vrStereoMode = intent.getBooleanExtra("vr_mode", false)
        state.useFrontCamera = intent.getBooleanExtra("front_cam", true)
        if (intent.getBooleanExtra("cinema", false)) {
            state.selectEnvironment(VirtualEnv.MOON)
            state.envBlend = 1f
        }
        val gyroEnabled = intent.getBooleanExtra("gyro_enabled", true)
        state.headLockEnabled = !gyroEnabled
        state.trackpadMode = intent.getBooleanExtra("trackpad_mode", true)
        state.winOffsetX = if (state.vrStereoMode) 0f else 0.03f
        state.timeText = clockFormat.format(Date())
        visionView.state = state

        bindDockAndPanels()
        refreshPanelsUi()
        updateTopPill()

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
                if (state.handTrackingEnabled) {
                    processHandGesture(snap)
                }
                visionView.postInvalidate()
            },
            onStatus = { status ->
                state.handStatus = status
                runOnUiThread { updateTopPill() }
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
                runOnUiThread { updateTopPill() }
                visionView.postInvalidate()
            }
        )
        streamClient?.start()

        visionView.onScreenTouch = { action, nx, ny ->
            handleDirectTouch(action, nx, ny)
        }

        startCameraIfPermitted()
    }

    private fun bindDockAndPanels() {
        dockShortcuts.setOnClickListener { togglePanel(ActivePanel.SHORTCUTS) }
        dockEnvs.setOnClickListener { togglePanel(ActivePanel.ENVIRONMENTS) }
        dockSettings.setOnClickListener { togglePanel(ActivePanel.SETTINGS) }
        findViewById<TextView>(R.id.dockExit).setOnClickListener { finish() }

        // Environment panel
        findViewById<TextView>(R.id.envLake).setOnClickListener {
            state.selectEnvironment(VirtualEnv.LAKE); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.envMoon).setOnClickListener {
            state.selectEnvironment(VirtualEnv.MOON); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.envDunes).setOnClickListener {
            state.selectEnvironment(VirtualEnv.DUNES); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.envReal).setOnClickListener {
            state.selectEnvironment(VirtualEnv.REAL); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.btnBlendMinus).setOnClickListener {
            state.adjustEnvBlend(-0.20f); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.btnBlendPlus).setOnClickListener {
            state.adjustEnvBlend(+0.20f); refreshPanelsUi(); visionView.invalidate()
        }

        // Settings panel switches
        findViewById<MaterialSwitch>(R.id.swSetGaze).apply {
            isChecked = state.gazeToSelect
            setOnCheckedChangeListener { _, checked -> state.gazeToSelect = checked; state.dwellProgress = 0f }
        }
        findViewById<MaterialSwitch>(R.id.swSetVolume).apply {
            isChecked = state.volumeKeyClick
            setOnCheckedChangeListener { _, checked -> state.volumeKeyClick = checked }
        }
        findViewById<MaterialSwitch>(R.id.swSetHand).apply {
            isChecked = state.handTrackingEnabled
            setOnCheckedChangeListener { _, checked -> state.handTrackingEnabled = checked }
        }
        findViewById<MaterialSwitch>(R.id.swSetTrackpad).apply {
            isChecked = state.trackpadMode
            setOnCheckedChangeListener { _, checked -> state.trackpadMode = checked }
        }
        findViewById<MaterialSwitch>(R.id.swSetZoom).apply {
            isChecked = state.zoomLensEnabled
            setOnCheckedChangeListener { _, checked -> state.zoomLensEnabled = checked }
        }
        findViewById<MaterialSwitch>(R.id.swSetGyro).apply {
            isChecked = !state.headLockEnabled
            setOnCheckedChangeListener { _, checked ->
                state.headLockEnabled = !checked
                if (state.headLockEnabled) {
                    state.headYawDeg = 0f
                    state.headPitchDeg = 0f
                } else {
                    headTracker?.recenter()
                }
            }
        }
        findViewById<MaterialSwitch>(R.id.swSetFrontCam).apply {
            isChecked = state.useFrontCamera
            setOnCheckedChangeListener { _, checked ->
                state.useFrontCamera = checked
                bindCamera()
            }
        }
        findViewById<MaterialSwitch>(R.id.swSetVr).apply {
            isChecked = state.vrStereoMode
            setOnCheckedChangeListener { _, checked ->
                state.vrStereoMode = checked
                state.recenterWindow()
                visionView.invalidate()
            }
        }
        findViewById<TextView>(R.id.btnOpacityMinus).setOnClickListener {
            state.adjustOpacity(-0.10f); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.btnOpacityPlus).setOnClickListener {
            state.adjustOpacity(+0.10f); refreshPanelsUi(); visionView.invalidate()
        }
        findViewById<TextView>(R.id.btnSetRecenter).setOnClickListener {
            headTracker?.recenter()
            state.recenterWindow()
            togglePanel(ActivePanel.NONE)
            visionView.invalidate()
        }

        // Shortcuts panel
        findViewById<TextView>(R.id.btnKeyRightClick).setOnClickListener {
            performPcRightClickAtCursor()
            togglePanel(ActivePanel.NONE)
        }
        findViewById<TextView>(R.id.btnKeyDoubleClick).setOnClickListener {
            performPcDoubleClickAtCursor()
            togglePanel(ActivePanel.NONE)
        }
        findViewById<TextView>(R.id.btnKeySpace).setOnClickListener { streamClient?.sendKey("space") }
        findViewById<TextView>(R.id.btnKeyEnter).setOnClickListener { streamClient?.sendKey("enter") }
        findViewById<TextView>(R.id.btnKeyEsc).setOnClickListener { streamClient?.sendKey("escape") }
        findViewById<TextView>(R.id.btnKeyBack).setOnClickListener { streamClient?.sendKey("backspace") }
        val etType = findViewById<EditText>(R.id.etQuickType)
        findViewById<TextView>(R.id.btnSendText).setOnClickListener {
            val txt = etType.text?.toString().orEmpty()
            if (txt.isNotEmpty()) {
                streamClient?.sendText(txt)
                etType.setText("")
            }
        }
    }

    private fun togglePanel(target: ActivePanel) {
        state.activePanel = if (state.activePanel == target) ActivePanel.NONE else target
        refreshPanelsUi()
    }

    private fun refreshPanelsUi() {
        panelShortcuts.visibility = if (state.activePanel == ActivePanel.SHORTCUTS) View.VISIBLE else View.GONE
        panelEnvs.visibility = if (state.activePanel == ActivePanel.ENVIRONMENTS) View.VISIBLE else View.GONE
        panelSettings.visibility = if (state.activePanel == ActivePanel.SETTINGS) View.VISIBLE else View.GONE

        dockShortcuts.alpha = if (state.activePanel == ActivePanel.SHORTCUTS) 1f else 0.72f
        dockEnvs.alpha = if (state.activePanel == ActivePanel.ENVIRONMENTS) 1f else 0.72f
        dockSettings.alpha = if (state.activePanel == ActivePanel.SETTINGS) 1f else 0.72f

        tvBlendVal.text = "${(state.envBlend * 100).toInt()}%"
        tvOpacityVal.text = "${(state.windowOpacity * 100).toInt()}%"

        fun styleEnv(id: Int, env: VirtualEnv, baseLabel: String) {
            val tv = findViewById<TextView>(id)
            val active = state.selectedEnv == env
            tv.text = if (active) "• $baseLabel" else baseLabel
            tv.setTextColor(if (active) Color.parseColor("#38BDF8") else Color.parseColor("#E2E8F0"))
        }
        styleEnv(R.id.envLake, VirtualEnv.LAKE, "Lake")
        styleEnv(R.id.envMoon, VirtualEnv.MOON, "Moon")
        styleEnv(R.id.envDunes, VirtualEnv.DUNES, "Dunes")
        styleEnv(R.id.envReal, VirtualEnv.REAL, "Real world")
    }

    private fun updateTopPill() {
        val status = when {
            state.isThermalHot -> "COOL DOWN!"
            state.handTrackingEnabled && state.hand.detected -> {
                if (state.isDraggingPc) "Dragging" else state.hand.gestureLabel
            }
            !state.isConnected -> "No PC"
            else -> state.handStatus
        }
        val tempStr = String.format(Locale.US, "%.0f°C", state.tempCelsius)
        tvTopPill.text = "${state.timeText}  •  ${state.batteryPercent}%  •  $tempStr  •  $status"
        tvTopPill.setTextColor(
            when {
                state.isThermalHot -> Color.parseColor("#F87171")
                state.isThermalWarm -> Color.parseColor("#FBBF24")
                else -> Color.parseColor("#E5E7EB")
            }
        )
    }

    private fun vibrateClick(strong: Boolean = false) {
        visionView.post {
            val flag = if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            visionView.performHapticFeedback(flag)
        }
    }

    /**
     * Effortless 1-hand clicking: Volume Up = Left Click, Volume Down = Right Click!
     * Aim with hand/finger OR gaze center dot, press Volume button -> ZERO slip!
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (state.volumeKeyClick) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                performPcClickAtCursor()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                performPcRightClickAtCursor()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun performPcClickAtCursor() {
        visionView.getNormalizedScreenRect(state, tmpScreen)
        val cx = state.virtualCursorX
        val cy = state.virtualCursorY
        if (tmpScreen.contains(cx, cy) && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
            val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
            val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
            streamClient?.sendClick(px, py)
            state.triggerClickFlash(cx, cy, rightClick = false)
            vibrateClick(strong = false)
        }
    }

    private fun performPcRightClickAtCursor() {
        visionView.getNormalizedScreenRect(state, tmpScreen)
        val cx = state.virtualCursorX
        val cy = state.virtualCursorY
        if (tmpScreen.contains(cx, cy) && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
            val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
            val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
            streamClient?.sendRightClick(px, py)
            state.triggerClickFlash(cx, cy, rightClick = true)
            vibrateClick(strong = true)
        }
    }

    private fun performPcDoubleClickAtCursor() {
        visionView.getNormalizedScreenRect(state, tmpScreen)
        val cx = state.virtualCursorX
        val cy = state.virtualCursorY
        if (tmpScreen.contains(cx, cy) && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
            val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
            val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
            streamClient?.sendDoubleClick(px, py)
            state.triggerClickFlash(cx, cy, rightClick = false)
            vibrateClick(strong = true)
        }
    }

    /**
     * Gaze-to-Select / Dwell Auto-Click:
     * Hold cursor steady on the PC screen for ~0.8s without pinching -> auto left click!
     */
    private fun processGazeDwell() {
        if (!state.gazeToSelect || state.activePanel != ActivePanel.NONE ||
            state.isDraggingPc || state.hand.isPinching || state.hand.isScrollPose
        ) {
            state.dwellProgress = 0f
            state.dwellStartMs = 0L
            return
        }

        // If no hand detected, center of view acts as gaze pointer (head-aim!)
        if (!state.handTrackingEnabled || !state.hand.detected) {
            state.virtualCursorX = 0.5f
            state.virtualCursorY = 0.5f
        }

        visionView.getNormalizedScreenRect(state, tmpScreen)
        val cx = state.virtualCursorX
        val cy = state.virtualCursorY
        if (!tmpScreen.contains(cx, cy)) {
            state.dwellProgress = 0f
            state.dwellStartMs = 0L
            state.dwellFired = false
            return
        }

        val moved = hypot((cx - state.dwellAnchorX).toDouble(), (cy - state.dwellAnchorY).toDouble())
        val now = SystemClock.elapsedRealtime()
        if (state.dwellStartMs == 0L || moved > 0.025) {
            state.dwellAnchorX = cx
            state.dwellAnchorY = cy
            state.dwellStartMs = now
            state.dwellProgress = 0f
            state.dwellFired = false
        } else if (!state.dwellFired) {
            val p = ((now - state.dwellStartMs).toFloat() / dwellClickThresholdMs.toFloat()).coerceIn(0f, 1f)
            state.dwellProgress = p
            if (p >= 1f) {
                state.dwellFired = true
                state.dwellProgress = 0f
                performPcClickAtCursor()
            }
        }
        visionView.postInvalidate()
    }

    private fun runWindowBarAction(action: WindowBarAction) {
        when (action) {
            WindowBarAction.CLOSE -> finish()
            WindowBarAction.BACK -> streamClient?.sendKey("escape")
            WindowBarAction.RECENTER -> {
                headTracker?.recenter()
                state.recenterWindow()
            }
            WindowBarAction.SMALLER -> state.adjustWindowSize(-0.07f)
            WindowBarAction.BIGGER -> state.adjustWindowSize(+0.07f)
            WindowBarAction.SCROLL_DOWN -> streamClient?.sendScroll(-3f)
            WindowBarAction.SCROLL_UP -> streamClient?.sendScroll(3f)
            else -> Unit
        }
        vibrateClick(strong = false)
        visionView.postInvalidate()
    }

    private fun processHandGesture(snap: HandSnapshot) {
        if (state.activePanel != ActivePanel.NONE) return
        if (!snap.detected) {
            if (state.isDraggingPc) streamClient?.sendUp(0.5f, 0.5f)
            state.wasPinching = false
            state.wasRightPinching = false
            state.isDraggingPc = false
            state.dragHoldProgress = 0f
            state.activeTarget = GestureTarget.NONE
            lastHandAction = WindowBarAction.NONE
            return
        }

        visionView.mapHandCursorToPointer(snap.cursorX, snap.cursorY, state, tmpViewPt)
        val cx = tmpViewPt.x
        val cy = tmpViewPt.y
        state.virtualCursorX = cx
        state.virtualCursorY = cy

        visionView.getNormalizedScreenRect(state, tmpScreen)

        if (snap.isScrollPose) {
            if (state.isDraggingPc) {
                streamClient?.sendUp(0.5f, 0.5f)
                state.isDraggingPc = false
            }
            if (abs(snap.scrollDelta) > 0.08f) streamClient?.sendScroll(snap.scrollDelta)
            state.dragHoldProgress = 0f
            state.activeTarget = GestureTarget.NONE
            state.wasPinching = false
            state.wasRightPinching = false
            return
        }

        if (snap.isRightPinching && !state.wasRightPinching) {
            performPcRightClickAtCursor()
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

            val hit = visionView.hitTestAction(cx, cy, state)
            lastHandAction = hit
            state.activeTarget = when (hit) {
                WindowBarAction.DRAG_BAR -> GestureTarget.MOVE_BAR
                WindowBarAction.RESIZE_ARC -> GestureTarget.RESIZE_HANDLE
                WindowBarAction.PC_SCREEN -> GestureTarget.PC_SCREEN
                else -> GestureTarget.NONE
            }
        } else if (snap.isPinching && state.wasPinching) {
            when (state.activeTarget) {
                GestureTarget.MOVE_BAR -> {
                    state.winOffsetX = (state.dragStartWinX + (cx - state.dragStartCursorX)).coerceIn(-0.42f, 0.42f)
                    state.winOffsetY = (state.dragStartWinY + (cy - state.dragStartCursorY)).coerceIn(-0.38f, 0.38f)
                }
                GestureTarget.RESIZE_HANDLE -> {
                    val deltaW = (cx - state.dragStartCursorX) * 1.55f
                    state.winWidthFrac = (state.dragStartWinW + deltaW).coerceIn(0.32f, 0.90f)
                }
                GestureTarget.PC_SCREEN -> {
                    if (tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                        val px = ((cx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                        val py = ((cy - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                        val heldMs = now - state.pinchStartTimeMs
                        val moved = hypot((cx - state.dragStartCursorX).toDouble(), (cy - state.dragStartCursorY).toDouble())
                        if (!state.isDraggingPc) {
                            state.dragHoldProgress = (heldMs.toFloat() / dragLockThresholdMs.toFloat()).coerceIn(0f, 1f)
                            if (heldMs >= dragLockThresholdMs || moved > 0.035) {
                                state.isDraggingPc = true
                                state.dragHoldProgress = 1f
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
            if (lastHandAction != WindowBarAction.NONE &&
                lastHandAction != WindowBarAction.PC_SCREEN &&
                lastHandAction != WindowBarAction.DRAG_BAR &&
                lastHandAction != WindowBarAction.RESIZE_ARC
            ) {
                runWindowBarAction(lastHandAction)
            } else if (state.activeTarget == GestureTarget.PC_SCREEN && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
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
            lastHandAction = WindowBarAction.NONE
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
        if (state.activePanel != ActivePanel.NONE) {
            if (action == MotionEvent.ACTION_DOWN) togglePanel(ActivePanel.NONE)
            return
        }
        visionView.getNormalizedScreenRect(state, tmpScreen)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = nx
                touchStartY = ny
                touchStartWinX = state.winOffsetX
                touchStartWinY = state.winOffsetY
                touchStartWinW = state.winWidthFrac
                state.virtualCursorX = nx
                state.virtualCursorY = ny

                touchAction = visionView.hitTestAction(nx, ny, state)
                when (touchAction) {
                    WindowBarAction.DRAG_BAR -> state.activeTarget = GestureTarget.MOVE_BAR
                    WindowBarAction.RESIZE_ARC -> state.activeTarget = GestureTarget.RESIZE_HANDLE
                    WindowBarAction.PC_SCREEN -> {
                        val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                        val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                        streamClient?.sendDown(px, py)
                        state.triggerClickFlash(nx, ny, rightClick = false)
                        state.activeTarget = GestureTarget.PC_SCREEN
                    }
                    WindowBarAction.NONE -> state.activeTarget = GestureTarget.NONE
                    else -> {
                        runWindowBarAction(touchAction)
                        state.activeTarget = GestureTarget.NONE
                    }
                }
                visionView.invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                state.virtualCursorX = nx
                state.virtualCursorY = ny
                when (touchAction) {
                    WindowBarAction.DRAG_BAR -> {
                        state.winOffsetX = (touchStartWinX + (nx - touchStartX)).coerceIn(-0.42f, 0.42f)
                        state.winOffsetY = (touchStartWinY + (ny - touchStartY)).coerceIn(-0.38f, 0.38f)
                    }
                    WindowBarAction.RESIZE_ARC -> {
                        val deltaW = (nx - touchStartX) * 1.55f
                        state.winWidthFrac = (touchStartWinW + deltaW).coerceIn(0.32f, 0.90f)
                    }
                    WindowBarAction.PC_SCREEN -> {
                        if (tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                            val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                            val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                            streamClient?.sendMove(px, py)
                        }
                    }
                    else -> Unit
                }
                visionView.invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (touchAction == WindowBarAction.PC_SCREEN && tmpScreen.width() > 0f && tmpScreen.height() > 0f) {
                    val px = ((nx - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
                    val py = ((ny - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
                    streamClient?.sendUp(px, py)
                }
                touchAction = WindowBarAction.NONE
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
            if (upright !== rawBmp) rawBmp.recycle()

            state.cameraFrame = upright
            if (state.handTrackingEnabled && !state.isThermalHot) {
                handTracker?.processFrame(upright)
            }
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
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        mainHandler.post(statusTick)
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
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Throwable) {
        }
        mainHandler.removeCallbacks(statusTick)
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
