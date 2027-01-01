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
    @Volatile var headLockEnabled: Boolean = false // false = True World-Lock pinned in room!
    @Volatile var invertYaw: Boolean = false       // Debug flip toggle just in case a phone swaps axis
    @Volatile var sensorName: String = "Sensor"

    // v5 effortless sketch control flags:
    // Center (+) aims via head/camera, Right side big [L] & [R] pads trigger clicks (by finger pinch OR touch OR Vol keys!)
    @Volatile var handTriggerEnabled: Boolean = true  // Hand pinch on right [L]/[R] pads!
    @Volatile var gazeToSelect: Boolean = false       // Optional auto-dwell (OFF by default since [L]/[R] is faster!)
    @Volatile var volumeKeyClick: Boolean = true      // Vol Up = L, Vol Down = R
    @Volatile var zoomLensEnabled: Boolean = true     // 2x magnifier lens around center (+) crosshair

    // Environment & glass blending
    @Volatile var selectedEnv: VirtualEnv = VirtualEnv.REAL
    @Volatile var envBlend: Float = 0f
    @Volatile var windowOpacity: Float = 0.92f

    // Side panel state
    @Volatile var activePanel: ActivePanel = ActivePanel.NONE

    // Top full-width status bar metrics (Wi-Fi, Battery, Temp, Date & Time)
    @Volatile var wifiStatus: String = "Wi-Fi"
    @Volatile var batteryPercent: Int = 100
    @Volatile var tempCelsius: Float = 32f
    @Volatile var dateText: String = ""
    @Volatile var timeText: String = ""

    // Stream & connection state
    @Volatile var connectionStatus: String = "Connecting..."
    @Volatile var isConnected: Boolean = false
    @Volatile var handStatus: String = "Ready"
    @Volatile var pcWidth: Int = 1920
    @Volatile var pcHeight: Int = 1080
    @Volatile var streamFps: Int = 0

    @Volatile var pcFrame: Bitmap? = null
    @Volatile var cameraFrame: Bitmap? = null
    @Volatile var hand: HandSnapshot = HandSnapshot()

    // In v5, center (+) is always the primary aim reticle on the PC screen
    @Volatile var aimX: Float = 0.5f
    @Volatile var aimY: Float = 0.5f

    // Live pressed/hover feedback on right-side [L] and [R] buttons
    @Volatile var hoverL: Boolean = false
    @Volatile var hoverR: Boolean = false
    @Volatile var pressedL: Boolean = false
    @Volatile var pressedR: Boolean = false

    // Dwell ring (optional)
    @Volatile var dwellProgress: Float = 0f
    @Volatile var dwellStartMs: Long = 0L
    @Volatile var dwellFired: Boolean = false
    @Volatile var lastAimPcX: Float = -1f
    @Volatile var lastAimPcY: Float = -1f

    // World-locked floating PC window anchor (degrees relative to headTracker base!)
    @Volatile var anchorYawDeg: Float = 0f
    @Volatile var anchorPitchDeg: Float = 0f
    @Volatile var winWidthFrac: Float = 0.66f
    @Volatile var winAspect: Float = 16f / 9f

    // Current smoothed head orientation (from HeadTracker)
    @Volatile var headYawDeg: Float = 0f
    @Volatile var headPitchDeg: Float = 0f

    // Active drag/resize state
    @Volatile var activeTarget: GestureTarget = GestureTarget.NONE
    @Volatile var isDraggingPc: Boolean = false
    @Volatile var dragStartAnchorX: Float = 0f
    @Volatile var dragStartAnchorY: Float = 0f
    @Volatile var dragStartWinW: Float = 0.66f
    @Volatile var dragStartTouchX: Float = 0f
    @Volatile var dragStartTouchY: Float = 0f

    // Click ripple flash
    @Volatile var clickFlashX: Float = 0.5f
    @Volatile var clickFlashY: Float = 0.5f
    @Volatile var clickFlashTimeMs: Long = 0L
    @Volatile var clickFlashIsRight: Boolean = false

    // Thermal guard
    val isThermalWarm: Boolean get() = tempCelsius >= 41f
    val isThermalHot: Boolean get() = tempCelsius >= 44f

    fun pinWindowHere() {
        anchorYawDeg = headYawDeg
        anchorPitchDeg = headPitchDeg
    }

    fun recenterAll() {
        anchorYawDeg = 0f
        anchorPitchDeg = 0f
        winWidthFrac = if (vrStereoMode) 0.78f else 0.66f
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
