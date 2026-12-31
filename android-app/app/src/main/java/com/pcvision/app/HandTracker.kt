package com.pcvision.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import kotlin.math.hypot

/**
 * Wraps MediaPipe HandLandmarker in LIVE_STREAM mode.
 * Expects upright, display-aligned Bitmaps (already rotated and mirrored for front cam if needed).
 */
class HandTracker(
    context: Context,
    private val onResult: (HandSnapshot) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private var handLandmarker: HandLandmarker? = null

    private var smoothX = 0.5f
    private var smoothY = 0.5f
    private var initializedCursor = false
    private var wasPinching = false

    @Volatile
    private var lastSentTimeMs = 0L

    init {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { result: HandLandmarkerResult, _ ->
                    handleResult(result)
                }
                .setErrorListener { error ->
                    Log.e("HandTracker", "MediaPipe error: ${error.message}")
                    onStatus("Hand err: ${error.message}")
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(context, options)
            onStatus("Hand tracking ready")
        } catch (t: Throwable) {
            Log.e("HandTracker", "Failed to initialize HandLandmarker", t)
            onStatus("Hand model missing / unsupported")
        }
    }

    fun processFrame(bitmap: Bitmap) {
        val detector = handLandmarker ?: return
        val now = SystemClock.uptimeMillis()
        val frameTime = if (now <= lastSentTimeMs) lastSentTimeMs + 1L else now
        lastSentTimeMs = frameTime

        try {
            val mpImage = BitmapImageBuilder(bitmap).build()
            detector.detectAsync(mpImage, frameTime)
        } catch (t: Throwable) {
            Log.e("HandTracker", "detectAsync failed", t)
        }
    }

    private fun handleResult(result: HandLandmarkerResult) {
        val hands = result.landmarks()
        if (hands.isEmpty() || hands[0].size < 21) {
            wasPinching = false
            onResult(HandSnapshot(detected = false))
            return
        }

        val lm = hands[0]
        val points = ArrayList<PointF>(21)
        for (i in 0 until 21) {
            points.add(PointF(lm[i].x(), lm[i].y()))
        }

        val thumbTip = lm[4]
        val indexTip = lm[8]
        val wrist = lm[0]
        val middleMcp = lm[9]

        // Scale pinch distance by hand size so it works close up and further away.
        val handScale = hypot(
            (middleMcp.x() - wrist.x()).toDouble(),
            (middleMcp.y() - wrist.y()).toDouble()
        ).toFloat().coerceAtLeast(0.05f)

        val pinchDist = hypot(
            (thumbTip.x() - indexTip.x()).toDouble(),
            (thumbTip.y() - indexTip.y()).toDouble()
        ).toFloat()

        val ratio = pinchDist / handScale

        // Hysteresis prevents flicker while holding a pinch.
        val pinching = if (wasPinching) ratio < 0.44f else ratio < 0.30f
        wasPinching = pinching

        val rawX = indexTip.x().coerceIn(0f, 1f)
        val rawY = indexTip.y().coerceIn(0f, 1f)

        if (!initializedCursor) {
            smoothX = rawX
            smoothY = rawY
            initializedCursor = true
        } else {
            val alpha = 0.35f
            smoothX += (rawX - smoothX) * alpha
            smoothY += (rawY - smoothY) * alpha
        }

        onResult(
            HandSnapshot(
                detected = true,
                landmarks = points,
                cursorX = smoothX,
                cursorY = smoothY,
                isPinching = pinching,
                pinchRatio = ratio
            )
        )
    }

    fun close() {
        try {
            handLandmarker?.close()
        } catch (_: Throwable) {
        }
        handLandmarker = null
    }
}
