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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import kotlin.math.hypot

class VisionActivity : AppCompatActivity() {

    private lateinit var visionView: VisionOverlayView
    private lateinit var tvBarWifi: TextView
    private lateinit var tvBarBattery: TextView
    private lateinit var tvBarDateTime: TextView
    private lateinit var btnPadLeft: TextView
    private lateinit var btnPadRight: TextView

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
    private val dateFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
    private val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

    private var streamClient: PcStreamClient? = null
    private var handTracker: HandTracker? = null
    private var headTracker: HeadTracker? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val tmpScreen = RectF()
    private val tmpViewPt = PointF()
    private val padLocation = IntArray(2)

    private var touchAction: WindowBarAction = WindowBarAction.NONE
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchStartAnchorYaw = 0f
    private var touchStartAnchorPitch = 0f
    private var touchStartWinW = 0.66f

    private var lastHandPinchOnL = false
    private var lastHandPinchOnR = false
    private var volUpDown = false
    private val dwellClickThresholdMs = 850L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) state.batteryPercent = (level * 100) / scale
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 320)
            state.tempCelsius = tempTenths / 10f
            updateTopBar()
        }
    }

    private val statusTick = object : Runnable {
        override fun run() {
            val now = Date()
            state.dateText = dateFormat.format(now)
            state.timeText = timeFormat.format(now)
            state.wifiStatus = readNetworkLabel()
            updateTopBar()
            processGazeDwell()
            mainHandler.postDelayed(this, 120L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_vision)
        hideSystemBars()

        visionView = findViewById(R.id.visionView)
        tvBarWifi = findViewById(R.id.tvBarWifi)
        tvBarBattery = findViewById(R.id.tvBarBattery)
        tvBarDateTime = findViewById(R.id.tvBarDateTime)
        btnPadLeft = findViewById(R.id.btnPadLeft)
        btnPadRight = findViewById(R.id.btnPadRight)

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
        visionView.state = state

        bindDockAndPanels()
        bindRightClickPads()
        refreshPanelsUi()
        updateTopBar()

        // World-Locked head tracking drives the center (+) aim over the PC screen!
        headTracker = HeadTracker(this) { yaw, pitch ->
            state.headYawDeg = yaw
            state.headPitchDeg = pitch
            if (!state.headLockEnabled) {
                updateMouseFromCenterAim()
                visionView.postInvalidateOnAnimation()
            }
        }
        state.sensorName = headTracker?.sensorName ?: "None"

        // Camera hand tracking ONLY triggers big [L] and [R] buttons on the right side!
        handTracker = HandTracker(
            context = this,
            onResult = { snap ->
                state.hand = snap
                if (state.handTriggerEnabled) {
                    processHandOnClickPads(snap)
                }
                visionView.postInvalidate()
            },
            onStatus = { status ->
                state.handStatus = status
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
                runOnUiThread { updateTopBar() }
                visionView.postInvalidate()
            }
        )
        streamClient?.start()

        visionView.onScreenTouch = { action, nx, ny ->
            handleDirectTouch(action, nx, ny)
        }

        startCameraIfPermitted()
    }

    /**
     * BIG [L] and [R] pads on right side:
     * Touch down on L -> mouse down at (+) aim (hold to drag with head!)
     * Touch up on L -> mouse up
     * Tap R -> Right click at (+) aim
     */
    private fun bindRightClickPads() {
        btnPadLeft.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    state.pressedL = true
                    refreshPadVisuals()
                    startLeftPressAtCrosshair()
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    state.pressedL = false
                    refreshPadVisuals()
                    releaseLeftPressAtCrosshair()
                    true
                }
                else -> true
            }
        }

        btnPadRight.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    state.pressedR = true
                    refreshPadVisuals()
                    rightClickAtCrosshair()
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    state.pressedR = false
                    refreshPadVisuals()
                    true
                }
                else -> true
            }
        }
    }

    private fun refreshPadVisuals() {
        runOnUiThread {
            val lHover = state.hoverL && !state.pressedL
            val rHover = state.hoverR && !state.pressedR
            btnPadLeft.setBackgroundResource(
                if (state.pressedL) R.drawable.bg_click_pad_active else R.drawable.bg_click_pad
            )
            btnPadRight.setBackgroundResource(
                if (state.pressedR) R.drawable.bg_click_pad_active else R.drawable.bg_click_pad
            )
            btnPadLeft.text = when {
                state.pressedL -> "L ●"
                lHover -> "L ○"
                else -> "L"
            }
            btnPadRight.text = when {
                state.pressedR -> "R ●"
                rHover -> "R ○"
                else -> "R"
            }
            btnPadLeft.setTextColor(if (lHover) Color.parseColor("#38BDF8") else Color.WHITE)
            btnPadRight.setTextColor(if (rHover) Color.parseColor("#FBBF24") else Color.WHITE)
            btnPadLeft.alpha = if (state.pressedL || lHover) 1f else 0.86f
            btnPadRight.alpha = if (state.pressedR || rHover) 1f else 0.86f
        }
    }

    private fun bindDockAndPanels() {
        dockShortcuts.setOnClickListener { togglePanel(ActivePanel.SHORTCUTS) }
        dockEnvs.setOnClickListener { togglePanel(ActivePanel.ENVIRONMENTS) }
        dockSettings.setOnClickListener { togglePanel(ActivePanel.SETTINGS) }
        dockExitClick()

        findViewById<TextView>(R.id.dockRecenter).setOnClickListener {
            state.pinWindowHere()
            vibrate(false)
            visionView.invalidate()
        }
        findViewById<TextView>(R.id.dockScrollUp).setOnClickListener {
            streamClient?.sendScroll(3f)
            vibrate(false)
        }
        findViewById<TextView>(R.id.dockScrollDown).setOnClickListener {
            streamClient?.sendScroll(-3f)
            vibrate(false)
        }

        // Environments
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

        // Settings switches
        findViewById<MaterialSwitch>(R.id.swSetWorldLock).apply {
            isChecked = !state.headLockEnabled
            setOnCheckedChangeListener { _, checked ->
                state.headLockEnabled = !checked
                if (checked) state.pinWindowHere()
                visionView.invalidate()
            }
        }
        findViewById<MaterialSwitch>(R.id.swSetFlipYaw).apply {
            isChecked = state.invertYaw
            setOnCheckedChangeListener { _, checked ->
                state.invertYaw = checked
                visionView.invalidate()
            }
        }
        findViewById<MaterialSwitch>(R.id.swSetHand).apply {
            isChecked = state.handTriggerEnabled
            setOnCheckedChangeListener { _, checked ->
                state.handTriggerEnabled = checked
                if (!checked) {
                    state.hoverL = false
                    state.hoverR = false
                    refreshPadVisuals()
                }
            }
        }
        findViewById<MaterialSwitch>(R.id.swSetGaze).apply {
            isChecked = state.gazeToSelect
            setOnCheckedChangeListener { _, checked -> state.gazeToSelect = checked; state.dwellProgress = 0f }
        }
        findViewById<MaterialSwitch>(R.id.swSetVolume).apply {
            isChecked = state.volumeKeyClick
            setOnCheckedChangeListener { _, checked -> state.volumeKeyClick = checked }
        }
        findViewById<MaterialSwitch>(R.id.swSetZoom).apply {
            isChecked = state.zoomLensEnabled
            setOnCheckedChangeListener { _, checked -> state.zoomLensEnabled = checked }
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
                state.recenterAll()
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
            state.pinWindowHere()
            togglePanel(ActivePanel.NONE)
            visionView.invalidate()
        }

        // Shortcuts
        findViewById<TextView>(R.id.btnKeyDoubleClick).setOnClickListener {
            doubleClickAtCrosshair()
            togglePanel(ActivePanel.NONE)
        }
        findViewById<TextView>(R.id.btnKeyPinHere).setOnClickListener {
            state.pinWindowHere()
            togglePanel(ActivePanel.NONE)
            visionView.invalidate()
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

    private fun dockExitClick() {
        findViewById<TextView>(R.id.dockExit).setOnClickListener { finish() }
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

        fun styleEnv(id: Int, env: VirtualEnv, label: String) {
            val tv = findViewById<TextView>(id)
            val active = state.selectedEnv == env
            tv.text = if (active) "• $label" else label
            tv.setTextColor(if (active) Color.parseColor("#38BDF8") else Color.parseColor("#E2E8F0"))
        }
        styleEnv(R.id.envLake, VirtualEnv.LAKE, "Lake")
        styleEnv(R.id.envMoon, VirtualEnv.MOON, "Moon")
        styleEnv(R.id.envDunes, VirtualEnv.DUNES, "Dunes")
        styleEnv(R.id.envReal, VirtualEnv.REAL, "Real world")
    }

    private fun readNetworkLabel(): String {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return "Offline"
            val caps = cm.getNetworkCapabilities(network) ?: return "Offline"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Hotspot/4G"
                else -> "Net"
            }
        } catch (_: Throwable) {
            "Net"
        }
    }

    private fun updateTopBar() {
        val pcState = if (state.isConnected) "PC ${state.streamFps}fps" else "No PC"
        val handTag = if (state.hand.detected) "Hand✓" else "Hand✗"
        val gyroTag = "${state.sensorName} ${state.headYawDeg.toInt()}°"
        tvBarWifi.text = "${state.wifiStatus}  •  $pcState  •  $handTag  •  $gyroTag"

        val tempStr = String.format(Locale.US, "%.0f°C", state.tempCelsius)
        tvBarBattery.text = if (state.isThermalHot) {
            "${state.batteryPercent}%  •  $tempStr HOT!"
        } else {
            "${state.batteryPercent}%  •  $tempStr"
        }
        tvBarBattery.setTextColor(
            when {
                state.isThermalHot -> Color.parseColor("#F87171")
                state.isThermalWarm -> Color.parseColor("#FBBF24")
                else -> Color.parseColor("#E2E8F0")
            }
        )
        tvBarDateTime.text = "${state.dateText}  •  ${state.timeText}"
    }

    private fun vibrate(strong: Boolean) {
        visionView.post {
            val flag = if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            visionView.performHapticFeedback(flag)
        }
    }

    // --- Center (+) Aim Helpers ---

    private fun getCrosshairPcCoords(): Pair<Float, Float>? {
        visionView.getNormalizedScreenRect(state, tmpScreen)
        if (tmpScreen.width() <= 0f || tmpScreen.height() <= 0f) return null
        if (!tmpScreen.contains(0.5f, 0.5f)) return null
        val px = ((0.5f - tmpScreen.left) / tmpScreen.width()).coerceIn(0f, 1f)
        val py = ((0.5f - tmpScreen.top) / tmpScreen.height()).coerceIn(0f, 1f)
        return px to py
    }

    private fun updateMouseFromCenterAim() {
        val coords = getCrosshairPcCoords() ?: return
        state.lastAimPcX = coords.first
        state.lastAimPcY = coords.second
        streamClient?.sendMove(coords.first, coords.second)
    }

    private fun startLeftPressAtCrosshair() {
        val coords = getCrosshairPcCoords() ?: return
        state.isDraggingPc = true
        streamClient?.sendDown(coords.first, coords.second)
        state.triggerClickFlash(0.5f, 0.5f, rightClick = false)
    }

    private fun releaseLeftPressAtCrosshair() {
        if (!state.isDraggingPc) return
        state.isDraggingPc = false
        val coords = getCrosshairPcCoords()
        if (coords != null) {
            streamClient?.sendUp(coords.first, coords.second)
        } else {
            streamClient?.sendUp(state.lastAimPcX.coerceIn(0f, 1f), state.lastAimPcY.coerceIn(0f, 1f))
        }
    }

    private fun rightClickAtCrosshair() {
        val coords = getCrosshairPcCoords() ?: return
        streamClient?.sendRightClick(coords.first, coords.second)
        state.triggerClickFlash(0.5f, 0.5f, rightClick = true)
    }

    private fun doubleClickAtCrosshair() {
        val coords = getCrosshairPcCoords() ?: return
        streamClient?.sendDoubleClick(coords.first, coords.second)
        state.triggerClickFlash(0.5f, 0.5f, rightClick = false)
        vibrate(true)
    }

    // --- Volume keys mirror big [L] (hold to drag!) & [R] ---
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (state.volumeKeyClick) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                if (!volUpDown) {
                    volUpDown = true
                    state.pressedL = true
                    refreshPadVisuals()
                    startLeftPressAtCrosshair()
                    vibrate(false)
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                state.pressedR = true
                refreshPadVisuals()
                rightClickAtCrosshair()
                vibrate(true)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (state.volumeKeyClick) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpDown = false
                state.pressedL = false
                refreshPadVisuals()
                releaseLeftPressAtCrosshair()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                state.pressedR = false
                refreshPadVisuals()
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    // --- Hand pinch ONLY activates the BIG [L] and [R] pads on the right side! ---
    private fun processHandOnClickPads(snap: HandSnapshot) {
        if (!snap.detected || state.activePanel != ActivePanel.NONE) {
            if (lastHandPinchOnL) {
                releaseLeftPressAtCrosshair()
                state.pressedL = false
            }
            lastHandPinchOnL = false
            lastHandPinchOnR = false
            state.hoverL = false
            state.hoverR = false
            refreshPadVisuals()
            return
        }

        // Generous normalized right-side zones (100% immune to cutouts, DPI, or edge cropping!):
        // Any hand in the RIGHT 36% of the view triggers L (upper half) or R (lower half)!
        visionView.mapCamToViewport(snap.cursorX, snap.cursorY, state, tmpViewPt)
        val vx = tmpViewPt.x
        val vy = tmpViewPt.y

        val inRightStrip = vx >= 0.64f
        val onL = inRightStrip && vy < 0.50f
        val onR = inRightStrip && vy >= 0.50f

        state.hoverL = onL
        state.hoverR = onR

        // Pinch on BIG [L] button -> Press/Hold Left Click at center (+) crosshair!
        if (onL && snap.isPinching && !lastHandPinchOnL) {
            lastHandPinchOnL = true
            state.pressedL = true
            startLeftPressAtCrosshair()
            vibrate(false)
        } else if (!snap.isPinching && lastHandPinchOnL) {
            lastHandPinchOnL = false
            state.pressedL = false
            releaseLeftPressAtCrosshair()
        }

        // Pinch on BIG [R] button -> Instant Right Click at center (+) crosshair!
        if (onR && snap.isPinching && !lastHandPinchOnR) {
            lastHandPinchOnR = true
            state.pressedR = true
            rightClickAtCrosshair()
            vibrate(true)
        } else if (!snap.isPinching && lastHandPinchOnR) {
            lastHandPinchOnR = false
            state.pressedR = false
        }

        refreshPadVisuals()
    }

    private fun isPointNearView(view: View, px: Float, py: Float, pad: Float): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        view.getLocationOnScreen(padLocation)
        val vx = padLocation[0].toFloat()
        val vy = padLocation[1].toFloat()
        return px in (vx - pad)..(vx + view.width + pad) &&
            py in (vy - pad)..(vy + view.height + pad)
    }

    // --- Optional Auto-Dwell (when enabled in Settings) ---
    private fun processGazeDwell() {
        if (!state.gazeToSelect || state.activePanel != ActivePanel.NONE || state.isDraggingPc) {
            state.dwellProgress = 0f
            state.dwellStartMs = 0L
            return
        }
        val coords = getCrosshairPcCoords()
        if (coords == null) {
            state.dwellProgress = 0f
            state.dwellStartMs = 0L
            state.dwellFired = false
            return
        }
        val moved = hypot((coords.first - state.lastAimPcX).toDouble(), (coords.second - state.lastAimPcY).toDouble())
        val now = SystemClock.elapsedRealtime()
        if (state.dwellStartMs == 0L || moved > 0.025) {
            state.lastAimPcX = coords.first
            state.lastAimPcY = coords.second
            state.dwellStartMs = now
            state.dwellProgress = 0f
            state.dwellFired = false
        } else if (!state.dwellFired) {
            val p = ((now - state.dwellStartMs).toFloat() / dwellClickThresholdMs.toFloat()).coerceIn(0f, 1f)
            state.dwellProgress = p
            if (p >= 1f) {
                state.dwellFired = true
                state.dwellProgress = 0f
                streamClient?.sendClick(coords.first, coords.second)
                state.triggerClickFlash(0.5f, 0.5f, rightClick = false)
                vibrate(false)
            }
        }
        visionView.postInvalidate()
    }

    // --- Bottom Window Bar & Direct Screen Touch ---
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
                touchStartAnchorYaw = state.anchorYawDeg
                touchStartAnchorPitch = state.anchorPitchDeg
                touchStartWinW = state.winWidthFrac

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
                    WindowBarAction.CLOSE -> finish()
                    WindowBarAction.BACK -> { streamClient?.sendKey("escape"); vibrate(false) }
                    WindowBarAction.RECENTER -> { state.pinWindowHere(); vibrate(false) }
                    WindowBarAction.SMALLER -> { state.adjustWindowSize(-0.07f); vibrate(false) }
                    WindowBarAction.BIGGER -> { state.adjustWindowSize(+0.07f); vibrate(false) }
                    WindowBarAction.SCROLL_DOWN -> { streamClient?.sendScroll(-3f); vibrate(false) }
                    WindowBarAction.SCROLL_UP -> { streamClient?.sendScroll(3f); vibrate(false) }
                    WindowBarAction.NONE -> state.activeTarget = GestureTarget.NONE
                }
                visionView.invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                when (touchAction) {
                    WindowBarAction.DRAG_BAR -> {
                        // Moving the drag pill re-pins the window to a NEW angle in your room!
                        state.anchorYawDeg = (touchStartAnchorYaw + (nx - touchStartX) * 62f).coerceIn(-120f, 120f)
                        state.anchorPitchDeg = (touchStartAnchorPitch - (ny - touchStartY) * 38f).coerceIn(-70f, 70f)
                    }
                    WindowBarAction.RESIZE_ARC -> {
                        state.winWidthFrac = (touchStartWinW + (nx - touchStartX) * 1.55f).coerceIn(0.32f, 0.90f)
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
            state.handStatus = "No cam"
            return
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCamera()
            } catch (t: Throwable) {
                Log.e("VisionActivity", "Camera init failed", t)
                state.handStatus = "Cam failed"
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
            state.handStatus = "Cam unavailable"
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
            if (state.handTriggerEnabled && !state.isThermalHot) {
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
