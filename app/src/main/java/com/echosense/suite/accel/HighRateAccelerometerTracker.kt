package com.echosense.suite.accel

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.sin

data class AccelHardwareInfo(
    val sensorName: String = "Accelerometer",
    val vendor: String = "Unknown",
    val minDelayUs: Int = 2500,
    val theoreticalMaxHz: Float = 400f,
    val measuredRateHz: Float = 0f,
    val maxRangeMps2: Float = 78.45f,
    val highRateUnlocked: Boolean = false,
    val isAvailable: Boolean = false,
)

object AccelBenchmarkGenerator {
    /**
     * Generates interleaved [x, y, z] synthetic mechanical vibration at [fundamentalHz] + 2x/3x harmonics.
     */
    fun generateMechanicalVibration(
        sampleRateHz: Float = 400f,
        durationSec: Float = 1.5f,
        fundamentalHz: Float = 54f,
    ): FloatArray {
        val n = (sampleRateHz * durationSec).toInt().coerceAtLeast(128)
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            val t = i / sampleRateHz
            val v1 = 0.65f * sin(2.0 * PI * fundamentalHz * t).toFloat()
            val v2 = 0.28f * sin(2.0 * PI * (fundamentalHz * 2f) * t).toFloat()
            val v3 = 0.14f * sin(2.0 * PI * (fundamentalHz * 3f) * t).toFloat()
            val vib = v1 + v2 + v3
            out[i * 3] = 0.12f + 0.35f * vib
            out[i * 3 + 1] = -0.18f + 0.25f * vib
            out[i * 3 + 2] = 9.81f + vib
        }
        return out
    }

    /**
     * Generates interleaved [x, y, z] synthetic slowed formant audio (speech played [speedFactor]x slower).
     */
    fun generateSlowedSpeechCapture(
        accelFsHz: Float = 400f,
        speedFactor: Float = 20f,
        durationSec: Float = 6f,
    ): FloatArray {
        val n = (accelFsHz * durationSec).toInt().coerceAtLeast(200)
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            val t = i / accelFsHz
            // Modulated vocal-tract formants scaled down by speedFactor into accel passband (15–150 Hz).
            val syllabic = 0.5f + 0.5f * sin(2.0 * PI * (3.5 / speedFactor) * t).toFloat()
            val f1 = 440f / speedFactor
            val f2 = 1180f / speedFactor
            val f3 = 2100f / speedFactor
            val sig = syllabic * (
                0.08f * sin(2.0 * PI * f1 * t).toFloat() +
                    0.05f * sin(2.0 * PI * f2 * t).toFloat() +
                    0.03f * sin(2.0 * PI * f3 * t).toFloat()
                )
            out[i * 3] = 0.05f + 0.4f * sig
            out[i * 3 + 1] = -0.05f - 0.3f * sig
            out[i * 3 + 2] = 9.81f + sig
        }
        return out
    }
}

class HighRateAccelerometerTracker(context: Context) : SensorEventListener {

    companion object {
        fun computeHardwareInfo(sensor: Sensor?, measuredRateHz: Float = 0f): AccelHardwareInfo {
            if (sensor == null) {
                return AccelHardwareInfo(
                    sensorName = "Unavailable",
                    vendor = "N/A",
                    minDelayUs = 0,
                    theoreticalMaxHz = 0f,
                    measuredRateHz = 0f,
                    highRateUnlocked = false,
                    isAvailable = false,
                )
            }
            val minDelay = sensor.minDelay
            val maxHz = if (minDelay > 0) 1_000_000f / minDelay.toFloat() else 0f
            return AccelHardwareInfo(
                sensorName = sensor.name ?: "Accelerometer",
                vendor = sensor.vendor ?: "Unknown",
                minDelayUs = minDelay,
                theoreticalMaxHz = maxHz,
                measuredRateHz = measuredRateHz,
                maxRangeMps2 = sensor.maximumRange,
                highRateUnlocked = maxHz >= 200f || measuredRateHz >= 200f,
                isAvailable = true,
            )
        }

        fun computeRateFromTimestampsNs(timestamps: List<Long>): Float {
            if (timestamps.size < 4) return 0f
            val deltas = ArrayList<Long>(timestamps.size - 1)
            for (i in 1 until timestamps.size) {
                val d = timestamps[i] - timestamps[i - 1]
                if (d in 100_000L..100_000_000L) {
                    deltas.add(d)
                }
            }
            if (deltas.isEmpty()) return 0f
            deltas.sort()
            val medianNs = deltas[deltas.size / 2]
            return (1_000_000_000.0 / medianNs.toDouble()).toFloat().coerceIn(20f, 2000f)
        }
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val lock = Any()
    private val batchFloats = ArrayList<Float>(128 * 3)
    private val recentTimestamps = ArrayDeque<Long>(128)
    private var captureBuffer = ArrayList<Float>(4096 * 3)
    private var capturingSpeech = false
    private var onBatchCallback: ((xyz: FloatArray, measuredFs: Float) -> Unit)? = null

    @Volatile
    var hardwareInfo: AccelHardwareInfo = computeHardwareInfo(accelSensor)
        private set

    fun queryHardwareInfo(): AccelHardwareInfo = computeHardwareInfo(accelSensor, hardwareInfo.measuredRateHz)

    fun startStreaming(onBatch: (xyz: FloatArray, measuredFs: Float) -> Unit): Boolean {
        val sensor = accelSensor ?: return false
        synchronized(lock) {
            batchFloats.clear()
            recentTimestamps.clear()
            onBatchCallback = onBatch
            hardwareInfo = computeHardwareInfo(sensor)
        }
        return sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST)
    }

    fun stopStreaming() {
        sensorManager.unregisterListener(this)
        synchronized(lock) {
            onBatchCallback = null
            batchFloats.clear()
        }
    }

    fun startSpeechCapture() {
        synchronized(lock) {
            captureBuffer.clear()
            capturingSpeech = true
        }
    }

    fun stopSpeechCapture(): FloatArray = synchronized(lock) {
        capturingSpeech = false
        captureBuffer.toFloatArray()
    }

    fun capturedFrameCount(): Int = synchronized(lock) { captureBuffer.size / 3 }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val ts = event.timestamp

        var emitArray: FloatArray? = null
        var emitFs = hardwareInfo.theoreticalMaxHz.coerceIn(50f, 2000f)
        var cb: ((FloatArray, Float) -> Unit)? = null

        synchronized(lock) {
            if (recentTimestamps.size >= 120) recentTimestamps.removeFirst()
            recentTimestamps.addLast(ts)
            if (recentTimestamps.size >= 16 && batchFloats.isEmpty()) {
                val est = computeRateFromTimestampsNs(recentTimestamps.toList())
                if (est > 1f) {
                    emitFs = est
                    hardwareInfo = computeHardwareInfo(accelSensor, est)
                }
            } else if (hardwareInfo.measuredRateHz > 1f) {
                emitFs = hardwareInfo.measuredRateHz
            }

            if (capturingSpeech && captureBuffer.size < 20_000 * 3) {
                captureBuffer.add(x)
                captureBuffer.add(y)
                captureBuffer.add(z)
            }

            batchFloats.add(x)
            batchFloats.add(y)
            batchFloats.add(z)
            if (batchFloats.size >= 32 * 3) {
                emitArray = batchFloats.toFloatArray()
                batchFloats.clear()
                cb = onBatchCallback
            }
        }

        if (emitArray != null && cb != null) {
            cb?.invoke(emitArray!!, emitFs)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
