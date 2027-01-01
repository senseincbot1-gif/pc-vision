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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * v6 Ultra-Responsive MediaPipe HandLandmarker wrapper:
 * - Lower thresholds (0.35) so hands stay captured cleanly in normal/dim room lighting!
 * - Accepts BOTH Thumb+Index PINCH *and* simple FIST (closed hand) for effortless L/R triggering!
 * - Uses palm center as backup position when fingers curl/overlap in a fist.
 * - Minimal latency (2-frame pinch confirm, 2-frame release) so clicks feel crisp and instant!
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

    private var debouncedTrigger = false
    private var triggerConfirm = 0
    private var releaseConfirm = 0
    private var missingFrames = 0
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
                .setMinHandDetectionConfidence(0.35f)
                .setMinHandPresenceConfidence(0.35f)
                .setMinTrackingConfidence(0.35f)
                .setResultListener { result: HandLandmarkerResult, _ ->
                    handleResult(result)
                }
                .setErrorListener { error ->
                    Log.e("HandTracker", "MediaPipe error: ${error.message}")
                    onStatus("Hand err")
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(context, options)
            onStatus("Show hand")
        } catch (t: Throwable) {
            Log.e("HandTracker", "Failed to initialize HandLandmarker", t)
            onStatus("Hand model missing")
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
            missingFrames++
            if (missingFrames >= 4) {
                debouncedTrigger = false
                triggerConfirm = 0
                releaseConfirm = 0
                initializedCursor = false
                onResult(HandSnapshot(detected = false))
            }
            return
        }
        missingFrames = 0

        val lm = hands[0]
        val points = ArrayList<PointF>(21)
        for (i in 0 until 21) {
            points.add(PointF(lm[i].x(), lm[i].y()))
        }

        val wrist = lm[0]
        val thumbTip = lm[4]
        val indexMcp = lm[5]
        val indexTip = lm[8]
        val middleMcp = lm[9]
        val middleTip = lm[12]
        val ringTip = lm[16]
        val pinkyTip = lm[20]

        val handScale = dist3(
            wrist.x(), wrist.y(), wrist.z(),
            middleMcp.x(), middleMcp.y(), middleMcp.z()
        ).coerceAtLeast(0.05f)

        // 1. Thumb + Index pinch ratio (generous threshold so angled pinches never miss!)
        val pinchRatio = dist3(
            thumbTip.x(), thumbTip.y(), thumbTip.z(),
            indexTip.x(), indexTip.y(), indexTip.z()
        ) / handScale

        // 2. Simple FIST detection (average distance of 4 fingertips to palm center!)
        val palmX = (wrist.x() + indexMcp.x() + middleMcp.x()) / 3f
        val palmY = (wrist.y() + indexMcp.y() + middleMcp.y()) / 3f
        val avgTipToPalm = (
            dist2(indexTip.x(), indexTip.y(), palmX, palmY) +
                dist2(middleTip.x(), middleTip.y(), palmX, palmY) +
                dist2(ringTip.x(), ringTip.y(), palmX, palmY) +
                dist2(pinkyTip.x(), pinkyTip.y(), palmX, palmY)
            ) / 4f
        val isFist = (avgTipToPalm / handScale) < 0.85f

        val isPinch = if (debouncedTrigger) pinchRatio < 0.56f else pinchRatio < 0.42f
        val rawTriggered = isPinch || isFist

        if (rawTriggered) {
            triggerConfirm++
            releaseConfirm = 0
            if (!debouncedTrigger && triggerConfirm >= 2) {
                debouncedTrigger = true
            }
        } else {
            releaseConfirm++
            triggerConfirm = 0
            if (debouncedTrigger && releaseConfirm >= 2) {
                debouncedTrigger = false
            }
        }

        // Use indexTip when open, palm center blended when making a fist so dot never jumps off L/R pad!
        val aimX = if (isFist) palmX else (indexTip.x() * 0.7f + palmX * 0.3f)
        val aimY = if (isFist) palmY else (indexTip.y() * 0.7f + palmY * 0.3f)

        if (!initializedCursor) {
            smoothX = aimX
            smoothY = aimY
            initializedCursor = true
        } else {
            smoothX += (aimX - smoothX) * 0.45f
            smoothY += (aimY - smoothY) * 0.45f
        }

        val pinchProgress = ((0.75f - pinchRatio) / (0.75f - 0.42f)).coerceIn(0f, 1f)
        val label = when {
            isFist -> "FIST CLICK"
            debouncedTrigger -> "PINCH"
            pinchProgress > 0.55f -> "READY"
            else -> "HAND OK"
        }

        onResult(
            HandSnapshot(
                detected = true,
                landmarks = points,
                cursorX = smoothX.coerceIn(0f, 1f),
                cursorY = smoothY.coerceIn(0f, 1f),
                isPinching = debouncedTrigger,
                isRightPinching = false,
                isScrollPose = false,
                scrollDelta = 0f,
                pinchRatio = pinchRatio,
                pinchProgress = pinchProgress,
                gestureLabel = label
            )
        )
    }

    private fun dist2(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        return hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
    }

    private fun dist3(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val dz = (z2 - z1) * 0.55f
        return sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
    }

    fun close() {
        try {
            handLandmarker?.close()
        } catch (_: Throwable) {
        }
        handLandmarker = null
    }
}
