package com.survey.s2p.survey360.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.survey.s2p.InstaApp
import kotlin.math.max

enum class ImuSource {
    PHONE,
    CAMERA
}

enum class ImuSensorType {
    ACCELEROMETER,
    GYROSCOPE
}

data class ImuSample(
    val source: ImuSource,
    val sensorType: ImuSensorType,
    val x: Double,
    val y: Double,
    val z: Double,
    val capturedAtEpochMs: Long
)

class AxisKalmanFilter(
    private val processNoise: Double = 0.01,
    private val measurementNoise: Double = 0.25
) {
    private var estimate = 0.0
    private var errorCovariance = 1.0
    private var initialized = false

    fun filter(measurement: Double): Double {
        if (!initialized) {
            estimate = measurement
            initialized = true
            return measurement
        }
        errorCovariance += processNoise
        val gain = errorCovariance / (errorCovariance + measurementNoise)
        estimate = estimate + gain * (measurement - estimate)
        errorCovariance = (1.0 - gain) * errorCovariance
        return estimate
    }
}

class ImuKalmanFilter {
    private val filters = mutableMapOf<String, Triple<AxisKalmanFilter, AxisKalmanFilter, AxisKalmanFilter>>()

    fun reset() {
        filters.clear()
    }

    fun filter(sample: ImuSample): ImuSample {
        val key = "${sample.source.name}:${sample.sensorType.name}"
        val triplet = filters.getOrPut(key) {
            Triple(AxisKalmanFilter(), AxisKalmanFilter(), AxisKalmanFilter())
        }
        return sample.copy(
            x = triplet.first.filter(sample.x),
            y = triplet.second.filter(sample.y),
            z = triplet.third.filter(sample.z),
        )
    }
}

class PhoneImuTracker(
    private val onSample: (ImuSample) -> Unit
) : SensorEventListener {
    companion object {
        private const val IMU_MAX_HZ = 50
        private const val IMU_SAMPLING_PERIOD_US = 1_000_000 / IMU_MAX_HZ
    }

    private val sensorManager: SensorManager by lazy {
        InstaApp.instance.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    }
    private var running = false
    private var epochOffsetMs = 0L

    fun start() {
        if (running) return
        running = true
        epochOffsetMs = System.currentTimeMillis() - (System.nanoTime() / 1_000_000L)
        register(Sensor.TYPE_ACCELEROMETER)
        register(Sensor.TYPE_GYROSCOPE)
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(this)
    }

    private fun register(sensorType: Int) {
        val sensor = sensorManager.getDefaultSensor(sensorType) ?: return
        sensorManager.registerListener(this, sensor, IMU_SAMPLING_PERIOD_US)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!running || event == null || event.values.size < 3) return
        val sensorType = when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> ImuSensorType.ACCELEROMETER
            Sensor.TYPE_GYROSCOPE -> ImuSensorType.GYROSCOPE
            else -> return
        }
        val captureEpochMs = max(
            1L,
            epochOffsetMs + (event.timestamp / 1_000_000L)
        )
        onSample(
            ImuSample(
                source = ImuSource.PHONE,
                sensorType = sensorType,
                x = event.values[0].toDouble(),
                y = event.values[1].toDouble(),
                z = event.values[2].toDouble(),
                capturedAtEpochMs = captureEpochMs,
            )
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/**
 * Placeholder adapter for camera-side IMU stream.
 * If/when the camera SDK exposes IMU callbacks, wire them here.
 */
class CameraImuTracker(
    private val onSample: (ImuSample) -> Unit
) {
    private var running = false

    fun start() {
        running = true
    }

    fun stop() {
        running = false
    }

    fun isRunning(): Boolean = running

    @Suppress("unused")
    fun onCameraSample(x: Double, y: Double, z: Double, timestampEpochMs: Long) {
        if (!running) return
        onSample(
            ImuSample(
                source = ImuSource.CAMERA,
                sensorType = ImuSensorType.GYROSCOPE,
                x = x,
                y = y,
                z = z,
                capturedAtEpochMs = timestampEpochMs,
            )
        )
    }
}
