package com.pcvision.app

import android.graphics.Bitmap
import android.graphics.PointF
import android.os.SystemClock

enum class GestureTarget {
    NONE,
    PC_SCREEN,
    MOVE_BAR,
    RESIZE_HANDLE
}

enum class VirtualEnv(val label: String) {
    REAL("Real world"),
    LAKE("Lake"),
    MOON("Moon"),
    DUNES("Dunes")
}

enum class ActivePanel {
    NONE,
    SHORTCUTS,
    ENVIRONMENTS,
    SETTINGS
}

data class HandSnapshot(
    val detected: Boolean = false,
    val landmarks: List<PointF> = emptyList(),
    val cursorX: Float = 0.5f,
    val cursorY: Float = 0.5f,
    val isPinching: Boolean = false,
    val isRightPinching: Boolean = false,
    val isScrollPose: Boolean = false,
    val scrollDelta: Float = 0f,
    val pinchRatio: Float = 1f,
    val pinchProgress: Float = 0f,
    val gestureLabel: String = ""
)

class VrControlState {
    // Display & camera modes
    @Volatile var vrStereoMode: Boolean = false
    @Volatile var useFrontCamera: Boolean = true
    @Volatile var headLockEnabled: Boolean = false // false = Smooth ultra-stable gyro

    // v4 effortless 1-hand control toggles (matching Vision Pro settings style!)
    @Volatile var handTrackingEnabled: Boolean = true
    @Volatile var trackpadMode: Boolean = true       // Pointer follows hand in lower zone
    @Volatile var gazeToSelect: Boolean = true       // Dwell auto-click ring (zero pinch needed!)
    @Volatile var volumeKeyClick: Boolean = true     // Vol Up = Left Click, Vol Down = Right Click
    @Volatile var zoomLensEnabled: Boolean = true    // 2x magnifier bubble over tiny PC buttons

    // Environment & glass blending (Real world <-> Lake / Moon / Dunes)
    @Volatile var selectedEnv: VirtualEnv = VirtualEnv.REAL
    @Volatile var envBlend: Float = 0f               // 0f = Real world, 1f = Full environment
    @Volatile var windowOpacity: Float = 0.90f       // 0.50..1.00

    // Floating side panel state
    @Volatile var activePanel: ActivePanel = ActivePanel.NONE

    // Live top status pill metrics
    @Volatile var batteryPercent: Int = 100
    @Volatile var tempCelsius: Float = 32f
    @Volatile var timeText: String = ""

    // Stream & connection state
    @Volatile var connectionStatus: String = "Connecting..."
    @Volatile var isConnected: Boolean = false
    @Volatile var handStatus: String = "Looking for hand"
    @Volatile var pcWidth: Int = 1920
    @Volatile var pcHeight: Int = 1080
    @Volatile var streamFps: Int = 0

    @Volatile var pcFrame: Bitmap? = null
    @Volatile var cameraFrame: Bitmap? = null

    @Volatile var hand: HandSnapshot = HandSnapshot()

    // Active pointer in viewport [0..1] coords (driven by hand, gaze center, or touch)
    @Volatile var virtualCursorX: Float = 0.5f
    @Volatile var virtualCursorY: Float = 0.5f

    // Dwell auto-click ring state (0..1)
    @Volatile var dwellProgress: Float = 0f
    @Volatile var dwellAnchorX: Float = 0.5f
    @Volatile var dwellAnchorY: Float = 0.5f
    @Volatile var dwellStartMs: Long = 0L
    @Volatile var dwellFired: Boolean = false

    // Floating window pose
    @Volatile var winOffsetX: Float = 0.03f // slightly right of left floating dock
    @Volatile var winOffsetY: Float = -0.02f
    @Volatile var winWidthFrac: Float = 0.68f
    @Volatile var winAspect: Float = 16f / 9f

    // Ultra-stable gyro shift
    @Volatile var headYawDeg: Float = 0f
    @Volatile var headPitchDeg: Float = 0f

    // Active drag/resize state
    @Volatile var activeTarget: GestureTarget = GestureTarget.NONE
    @Volatile var wasPinching: Boolean = false
    @Volatile var wasRightPinching: Boolean = false
    @Volatile var pinchStartTimeMs: Long = 0L
    @Volatile var dragHoldProgress: Float = 0f
    @Volatile var isDraggingPc: Boolean = false
    @Volatile var dragStartCursorX: Float = 0f
    @Volatile var dragStartCursorY: Float = 0f
    @Volatile var dragStartWinX: Float = 0.03f
    @Volatile var dragStartWinY: Float = -0.02f
    @Volatile var dragStartWinW: Float = 0.68f

    // Visual click ripple feedback
    @Volatile var clickFlashX: Float = 0.5f
    @Volatile var clickFlashY: Float = 0.5f
    @Volatile var clickFlashTimeMs: Long = 0L
    @Volatile var clickFlashIsRight: Boolean = false

    // Keep thermal guard friendly
    val isThermalWarm: Boolean get() = tempCelsius >= 41f
    val isThermalHot: Boolean get() = tempCelsius >= 44f

    fun recenterWindow() {
        winOffsetX = if (vrStereoMode) 0f else 0.03f
        winOffsetY = -0.02f
        winWidthFrac = if (vrStereoMode) 0.78f else 0.68f
    }

    fun adjustWindowSize(delta: Float) {
        winWidthFrac = (winWidthFrac + delta).coerceIn(0.32f, 0.90f)
    }

    fun adjustOpacity(delta: Float) {
        windowOpacity = (windowOpacity + delta).coerceIn(0.45f, 1.0f)
    }

    fun adjustEnvBlend(delta: Float) {
        envBlend = (envBlend + delta).coerceIn(0f, 1f)
        if (envBlend <= 0.01f) selectedEnv = VirtualEnv.REAL
        else if (selectedEnv == VirtualEnv.REAL) selectedEnv = VirtualEnv.LAKE
    }

    fun selectEnvironment(env: VirtualEnv) {
        selectedEnv = env
        envBlend = if (env == VirtualEnv.REAL) 0f else if (envBlend < 0.25f) 0.85f else envBlend
    }

    fun triggerClickFlash(vx: Float, vy: Float, rightClick: Boolean = false) {
        clickFlashX = vx
        clickFlashY = vy
        clickFlashIsRight = rightClick
        clickFlashTimeMs = SystemClock.elapsedRealtime()
    }
}
