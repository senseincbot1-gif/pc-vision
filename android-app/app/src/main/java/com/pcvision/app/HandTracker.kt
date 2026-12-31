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

/**
 * Upgraded v2 MediaPipe HandLandmarker wrapper with:
 * - Adaptive velocity smoothing (steady when aiming, snappy when moving fast)
 * - Cursor freeze/anchor damping as thumb approaches index finger (prevents click slip)
 * - Thumb + Index pinch -> Left click / drag
 * - Thumb + Middle pinch -> Right click
 * - Peace sign (Index + Middle up, Ring + Pinky curled) moving up/down -> Smooth scroll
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
    private var wasRightPinching = false

    private var lastScrollY: Float? = null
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
                .setMinHandDetectionConfidence(0.55f)
                .setMinHandPresenceConfidence(0.55f)
                .setMinTrackingConfidence(0.55f)
                .setResultListener { result: HandLandmarkerResult, _ ->
                    handleResult(result)
                }
                .setErrorListener { error ->
                    Log.e("HandTracker", "MediaPipe error: ${error.message}")
                    onStatus("Hand err")
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(context, options)
            onStatus("Hand ready")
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
            wasPinching = false
            wasRightPinching = false
            lastScrollY = null
            onResult(HandSnapshot(detected = false))
            return
        }

        val lm = hands[0]
        val points = ArrayList<PointF>(21)
        for (i in 0 until 21) {
            points.add(PointF(lm[i].x(), lm[i].y()))
        }

        val wrist = lm[0]
        val thumbTip = lm[4]
        val indexMcp = lm[5]
        val indexPip = lm[6]
        val indexTip = lm[8]
        val middleMcp = lm[9]
        val middlePip = lm[10]
        val middleTip = lm[12]
        val ringPip = lm[14]
        val ringTip = lm[16]
        val pinkyPip = lm[18]
        val pinkyTip = lm[20]

        val handScale = hypot(
            (middleMcp.x() - wrist.x()).toDouble(),
            (middleMcp.y() - wrist.y()).toDouble()
        ).toFloat().coerceAtLeast(0.06f)

        // Left pinch: thumb tip <-> index tip
        val leftPinchRatio = dist(thumbTip.x(), thumbTip.y(), indexTip.x(), indexTip.y()) / handScale
        // Right pinch: thumb tip <-> middle tip
        val rightPinchRatio = dist(thumbTip.x(), thumbTip.y(), middleTip.x(), middleTip.y()) / handScale

        // Detect peace sign for smooth scrolling (index & middle extended, ring & pinky curled)
        val indexExtended = indexTip.y() < indexPip.y() - 0.02f * handScale * 4f
        val middleExtended = middleTip.y() < middlePip.y() - 0.02f * handScale * 4f
        val ringCurled = ringTip.y() > ringPip.y() - 0.01f
        val pinkyCurled = pinkyTip.y() > pinkyPip.y() - 0.01f
        val fingersApart = dist(indexTip.x(), indexTip.y(), middleTip.x(), middleTip.y()) > handScale * 0.28f

        val isScrollPose = indexExtended && middleExtended && ringCurled && pinkyCurled &&
            fingersApart && leftPinchRatio > 0.55f && rightPinchRatio > 0.55f

        val leftPinching = if (isScrollPose) {
            false
        } else if (wasPinching) {
            leftPinchRatio < 0.45f
        } else {
            leftPinchRatio < 0.30f
        }

        val rightPinching = if (isScrollPose || leftPinching) {
            false
        } else if (wasRightPinching) {
            rightPinchRatio < 0.42f
        } else {
            rightPinchRatio < 0.27f
        }

        wasPinching = leftPinching
        wasRightPinching = rightPinching

        // Normalized pinch progress (0 = far apart, 1 = pinched) for cursor ring animation
        val pinchProgress = ((0.65f - leftPinchRatio) / (0.65f - 0.30f)).coerceIn(0f, 1f)

        // Blend index tip with index MCP lightly when far, strictly index tip when aiming
        val rawX = indexTip.x().coerceIn(0f, 1f)
        val rawY = indexTip.y().coerceIn(0f, 1f)

        if (!initializedCursor) {
            smoothX = rawX
            smoothY = rawY
            initializedCursor = true
        } else {
            val moveDist = dist(rawX, rawY, smoothX, smoothY)
            // Adaptive smoothing: steady when holding still, fast when moving across screen
            var alpha = when {
                moveDist < 0.008f -> 0.14f
                moveDist < 0.03f -> 0.28f
                else -> 0.52f
            }
            // Anchor/dampen cursor right as thumb approaches index tip so click doesn't slip!
            if (pinchProgress > 0.55f && !leftPinching && moveDist < 0.05f) {
                alpha *= 0.30f
            }
            smoothX += (rawX - smoothX) * alpha
            smoothY += (rawY - smoothY) * alpha
        }

        // Scroll delta from peace sign vertical movement
        var scrollDelta = 0f
        if (isScrollPose) {
            val midY = (indexTip.y() + middleTip.y()) * 0.5f
            val prev = lastScrollY
            if (prev != null) {
                val dy = prev - midY // hand moves UP -> scroll UP (positive)
                if (abs(dy) > 0.006f) {
                    scrollDelta = (dy * 18f).coerceIn(-4f, 4f)
                }
            }
            lastScrollY = midY
        } else {
            lastScrollY = null
        }

        val label = when {
            isScrollPose -> "SCROLL"
            leftPinching -> "PINCH"
            rightPinching -> "RIGHT"
            pinchProgress > 0.65f -> "READY"
            else -> "AIM"
        }

        onResult(
            HandSnapshot(
                detected = true,
                landmarks = points,
                cursorX = smoothX,
                cursorY = smoothY,
                isPinching = leftPinching,
                isRightPinching = rightPinching,
                isScrollPose = isScrollPose,
                scrollDelta = scrollDelta,
                pinchRatio = leftPinchRatio,
                pinchProgress = pinchProgress,
                gestureLabel = label
            )
        )
    }

    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        return hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
    }

    fun close() {
        try {
            handLandmarker?.close()
        } catch (_: Throwable) {
        }
        handLandmarker = null
    }
}
