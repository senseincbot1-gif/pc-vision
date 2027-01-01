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
import kotlin.math.tan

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
 * v5 True World-Lock AR/VR Canvas renderer matching the user's exact sketch:
 * - True 1:1 FOV World-Lock: window stays pinned to its room angle (anchorYaw, anchorPitch)!
 * - Fixed center (+) crosshair aims cleanly as you turn your head / camera
 * - Off-screen "< PC" / "PC >" guide arrow whenever you look away from your pinned window
 * - Big [L] & [R] click pads live in XML on the right; hand skeleton draws cleanly on top
 * - 2x Zoom magnifier lens around center (+) crosshair for tiny PC buttons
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

    // Crisp center (+) aim crosshair
    private val crossHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BB000000")
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }
    private val dwellArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
    }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    // Subtle high-contrast hand dots for right-side [L]/[R] pinch
    private val boneHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99000000")
        strokeWidth = 5.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD38BDF8")
        strokeWidth = 2.8f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BB000000")
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val pinchDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // 2x Zoom lens bubble
    private val lensBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE0B1120")
        style = Paint.Style.FILL
    }
    private val lensStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val lensCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE22C55E")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    // Off-screen PC edge arrow pill
    private val arrowBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC0F172A")
        style = Paint.Style.FILL
    }
    private val arrowTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        textSize = 18f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val clipPath = Path()
    private val lensClipPath = Path()
    private val screenRect = RectF()
    private val dragPillRect = RectF()
    private val resizeArcRect = RectF()
    private val shadowRect = RectF()
    private val arcRect = RectF()
    private val arrowRect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val tmpPt = PointF()
    private val tmpPt2 = PointF()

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

        if (SystemClock.elapsedRealtime() - s.clickFlashTimeMs < 320L || s.dwellProgress > 0f) {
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

        // 2. Smooth environment blend
        if (s.selectedEnv != VirtualEnv.REAL && s.envBlend > 0.01f) {
            envRenderer.draw(canvas, s.selectedEnv, s.envBlend, vpX, vpY, vpW, vpH)
        }

        // 3. World-Locked PC window rect
        computeWindowRect(vpX, vpY, vpW, vpH, eyeParallaxPx, s, screenRect)

        // Off-screen guide arrow when head is turned away from pinned PC window!
        if (screenRect.right < vpX + 18f) {
            drawOffscreenArrow(canvas, vpX + 86f, vpY + vpH * 0.5f, "‹ PC")
        } else if (screenRect.left > vpX + vpW - 18f) {
            drawOffscreenArrow(canvas, vpX + vpW - 140f, vpY + vpH * 0.5f, "PC ›")
        }

        // Soft shadow
        shadowRect.set(screenRect)
        shadowRect.offset(0f, 10f)
        shadowRect.inset(-6f, -6f)
        shadowPaint.alpha = (s.windowOpacity * 120f).toInt()
        canvas.drawRoundRect(shadowRect, 22f, 22f, shadowPaint)

        // PC frame
        val winAlpha = (s.windowOpacity * 255f).toInt().coerceIn(115, 255)
        val cornerR = if (s.vrStereoMode) 14f else 20f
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

        // Border highlight when dragging or aiming
        framePaint.color = when {
            s.pressedL || s.isDraggingPc -> Color.parseColor("#EE22C55E")
            s.activeTarget == GestureTarget.MOVE_BAR || s.activeTarget == GestureTarget.RESIZE_HANDLE ->
                Color.parseColor("#EE38BDF8")
            else -> Color.parseColor("#55FFFFFF")
        }
        canvas.drawRoundRect(screenRect, cornerR, cornerR, framePaint)

        // Curved white bottom-right resize arc
        val arcOffset = if (s.vrStereoMode) 8f else 12f
        val arcSize = if (s.vrStereoMode) 24f else 36f
        resizeArcRect.set(
            screenRect.right - arcSize + arcOffset,
            screenRect.bottom - arcSize + arcOffset,
            screenRect.right + arcOffset,
            screenRect.bottom + arcOffset
        )
        cornerArcPaint.color = if (s.activeTarget == GestureTarget.RESIZE_HANDLE) {
            Color.parseColor("#FF22C55E")
        } else {
            Color.parseColor("#E6FFFFFF")
        }
        canvas.drawArc(resizeArcRect, 0f, 90f, false, cornerArcPaint)

        // Sleek floating bottom bar right below PC window
        drawBottomBar(canvas, vpX, vpY, vpW, vpH, s, recordHits)

        // 4. Hand skeleton (only shown when hand visible — helps aim finger on [L] / [R] pads!)
        val hand = s.hand
        if (s.handTriggerEnabled && hand.detected && hand.landmarks.size >= 21) {
            val scale = if (s.vrStereoMode) 0.70f else 1f
            boneHaloPaint.strokeWidth = 5.5f * scale
            bonePaint.strokeWidth = 2.8f * scale
            for ((a, b) in handConnections) {
                mapCamToViewport(hand.landmarks[a].x, hand.landmarks[a].y, s, tmpPt)
                mapCamToViewport(hand.landmarks[b].x, hand.landmarks[b].y, s, tmpPt2)
                canvas.drawLine(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, vpX + tmpPt2.x * vpW, vpY + tmpPt2.y * vpH, boneHaloPaint)
                canvas.drawLine(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, vpX + tmpPt2.x * vpW, vpY + tmpPt2.y * vpH, bonePaint)
            }
            for (i in 0 until 21) {
                mapCamToViewport(hand.landmarks[i].x, hand.landmarks[i].y, s, tmpPt)
                val px = vpX + tmpPt.x * vpW
                val py = vpY + tmpPt.y * vpH
                val r = (if (i == 4 || i == 8) 5.5f else 3.2f) * scale
                canvas.drawCircle(px, py, r + 1.8f * scale, dotHaloPaint)
                canvas.drawCircle(px, py, r, dotPaint)
            }
            // Pinch dot at index fingertip
            mapCamToViewport(hand.cursorX, hand.cursorY, s, tmpPt)
            pinchDotPaint.color = if (hand.isPinching) Color.parseColor("#FF22C55E") else Color.parseColor("#FF38BDF8")
            canvas.drawCircle(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, 9f * scale, dotHaloPaint)
            canvas.drawCircle(vpX + tmpPt.x * vpW, vpY + tmpPt.y * vpH, 6.5f * scale, pinchDotPaint)
        }

        // 5. Center (+) crosshair (exact match to user's sketch!)
        val cx = vpX + vpW * 0.5f
        val cy = vpY + vpH * 0.5f
        val arm = if (s.vrStereoMode) 11f else 15f
        crossPaint.color = when {
            s.pressedL || s.isDraggingPc -> Color.parseColor("#FF22C55E")
            s.pressedR -> Color.parseColor("#FFFBBF24")
            screenRect.contains(cx, cy) -> Color.WHITE
            else -> Color.parseColor("#99FFFFFF")
        }
        canvas.drawLine(cx - arm, cy, cx + arm, cy, crossHaloPaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, crossHaloPaint)
        canvas.drawLine(cx - arm, cy, cx + arm, cy, crossPaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, crossPaint)

        // Optional dwell ring around (+)
        if (s.dwellProgress > 0.02f) {
            val r = arm + 9f
            arcRect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(arcRect, -90f, s.dwellProgress * 360f, false, dwellArcPaint)
        }

        // Click ripple flash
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

        // 6. Subtle 2x zoom bubble near top-right corner of PC (never blocks center crosshair!)
        if (s.zoomLensEnabled && pcBmp != null && !pcBmp.isRecycled &&
            screenRect.contains(cx, cy) && !s.vrStereoMode && s.activePanel == ActivePanel.NONE
        ) {
            drawZoomLens(canvas, pcBmp, cx, cy, vpX, vpY, vpW)
        }

        canvas.restore()
    }

    private fun drawOffscreenArrow(canvas: Canvas, x: Float, y: Float, label: String) {
        arrowRect.set(x - 42f, y - 22f, x + 42f, y + 22f)
        canvas.drawRoundRect(arrowRect, 22f, 22f, arrowBgPaint)
        canvas.drawRoundRect(arrowRect, 22f, 22f, framePaint)
        canvas.drawText(label, x, y + 6f, arrowTextPaint)
    }

    private fun drawZoomLens(
        canvas: Canvas,
        pcBmp: Bitmap,
        aimX: Float,
        aimY: Float,
        vpX: Float,
        vpY: Float,
        vpW: Float
    ) {
        val u = ((aimX - screenRect.left) / screenRect.width()).coerceIn(0f, 1f)
        val v = ((aimY - screenRect.top) / screenRect.height()).coerceIn(0f, 1f)

        val lensR = 46f
        val lensX = vpX + vpW - 180f
        val lensY = vpY + 98f

        val halfSrcW = (pcBmp.width * 0.055f).toInt().coerceAtLeast(22)
        val halfSrcH = (pcBmp.height * 0.085f).toInt().coerceAtLeast(22)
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

        canvas.drawLine(lensX - 10f, lensY, lensX + 10f, lensY, lensCrossPaint)
        canvas.drawLine(lensX, lensY - 10f, lensX, lensY + 10f, lensCrossPaint)
        canvas.drawCircle(lensX, lensY, lensR, lensStrokePaint)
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
        val btnR = if (s.vrStereoMode) 13f else 20f
        val gap = if (s.vrStereoMode) 5f else 9f
        val pillW = if (s.vrStereoMode) 60f else 112f
        val pillH = if (s.vrStereoMode) 8f else 12f

        val totalW = (barOrder.size - 1) * (btnR * 2f) + pillW + (barOrder.size - 1) * gap
        var curX = screenRect.centerX() - totalW * 0.5f
        val centerY = screenRect.bottom + (if (s.vrStereoMode) 20f else 32f)

        if (recordHits) btnRects.clear()
        if (centerY < vpY - 40f || centerY > vpY + vpH + 40f) return

        for ((action, label) in barOrder) {
            if (action == WindowBarAction.DRAG_BAR) {
                dragPillRect.set(curX, centerY - pillH * 0.5f, curX + pillW, centerY + pillH * 0.5f)
                val pillR = pillH * 0.5f
                canvas.drawRoundRect(
                    dragPillRect, pillR, pillR,
                    if (s.activeTarget == GestureTarget.MOVE_BAR) dragPillActivePaint else dragPillPaint
                )
                if (recordHits) {
                    btnRects[action] = RectF(
                        (dragPillRect.left - vpX - 10f) / vpW,
                        (dragPillRect.top - vpY - 16f) / vpH,
                        (dragPillRect.right - vpX + 10f) / vpW,
                        (dragPillRect.bottom - vpY + 16f) / vpH
                    )
                }
                curX += pillW + gap
            } else {
                val cx = curX + btnR
                canvas.drawCircle(cx, centerY, btnR, btnCirclePaint)
                canvas.drawCircle(cx, centerY, btnR, btnCircleStroke)
                btnIconPaint.textSize = if (s.vrStereoMode) 13f else 20f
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

            if (nx in (nRight - 0.06f)..(nRight + 0.06f) &&
                ny in (nBottom - 0.09f)..(nBottom + 0.09f)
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
        val maxW = vpW * 0.86f
        val minW = vpW * 0.30f
        var winW = (vpW * s.winWidthFrac).coerceIn(minW, maxW)
        var winH = winW / s.winAspect.coerceIn(0.6f, 3.0f)
        val maxH = vpH * 0.68f
        if (winH > maxH) {
            winH = maxH
            winW = winH * s.winAspect.coerceIn(0.6f, 3.0f)
        }

        // 3D TANGENT-PROJECTION True World-Lock:
        // Keeps the PC screen glued pixel-for-pixel to a real wall spot as you turn the camera!
        val dYawRaw = wrapAngle(s.headYawDeg - s.anchorYawDeg)
        val dYaw = (if (s.invertYaw) -dYawRaw else dYawRaw)
        val dPitch = s.headPitchDeg - s.anchorPitchDeg

        val headShiftX: Float
        val headShiftY: Float
        if (s.headLockEnabled) {
            headShiftX = 0f
            headShiftY = 0f
        } else if (kotlin.math.abs(dYaw) > 78f) {
            // Far behind user -> park cleanly off-screen so off-screen arrow points back
            headShiftX = if (dYaw > 0f) -vpW * 2.5f else vpW * 2.5f
            headShiftY = 0f
        } else {
            val hHalfTan = tan(Math.toRadians(31.0)).toFloat() // ~62 deg horizontal camera FOV
            val vHalfTan = tan(Math.toRadians(19.0)).toFloat() // ~38 deg vertical camera FOV
            val yawClamped = dYaw.coerceIn(-75f, 75f)
            val pitchClamped = dPitch.coerceIn(-60f, 60f)
            headShiftX = -(tan(Math.toRadians(yawClamped.toDouble())).toFloat() / hHalfTan) * (vpW * 0.5f)
            headShiftY = (tan(Math.toRadians(pitchClamped.toDouble())).toFloat() / vHalfTan) * (vpH * 0.5f)
        }

        val cx = vpX + vpW * 0.5f + headShiftX + eyeParallaxPx
        val cy = vpY + vpH * 0.50f + headShiftY

        outScreen.set(cx - winW * 0.5f, cy - winH * 0.5f, cx + winW * 0.5f, cy + winH * 0.5f)
    }

    private fun wrapAngle(deg: Float): Float {
        var a = deg
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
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
