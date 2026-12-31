package com.pcvision.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Renders both AR Single-Screen mode (no VR box needed) and VR Stereo Side-by-Side mode
 * (for Cardboard-style headsets). Draws live camera passthrough (or dark cinema gradient),
 * the floating PC monitor window with gyro shift, move/resize handles, hand landmarks,
 * and the pinch cursor dot (cyan -> green when pinching).
 */
class VisionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var state: VrControlState? = null
    var onScreenTouch: ((action: Int, nx: Float, ny: Float) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6638BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA0F172A")
        style = Paint.Style.FILL
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC38BDF8")
        style = Paint.Style.FILL
    }
    private val handleActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF22C55E")
        style = Paint.Style.FILL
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
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC94A3B8")
        textSize = 22f
        textAlign = Paint.Align.LEFT
    }
    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8838BDF8")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD38BDF8")
        style = Paint.Style.FILL
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val dividerPaint = Paint().apply {
        color = Color.BLACK
        strokeWidth = 6f
    }
    private val clipPath = Path()
    private val screenRect = RectF()
    private val moveBarRect = RectF()
    private val resizeRect = RectF()
    private val srcRect = android.graphics.Rect()
    private val dstRect = RectF()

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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = state ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (s.vrStereoMode) {
            val halfW = w * 0.5f
            val ipdPx = w * 0.012f
            drawEye(canvas, 0f, 0f, halfW, h, -ipdPx, s, showHud = false)
            drawEye(canvas, halfW, 0f, halfW, h, +ipdPx, s, showHud = true)
            canvas.drawLine(halfW, 0f, halfW, h, dividerPaint)
        } else {
            drawEye(canvas, 0f, 0f, w, h, 0f, s, showHud = true)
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

        // 1. Background: Cinema Mode dark sky OR live Camera passthrough
        val camBmp = s.cameraFrame
        if (s.cinemaMode || camBmp == null || camBmp.isRecycled) {
            if (cinemaShader == null || lastShaderH != height) {
                cinemaShader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    Color.parseColor("#0B1026"),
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

        // 2. Compute floating PC window rect in this eye's viewport
        computeWindowRects(vpX, vpY, vpW, vpH, eyeParallaxPx, s, screenRect, moveBarRect, resizeRect)

        // 3. Draw soft shadow behind floating window
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66000000")
            style = Paint.Style.FILL
        }
        val shadowRect = RectF(screenRect).apply { offset(0f, 10f); inset(-6f, -6f) }
        canvas.drawRoundRect(shadowRect, 20f, 20f, shadowPaint)

        // 4. Draw PC stream frame clipped inside rounded floating window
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
            textPaint.textSize = if (s.vrStereoMode) 20f else 30f
            canvas.drawText(
                s.connectionStatus,
                screenRect.centerX(),
                screenRect.centerY(),
                textPaint
            )
            val subPaint = Paint(textPaint).apply {
                color = Color.parseColor("#64748B")
                textSize = if (s.vrStereoMode) 14f else 20f
            }
            canvas.drawText(
                "Run start_server.bat on PC (same Wi-Fi)",
                screenRect.centerX(),
                screenRect.centerY() + (if (s.vrStereoMode) 28f else 38f),
                subPaint
            )
        }
        canvas.restore()

        // Border around floating window
        framePaint.color = when {
            s.activeTarget == GestureTarget.PC_SCREEN -> Color.parseColor("#AA22C55E")
            s.isConnected -> Color.parseColor("#8838BDF8")
            else -> Color.parseColor("#66FBBF24")
        }
        canvas.drawRoundRect(screenRect, cornerR, cornerR, framePaint)

        // 5. Draw Move Bar (top pill)
        val moveActive = s.activeTarget == GestureTarget.MOVE_BAR
        canvas.drawRoundRect(
            moveBarRect,
            moveBarRect.height() / 2f,
            moveBarRect.height() / 2f,
            if (moveActive) handleActivePaint else barPaint
        )
        canvas.drawRoundRect(
            moveBarRect,
            moveBarRect.height() / 2f,
            moveBarRect.height() / 2f,
            framePaint
        )

        // 6. Draw Resize Handle (bottom-right circle/pill)
        val resizeActive = s.activeTarget == GestureTarget.RESIZE_HANDLE
        canvas.drawRoundRect(
            resizeRect,
            resizeRect.height() / 2f,
            resizeRect.height() / 2f,
            if (resizeActive) handleActivePaint else handlePaint
        )

        // 7. Draw Hand landmarks & pinch cursor
        val hand = s.hand
        if (hand.detected && hand.landmarks.size >= 21) {
            for ((a, b) in handConnections) {
                val p1 = hand.landmarks[a]
                val p2 = hand.landmarks[b]
                canvas.drawLine(
                    vpX + p1.x * vpW, vpY + p1.y * vpH,
                    vpX + p2.x * vpW, vpY + p2.y * vpH,
                    bonePaint
                )
            }
            for (pt in hand.landmarks) {
                canvas.drawCircle(
                    vpX + pt.x * vpW,
                    vpY + pt.y * vpH,
                    if (s.vrStereoMode) 3.5f else 5f,
                    dotPaint
                )
            }

            // Cursor reticle at index fingertip
            val cx = vpX + hand.cursorX * vpW
            val cy = vpY + hand.cursorY * vpH
            val radius = if (hand.isPinching) 11f else 17f
            cursorRingPaint.color = if (hand.isPinching) Color.parseColor("#FF22C55E") else Color.parseColor("#FF38BDF8")
            canvas.drawCircle(cx, cy, if (s.vrStereoMode) radius * 0.8f else radius, cursorRingPaint)
            if (hand.isPinching) {
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#BB22C55E") }
                canvas.drawCircle(cx, cy, if (s.vrStereoMode) 5f else 7f, fill)
            }
        }

        // 8. Tiny status HUD (bottom-left)
        if (showHud) {
            hudPaint.textSize = if (s.vrStereoMode) 16f else 22f
            val modeLabel = if (s.vrStereoMode) "VR" else "AR"
            val handLabel = if (s.hand.detected) {
                if (s.hand.isPinching) "PINCH" else "HAND OK"
            } else {
                s.handStatus
            }
            canvas.drawText(
                "$modeLabel | ${s.streamFps} FPS | ${s.connectionStatus} | $handLabel",
                vpX + 18f,
                vpY + vpH - 18f,
                hudPaint
            )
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
        val maxW = vpW * 0.92f
        val minW = vpW * 0.30f
        var winW = (vpW * s.winWidthFrac).coerceIn(minW, maxW)
        var winH = winW / s.winAspect.coerceIn(0.6f, 3.0f)
        val maxH = vpH * 0.78f
        if (winH > maxH) {
            winH = maxH
            winW = winH * s.winAspect.coerceIn(0.6f, 3.0f)
        }

        // Convert head yaw/pitch into smooth window offset (negative so window feels anchored in room).
        val headShiftX = -(s.headYawDeg / 55f) * vpW * 0.45f
        val headShiftY = (s.headPitchDeg / 45f) * vpH * 0.35f

        val cx = vpX + vpW * 0.5f + s.winOffsetX * vpW + headShiftX + eyeParallaxPx
        val cy = vpY + vpH * 0.52f + s.winOffsetY * vpH + headShiftY

        outScreen.set(cx - winW * 0.5f, cy - winH * 0.5f, cx + winW * 0.5f, cy + winH * 0.5f)

        val barW = winW * 0.34f
        val barH = if (s.vrStereoMode) 14f else 18f
        val barGap = if (s.vrStereoMode) 10f else 14f
        outMove.set(cx - barW * 0.5f, outScreen.top - barGap - barH, cx + barW * 0.5f, outScreen.top - barGap)

        val handleSize = if (s.vrStereoMode) 26f else 36f
        outResize.set(
            outScreen.right - handleSize * 0.6f,
            outScreen.bottom - handleSize * 0.6f,
            outScreen.right + handleSize * 0.8f,
            outScreen.bottom + handleSize * 0.8f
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
