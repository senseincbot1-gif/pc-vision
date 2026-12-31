package com.pcvision.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs

/**
 * v5 True World-Lock orientation tracker (3DoF room-pinned feel, NO ARCore needed!).
 *
 * Keeps Vivo T2x's virtual gyro rock-steady using:
 * - 5-sample median filter to eliminate sudden spikes
 * - 1.3 deg deadzone so holding still produces ZERO shake
 * - Full wide range (+/-120 deg yaw, +/-70 deg pitch) so the PC screen stays
 *   genuinely pinned to one spot in your room as you turn your head away and back!
 */
class HeadTracker(
    context: Context,
    private val onPose: (yawDeg: Float, pitchDeg: Float) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotMatrix = FloatArray(9)
    private val remapped = FloatArray(9)
    private val orientation = FloatArray(3)

    private val yawWindow = FloatArray(5)
    private val pitchWindow = FloatArray(5)
    private var winIdx = 0
    private var winCount = 0

    private var rawYaw = 0f
    private var rawPitch = 0f
    private var baseYaw = 0f
    private var basePitch = 0f
    private var hasBase = false

    private var stableYaw = 0f
    private var stablePitch = 0f
    private var anchoredYaw = 0f
    private var anchoredPitch = 0f
    private var displayRotation = Surface.ROTATION_90

    val hasSensor: Boolean get() = rotationSensor != null

    fun setDisplayRotation(rotation: Int) {
        displayRotation = rotation
    }

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun recenter() {
        baseYaw = rawYaw
        basePitch = rawPitch
        stableYaw = 0f
        stablePitch = 0f
        anchoredYaw = 0f
        anchoredPitch = 0f
        winIdx = 0
        winCount = 0
        hasBase = true
        onPose(0f, 0f)
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)

        when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapped
            )
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remapped
            )
            else -> System.arraycopy(rotMatrix, 0, remapped, 0, 9)
        }

        SensorManager.getOrientation(remapped, orientation)
        rawYaw = Math.toDegrees(orientation[0].toDouble()).toFloat()
        rawPitch = Math.toDegrees(orientation[1].toDouble()).toFloat()

        if (!hasBase) {
            baseYaw = rawYaw
            basePitch = rawPitch
            hasBase = true
            return
        }

        // Wide room range so the PC window genuinely stays pinned in space!
        val relYaw = wrapAngle(rawYaw - baseYaw).coerceIn(-120f, 120f)
        val relPitch = wrapAngle(rawPitch - basePitch).coerceIn(-70f, 70f)

        // 1. Median filter kills sudden virtual-gyro spikes
        yawWindow[winIdx] = relYaw
        pitchWindow[winIdx] = relPitch
        winIdx = (winIdx + 1) % yawWindow.size
        if (winCount < yawWindow.size) winCount++

        val medYaw = medianOf(yawWindow, winCount)
        val medPitch = medianOf(pitchWindow, winCount)

        // 2. Deadzone ignores tiny tremor (< 1.3 deg)
        val dy = medYaw - anchoredYaw
        val dp = medPitch - anchoredPitch
        if (abs(dy) > 1.3f) {
            anchoredYaw += (dy - kotlin.math.sign(dy) * 1.3f)
        }
        if (abs(dp) > 1.3f) {
            anchoredPitch += (dp - kotlin.math.sign(dp) * 1.3f)
        }

        // 3. Smooth response: steady when resting, crisp when intentionally turning head
        val gap = abs(anchoredYaw - stableYaw) + abs(anchoredPitch - stablePitch)
        val alpha = if (gap > 10f) 0.24f else 0.12f
        val nextYaw = stableYaw + (anchoredYaw - stableYaw) * alpha
        val nextPitch = stablePitch + (anchoredPitch - stablePitch) * alpha

        stableYaw += (nextYaw - stableYaw).coerceIn(-3.5f, 3.5f)
        stablePitch += (nextPitch - stablePitch).coerceIn(-2.5f, 2.5f)

        onPose(stableYaw, stablePitch)
    }

    private fun medianOf(arr: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        val copy = arr.copyOf(count)
        copy.sort()
        return copy[count / 2]
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun wrapAngle(deg: Float): Float {
        var a = deg
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
    }
}
