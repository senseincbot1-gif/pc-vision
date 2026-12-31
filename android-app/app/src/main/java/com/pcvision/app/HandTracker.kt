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
 * v3 MediaPipe HandLandmarker wrapper focused on reliable capture + rock-solid tap/drag:
 * - Lower detection/tracking thresholds (0.45) so hand stays locked in normal room lighting
 * - 3D (x, y, z) pinch distance so angled/sideways pinches work accurately
 * - Multi-frame debounce (2 frames to pinch, 3 frames to release) -> zero flicker/dropped drags
 * - Palm-stabilized anchor blending when approaching pinch so bending index finger never slips off target
 * - Smooth adaptive cursor + Peace Sign (Index + Middle up) air scroll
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

    private var debouncedPinching = false
    private var pinchConfirmCount = 0
    private var releaseConfirmCount = 0

    private var debouncedRightPinching = false
    private var rightPinchConfirm = 0
    private var rightReleaseConfirm = 0

    private var missingFrameCount = 0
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
                .setMinHandDetectionConfidence(0.45f)
                .setMinHandPresenceConfidence(0.45f)
                .setMinTrackingConfidence(0.45f)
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
            missingFrameCount++
            // Hold state briefly for 2 frames so momentary occlusion doesn't drop a drag
            if (missingFrameCount >= 3) {
                debouncedPinching = false
                debouncedRightPinching = false
                pinchConfirmCount = 0
                releaseConfirmCount = 0
                rightPinchConfirm = 0
                rightReleaseConfirm = 0
                lastScrollY = null
                onResult(HandSnapshot(detected = false))
            }
            return
        }
        missingFrameCount = 0

        val lm = hands[0]
        val points = ArrayList<PointF>(21)
        for (i in 0 until 21) {
            points.add(PointF(lm[i].x(), lm[i].y()))
        }

        val wrist = lm[0]
        val thumbTip = lm[4]
        val indexPip = lm[6]
        val indexTip = lm[8]
        val middleMcp = lm[9]
        val middlePip = lm[10]
        val middleTip = lm[12]
        val ringPip = lm[14]
        val ringTip = lm[16]
        val pinkyPip = lm[18]
        val pinkyTip = lm[20]

        val handScale = dist3(
            wrist.x(), wrist.y(), wrist.z(),
            middleMcp.x(), middleMcp.y(), middleMcp.z()
        ).coerceAtLeast(0.06f)

        // 3D pinch ratios (much better when hand tilts slightly!)
        val leftRatio = dist3(
            thumbTip.x(), thumbTip.y(), thumbTip.z(),
            indexTip.x(), indexTip.y(), indexTip.z()
        ) / handScale

        val rightRatio = dist3(
            thumbTip.x(), thumbTip.y(), thumbTip.z(),
            middleTip.x(), middleTip.y(), middleTip.z()
        ) / handScale

        // Peace sign scroll pose
        val indexUp = indexTip.y() < indexPip.y() - handScale * 0.14f
        val middleUp = middleTip.y() < middlePip.y() - handScale * 0.14f
        val ringCurled = ringTip.y() > ringPip.y() - handScale * 0.05f
        val pinkyCurled = pinkyTip.y() > pinkyPip.y() - handScale * 0.05f
        val fingersApart = dist2(indexTip.x(), indexTip.y(), middleTip.x(), middleTip.y()) > handScale * 0.25f

        val isScrollPose = indexUp && middleUp && ringCurled && pinkyCurled &&
            fingersApart && leftRatio > 0.56f && rightRatio > 0.56f

        // Debounced Left Pinch (Thumb + Index)
        val rawLeftPinch = if (debouncedPinching) leftRatio < 0.48f else leftRatio < 0.34f
        if (isScrollPose) {
            debouncedPinching = false
            pinchConfirmCount = 0
            releaseConfirmCount = 0
        } else if (rawLeftPinch) {
            pinchConfirmCount++
            releaseConfirmCount = 0
            if (!debouncedPinching && pinchConfirmCount >= 2) {
                debouncedPinching = true
            }
        } else {
            releaseConfirmCount++
            pinchConfirmCount = 0
            if (debouncedPinching && releaseConfirmCount >= 3) {
                debouncedPinching = false
            }
        }

        // Debounced Right Pinch (Thumb + Middle)
        val rawRightPinch = if (debouncedRightPinching) rightRatio < 0.44f else rightRatio < 0.31f
        if (isScrollPose || debouncedPinching) {
            debouncedRightPinching = false
            rightPinchConfirm = 0
            rightReleaseConfirm = 0
        } else if (rawRightPinch) {
            rightPinchConfirm++
            rightReleaseConfirm = 0
            if (!debouncedRightPinching && rightPinchConfirm >= 2) {
                debouncedRightPinching = true
            }
        } else {
            rightReleaseConfirm++
            rightPinchConfirm = 0
            if (debouncedRightPinching && rightReleaseConfirm >= 3) {
                debouncedRightPinching = false
            }
        }

        val pinchProgress = ((0.68f - leftRatio) / (0.68f - 0.34f)).coerceIn(0f, 1f)

        // Blend midpoint slightly with indexTip during pinch so bending finger doesn't pull cursor down
        val aimX = if (debouncedPinching || pinchProgress > 0.6f) {
            indexTip.x() * 0.45f + thumbTip.x() * 0.35f + indexPip.x() * 0.20f
        } else {
            indexTip.x() * 0.85f + indexPip.x() * 0.15f
        }.coerceIn(0f, 1f)

        val aimY = if (debouncedPinching || pinchProgress > 0.6f) {
            indexTip.y() * 0.45f + thumbTip.y() * 0.35f + indexPip.y() * 0.20f
        } else {
            indexTip.y() * 0.85f + indexPip.y() * 0.15f
        }.coerceIn(0f, 1f)

        if (!initializedCursor) {
            smoothX = aimX
            smoothY = aimY
            initializedCursor = true
        } else {
            val moveDist = dist2(aimX, aimY, smoothX, smoothY)
            var alpha = when {
                moveDist < 0.009f -> 0.12f
                moveDist < 0.035f -> 0.26f
                else -> 0.50f
            }
            // Freeze cursor slightly right before pinch completes so tap hits exact pixel!
            if (pinchProgress > 0.58f && !debouncedPinching && moveDist < 0.055f) {
                alpha *= 0.22f
            }
            smoothX += (aimX - smoothX) * alpha
            smoothY += (aimY - smoothY) * alpha
        }

        // Scroll delta from peace sign movement
        var scrollDelta = 0f
        if (isScrollPose) {
            val midY = (indexTip.y() + middleTip.y()) * 0.5f
            val prev = lastScrollY
            if (prev != null) {
                val dy = prev - midY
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
            debouncedPinching -> "PINCH"
            debouncedRightPinching -> "RIGHT"
            pinchProgress > 0.62f -> "READY"
            else -> "AIM"
        }

        onResult(
            HandSnapshot(
                detected = true,
                landmarks = points,
                cursorX = smoothX,
                cursorY = smoothY,
                isPinching = debouncedPinching,
                isRightPinching = debouncedRightPinching,
                isScrollPose = isScrollPose,
                scrollDelta = scrollDelta,
                pinchRatio = leftRatio,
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
        val dz = (z2 - z1) * 0.6f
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
