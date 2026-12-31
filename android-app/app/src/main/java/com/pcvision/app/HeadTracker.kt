package com.pcvision.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs

/**
 * Orientation tracker designed to work cleanly even on phones with virtual gyroscopes
 * (like Vivo T2x 5G). Uses GAME_ROTATION_VECTOR -> ROTATION_VECTOR fallback, applies
 * low-pass smoothing, and supports one-tap recenter.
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

    private var rawYaw = 0f
    private var rawPitch = 0f
    private var baseYaw = 0f
    private var basePitch = 0f
    private var hasBase = false

    private var smoothYaw = 0f
    private var smoothPitch = 0f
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
        smoothYaw = 0f
        smoothPitch = 0f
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
        }

        val relYaw = wrapAngle(rawYaw - baseYaw).coerceIn(-60f, 60f)
        val relPitch = wrapAngle(rawPitch - basePitch).coerceIn(-45f, 45f)

        // Low-pass filter to reduce virtual-gyro jitter.
        val alpha = if (abs(relYaw - smoothYaw) > 8f || abs(relPitch - smoothPitch) > 8f) 0.32f else 0.14f
        smoothYaw += (relYaw - smoothYaw) * alpha
        smoothPitch += (relPitch - smoothPitch) * alpha

        onPose(smoothYaw, smoothPitch)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun wrapAngle(deg: Float): Float {
        var a = deg
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
    }
}
