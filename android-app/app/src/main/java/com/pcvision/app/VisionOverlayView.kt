package com.pcvision.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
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
 * v3 AR/VR Canvas renderer:
 * - Translucent Glass PC window (60% / 80% / 100%) so your real hand shows through!
 * - High-contrast hand skeleton (dark outline + glowing cyan/white bones) ALWAYS visible on top
 * - Thumb-to-index pinch line that lights up green as fingers come together
 * - Air Trackpad subtle zone guide at bottom (keep hand in clear camera view, control full PC!)
 * - Animated Drag-Lock arc around cursor while holding pinch
 * - Gentle, clamped ultra-stable gyro parallax (never flies off-screen!)
 */
class VisionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var state: VrControlState? = null
    var onScreenTouch: ((action: Int, nx: Float, ny: Float) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pcBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66000000")
        style = Paint.Style.FILL
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9938BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BB0F172A")
        style = Paint.Style.FILL
    }
    private val barTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 15f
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
        color = Color.parseColor("#CC0B1120")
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
        textSize = 18f
        textAlign = Paint.Align.LEFT
    }
    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99090D16")
        style = Paint.Style.FILL
    }

    // High-contrast hand rendering (clearly visible ON TOP of bright or dark PC screens!)
    private val boneHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA000000")
        strokeWidth = 7f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE38BDF8")
        strokeWidth = 3.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pinchLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC000000")
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFFFF")
        style = Paint.Style.FILL
    }
    private val tipAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF38BDF8")
        style = Paint.Style.FILL
    }
    private val cursorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA000000")
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }
    private val dragArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF22C55E")
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }
    private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD0F172A")
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        textSize = 16f
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }
    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4438BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }
    private val zoneTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88CBD5E1")
        textSize = 14f
        textAlign = Paint.Align.CENTER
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
    private val zoneRect = RectF()
    private val arcRect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val tmpPt = PointF()
    private val tmpPt2 = PointF()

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

    /**
     * Converts raw camera hand cursor -> active viewport cursor.
     * In Air Trackpad mode, holding your hand comfortably in the middle/lower zone
     * smoothly maps across the entire PC screen so you never have to block the screen!
     */
    fun mapHandCursorToPointer(camX: Float, camY: Float, s: VrControlState, out: PointF) {
        mapCamToViewport(camX, camY, s, out)
        if (s.trackpadMode) {
            // Active comfortable hand box: x in [0.18..0.82], y in [0.28..0.92]
            val nx = ((out.x - 0.18f) / 0.64f).coerceIn(0.02f, 0.98f)
            val ny = ((out.y - 0.28f) / 0.64f).coerceIn(0.02f, 0.98f)
            out.set(nx, ny)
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

        if (SystemClock.elapsedRealtime() - s.clickFlashTimeMs < 320L || s.dragHoldProgress > 0f) {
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

        // 1. Live Camera Background (or Cinema dark gradient)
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

        // 2. Subtle Hand Trackpad Zone guide when Trackpad mode is active
        if (s.trackpadMode && !s.vrStereoMode) {
            zoneRect.set(vpX + vpW * 0.22f, vpY + vpH * 0.78f, vpX + vpW * 0.78f, vpY + vpH * 0.94f)
            canvas.drawRoundRect(zoneRect, 18f, 18f, zonePaint)
            if (!s.hand.detected) {
                canvas.drawText("HAND ZONE (keep hand here)", zoneRect.centerX(), zoneRect.centerY() + 5f, zoneTextPaint)
            }
        }

        // 3. Floating PC window geometry
        computeWindowRects(vpX, vpY, vpW, vpH, eyeParallaxPx, s, screenRect, moveBarRect, resizeRect)

        // 4. Soft shadow
        shadowRect.set(screenRect)
        shadowRect.offset(0f, 8f)
        shadowRect.inset(-5f, -5f)
        shadowPaint.alpha = (s.windowOpacity * 110f).toInt()
        canvas.drawRoundRect(shadowRect, 20f, 20f, shadowPaint)

        // 5. Glass-transparent PC screen (so your real hand shows through behind it!)
        var effectiveOpacity = s.windowOpacity
        if (s.hand.detected && !s.trackpadMode && !s.cinemaMode) {
            // Gently make screen even more see-through when your hand passes right behind it
            effectiveOpacity = (effectiveOpacity - 0.12f).coerceAtLeast(0.42f)
        }
        val winAlpha = (effectiveOpacity * 255f).toInt().coerceIn(100, 255)

        val cornerR = if (s.vrStereoMode) 14f else 18f
        clipPath.reset()
        clipPath.addRoundRect(screenRect, cornerR, cornerR, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        val pcBmp = s.pcFrame
        if (pcBmp != null && !pcBmp.isRecycled) {
            pcBitmapPaint.alpha = winAlpha
            srcRect.set(0, 0, pcBmp.width, pcBmp.height)
            canvas.drawBitmap(pcBmp, srcRect, screenRect, pcBitmapPaint)
        } else {
            placeholderPaint.alpha = winAlpha
            canvas.drawRect(screenRect, placeholderPaint)
            textPaint.textSize = if (s.vrStereoMode) 18f else 26f
            canvas.drawText(s.connectionStatus, screenRect.centerX(), screenRect.centerY() - 10f, textPaint)
            subTextPaint.textSize = if (s.vrStereoMode) 13f else 17f
            canvas.drawText(
                "Hotspot? Run start_server.bat as Admin on PC",
                screenRect.centerX(),
                screenRect.centerY() + (if (s.vrStereoMode) 22f else 28f),
                subTextPaint
            )
        }
        canvas.restore()

        // Border around floating window
        framePaint.color = when {
            s.activeTarget == GestureTarget.PC_SCREEN -> Color.parseColor("#EE22C55E")
            s.activeTarget == GestureTarget.MOVE_BAR || s.activeTarget == GestureTarget.RESIZE_HANDLE ->
                Color.parseColor("#EEFBBF24")
            s.isConnected -> Color.parseColor("#BB38BDF8")
            else -> Color.parseColor("#AAFBBF24")
        }
        canvas.drawRoundRect(screenRect, cornerR, cornerR, framePaint)

        // 6. Move bar (top)
        val moveActive = s.activeTarget == GestureTarget.MOVE_BAR
        val barR = moveBarRect.height() * 0.5f
        canvas.drawRoundRect(moveBarRect, barR, barR, if (moveActive) handleActivePaint else barPaint)
        canvas.drawRoundRect(moveBarRect, barR, barR, framePaint)
        barTextPaint.textSize = if (s.vrStereoMode) 11f else 15f
        canvas.drawText(
            if (moveActive) "MOVING..." else "⠿  MOVE",
            moveBarRect.centerX(),
            moveBarRect.centerY() + (if (s.vrStereoMode) 4f else 5f),
            barTextPaint
        )

        // 7. Resize handle (bottom-right)
        val resizeActive = s.activeTarget == GestureTarget.RESIZE_HANDLE
        val hr = resizeRect.height() * 0.5f
        canvas.drawRoundRect(resizeRect, hr, hr, if (resizeActive) handleActivePaint else handlePaint)
        handleIconPaint.textSize = if (s.vrStereoMode) 15f else 21f
        canvas.drawText("⤢", resizeRect.centerX(), resizeRect.centerY() + (if (s.vrStereoMode) 5f else 7f), handleIconPaint)

        // 8. Click ripple flash
        val elapsed = SystemClock.elapsedRealtime() - s.clickFlashTimeMs
        if (elapsed in 0..320L) {
            val t = elapsed / 320f
            val fx = vpX + s.clickFlashX * vpW
            val fy = vpY + s.clickFlashY * vpH
            flashPaint.color = if (s.clickFlashIsRight) {
                Color.argb(((1f - t) * 235).toInt(), 251, 191, 36)
            } else {
                Color.argb(((1f - t) * 235).toInt(), 34, 197, 94)
            }
            canvas.drawCircle(fx, fy, 12f + t * 44f, flashPaint)
        }

        // 9. High-contrast hand skeleton ALWAYS drawn cleanly ON TOP of the PC screen!
        val hand = s.hand
        if (hand.detected && hand.landmarks.size >= 21) {
            val scale = if (s.vrStereoMode) 0.72f else 1f
            boneHaloPaint.strokeWidth = 6.5f * scale
            bonePaint.strokeWidth = 3.2f * scale

            for ((a, b) in handConnections) {
                mapCamToViewport(hand.landmarks[a].x, hand.landmarks[a].y, s, tmpPt)
                mapCamToViewport(hand.landmarks[b].x, hand.landmarks[b].y, s, tmpPt2)
                val x1 = vpX + tmpPt.x * vpW
                val y1 = vpY + tmpPt.y * vpH
                val x2 = vpX + tmpPt2.x * vpW
                val y2 = vpY + tmpPt2.y * vpH
                canvas.drawLine(x1, y1, x2, y2, boneHaloPaint)
                canvas.drawLine(x1, y1, x2, y2, bonePaint)
            }

            // Pinch connector line between thumb tip (4) & index tip (8)
            mapCamToViewport(hand.landmarks[4].x, hand.landmarks[4].y, s, tmpPt)
            mapCamToViewport(hand.landmarks[8].x, hand.landmarks[8].y, s, tmpPt2)
            pinchLinePaint.strokeWidth = (2.5f + hand.pinchProgress * 3.5f) * scale
            pinchLinePaint.color = if (hand.isPinching) {
                Color.parseColor("#FF22C55E")
            } else {
                Color.argb((110 + hand.pinchProgress * 145).toInt(), 74, 222, 128)
            }
            canvas.drawLine(
                vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH,
                vpX + tmpPt2.x * vpW, vpY + tmpPt2.y * vpH,
                pinchLinePaint
            )

            // Landmark dots with dark outline halo so they pop over white websites too
            for (i in 0 until 21) {
                val pt = hand.landmarks[i]
                mapCamToViewport(pt.x, pt.y, s, tmpPt)
                val px = vpX + tmpPt.x * vpW
                val py = vpY + tmpPt.y * vpH
                val isKeyTip = (i == 4 || i == 8 || i == 12)
                val r = (if (isKeyTip) 6.5f else 4.2f) * scale
                canvas.drawCircle(px, py, r + 2f * scale, dotHaloPaint)
                canvas.drawCircle(px, py, r, if (isKeyTip) tipAccentPaint else dotPaint)
            }

            // Virtual cursor reticle (amplified in Air Trackpad mode!)
            val cx = vpX + s.virtualCursorX * vpW
            val cy = vpY + s.virtualCursorY * vpH
            val ringR = (25f - hand.pinchProgress * 12f).coerceAtLeast(11f) * scale

            val cursorColor = when {
                hand.isScrollPose -> Color.parseColor("#FFA855F7")
                hand.isRightPinching -> Color.parseColor("#FFFBBF24")
                s.isDraggingPc -> Color.parseColor("#FF10B981")
                hand.isPinching -> Color.parseColor("#FF22C55E")
                hand.pinchProgress > 0.60f -> Color.parseColor("#FF4ADE80")
                else -> Color.parseColor("#FF38BDF8")
            }

            cursorHaloPaint.strokeWidth = 8.5f * scale
            cursorRingPaint.strokeWidth = 4.5f * scale
            cursorRingPaint.color = cursorColor
            canvas.drawCircle(cx, cy, ringR, cursorHaloPaint)
            canvas.drawCircle(cx, cy, ringR, cursorRingPaint)

            // Drag-lock progress arc around cursor while holding pinch (0 -> 300ms)
            if (s.dragHoldProgress > 0.01f && !s.isDraggingPc) {
                val arcR = ringR + 7f * scale
                arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
                dragArcPaint.strokeWidth = 5f * scale
                canvas.drawArc(arcRect, -90f, s.dragHoldProgress * 360f, false, dragArcPaint)
            }

            if (hand.isPinching || hand.isRightPinching || hand.isScrollPose) {
                cursorFillPaint.color = cursorColor
                cursorFillPaint.alpha = 200
                canvas.drawCircle(cx, cy, 7.5f * scale, cursorFillPaint)
            }

            if (showHud && hand.gestureLabel.isNotEmpty()) {
                val label = when {
                    s.activeTarget == GestureTarget.MOVE_BAR -> "MOVE"
                    s.activeTarget == GestureTarget.RESIZE_HANDLE -> "RESIZE"
                    s.isDraggingPc -> "DRAG LOCK"
                    else -> hand.gestureLabel
                }
                badgeTextPaint.textSize = if (s.vrStereoMode) 12f else 16f
                val tw = badgeTextPaint.measureText(label)
                val bx = (cx + 22f * scale).coerceAtMost(vpX + vpW - tw - 20f)
                val by = (cy - 22f * scale).coerceAtLeast(vpY + 24f)
                badgeRect.set(bx - 8f, by - badgeTextPaint.textSize, bx + tw + 8f, by + 7f)
                canvas.drawRoundRect(badgeRect, 9f, 9f, badgeBgPaint)
                canvas.drawText(label, bx, by, badgeTextPaint)
            }
        }

        // 10. Bottom compact HUD
        if (showHud) {
            hudPaint.textSize = if (s.vrStereoMode) 13f else 17f
            val modeLabel = if (s.vrStereoMode) "VR" else "AR"
            val ptrLabel = if (s.trackpadMode) "Trackpad" else "Direct"
            val gyroLabel = if (s.headLockEnabled) "Fixed" else "Smooth"
            val handLabel = if (s.hand.detected) {
                if (s.isDraggingPc) "DRAG" else s.hand.gestureLabel
            } else {
                s.handStatus
            }
            val msg = "$modeLabel | $ptrLabel | $gyroLabel | ${s.streamFps} FPS | $handLabel"
            val mw = hudPaint.measureText(msg)
            badgeRect.set(vpX + 10f, vpY + vpH - 38f, vpX + 24f + mw, vpY + vpH - 6f)
            canvas.drawRoundRect(badgeRect, 11f, 11f, hudBgPaint)
            canvas.drawText(msg, vpX + 17f, vpY + vpH - 15f, hudPaint)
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
        val maxH = vpH * 0.66f
        if (winH > maxH) {
            winH = maxH
            winW = winH * s.winAspect.coerceIn(0.6f, 3.0f)
        }

        // Ultra-stable clamped gyro shift (subtle & steady, never runs off-screen!)
        val headShiftX = if (s.headLockEnabled) 0f else -(s.headYawDeg / 35f) * vpW * 0.18f
        val headShiftY = if (s.headLockEnabled) 0f else (s.headPitchDeg / 25f) * vpH * 0.12f

        val cx = vpX + vpW * 0.5f + s.winOffsetX * vpW + headShiftX + eyeParallaxPx
        val cy = vpY + vpH * 0.50f + s.winOffsetY * vpH + headShiftY

        outScreen.set(cx - winW * 0.5f, cy - winH * 0.5f, cx + winW * 0.5f, cy + winH * 0.5f)

        val barW = (winW * 0.34f).coerceAtLeast(if (s.vrStereoMode) 88f else 145f)
        val barH = if (s.vrStereoMode) 22f else 30f
        val barGap = if (s.vrStereoMode) 7f else 10f
        outMove.set(cx - barW * 0.5f, outScreen.top - barGap - barH, cx + barW * 0.5f, outScreen.top - barGap)

        val handleSize = if (s.vrStereoMode) 30f else 46f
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
