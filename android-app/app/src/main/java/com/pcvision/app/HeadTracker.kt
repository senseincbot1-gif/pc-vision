package com.pcvision.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/**
 * v6 Gimbal-Lock-Free True World-Lock HeadTracker!
 *
 * Root cause fixed from v5:
 * - Previously used remapCoordinateSystem + getOrientation(), which flips signs and
 *   gimbal-locks when holding a phone upright in landscape facing a wall (causing the
 *   floating PC screen to chase/stick to the camera instead of staying pinned to the wall!).
 *
 * Fix:
 * - Compute the phone back camera's TRUE 3D forward vector directly from the rotation matrix:
 *     worldForward = R * (0, 0, -1) = (-R[2], -R[5], -R[8])
 * - yaw   = atan2(fx, fy)   -> increases when turning RIGHT (clockwise from above)
 * - pitch = asin(fz)        -> increases when tilting UP
 * - 100% immune to landscape/portrait flip & zero gimbal lock looking at a wall!
 * - Fast low-latency response (no lag dragging screen behind camera!) with 3-sample median spike filter.
 * - Includes 3-tier sensor fallback for Vivo T2x / budget phones:
 *     GAME_ROTATION_VECTOR -> ROTATION_VECTOR -> ACCELEROMETER + MAGNETIC_FIELD.
 */
class HeadTracker(
    context: Context,
    private val onPose: (yawDeg: Float, pitchDeg: Float) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val gameRotSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val rotSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val rotMatrix = FloatArray(9)
    private val accelVals = FloatArray(3)
    private val magVals = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    private val yawWindow = FloatArray(3)
    private val pitchWindow = FloatArray(3)
    private var winIdx = 0
    private var winCount = 0

    private var rawYaw = 0f
    private var rawPitch = 0f
    private var baseYaw = 0f
    private var basePitch = 0f
    private var hasBase = false

    private var smoothYaw = 0f
    private var smoothPitch = 0f

    val sensorName: String
        get() = when {
            gameRotSensor != null -> "GameRot"
            rotSensor != null -> "RotVec"
            accelSensor != null && magSensor != null -> "AccMag"
            else -> "NoSensor"
        }

    val hasSensor: Boolean
        get() = gameRotSensor != null || rotSensor != null || (accelSensor != null && magSensor != null)

    fun setDisplayRotation(rotation: Int) {
        // Not needed: worldForward = R * (0,0,-1) is orientation-independent!
    }

    fun start() {
        when {
            gameRotSensor != null -> {
                sensorManager.registerListener(this, gameRotSensor, SensorManager.SENSOR_DELAY_FASTEST)
            }
            rotSensor != null -> {
                sensorManager.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_FASTEST)
            }
            accelSensor != null && magSensor != null -> {
                sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME)
                sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_GAME)
            }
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
        winIdx = 0
        winCount = 0
        hasBase = true
        onPose(0f, 0f)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                processRotationMatrix()
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, accelVals, 0, 3)
                hasAccel = true
                if (hasMag) {
                    if (SensorManager.getRotationMatrix(rotMatrix, null, accelVals, magVals)) {
                        processRotationMatrix()
                    }
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, magVals, 0, 3)
                hasMag = true
            }
        }
    }

    private fun processRotationMatrix() {
        // Back camera forward vector in world space (East=+X, North=+Y, Up=+Z):
        // device (0, 0, -1) -> (-R[2], -R[5], -R[8])
        val fx = -rotMatrix[2]
        val fy = -rotMatrix[5]
        val fz = (-rotMatrix[8]).coerceIn(-1f, 1f)

        // Gimbal-lock-free azimuth (yaw) and elevation (pitch)
        val yawRad = atan2(fx.toDouble(), fy.toDouble())
        val pitchRad = asin(fz.toDouble())

        rawYaw = Math.toDegrees(yawRad).toFloat()
        rawPitch = Math.toDegrees(pitchRad).toFloat()

        if (!hasBase) {
            baseYaw = rawYaw
            basePitch = rawPitch
            hasBase = true
            onPose(0f, 0f)
            return
        }

        val relYaw = wrapAngle(rawYaw - baseYaw).coerceIn(-150f, 150f)
        val relPitch = (rawPitch - basePitch).coerceIn(-80f, 80f)

        // Tiny 3-sample median filter suppresses single-frame spikes with ZERO lag
        yawWindow[winIdx] = relYaw
        pitchWindow[winIdx] = relPitch
        winIdx = (winIdx + 1) % yawWindow.size
        if (winCount < yawWindow.size) winCount++

        val medYaw = medianOf(yawWindow, winCount)
        val medPitch = medianOf(pitchWindow, winCount)

        // Deadzone only for microscopic jitter (< 0.45 deg)
        val dy = wrapAngle(medYaw - smoothYaw)
        val dp = medPitch - smoothPitch
        if (abs(dy) < 0.45f && abs(dp) < 0.45f) return

        // FAST responsive tracking (alpha 0.55) so window feels NAILED to the wall (never lags behind camera!)
        val alpha = if (abs(dy) > 3f || abs(dp) > 3f) 0.65f else 0.42f
        smoothYaw = wrapAngle(smoothYaw + dy * alpha)
        smoothPitch += dp * alpha

        onPose(smoothYaw, smoothPitch)
    }

    private fun medianOf(arr: FloatArray, count: Int): Float {
        if (count == 3) {
            val a = arr[0]; val b = arr[1]; val c = arr[2]
            return maxOf(minOf(a, b), minOf(maxOf(a, b), c))
        }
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
