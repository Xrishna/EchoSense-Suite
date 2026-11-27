package com.echosense.suite.slam

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

data class ImuPoseState(
    val unwrappedHeadingDeg: Float = 0f,
    val wrappedHeadingDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val yawRateDegPerSec: Float = 0f,
    val walkDistanceM: Float = 0f,
    val stepCount: Int = 0,
    val hasGyroscope: Boolean = false,
    val hasAccelerometer: Boolean = false,
    val latestTimestampNs: Long = 0L,
)

data class ImuSampleRecord(
    val timestampNs: Long,
    val ax: Float,
    val ay: Float,
    val az: Float,
    val gx: Float,
    val gy: Float,
    val gz: Float,
    val headingDeg: Float,
    val pitchDeg: Float,
    val walkDistanceM: Float,
)

/**
 * Pure Kotlin IMU kinematics: complementary gravity tracking, gravity-projected yaw integration
 * (robust to handheld tablet tilt), adaptive stationary gyro-bias tracking, and stride detection.
 */
class ImuKinematics(
    private val stepLengthM: Float = DEFAULT_STEP_LENGTH_M,
) {
    companion object {
        const val DEFAULT_STEP_LENGTH_M = 0.62f
        private const val GRAVITY_MPS2 = 9.80665f
        private const val RAD_TO_DEG = (180.0 / PI).toFloat()
        private const val MIN_DT_SEC = 0.001f
        private const val MAX_DT_SEC = 0.15f
    }

    private var gx = 0f
    private var gy = 0f
    private var gz = GRAVITY_MPS2
    private var gravityInitialized = false

    private var lastAccelNs = 0L
    private var lastGyroNs = 0L

    private var latestAx = 0f
    private var latestAy = 0f
    private var latestAz = GRAVITY_MPS2
    private var latestGx = 0f
    private var latestGy = 0f
    private var latestGz = 0f

    private var gyroYawBiasRad = 0f
    private var unwrappedHeadingRad = 0f
    private var yawRateDegPerSec = 0f
    private var pitchDeg = 0f

    private var dynAccLp = 0f
    private var inStepPeak = false
    private var lastStepNs = 0L
    private var stepCount = 0
    private var walkDistanceM = 0f

    private var hasGyroFlag = false
    private var hasAccelFlag = false

    fun reset(hasGyro: Boolean = hasGyroFlag, hasAccel: Boolean = hasAccelFlag) {
        gx = 0f
        gy = 0f
        gz = GRAVITY_MPS2
        gravityInitialized = false
        lastAccelNs = 0L
        lastGyroNs = 0L
        latestAx = 0f
        latestAy = 0f
        latestAz = GRAVITY_MPS2
        latestGx = 0f
        latestGy = 0f
        latestGz = 0f
        gyroYawBiasRad = 0f
        unwrappedHeadingRad = 0f
        yawRateDegPerSec = 0f
        pitchDeg = 0f
        dynAccLp = 0f
        inStepPeak = false
        lastStepNs = 0L
        stepCount = 0
        walkDistanceM = 0f
        hasGyroFlag = hasGyro
        hasAccelFlag = hasAccel
    }

    fun onAccelerometer(ax: Float, ay: Float, az: Float, timestampNs: Long): ImuPoseState {
        hasAccelFlag = true
        latestAx = ax
        latestAy = ay
        latestAz = az

        if (!gravityInitialized) {
            gx = ax
            gy = ay
            gz = az
            gravityInitialized = true
        } else {
            val dt = if (lastAccelNs > 0L && timestampNs > lastAccelNs) {
                ((timestampNs - lastAccelNs) * 1e-9f).coerceIn(MIN_DT_SEC, MAX_DT_SEC)
            } else {
                0.02f
            }
            val alpha = (dt / (0.25f + dt)).coerceIn(0.02f, 0.25f)
            gx += alpha * (ax - gx)
            gy += alpha * (ay - gy)
            gz += alpha * (az - gz)
        }
        lastAccelNs = timestampNs

        val mag = sqrt(ax * ax + ay * ay + az * az)
        val gNorm = sqrt(gx * gx + gy * gy + gz * gz).coerceAtLeast(1e-3f)
        // Compute signed pitch angle relative to horizontal ceiling-facing orientation (deg).
        pitchDeg = atan2(sqrt(gx * gx + gy * gy), abs(gz)) * RAD_TO_DEG

        val dynAcc = (mag - gNorm)
        dynAccLp = 0.70f * dynAccLp + 0.30f * dynAcc
        if (!inStepPeak && dynAccLp > 1.05f && (lastStepNs == 0L || timestampNs - lastStepNs >= 320_000_000L)) {
            inStepPeak = true
            lastStepNs = timestampNs
            stepCount += 1
            walkDistanceM += stepLengthM
        } else if (inStepPeak && dynAccLp < 0.25f) {
            inStepPeak = false
        }

        return snapshot(timestampNs)
    }

    fun onGyroscope(wx: Float, wy: Float, wz: Float, timestampNs: Long): ImuPoseState {
        hasGyroFlag = true
        latestGx = wx
        latestGy = wy
        latestGz = wz

        val dt = if (lastGyroNs > 0L && timestampNs > lastGyroNs) {
            ((timestampNs - lastGyroNs) * 1e-9f).coerceIn(MIN_DT_SEC, MAX_DT_SEC)
        } else {
            0f
        }
        lastGyroNs = timestampNs

        val gNorm = sqrt(gx * gx + gy * gy + gz * gz).coerceAtLeast(1e-3f)
        val gHatX = gx / gNorm
        val gHatY = gy / gNorm
        val gHatZ = gz / gNorm

        // Project angular rate onto gravity vector so horizontal heading integrates cleanly at any tilt.
        val rawYawRadPerSec = -(wx * gHatX + wy * gHatY + wz * gHatZ)

        if (abs(rawYawRadPerSec - gyroYawBiasRad) < 0.032f) {
            gyroYawBiasRad = 0.992f * gyroYawBiasRad + 0.008f * rawYawRadPerSec
        }

        val unbiased = rawYawRadPerSec - gyroYawBiasRad
        val filteredYawRadPerSec = if (abs(unbiased) < 0.012f) 0f else unbiased
        yawRateDegPerSec = filteredYawRadPerSec * RAD_TO_DEG

        if (dt > 0f) {
            unwrappedHeadingRad += filteredYawRadPerSec * dt
        }

        return snapshot(timestampNs)
    }

    fun injectSyntheticStep(headingDeg: Float, distanceDeltaM: Float, timestampNs: Long): ImuPoseState {
        unwrappedHeadingRad = (headingDeg / RAD_TO_DEG)
        walkDistanceM += distanceDeltaM.coerceAtLeast(0f)
        if (distanceDeltaM > 0.25f) stepCount += 1
        return snapshot(timestampNs)
    }

    fun latestSampleRecord(timestampNs: Long): ImuSampleRecord {
        val snap = snapshot(timestampNs)
        return ImuSampleRecord(
            timestampNs = timestampNs,
            ax = latestAx,
            ay = latestAy,
            az = latestAz,
            gx = latestGx,
            gy = latestGy,
            gz = latestGz,
            headingDeg = snap.unwrappedHeadingDeg,
            pitchDeg = snap.pitchDeg,
            walkDistanceM = snap.walkDistanceM,
        )
    }

    fun snapshot(timestampNs: Long = 0L): ImuPoseState {
        val deg = unwrappedHeadingRad * RAD_TO_DEG
        val wrapped = ((deg % 360f) + 360f) % 360f
        return ImuPoseState(
            unwrappedHeadingDeg = deg,
            wrappedHeadingDeg = wrapped,
            pitchDeg = pitchDeg,
            yawRateDegPerSec = yawRateDegPerSec,
            walkDistanceM = walkDistanceM,
            stepCount = stepCount,
            hasGyroscope = hasGyroFlag,
            hasAccelerometer = hasAccelFlag,
            latestTimestampNs = timestampNs,
        )
    }
}

class ImuOdometryTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val kinematics = ImuKinematics()
    private val lock = Any()
    private val recordedSamples = ArrayDeque<ImuSampleRecord>(4096)

    @Volatile
    var latestPose: ImuPoseState = ImuPoseState(
        hasGyroscope = gyroSensor != null,
        hasAccelerometer = accelSensor != null,
    )
        private set

    fun start() {
        synchronized(lock) {
            kinematics.reset(hasGyro = gyroSensor != null, hasAccel = accelSensor != null)
            recordedSamples.clear()
            latestPose = kinematics.snapshot()
        }
        accelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun appendSyntheticSample(record: ImuSampleRecord) {
        synchronized(lock) {
            if (recordedSamples.size >= 4096) recordedSamples.removeFirst()
            recordedSamples.addLast(record)
        }
    }

    fun drainRecordedSamples(): List<ImuSampleRecord> = synchronized(lock) {
        recordedSamples.toList().also { recordedSamples.clear() }
    }

    fun snapshotSamples(): List<ImuSampleRecord> = synchronized(lock) {
        recordedSamples.toList()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val pose = synchronized(lock) {
            val next = when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> kinematics.onAccelerometer(
                    event.values[0],
                    event.values[1],
                    event.values[2],
                    event.timestamp,
                )
                Sensor.TYPE_GYROSCOPE -> kinematics.onGyroscope(
                    event.values[0],
                    event.values[1],
                    event.values[2],
                    event.timestamp,
                )
                else -> kinematics.snapshot(event.timestamp)
            }
            if (event.sensor.type == Sensor.TYPE_GYROSCOPE || accelSensor == null) {
                if (recordedSamples.size >= 4096) recordedSamples.removeFirst()
                recordedSamples.addLast(kinematics.latestSampleRecord(event.timestamp))
            }
            next
        }
        latestPose = pose
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
