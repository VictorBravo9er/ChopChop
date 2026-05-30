package com.victor.flash.chop_chop

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * FlashlightService: Monitors sensors for the "Chop-Chop" gesture.
 * Signature: Side-to-side linear motion (X/Z) + Wrist pivot (Rotation).
 * Licensed under MIT License.
 */
class FlashlightService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var cameraManager: CameraManager
    private lateinit var prefs: SharedPreferences
    private var accelSensor: Sensor? = null
    private var gyroSensor: Sensor? = null
    private var cameraId: String? = null
    private var isFlashOn = false

    // Gesture Detection State
    private var lastSpikeTime: Long = 0
    private var spikeCount = 0
    private var lastGestureToggleTime: Long = 0
    
    // Rotational State (Gyroscope)
    private var currentGyroX = 0f 
    private var currentGyroY = 0f 
    private var currentGyroZ = 0f 

    // Configurable Thresholds
    private var chopThreshold = 25.0f 
    private val windowMin = 150L      
    private val windowMax = 1000L      
    private val cooldown = 1000L      

    companion object {
        private const val TAG = "FlashlightService"
        private const val CHANNEL_ID = "ChopChopChannel"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "ChopChopPrefs"
        private const val KEY_THRESHOLD = "threshold"
        
        const val ACTION_STOP = "com.victor.flash.chop_chop.STOP"
        const val ACTION_UPDATE_SENSITIVITY = "com.victor.flash.chop_chop.UPDATE_SENSITIVITY"
        const val EXTRA_SENSITIVITY = "extra_sensitivity"
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service Created")
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        
        // Load threshold from persistence
        chopThreshold = prefs.getFloat(KEY_THRESHOLD, 25.0f)
        Log.d(TAG, "Initialized with threshold: $chopThreshold")
        
        accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) 
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        startAsForeground()

        try {
            cameraId = cameraManager.cameraIdList.find { id ->
                cameraManager.getCameraCharacteristics(id)[android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
            } ?: cameraManager.cameraIdList.firstOrNull()

            cameraManager.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(id: String, enabled: Boolean) {
                        super.onTorchModeChanged(id, enabled)
                        if (id == cameraId) {
                            isFlashOn = enabled
                            Log.v(TAG, "Hardware Torch State: $isFlashOn")
                        }
                    }
                },
                null,
            )
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Camera Access Exception", e)
        }
        
        registerSensors()
    }

    private fun registerSensors() {
        accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()

        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "Stop Action Received")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_SENSITIVITY -> {
                val newThreshold = intent.getFloatExtra(EXTRA_SENSITIVITY, 25.0f)
                chopThreshold = newThreshold
                prefs.edit { putFloat(KEY_THRESHOLD, newThreshold) }
                Log.d(TAG, "Manual threshold updated: $chopThreshold")
                startAsForeground() // Update notification text
            }
        }
        
        return START_STICKY
    }

    private fun startAsForeground() {
        createNotificationChannel()
        val stopIntent = Intent(this, FlashlightService::class.java).apply { action = ACTION_STOP }
        val pendingStop = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Chop-Chop Active")
            .setContentText("Sensitivity: ${"%.1f".format(chopThreshold)}")
            .setSmallIcon(R.drawable.ic_flashlight_gesture)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", pendingStop)
            .setOngoing(true)
            .setSilent(true) 
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val currentTime = System.currentTimeMillis()

        // 1. Update Angular Velocity state
        if (event?.sensor?.type == Sensor.TYPE_GYROSCOPE) {
            currentGyroX = abs(event.values[0])
            currentGyroY = abs(event.values[1])
            currentGyroZ = abs(event.values[2])
            return
        }

        // 2. Process Linear Acceleration
        if ((event?.sensor?.type == Sensor.TYPE_LINEAR_ACCELERATION) || (event?.sensor?.type == Sensor.TYPE_ACCELEROMETER)) {
            val xForce = abs(event.values[0])
            val yForce = abs(event.values[1])
            val zForce = abs(event.values[2])
            
            // --- GESTURE SIGNATURE MATCHING ---
            
            // A. Linear Force: We capture both side-to-side (X) and front-back (Z) motion
            val combinedForce = max(xForce, zForce)
            
            // B. Walking Veto: Real gesture force must be significantly higher than vertical noise
            if (combinedForce < (yForce * 1.4f)) return 

            // C. Pivot Validation: Confirm intentional wrist motion
            // We look for total angular velocity to filter out passive vibration (like pocket noise)
            val angularMagnitude = sqrt(
                (currentGyroX * currentGyroX) + (currentGyroY * currentGyroY) + (currentGyroZ * currentGyroZ),
            )
            val isHandheldMotion = angularMagnitude > 1.2f

            if ((combinedForce > chopThreshold) && isHandheldMotion) {
                val timeDiff = currentTime - lastSpikeTime
                
                if ((currentTime - lastGestureToggleTime) < cooldown) return
                if (timeDiff < windowMin) return 

                if (timeDiff in (windowMin..windowMax)) {
                    Log.i(TAG, "Chop Detected! F:${"%.1f".format(combinedForce)} \u03C9:${"%.1f".format(angularMagnitude)}")
                    toggleFlashlight()
                    spikeCount = 0
                    lastGestureToggleTime = currentTime
                } else {
                    spikeCount = 1
                    Log.v(TAG, "First spike recorded. Waiting for second...")
                }
                lastSpikeTime = currentTime
            }
        }
    }

    private fun toggleFlashlight() {
        try {
            cameraId?.let { 
                val target = !isFlashOn
                cameraManager.setTorchMode(it, target) 
                Log.d(TAG, "Flash command sent: $target")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Flash toggle error", e)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        Log.i(TAG, "Service Destroyed")
        sensorManager.unregisterListener(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Gesture Service", NotificationManager.IMPORTANCE_LOW)
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }
}
