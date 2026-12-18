package com.vishal.max

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

class TouchGuardManager(
    context: Context,
    private val onTouchDetected: () -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var isActive = false
    private var lastAlertTime = 0L
    private var baselineMagnitude = 9.8f

    // Sensitivity (kitne hilne par alert baje)
    private val motionThreshold = 2.2f
    private val alertCooldownMs = 8000L // 8 second ka gap

    fun startGuard() {
        if (isActive || accelerometer == null) return
        isActive = true
        lastAlertTime = System.currentTimeMillis() + 2000L // 2 sec settle time
        sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stopGuard() {
        if (!isActive) return
        isActive = false
        sensorManager.unregisterListener(this)
    }

    fun isGuardActive(): Boolean = isActive

    override fun onSensorChanged(event: SensorEvent?) {
        if (!isActive || event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val magnitude = sqrt(x * x + y * y + z * z)

        val delta = kotlin.math.abs(magnitude - baselineMagnitude)
        baselineMagnitude = baselineMagnitude * 0.9f + magnitude * 0.1f

        val now = System.currentTimeMillis()
        if (delta > motionThreshold && (now - lastAlertTime) > alertCooldownMs) {
            lastAlertTime = now
            onTouchDetected()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
