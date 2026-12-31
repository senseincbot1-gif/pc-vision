package com.pcvision.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader

/**
 * Lightweight procedural virtual landscapes (zero asset bloat!) matching the Vision Pro
 * environment cards: Lake, Moon, and Dunes. Crossfades smoothly with real camera feed.
 */
class EnvironmentRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mountainPath = Path()
    private val nearHillPath = Path()
    private val starSeed = Array(42) { i ->
        val x = ((i * 73 + 19) % 100) / 100f
        val y = ((i * 37 + 11) % 58) / 100f
        val r = 1.2f + (i % 3) * 0.9f
        Triple(x, y, r)
    }

    private var cachedEnv: VirtualEnv? = null
    private var cachedW = 0f
    private var cachedH = 0f
    private var skyShader: LinearGradient? = null
    private var waterShader: LinearGradient? = null
    private var glowShader: RadialGradient? = null

    fun draw(canvas: Canvas, env: VirtualEnv, blend: Float, x: Float, y: Float, w: Float, h: Float) {
        if (env == VirtualEnv.REAL || blend <= 0.01f) return
        val alpha = (blend * 255f).toInt().coerceIn(0, 255)

        if (cachedEnv != env || cachedW != w || cachedH != h) {
            cachedEnv = env
            cachedW = w
            cachedH = h
            rebuildShaders(env, x, y, w, h)
        }

        canvas.save()
        canvas.translate(x, y)
        paint.style = Paint.Style.FILL

        when (env) {
            VirtualEnv.LAKE -> drawLake(canvas, w, h, alpha)
            VirtualEnv.MOON -> drawMoon(canvas, w, h, alpha)
            VirtualEnv.DUNES -> drawDunes(canvas, w, h, alpha)
            VirtualEnv.REAL -> Unit
        }

        canvas.restore()
    }

    private fun rebuildShaders(env: VirtualEnv, x: Float, y: Float, w: Float, h: Float) {
        when (env) {
            VirtualEnv.LAKE -> {
                skyShader = LinearGradient(
                    0f, 0f, 0f, h * 0.62f,
                    intArrayOf(
                        Color.parseColor("#1D1B42"),
                        Color.parseColor("#513F6E"),
                        Color.parseColor("#B888A6")
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                waterShader = LinearGradient(
                    0f, h * 0.62f, 0f, h,
                    intArrayOf(
                        Color.parseColor("#7E658D"),
                        Color.parseColor("#2A2C54"),
                        Color.parseColor("#0D1226")
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                glowShader = RadialGradient(
                    w * 0.5f, h * 0.60f, w * 0.35f,
                    Color.parseColor("#99FFD6E0"),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
            }
            VirtualEnv.MOON -> {
                skyShader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(
                        Color.parseColor("#02040A"),
                        Color.parseColor("#060B18"),
                        Color.parseColor("#0E1424")
                    ),
                    floatArrayOf(0f, 0.6f, 1f),
                    Shader.TileMode.CLAMP
                )
                glowShader = RadialGradient(
                    w * 0.68f, h * 0.28f, w * 0.16f,
                    intArrayOf(
                        Color.parseColor("#FF7DD3FC"),
                        Color.parseColor("#8838BDF8"),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP
                )
                waterShader = LinearGradient(
                    0f, h * 0.68f, 0f, h,
                    intArrayOf(
                        Color.parseColor("#6B7280"),
                        Color.parseColor("#374151"),
                        Color.parseColor("#111827")
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            VirtualEnv.DUNES -> {
                skyShader = LinearGradient(
                    0f, 0f, 0f, h * 0.65f,
                    intArrayOf(
                        Color.parseColor("#5486B8"),
                        Color.parseColor("#9CC2DD"),
                        Color.parseColor("#F3D5B5")
                    ),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                waterShader = LinearGradient(
                    0f, h * 0.56f, 0f, h,
                    intArrayOf(
                        Color.parseColor("#DEB896"),
                        Color.parseColor("#B88964"),
                        Color.parseColor("#754E35")
                    ),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                glowShader = RadialGradient(
                    w * 0.30f, h * 0.54f, w * 0.30f,
                    Color.parseColor("#99FFF3D6"),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
            }
            VirtualEnv.REAL -> Unit
        }
    }

    private fun drawLake(canvas: Canvas, w: Float, h: Float, alpha: Int) {
        paint.shader = skyShader
        paint.alpha = alpha
        canvas.drawRect(0f, 0f, w, h * 0.63f, paint)

        paint.shader = glowShader
        paint.alpha = alpha
        canvas.drawRect(0f, h * 0.25f, w, h * 0.72f, paint)
        paint.shader = null

        // Distant mountain silhouette
        mountainPath.reset()
        mountainPath.moveTo(0f, h * 0.63f)
        mountainPath.lineTo(w * 0.14f, h * 0.44f)
        mountainPath.lineTo(w * 0.28f, h * 0.55f)
        mountainPath.lineTo(w * 0.44f, h * 0.39f)
        mountainPath.lineTo(w * 0.62f, h * 0.54f)
        mountainPath.lineTo(w * 0.80f, h * 0.41f)
        mountainPath.lineTo(w, h * 0.56f)
        mountainPath.lineTo(w, h * 0.63f)
        mountainPath.close()
        paint.color = Color.argb((alpha * 0.88f).toInt(), 36, 31, 61)
        canvas.drawPath(mountainPath, paint)

        // Lake water
        paint.shader = waterShader
        paint.alpha = alpha
        canvas.drawRect(0f, h * 0.62f, w, h, paint)
        paint.shader = null

        // Shimmering reflection streaks
        paint.color = Color.argb((alpha * 0.20f).toInt(), 255, 224, 240)
        for (i in 0..7) {
            val ry = h * (0.65f + i * 0.042f)
            val rw = w * (0.26f - i * 0.02f)
            canvas.drawRoundRect(w * 0.5f - rw, ry, w * 0.5f + rw, ry + 3f, 2f, 2f, paint)
        }
    }

    private fun drawMoon(canvas: Canvas, w: Float, h: Float, alpha: Int) {
        paint.shader = skyShader
        paint.alpha = alpha
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        // Stars
        paint.color = Color.argb((alpha * 0.82f).toInt(), 240, 248, 255)
        for ((sx, sy, sr) in starSeed) {
            canvas.drawCircle(sx * w, sy * h, sr, paint)
        }

        // Glowing Earth in space
        paint.shader = glowShader
        paint.alpha = alpha
        canvas.drawCircle(w * 0.68f, h * 0.28f, w * 0.16f, paint)
        paint.shader = null

        paint.color = Color.argb(alpha, 56, 189, 248)
        canvas.drawCircle(w * 0.68f, h * 0.28f, w * 0.068f, paint)
        paint.color = Color.argb((alpha * 0.6f).toInt(), 224, 242, 254)
        canvas.drawCircle(w * 0.665f, h * 0.265f, w * 0.042f, paint)

        // Lunar horizon
        mountainPath.reset()
        mountainPath.moveTo(0f, h)
        mountainPath.lineTo(0f, h * 0.72f)
        mountainPath.quadTo(w * 0.25f, h * 0.63f, w * 0.52f, h * 0.71f)
        mountainPath.quadTo(w * 0.78f, h * 0.76f, w, h * 0.68f)
        mountainPath.lineTo(w, h)
        mountainPath.close()
        paint.shader = waterShader
        paint.alpha = alpha
        canvas.drawPath(mountainPath, paint)
        paint.shader = null

        // Subtle craters
        paint.color = Color.argb((alpha * 0.35f).toInt(), 17, 24, 39)
        canvas.drawOval(w * 0.16f, h * 0.79f, w * 0.30f, h * 0.86f, paint)
        canvas.drawOval(w * 0.56f, h * 0.83f, w * 0.74f, h * 0.91f, paint)
    }

    private fun drawDunes(canvas: Canvas, w: Float, h: Float, alpha: Int) {
        paint.shader = skyShader
        paint.alpha = alpha
        canvas.drawRect(0f, 0f, w, h * 0.66f, paint)

        paint.shader = glowShader
        paint.alpha = alpha
        canvas.drawRect(0f, h * 0.22f, w, h * 0.75f, paint)
        paint.shader = null

        // Back dune ridge
        mountainPath.reset()
        mountainPath.moveTo(0f, h)
        mountainPath.lineTo(0f, h * 0.60f)
        mountainPath.cubicTo(w * 0.26f, h * 0.50f, w * 0.52f, h * 0.68f, w, h * 0.54f)
        mountainPath.lineTo(w, h)
        mountainPath.close()
        paint.shader = waterShader
        paint.alpha = alpha
        canvas.drawPath(mountainPath, paint)
        paint.shader = null

        // Near dune shadow curve
        nearHillPath.reset()
        nearHillPath.moveTo(0f, h)
        nearHillPath.lineTo(0f, h * 0.76f)
        nearHillPath.cubicTo(w * 0.35f, h * 0.62f, w * 0.70f, h * 0.86f, w, h * 0.70f)
        nearHillPath.lineTo(w, h)
        nearHillPath.close()
        paint.color = Color.argb((alpha * 0.52f).toInt(), 92, 58, 36)
        canvas.drawPath(nearHillPath, paint)
    }
}
