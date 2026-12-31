package com.pcvision.app

import android.graphics.Bitmap
import android.graphics.PointF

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
    val pinchRatio: Float = 1f
)

class VrControlState {
    @Volatile var vrStereoMode: Boolean = false
    @Volatile var cinemaMode: Boolean = false
    @Volatile var useFrontCamera: Boolean = false

    @Volatile var connectionStatus: String = "Connecting..."
    @Volatile var isConnected: Boolean = false
    @Volatile var handStatus: String = "Hand tracker loading..."
    @Volatile var pcWidth: Int = 1920
    @Volatile var pcHeight: Int = 1080
    @Volatile var streamFps: Int = 0

    // Latest decoded PC frame and camera passthrough frame
    @Volatile var pcFrame: Bitmap? = null
    @Volatile var cameraFrame: Bitmap? = null

    // Hand tracking snapshot in normalized [0..1] viewport coordinates
    @Volatile var hand: HandSnapshot = HandSnapshot()

    // Floating window pose relative to center (in normalized viewport units)
    @Volatile var winOffsetX: Float = 0f
    @Volatile var winOffsetY: Float = 0f
    @Volatile var winWidthFrac: Float = 0.68f
    @Volatile var winAspect: Float = 16f / 9f

    // Head-tracking shift (from gyro/virtual gyro)
    @Volatile var headYawDeg: Float = 0f
    @Volatile var headPitchDeg: Float = 0f

    // Active drag/resize state
    @Volatile var activeTarget: GestureTarget = GestureTarget.NONE
    @Volatile var wasPinching: Boolean = false
    @Volatile var dragStartCursorX: Float = 0f
    @Volatile var dragStartCursorY: Float = 0f
    @Volatile var dragStartWinX: Float = 0f
    @Volatile var dragStartWinY: Float = 0f
    @Volatile var dragStartWinW: Float = 0.68f

    fun recenterWindow() {
        winOffsetX = 0f
        winOffsetY = 0f
        winWidthFrac = if (vrStereoMode) 0.78f else 0.68f
    }
}
