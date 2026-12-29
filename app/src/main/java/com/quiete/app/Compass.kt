package com.quiete.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Legge la direzione verso cui punta il lato alto del telefono, in gradi 0..360.
 * Vale anche a schermo in giù; se il telefono è quasi verticale la direzione è null.
 *
 * Per consumare poco preferisce il sensore senza giroscopio e chiede poche letture
 * al secondo. Resta attivo finché non si chiama [release].
 */
class Compass(context: Context, periodMs: Int, private val onHeading: (Float?) -> Unit) {

    private val manager = context.getSystemService(SensorManager::class.java)
    private val rotation = FloatArray(9)
    private val vector = FloatArray(4)

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            // Su alcuni telefoni passare più di 4 valori genera un errore.
            event.values.copyInto(vector, 0, 0, minOf(4, event.values.size))
            SensorManager.getRotationMatrixFromVector(rotation, vector)
            // Seconda colonna = lato alto del telefono, in coordinate est / nord / alto.
            if (abs(rotation[7]) > MAX_TILT) {
                onHeading(null)
            } else {
                val degrees = Math.toDegrees(atan2(rotation[1], rotation[4]).toDouble()).toFloat()
                onHeading(degrees.mod(360f))
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    init {
        sensorOf(manager)?.let { manager.registerListener(listener, it, periodMs * 1000) }
    }

    fun release() = manager.unregisterListener(listener)

    companion object {
        /** Seno dell'inclinazione massima, circa 60°. */
        private const val MAX_TILT = 0.87f

        private fun sensorOf(manager: SensorManager): Sensor? =
            manager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
                ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        fun isAvailable(context: Context): Boolean =
            sensorOf(context.getSystemService(SensorManager::class.java)) != null
    }
}
