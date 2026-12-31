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

enum class WindowBarAction {
    NONE,
    CLOSE,
    BACK,
    RECENTER,
    DRAG_BAR,
    SMALLER,
    BIGGER,
    SCROLL_DOWN,
    SCROLL_UP,
    RESIZE_ARC,
    PC_SCREEN
}

/**
 * v4 Apple Vision Pro-inspired AR/VR Canvas renderer:
 * - Crossfades live camera feed with procedural Lake / Moon / Dunes environments
 * - Translucent glass PC screen + curved white corner resize arc
 * - Floating circular bottom bar: [x] [<] [o] [===drag===] [-] [+] [v] [^]
 * - 2x Cursor Magnifier bubble for effortless clicking of tiny Windows buttons
 * - High-contrast hand skeleton + Auto-Dwell circular progress ring + Click ripple
 */
class VisionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var state: VrControlState? = null
    var onScreenTouch: ((action: Int, nx: Float, ny: Float) -> Unit)? = null

    private val envRenderer = EnvironmentRenderer()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pcBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88000000")
        style = Paint.Style.FILL
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC0B1120")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F1F5F9")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = 17f
        textAlign = Paint.Align.CENTER
    }

    // Bottom floating Vision Pro bar paints
    private val btnCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C4161A24")
        style = Paint.Style.FILL
    }
    private val btnCircleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }
    private val btnIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        textSize = 20f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val dragPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6FFFFFF")
        style = Paint.Style.FILL
    }
    private val dragPillActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF22C55E")
        style = Paint.Style.FILL
    }
    private val cornerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    // High-contrast hand rendering
    private val boneHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA000000")
        strokeWidth = 6.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE38BDF8")
        strokeWidth = 3.2f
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
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val tipAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF38BDF8")
        style = Paint.Style.FILL
    }

    // Cursor + Dwell ring + Drag lock arc
    private val cursorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BB000000")
        style = Paint.Style.STROKE
        strokeWidth = 7.5f
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val dwellArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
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
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    // 2x Zoom lens bubble
    private val lensBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE0B1120")
        style = Paint.Style.FILL
    }
    private val lensStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD22C55E")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    // Subtle trackpad zone
    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }
    private val zoneTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#77E2E8F0")
        textSize = 13f
        textAlign = Paint.Align.CENTER
    }

    private val clipPath = Path()
    private val lensClipPath = Path()
    private val screenRect = RectF()
    private val dragPillRect = RectF()
    private val resizeArcRect = RectF()
    private val shadowRect = RectF()
    private val zoneRect = RectF()
    private val arcRect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val tmpPt = PointF()
    private val tmpPt2 = PointF()

    // Cached bottom bar button hit rects (normalized in viewport [0..1])
    private val btnRects = HashMap<WindowBarAction, RectF>()
    private val barOrder = arrayOf(
        WindowBarAction.CLOSE to "×",
        WindowBarAction.BACK to "‹",
        WindowBarAction.RECENTER to "↻",
        WindowBarAction.DRAG_BAR to "",
        WindowBarAction.SMALLER to "−",
        WindowBarAction.BIGGER to "+",
        WindowBarAction.SCROLL_DOWN to "↓",
        WindowBarAction.SCROLL_UP to "↑"
    )

    private val handConnections = arrayOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4,
        0 to 5, 5 to 6, 6 to 7, 7 to 8,
        5 to 9, 9 to 10, 10 to 11, 11 to 12,
        9 to 13, 13 to 14, 14 to 15, 15 to 16,
        13 to 17, 17 to 18, 18 to 19, 19 to 20,
        0 to 17
    )

    private var darkFallbackShader: LinearGradient? = null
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

    fun mapHandCursorToPointer(camX: Float, camY: Float, s: VrControlState, out: PointF) {
        mapCamToViewport(camX, camY, s, out)
        if (s.trackpadMode) {
            val nx = ((out.x - 0.18f) / 0.64f).coerceIn(0.02f, 0.98f)
            val ny = ((out.y - 0.25f) / 0.66f).coerceIn(0.02f, 0.98f)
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
            drawEye(canvas, 0f, 0f, halfW, h, -ipdPx, s, recordHits = false)
            drawEye(canvas, halfW, 0f, halfW, h, +ipdPx, s, recordHits = true)
            bgPaint.shader = null
            bgPaint.color = Color.BLACK
            canvas.drawRect(halfW - 3f, 0f, halfW + 3f, h, bgPaint)
        } else {
            drawEye(canvas, 0f, 0f, w, h, 0f, s, recordHits = true)
        }

        if (SystemClock.elapsedRealtime() - s.clickFlashTimeMs < 320L ||
            s.dragHoldProgress > 0f || s.dwellProgress > 0f
        ) {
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
        recordHits: Boolean
    ) {
        canvas.save()
        canvas.clipRect(vpX, vpY, vpX + vpW, vpY + vpH)

        // 1. Live camera background
        val camBmp = s.cameraFrame
        if (camBmp != null && !camBmp.isRecycled && s.envBlend < 0.99f) {
            drawCenterCrop(canvas, camBmp, vpX, vpY, vpW, vpH)
        } else {
            if (darkFallbackShader == null || lastShaderH != height) {
                darkFallbackShader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    Color.parseColor("#0B1020"),
                    Color.parseColor("#03050B"),
                    Shader.TileMode.CLAMP
                )
                lastShaderH = height
            }
            bgPaint.shader = darkFallbackShader
            canvas.drawRect(vpX, vpY, vpX + vpW, vpY + vpH, bgPaint)
            bgPaint.shader = null
        }

        // 2. Smoothly crossfade virtual environment (Lake / Moon / Dunes)
        if (s.selectedEnv != VirtualEnv.REAL && s.envBlend > 0.01f) {
            envRenderer.draw(canvas, s.selectedEnv, s.envBlend, vpX, vpY, vpW, vpH)
        }

        // 3. Subtle Air Trackpad hand zone at bottom
        if (s.trackpadMode && s.handTrackingEnabled && !s.vrStereoMode && !s.hand.detected) {
            zoneRect.set(vpX + vpW * 0.28f, vpY + vpH * 0.87f, vpX + vpW * 0.72f, vpY + vpH * 0.96f)
            canvas.drawRoundRect(zoneRect, 18f, 18f, zonePaint)
            canvas.drawText("Rest hand here (or aim + Vol Up to click)", zoneRect.centerX(), zoneRect.centerY() + 5f, zoneTextPaint)
        }

        // 4. Floating PC window rect
        computeWindowRect(vpX, vpY, vpW, vpH, eyeParallaxPx, s, screenRect)

        // Soft shadow behind floating glass window
        shadowRect.set(screenRect)
        shadowRect.offset(0f, 10f)
        shadowRect.inset(-6f, -6f)
        shadowPaint.alpha = (s.windowOpacity * 125f).toInt()
        canvas.drawRoundRect(shadowRect, 24f, 24f, shadowPaint)

        // PC Screen clipped to rounded glass panel
        val winAlpha = (s.windowOpacity * 255f).toInt().coerceIn(110, 255)
        val cornerR = if (s.vrStereoMode) 16f else 22f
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
            subTextPaint.textSize = if (s.vrStereoMode) 12f else 17f
            canvas.drawText(
                "Run start_server.bat as Admin on PC",
                screenRect.centerX(),
                screenRect.centerY() + (if (s.vrStereoMode) 22f else 28f),
                subTextPaint
            )
        }
        canvas.restore()

        // Crisp Vision Pro border
        framePaint.color = when {
            s.activeTarget == GestureTarget.PC_SCREEN -> Color.parseColor("#DD22C55E")
            s.activeTarget == GestureTarget.MOVE_BAR || s.activeTarget == GestureTarget.RESIZE_HANDLE ->
                Color.parseColor("#EE38BDF8")
            else -> Color.parseColor("#4DFFFFFF")
        }
        canvas.drawRoundRect(screenRect, cornerR, cornerR, framePaint)

        // 5. Curved white corner resize arc (bottom-right, just like Vision Pro!)
        val arcOffset = if (s.vrStereoMode) 8f else 12f
        val arcSize = if (s.vrStereoMode) 26f else 38f
        resizeArcRect.set(
            screenRect.right - arcSize + arcOffset,
            screenRect.bottom - arcSize + arcOffset,
            screenRect.right + arcOffset,
            screenRect.bottom + arcOffset
        )
        cornerArcPaint.color = if (s.activeTarget == GestureTarget.RESIZE_HANDLE) {
            Color.parseColor("#FF22C55E")
        } else {
            Color.parseColor("#DDFFFFFF")
        }
        cornerArcPaint.strokeWidth = if (s.vrStereoMode) 4f else 5.5f
        canvas.drawArc(resizeArcRect, 0f, 90f, false, cornerArcPaint)

        // 6. Sleek floating bottom window bar: [×] [‹] [↻] [===pill===] [−] [+] [↓] [↑]
        drawBottomBar(canvas, vpX, vpY, vpW, vpH, s, recordHits)

        // 7. Click ripple animation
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

        // 8. High-contrast hand skeleton (drawn cleanly ON TOP of everything!)
        val hand = s.hand
        if (s.handTrackingEnabled && hand.detected && hand.landmarks.size >= 21) {
            val scale = if (s.vrStereoMode) 0.70f else 1f
            boneHaloPaint.strokeWidth = 6f * scale
            bonePaint.strokeWidth = 3f * scale

            for ((a, b) in handConnections) {
                mapCamToViewport(hand.landmarks[a].x, hand.landmarks[a].y, s, tmpPt)
                mapCamToViewport(hand.landmarks[b].x, hand.landmarks[b].y, s, tmpPt2)
                canvas.drawLine(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, vpX + tmpPt2.x * vpW, vpY + tmpPt2.y * vpH, boneHaloPaint)
                canvas.drawLine(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, vpX + tmpPt2.x * vpW, vpY + tmpPt2.y * vpH, bonePaint)
            }

            // Pinch progress connector line
            mapCamToViewport(hand.landmarks[4].x, hand.landmarks[4].y, s, tmpPt)
            mapCamToViewport(hand.landmarks[8].x, hand.landmarks[8].y, s, tmpPt2)
            pinchLinePaint.strokeWidth = (2.5f + hand.pinchProgress * 3.5f) * scale
            pinchLinePaint.color = if (hand.isPinching) {
                Color.parseColor("#FF22C55E")
            } else {
                Color.argb((110 + hand.pinchProgress * 145).toInt(), 74, 222, 128)
            }
            canvas.drawLine(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, vpX + tmpPt2.x * vpW, vpY + tmpPt2.y * vpH, pinchLinePaint)

            for (i in 0 until 21) {
                val pt = hand.landmarks[i]
                mapCamToViewport(pt.x, pt.y, s, tmpPt)
                val px = vpX + tmpPt.x * vpW
                val py = vpY + tmpPt.y * vpH
                val isKey = (i == 4 || i == 8 || i == 12)
                val r = (if (isKey) 6f else 3.8f) * scale
                canvas.drawCircle(px, py, r + 1.8f * scale, dotHaloPaint)
                canvas.drawCircle(px, py, r, if (isKey) tipAccentPaint else dotPaint)
            }
        }

        // 9. Active pointer reticle (hand cursor OR center gaze dot when Gaze mode is on!)
        val showPointer = (s.handTrackingEnabled && hand.detected) || s.gazeToSelect
        if (showPointer) {
            val ptrX = vpX + s.virtualCursorX * vpW
            val ptrY = vpY + s.virtualCursorY * vpH
            val scale = if (s.vrStereoMode) 0.72f else 1f
            val baseR = if (s.handTrackingEnabled && hand.detected) {
                (23f - hand.pinchProgress * 10f).coerceAtLeast(10f)
            } else {
                13f
            } * scale

            val cursorColor = when {
                hand.isScrollPose -> Color.parseColor("#FFA855F7")
                hand.isRightPinching -> Color.parseColor("#FFFBBF24")
                s.isDraggingPc -> Color.parseColor("#FF10B981")
                hand.isPinching -> Color.parseColor("#FF22C55E")
                else -> Color.parseColor("#FFFFFFFF")
            }

            cursorHaloPaint.strokeWidth = 7f * scale
            cursorRingPaint.strokeWidth = 3.5f * scale
            cursorRingPaint.color = cursorColor
            canvas.drawCircle(ptrX, ptrY, baseR, cursorHaloPaint)
            canvas.drawCircle(ptrX, ptrY, baseR, cursorRingPaint)

            // Dwell auto-click progress ring
            if (s.dwellProgress > 0.02f) {
                val r = baseR + 7f * scale
                arcRect.set(ptrX - r, ptrY - r, ptrX + r, ptrY + r)
                dwellArcPaint.strokeWidth = 4.5f * scale
                canvas.drawArc(arcRect, -90f, s.dwellProgress * 360f, false, dwellArcPaint)
            }

            // Drag-lock hold progress arc
            if (s.dragHoldProgress > 0.02f && !s.isDraggingPc) {
                val r = baseR + 7f * scale
                arcRect.set(ptrX - r, ptrY - r, ptrX + r, ptrY + r)
                dragArcPaint.strokeWidth = 4.5f * scale
                canvas.drawArc(arcRect, -90f, s.dragHoldProgress * 360f, false, dragArcPaint)
            }

            if (hand.isPinching || hand.isRightPinching || !hand.detected) {
                cursorFillPaint.color = cursorColor
                cursorFillPaint.alpha = if (hand.isPinching) 210 else 150
                canvas.drawCircle(ptrX, ptrY, (if (hand.isPinching) 6.5f else 4f) * scale, cursorFillPaint)
            }

            // 10. 2x Cursor Magnifier Zoom Bubble (only when hovering on PC screen!)
            if (s.zoomLensEnabled && pcBmp != null && !pcBmp.isRecycled &&
                screenRect.contains(ptrX, ptrY) && !s.vrStereoMode && s.activePanel == ActivePanel.NONE
            ) {
                drawZoomLens(canvas, pcBmp, ptrX, ptrY, vpX, vpY, vpW, vpH)
            }
        }

        canvas.restore()
    }

    private fun drawBottomBar(
        canvas: Canvas,
        vpX: Float,
        vpY: Float,
        vpW: Float,
        vpH: Float,
        s: VrControlState,
        recordHits: Boolean
    ) {
        val btnR = if (s.vrStereoMode) 14f else 22f
        val gap = if (s.vrStereoMode) 6f else 10f
        val pillW = if (s.vrStereoMode) 66f else 120f
        val pillH = if (s.vrStereoMode) 9f else 13f

        val totalW = (barOrder.size - 1) * (btnR * 2f) + pillW + (barOrder.size - 1) * gap
        var curX = screenRect.centerX() - totalW * 0.5f
        val centerY = (screenRect.bottom + (if (s.vrStereoMode) 22f else 36f))
            .coerceAtMost(vpY + vpH - btnR - 8f)

        if (recordHits) btnRects.clear()

        for ((action, label) in barOrder) {
            if (action == WindowBarAction.DRAG_BAR) {
                dragPillRect.set(curX, centerY - pillH * 0.5f, curX + pillW, centerY + pillH * 0.5f)
                val pillR = pillH * 0.5f
                canvas.drawRoundRect(
                    dragPillRect,
                    pillR,
                    pillR,
                    if (s.activeTarget == GestureTarget.MOVE_BAR) dragPillActivePaint else dragPillPaint
                )
                if (recordHits) {
                    btnRects[action] = RectF(
                        (dragPillRect.left - vpX - 10f) / vpW,
                        (dragPillRect.top - vpY - 14f) / vpH,
                        (dragPillRect.right - vpX + 10f) / vpW,
                        (dragPillRect.bottom - vpY + 14f) / vpH
                    )
                }
                curX += pillW + gap
            } else {
                val cx = curX + btnR
                canvas.drawCircle(cx, centerY, btnR, btnCirclePaint)
                canvas.drawCircle(cx, centerY, btnR, btnCircleStroke)
                btnIconPaint.textSize = if (s.vrStereoMode) 14f else 21f
                canvas.drawText(label, cx, centerY + btnIconPaint.textSize * 0.34f, btnIconPaint)
                if (recordHits) {
                    btnRects[action] = RectF(
                        (cx - btnR - vpX - 4f) / vpW,
                        (centerY - btnR - vpY - 4f) / vpH,
                        (cx + btnR - vpX + 4f) / vpW,
                        (centerY + btnR - vpY + 4f) / vpH
                    )
                }
                curX += btnR * 2f + gap
            }
        }
    }

    private fun drawZoomLens(
        canvas: Canvas,
        pcBmp: Bitmap,
        ptrX: Float,
        ptrY: Float,
        vpX: Float,
        vpY: Float,
        vpW: Float,
        vpH: Float
    ) {
        val u = ((ptrX - screenRect.left) / screenRect.width()).coerceIn(0f, 1f)
        val v = ((ptrY - screenRect.top) / screenRect.height()).coerceIn(0f, 1f)

        val lensR = 62f
        val lensX = (ptrX + 86f).let { if (it + lensR > vpX + vpW - 12f) ptrX - 86f else it }
        val lensY = (ptrY - 76f).coerceAtLeast(vpY + lensR + 48f)

        val halfSrcW = (pcBmp.width * 0.06f).toInt().coerceAtLeast(24)
        val halfSrcH = (pcBmp.height * 0.09f).toInt().coerceAtLeast(24)
        val sx = (u * pcBmp.width).toInt()
        val sy = (v * pcBmp.height).toInt()
        srcRect.set(
            (sx - halfSrcW).coerceAtLeast(0),
            (sy - halfSrcH).coerceAtLeast(0),
            (sx + halfSrcW).coerceAtMost(pcBmp.width),
            (sy + halfSrcH).coerceAtMost(pcBmp.height)
        )
        dstRect.set(lensX - lensR, lensY - lensR, lensX + lensR, lensY + lensR)

        canvas.save()
        lensClipPath.reset()
        lensClipPath.addCircle(lensX, lensY, lensR, Path.Direction.CW)
        canvas.drawCircle(lensX, lensY, lensR, lensBgPaint)
        canvas.clipPath(lensClipPath)
        canvas.drawBitmap(pcBmp, srcRect, dstRect, pcBitmapPaint)
        canvas.restore()

        // Crosshair + clean white ring
        canvas.drawLine(lensX - 12f, lensY, lensX + 12f, lensY, crosshairPaint)
        canvas.drawLine(lensX, lensY - 12f, lensX, lensY + 12f, crosshairPaint)
        canvas.drawCircle(lensX, lensY, lensR, lensStrokePaint)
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

    fun getNormalizedScreenRect(s: VrControlState, out: RectF) {
        val vpW = if (s.vrStereoMode) width * 0.5f else width.toFloat()
        val vpH = height.toFloat()
        if (vpW <= 0f || vpH <= 0f) return
        computeWindowRect(0f, 0f, vpW, vpH, 0f, s, out)
        out.set(out.left / vpW, out.top / vpH, out.right / vpW, out.bottom / vpH)
    }

    fun hitTestAction(nx: Float, ny: Float, s: VrControlState): WindowBarAction {
        for ((action, rect) in btnRects) {
            if (rect.contains(nx, ny)) return action
        }

        val vpW = if (s.vrStereoMode) width * 0.5f else width.toFloat()
        val vpH = height.toFloat()
        if (vpW > 0f && vpH > 0f) {
            computeWindowRect(0f, 0f, vpW, vpH, 0f, s, screenRect)
            val nLeft = screenRect.left / vpW
            val nTop = screenRect.top / vpH
            val nRight = screenRect.right / vpW
            val nBottom = screenRect.bottom / vpH

            // Curved bottom-right resize arc hit area
            val resizePadX = 0.06f
            val resizePadY = 0.09f
            if (nx in (nRight - resizePadX)..(nRight + resizePadX) &&
                ny in (nBottom - resizePadY)..(nBottom + resizePadY)
            ) {
                return WindowBarAction.RESIZE_ARC
            }

            if (nx in nLeft..nRight && ny in nTop..nBottom) {
                return WindowBarAction.PC_SCREEN
            }
        }
        return WindowBarAction.NONE
    }

    private fun computeWindowRect(
        vpX: Float,
        vpY: Float,
        vpW: Float,
        vpH: Float,
        eyeParallaxPx: Float,
        s: VrControlState,
        outScreen: RectF
    ) {
        val maxW = vpW * 0.88f
        val minW = vpW * 0.30f
        var winW = (vpW * s.winWidthFrac).coerceIn(minW, maxW)
        var winH = winW / s.winAspect.coerceIn(0.6f, 3.0f)
        val maxH = vpH * 0.64f
        if (winH > maxH) {
            winH = maxH
            winW = winH * s.winAspect.coerceIn(0.6f, 3.0f)
        }

        // Ultra-stable clamped gyro shift
        val headShiftX = if (s.headLockEnabled) 0f else -(s.headYawDeg / 35f) * vpW * 0.16f
        val headShiftY = if (s.headLockEnabled) 0f else (s.headPitchDeg / 25f) * vpH * 0.10f

        val cx = vpX + vpW * 0.5f + s.winOffsetX * vpW + headShiftX + eyeParallaxPx
        val cy = vpY + vpH * 0.49f + s.winOffsetY * vpH + headShiftY

        outScreen.set(cx - winW * 0.5f, cy - winH * 0.5f, cx + winW * 0.5f, cy + winH * 0.5f)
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
