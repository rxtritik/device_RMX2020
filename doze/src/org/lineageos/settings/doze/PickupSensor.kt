/*
 * Copyright (C) 2021-2025 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.doze

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import kotlin.math.abs

class PickupSensor(
    private val context: Context,
    @Suppress("UNUSED_PARAMETER") type: String,
    @Suppress("UNUSED_PARAMETER") value: Float,
) : SensorEventListener {

    private val sensorManager: SensorManager = context.getSystemService(SensorManager::class.java)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val proxSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val powerManager: PowerManager = context.getSystemService(PowerManager::class.java)
    private val wakeLock: PowerManager.WakeLock = powerManager.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        TAG
    )
    private val executorService = Executors.newSingleThreadExecutor()

    private var entryTimestamp: Long = 0L
    private var isNear: Boolean = false
    private var wasFlatOrDown: Boolean = false
    private var isEnabled: Boolean = false

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_PROXIMITY) {
            val maxRange = proxSensor?.maximumRange ?: 5f
            isNear = event.values[0] < maxRange && event.values[0] < 3f
            if (isNear) {
                // Phone went into pocket / face down; reset state so pulling it out can trigger wake
                wasFlatOrDown = true
            }
            return
        }

        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]

        // State 1: Device is resting flat on a table (z > 8.2) or upside-down/in pocket
        if (z > 8.2f && abs(x) < 4.5f && abs(y) < 4.5f) {
            wasFlatOrDown = true
            return
        }

        // State 2: Device was lifted from flat/pocket into a natural upright viewing angle
        // (y between 4.5 and 9.6, z between -2.0 and 8.2, not sideways, and proximity uncovered)
        val isUpright = y in 4.5f..9.6f && z in -2.0f..8.2f && abs(x) < 5.5f

        if (wasFlatOrDown && isUpright && !isNear) {
            wasFlatOrDown = false
            val now = SystemClock.elapsedRealtime()
            if (now - entryTimestamp >= MIN_PULSE_INTERVAL_MS) {
                entryTimestamp = now
                if (DEBUG) Log.d(TAG, "Pickup gesture detected (x=$x, y=$y, z=$z)")
                triggerAction()
            }
        }
    }

    private fun triggerAction() {
        wakeLock.acquire(WAKELOCK_TIMEOUT_MS)
        if (Utils.isPickUpSetToWake(context)) {
            powerManager.wakeUp(
                SystemClock.uptimeMillis(),
                PowerManager.WAKE_REASON_GESTURE,
                TAG
            )
        } else {
            Utils.launchDozePulse(context)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        // Empty
    }

    fun enable() {
        if (accelSensor != null && !isEnabled) {
            Log.d(TAG, "Enabling accelerometer-based pickup sensor")
            isEnabled = true
            wasFlatOrDown = false
            isNear = false
            entryTimestamp = SystemClock.elapsedRealtime()
            executorService.submit {
                proxSensor?.let {
                    sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
                }
                sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
    }

    fun disable() {
        if (isEnabled) {
            Log.d(TAG, "Disabling pickup sensor")
            isEnabled = false
            executorService.submit {
                sensorManager.unregisterListener(this)
            }
        }
    }

    companion object {
        private const val TAG = "PickupSensor"
        private const val DEBUG = false

        private const val MIN_PULSE_INTERVAL_MS = 2500L
        private const val WAKELOCK_TIMEOUT_MS = 300L
    }
}
