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
    @Volatile var vrStereoMode: Boolean = false
    @Volatile var cinemaMode: Boolean = false
    @Volatile var useFrontCamera: Boolean = true
    @Volatile var headLockEnabled: Boolean = false // false = Ultra-stable Smooth Gyro!
    @Volatile var trackpadMode: Boolean = true     // true = Hand in open lower zone controls full PC!

    // Screen transparency (0.45..1.0): lets your real hand show through behind the PC screen!
    @Volatile var windowOpacity: Float = 0.80f

    @Volatile var connectionStatus: String = "Connecting..."
    @Volatile var isConnected: Boolean = false
    @Volatile var handStatus: String = "Show hand"
    @Volatile var pcWidth: Int = 1920
    @Volatile var pcHeight: Int = 1080
    @Volatile var streamFps: Int = 0

    @Volatile var pcFrame: Bitmap? = null
    @Volatile var cameraFrame: Bitmap? = null

    @Volatile var hand: HandSnapshot = HandSnapshot()

    // Mapped virtual cursor in viewport [0..1] coords (accounts for Air Trackpad scaling!)
    @Volatile var virtualCursorX: Float = 0.5f
    @Volatile var virtualCursorY: Float = 0.5f

    // Floating window pose — default slightly smaller & higher so bottom Hand Zone stays open!
    @Volatile var winOffsetX: Float = 0f
    @Volatile var winOffsetY: Float = -0.05f
    @Volatile var winWidthFrac: Float = 0.66f
    @Volatile var winAspect: Float = 16f / 9f

    // Ultra-stable gyro shift
    @Volatile var headYawDeg: Float = 0f
    @Volatile var headPitchDeg: Float = 0f

    // Active drag/resize state
    @Volatile var activeTarget: GestureTarget = GestureTarget.NONE
    @Volatile var wasPinching: Boolean = false
    @Volatile var wasRightPinching: Boolean = false
    @Volatile var pinchStartTimeMs: Long = 0L
    @Volatile var dragHoldProgress: Float = 0f // 0..1 while waiting to lock drag
    @Volatile var isDraggingPc: Boolean = false
    @Volatile var dragStartCursorX: Float = 0f
    @Volatile var dragStartCursorY: Float = 0f
    @Volatile var dragStartWinX: Float = 0f
    @Volatile var dragStartWinY: Float = 0f
    @Volatile var dragStartWinW: Float = 0.66f

    // Visual click flash feedback
    @Volatile var clickFlashX: Float = 0.5f
    @Volatile var clickFlashY: Float = 0.5f
    @Volatile var clickFlashTimeMs: Long = 0L
    @Volatile var clickFlashIsRight: Boolean = false

    fun recenterWindow() {
        winOffsetX = 0f
        winOffsetY = if (vrStereoMode) 0f else -0.05f
        winWidthFrac = if (vrStereoMode) 0.78f else 0.66f
    }

    fun adjustWindowSize(delta: Float) {
        winWidthFrac = (winWidthFrac + delta).coerceIn(0.32f, 0.94f)
    }

    fun cycleOpacity() {
        windowOpacity = when {
            windowOpacity >= 0.95f -> 0.80f
            windowOpacity >= 0.75f -> 0.60f
            else -> 1.0f
        }
    }

    fun triggerClickFlash(vx: Float, vy: Float, rightClick: Boolean = false) {
        clickFlashX = vx
        clickFlashY = vy
        clickFlashIsRight = rightClick
        clickFlashTimeMs = SystemClock.elapsedRealtime()
    }
}
