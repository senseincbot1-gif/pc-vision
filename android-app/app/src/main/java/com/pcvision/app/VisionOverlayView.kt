package com.pcvision.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * v2 AR/VR Canvas renderer with:
 * - Exact center-crop coordinate mapping (fingertip dots sit dead-on real fingers on 20:9 screens!)
 * - Glowing pinch-progress ring & click ripple animation
 * - Clear gesture badge near cursor (AIM / READY / PINCH / DRAG / RIGHT / SCROLL)
 * - Larger, clearly labeled MOVE bar and RESIZE corner handle
 * - Zero Paint allocations inside onDraw for smoother FPS
 */
class VisionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var state: VrControlState? = null
    var onScreenTouch: ((action: Int, nx: Float, ny: Float) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#77000000")
        style = Paint.Style.FILL
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8838BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BB0F172A")
        style = Paint.Style.FILL
    }
    private val barTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 16f
        textAlign = Paint.Align.CENTER
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD38BDF8")
        style = Paint.Style.FILL
    }
    private val handleActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF22C55E")
        style = Paint.Style.FILL
    }
    private val handleIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#04101C")
        textSize = 20f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE0B1120")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = 18f
        textAlign = Paint.Align.CENTER
    }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 20f
        textAlign = Paint.Align.LEFT
    }
    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88090D16")
        style = Paint.Style.FILL
    }
    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7738BDF8")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC38BDF8")
        style = Paint.Style.FILL
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }
    private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC0F172A")
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        textSize = 17f
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val dividerPaint = Paint().apply {
        color = Color.BLACK
        strokeWidth = 6f
    }

    private val clipPath = Path()
    private val screenRect = RectF()
    private val moveBarRect = RectF()
    private val resizeRect = RectF()
    private val shadowRect = RectF()
    private val badgeRect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val tmpPt = PointF()

    private val handConnections = arrayOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4,
        0 to 5, 5 to 6, 6 to 7, 7 to 8,
        5 to 9, 9 to 10, 10 to 11, 11 to 12,
        9 to 13, 13 to 14, 14 to 15, 15 to 16,
        13 to 17, 17 to 18, 18 to 19, 19 to 20,
        0 to 17
    )

    private var cinemaShader: LinearGradient? = null
    private var lastShaderH = 0

    /**
     * Exact inverse of drawCenterCrop: converts camera-normalized [0..1] coords into
     * viewport-normalized [0..1] coords so fingertip dots match your actual fingers.
     */
    fun mapCamToViewport(camX: Float, camY: Float, s: VrControlState, out: PointF) {
        val vpW = if (s.vrStereoMode) width * 0.5f else width.toFloat()
        val vpH = height.toFloat()
        val camBmp = s.cameraFrame
        if (vpW <= 0f || vpH <= 0f || camBmp == null || camBmp.isRecycled || camBmp.width <= 0 || camBmp.height <= 0) {
            out.set(camX, camY)
            return
        }
        val viewRatio = vpW / vpH
        val bmpRatio = camBmp.width.toFloat() / camBmp.height.toFloat()

        if (bmpRatio > viewRatio) {
            val visibleFrac = viewRatio / bmpRatio
            val margin = (1f - visibleFrac) * 0.5f
            out.set(((camX - margin) / visibleFrac).coerceIn(0f, 1f), camY.coerceIn(0f, 1f))
        } else {
            val visibleFrac = bmpRatio / viewRatio
            val margin = (1f - visibleFrac) * 0.5f
            out.set(camX.coerceIn(0f, 1f), ((camY - margin) / visibleFrac).coerceIn(0f, 1f))
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = state ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (s.vrStereoMode) {
            val halfW = w * 0.5f
            val ipdPx = w * 0.011f
            drawEye(canvas, 0f, 0f, halfW, h, -ipdPx, s, showHud = false)
            drawEye(canvas, halfW, 0f, halfW, h, +ipdPx, s, showHud = true)
            canvas.drawLine(halfW, 0f, halfW, h, dividerPaint)
        } else {
            drawEye(canvas, 0f, 0f, w, h, 0f, s, showHud = true)
        }

        // Keep click flash animation smooth for ~300ms
        if (SystemClock.elapsedRealtime() - s.clickFlashTimeMs < 320L) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawEye(
        canvas: Canvas,
        vpX: Float,
        vpY: Float,
        vpW: Float,
        vpH: Float,
        eyeParallaxPx: Float,
        s: VrControlState,
        showHud: Boolean
    ) {
        canvas.save()
        canvas.clipRect(vpX, vpY, vpX + vpW, vpY + vpH)

        // 1. Background
        val camBmp = s.cameraFrame
        if (s.cinemaMode || camBmp == null || camBmp.isRecycled) {
            if (cinemaShader == null || lastShaderH != height) {
                cinemaShader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    Color.parseColor("#0C132D"),
                    Color.parseColor("#02040A"),
                    Shader.TileMode.CLAMP
                )
                lastShaderH = height
            }
            bgPaint.shader = cinemaShader
            canvas.drawRect(vpX, vpY, vpX + vpW, vpY + vpH, bgPaint)
            bgPaint.shader = null
        } else {
            drawCenterCrop(canvas, camBmp, vpX, vpY, vpW, vpH)
        }

        // 2. Floating PC window geometry
        computeWindowRects(vpX, vpY, vpW, vpH, eyeParallaxPx, s, screenRect, moveBarRect, resizeRect)

        // 3. Soft shadow
        shadowRect.set(screenRect)
        shadowRect.offset(0f, 10f)
        shadowRect.inset(-6f, -6f)
        canvas.drawRoundRect(shadowRect, 20f, 20f, shadowPaint)

        // 4. PC Screen stream
        val cornerR = if (s.vrStereoMode) 14f else 18f
        clipPath.reset()
        clipPath.addRoundRect(screenRect, cornerR, cornerR, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        val pcBmp = s.pcFrame
        if (pcBmp != null && !pcBmp.isRecycled) {
            srcRect.set(0, 0, pcBmp.width, pcBmp.height)
            canvas.drawBitmap(pcBmp, srcRect, screenRect, null)
        } else {
            canvas.drawRect(screenRect, placeholderPaint)
            textPaint.textSize = if (s.vrStereoMode) 18f else 28f
            canvas.drawText(s.connectionStatus, screenRect.centerX(), screenRect.centerY() - 12f, textPaint)
            subTextPaint.textSize = if (s.vrStereoMode) 13f else 18f
            canvas.drawText(
                "Hotspot? Run start_server.bat as Admin on PC",
                screenRect.centerX(),
                screenRect.centerY() + (if (s.vrStereoMode) 22f else 30f),
                subTextPaint
            )
        }
        canvas.restore()

        // Border color shows active state
        framePaint.color = when {
            s.activeTarget == GestureTarget.PC_SCREEN -> Color.parseColor("#CC22C55E")
            s.activeTarget == GestureTarget.MOVE_BAR || s.activeTarget == GestureTarget.RESIZE_HANDLE ->
                Color.parseColor("#CCFBBF24")
            s.isConnected -> Color.parseColor("#9938BDF8")
            else -> Color.parseColor("#88FBBF24")
        }
        canvas.drawRoundRect(screenRect, cornerR, cornerR, framePaint)

        // 5. Move bar (bigger & labeled)
        val moveActive = s.activeTarget == GestureTarget.MOVE_BAR
        val barR = moveBarRect.height() * 0.5f
        canvas.drawRoundRect(moveBarRect, barR, barR, if (moveActive) handleActivePaint else barPaint)
        canvas.drawRoundRect(moveBarRect, barR, barR, framePaint)
        barTextPaint.textSize = if (s.vrStereoMode) 12f else 16f
        canvas.drawText(
            if (moveActive) "MOVING..." else "⠿  MOVE",
            moveBarRect.centerX(),
            moveBarRect.centerY() + (if (s.vrStereoMode) 4f else 6f),
            barTextPaint
        )

        // 6. Resize handle (bottom-right)
        val resizeActive = s.activeTarget == GestureTarget.RESIZE_HANDLE
        val hr = resizeRect.height() * 0.5f
        canvas.drawRoundRect(resizeRect, hr, hr, if (resizeActive) handleActivePaint else handlePaint)
        handleIconPaint.textSize = if (s.vrStereoMode) 16f else 22f
        canvas.drawText("⤢", resizeRect.centerX(), resizeRect.centerY() + (if (s.vrStereoMode) 6f else 8f), handleIconPaint)

        // 7. Click ripple flash
        val elapsed = SystemClock.elapsedRealtime() - s.clickFlashTimeMs
        if (elapsed in 0..320L) {
            val t = elapsed / 320f
            val fx = vpX + s.clickFlashX * vpW
            val fy = vpY + s.clickFlashY * vpH
            flashPaint.color = if (s.clickFlashIsRight) {
                Color.argb(((1f - t) * 230).toInt(), 251, 191, 36)
            } else {
                Color.argb(((1f - t) * 230).toInt(), 34, 197, 94)
            }
            canvas.drawCircle(fx, fy, 14f + t * 44f, flashPaint)
        }

        // 8. Hand skeleton & aligned pinch cursor
        val hand = s.hand
        if (hand.detected && hand.landmarks.size >= 21) {
            val scale = if (s.vrStereoMode) 0.78f else 1f
            for ((a, b) in handConnections) {
                mapCamToViewport(hand.landmarks[a].x, hand.landmarks[a].y, s, tmpPt)
                val x1 = vpX + tmpPt.x * vpW
                val y1 = vpY + tmpPt.y * vpH
                mapCamToViewport(hand.landmarks[b].x, hand.landmarks[b].y, s, tmpPt)
                val x2 = vpX + tmpPt.x * vpW
                val y2 = vpY + tmpPt.y * vpH
                canvas.drawLine(x1, y1, x2, y2, bonePaint)
            }
            for (pt in hand.landmarks) {
                mapCamToViewport(pt.x, pt.y, s, tmpPt)
                canvas.drawCircle(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, 4.5f * scale, dotPaint)
            }

            // Aligned cursor tip
            mapCamToViewport(hand.cursorX, hand.cursorY, s, tmpPt)
            val cx = vpX + tmpPt.x * vpW
            val cy = vpY + tmpPt.y * vpH

            val ringR = (26f - hand.pinchProgress * 14f).coerceAtLeast(10f) * scale
            val cursorColor = when {
                hand.isScrollPose -> Color.parseColor("#FFA855F7")
                hand.isRightPinching -> Color.parseColor("#FFFBBF24")
                hand.isPinching -> Color.parseColor("#FF22C55E")
                hand.pinchProgress > 0.65f -> Color.parseColor("#FF4ADE80")
                else -> Color.parseColor("#FF38BDF8")
            }

            cursorRingPaint.color = cursorColor
            canvas.drawCircle(cx, cy, ringR, cursorRingPaint)

            if (hand.isPinching || hand.isRightPinching || hand.isScrollPose) {
                cursorFillPaint.color = cursorColor
                cursorFillPaint.alpha = 185
                canvas.drawCircle(cx, cy, 7f * scale, cursorFillPaint)
            }

            // Tiny gesture badge next to cursor (only in AR or right eye)
            if (showHud && hand.gestureLabel.isNotEmpty()) {
                val label = when {
                    s.activeTarget == GestureTarget.MOVE_BAR -> "MOVE"
                    s.activeTarget == GestureTarget.RESIZE_HANDLE -> "RESIZE"
                    s.isDraggingPc -> "DRAG"
                    else -> hand.gestureLabel
                }
                badgeTextPaint.textSize = if (s.vrStereoMode) 13f else 17f
                val tw = badgeTextPaint.measureText(label)
                val bx = (cx + 22f * scale).coerceAtMost(vpX + vpW - tw - 24f)
                val by = (cy - 26f * scale).coerceAtLeast(vpY + 26f)
                badgeRect.set(bx - 8f, by - badgeTextPaint.textSize, bx + tw + 8f, by + 8f)
                canvas.drawRoundRect(badgeRect, 10f, 10f, badgeBgPaint)
                canvas.drawText(label, bx, by, badgeTextPaint)
            }
        }

        // 9. Compact bottom HUD
        if (showHud) {
            hudPaint.textSize = if (s.vrStereoMode) 14f else 19f
            val modeLabel = if (s.vrStereoMode) "VR" else "AR"
            val handLabel = if (s.hand.detected) s.hand.gestureLabel else s.handStatus
            val msg = "$modeLabel | ${s.streamFps} FPS | ${s.connectionStatus} | $handLabel"
            val mw = hudPaint.measureText(msg)
            badgeRect.set(vpX + 10f, vpY + vpH - 42f, vpX + 26f + mw, vpY + vpH - 8f)
            canvas.drawRoundRect(badgeRect, 12f, 12f, hudBgPaint)
            canvas.drawText(msg, vpX + 18f, vpY + vpH - 18f, hudPaint)
        }

        canvas.restore()
    }

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap, x: Float, y: Float, w: Float, h: Float) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return

        val viewRatio = w / h
        val bmpRatio = bw / bh
        if (bmpRatio > viewRatio) {
            val cropW = bh * viewRatio
            val left = ((bw - cropW) / 2f).toInt()
            srcRect.set(left, 0, (left + cropW).toInt(), bmp.height)
        } else {
            val cropH = bw / viewRatio
            val top = ((bh - cropH) / 2f).toInt()
            srcRect.set(0, top, bmp.width, (top + cropH).toInt())
        }
        dstRect.set(x, y, x + w, y + h)
        canvas.drawBitmap(bmp, srcRect, dstRect, null)
    }

    fun computeNormalizedWindowRect(
        s: VrControlState,
        outScreen: RectF,
        outMove: RectF,
        outResize: RectF
    ) {
        val vpW = if (s.vrStereoMode) width * 0.5f else width.toFloat()
        val vpH = height.toFloat()
        if (vpW <= 0f || vpH <= 0f) return
        computeWindowRects(0f, 0f, vpW, vpH, 0f, s, outScreen, outMove, outResize)
        outScreen.set(outScreen.left / vpW, outScreen.top / vpH, outScreen.right / vpW, outScreen.bottom / vpH)
        outMove.set(outMove.left / vpW, outMove.top / vpH, outMove.right / vpW, outMove.bottom / vpH)
        outResize.set(outResize.left / vpW, outResize.top / vpH, outResize.right / vpW, outResize.bottom / vpH)
    }

    private fun computeWindowRects(
        vpX: Float,
        vpY: Float,
        vpW: Float,
        vpH: Float,
        eyeParallaxPx: Float,
        s: VrControlState,
        outScreen: RectF,
        outMove: RectF,
        outResize: RectF
    ) {
        val maxW = vpW * 0.94f
        val minW = vpW * 0.30f
        var winW = (vpW * s.winWidthFrac).coerceIn(minW, maxW)
        var winH = winW / s.winAspect.coerceIn(0.6f, 3.0f)
        val maxH = vpH * 0.72f
        if (winH > maxH) {
            winH = maxH
            winW = winH * s.winAspect.coerceIn(0.6f, 3.0f)
        }

        val headShiftX = if (s.headLockEnabled) 0f else -(s.headYawDeg / 55f) * vpW * 0.45f
        val headShiftY = if (s.headLockEnabled) 0f else (s.headPitchDeg / 45f) * vpH * 0.35f

        val cx = vpX + vpW * 0.5f + s.winOffsetX * vpW + headShiftX + eyeParallaxPx
        val cy = vpY + vpH * 0.56f + s.winOffsetY * vpH + headShiftY

        outScreen.set(cx - winW * 0.5f, cy - winH * 0.5f, cx + winW * 0.5f, cy + winH * 0.5f)

        val barW = (winW * 0.34f).coerceAtLeast(if (s.vrStereoMode) 90f else 150f)
        val barH = if (s.vrStereoMode) 22f else 32f
        val barGap = if (s.vrStereoMode) 8f else 12f
        outMove.set(cx - barW * 0.5f, outScreen.top - barGap - barH, cx + barW * 0.5f, outScreen.top - barGap)

        val handleSize = if (s.vrStereoMode) 32f else 48f
        outResize.set(
            outScreen.right - handleSize * 0.55f,
            outScreen.bottom - handleSize * 0.55f,
            outScreen.right + handleSize * 0.65f,
            outScreen.bottom + handleSize * 0.65f
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = state ?: return false
        val vpW = if (s.vrStereoMode) width * 0.5f else width.toFloat()
        val vpH = height.toFloat()
        if (vpW <= 0f || vpH <= 0f) return false

        val localX = if (s.vrStereoMode && event.x > vpW) event.x - vpW else event.x
        val nx = (localX / vpW).coerceIn(0f, 1f)
        val ny = (event.y / vpH).coerceIn(0f, 1f)

        onScreenTouch?.invoke(event.actionMasked, nx, ny)
        return true
    }
}
