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
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlin.math.abs

/**
 * FlashlightService: Monitors accelerometer and gyroscope to detect the "Chop-Chop" gesture.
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
    
    // Rotational State
    private var currentGyroY = 0f 
    private var currentGyroX = 0f 

    // Calibration State
    private var isCalibrating = false
    private var isVolumeButtonPressed = false
    private var maxNoiseObserved = 0f
    private var gesturePeaks = mutableListOf<Float>()
    private var lastBroadcastTime = 0L
    private var calibrationGestureCount = 0

    // Configurable Thresholds
    private var chopThreshold = 25.0f 
    private val windowMin = 150L      
    private val windowMax = 800L      
    private val cooldown = 1000L      
    private val twistVetoThreshold = 6.0f 

    companion object {
        private const val TAG = "FlashlightService"
        private const val CHANNEL_ID = "ChopChopChannel"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "ChopChopPrefs"
        private const val KEY_THRESHOLD = "threshold"
        
        const val ACTION_STOP = "com.victor.flash.chop_chop.STOP"
        const val ACTION_UPDATE_SENSITIVITY = "com.victor.flash.chop_chop.UPDATE_SENSITIVITY"
        const val ACTION_START_CALIBRATION = "com.victor.flash.chop_chop.START_CALIBRATION"
        const val ACTION_FINISH_CALIBRATION = "com.victor.flash.chop_chop.FINISH_CALIBRATION"
        const val ACTION_VOLUME_BUTTON_EVENT = "com.victor.flash.chop_chop.VOLUME_BUTTON_EVENT"
        const val EXTRA_SENSITIVITY = "extra_sensitivity"
        const val EXTRA_IS_PRESSED = "extra_is_pressed"
        const val CALIBRATION_RESULT_BROADCAST = "com.victor.flash.chop_chop.CALIBRATION_RESULT"
        const val EXTRA_CALIBRATED_THRESHOLD = "extra_calibrated_threshold"
        const val EXTRA_GESTURE_COUNT = "extra_gesture_count"
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service Created")
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        
        chopThreshold = prefs.getFloat(KEY_THRESHOLD, 25.0f)
        Log.d(TAG, "Loaded threshold: $chopThreshold")
        
        accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) 
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        startAsForeground()

        try {
            cameraId = cameraManager.cameraIdList.find { id ->
                cameraManager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: cameraManager.cameraIdList.firstOrNull()

            cameraManager.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(id: String, enabled: Boolean) {
                    super.onTorchModeChanged(id, enabled)
                    if (id == cameraId) {
                        isFlashOn = enabled
                        Log.v(TAG, "Hardware Torch State: $isFlashOn")
                    }
                }
            }, null)
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Camera Access Exception", e)
        }
        
        registerSensors()
    }

    private fun registerSensors() {
        accelSensor?.let { 
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            Log.d(TAG, "Registered Accel: ${it.name}")
        }
        gyroSensor?.let { 
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            Log.d(TAG, "Registered Gyro: ${it.name}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()

        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "Stop Action Received")
                if (isCalibrating) finalizeCalibration()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_SENSITIVITY -> {
                val newThreshold = intent.getFloatExtra(EXTRA_SENSITIVITY, 25.0f)
                chopThreshold = newThreshold
                prefs.edit { putFloat(KEY_THRESHOLD, newThreshold) }
                Log.d(TAG, "Threshold manually updated: $chopThreshold")
            }
            ACTION_START_CALIBRATION -> {
                isCalibrating = true
                maxNoiseObserved = 0f
                gesturePeaks.clear()
                calibrationGestureCount = 0
                Log.i(TAG, "Calibration Mode Engaged")
                startAsForeground()
            }
            ACTION_FINISH_CALIBRATION -> {
                if (isCalibrating) {
                    Log.i(TAG, "Calibration Finished by User")
                    finalizeCalibration()
                }
            }
            ACTION_VOLUME_BUTTON_EVENT -> {
                val isPressed = intent.getBooleanExtra(EXTRA_IS_PRESSED, false)
                if (!isPressed && isVolumeButtonPressed) {
                    calibrationGestureCount++
                    Log.d(TAG, "Gesture #$calibrationGestureCount recorded")
                }
                isVolumeButtonPressed = isPressed
            }
        }
        
        return START_STICKY
    }

    private fun startAsForeground() {
        createNotificationChannel()
        val stopIntent = Intent(this, FlashlightService::class.java).apply { action = ACTION_STOP }
        val pendingStop = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        val title = if (isCalibrating) "Chop-Chop: Calibrating" else "Chop-Chop: Active"
        val text = if (isCalibrating) "Hold volume + Chop 3x" else "Listening for gesture..."

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_flashlight_gesture)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", pendingStop)
            .setOngoing(true)
            .setSilent(true) 
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val currentTime = System.currentTimeMillis()

        if (event?.sensor?.type == Sensor.TYPE_GYROSCOPE) {
            currentGyroX = abs(event.values[0])
            currentGyroY = abs(event.values[1])
            return
        }

        if (event?.sensor?.type == Sensor.TYPE_LINEAR_ACCELERATION || event?.sensor?.type == Sensor.TYPE_ACCELEROMETER) {
            val yForce = abs(event.values[1])
            val zForce = abs(event.values[2])
            val totalForce = zForce + (yForce * 0.5f)

            if (isCalibrating) {
                if (isVolumeButtonPressed) {
                    if (totalForce > 8f) gesturePeaks.add(totalForce)
                } else {
                    if (totalForce > maxNoiseObserved) maxNoiseObserved = totalForce
                }
                
                if (currentTime - lastBroadcastTime > 200) {
                    val resultIntent = Intent(CALIBRATION_RESULT_BROADCAST).apply {
                        putExtra(EXTRA_GESTURE_COUNT, calibrationGestureCount)
                        setPackage(packageName)
                    }
                    sendBroadcast(resultIntent)
                    lastBroadcastTime = currentTime
                }
                return
            }

            // --- SIGNATURE DETECTION ---
            if (currentGyroY > twistVetoThreshold) return 
            if (zForce < (yForce * 1.5f)) return 

            if (zForce > chopThreshold && currentGyroX > 1.0f) {
                val timeDiff = currentTime - lastSpikeTime
                if ((currentTime - lastGestureToggleTime) < cooldown) return
                if (timeDiff < windowMin) return 

                if (timeDiff in windowMin..windowMax) {
                    Log.i(TAG, "Gesture Detected! Toggling Flashlight.")
                    spikeCount++
                    if (spikeCount >= 2) {
                        toggleFlashlight()
                        spikeCount = 0
                        lastGestureToggleTime = currentTime
                    }
                } else {
                    spikeCount = 1
                }
                lastSpikeTime = currentTime
            }
        }
    }

    private fun finalizeCalibration() {
        isCalibrating = false
        val finalThreshold = if (gesturePeaks.isEmpty()) {
            25.0f
        } else {
            val avgGestureStrength = gesturePeaks.average().toFloat()
            val recommended = (maxNoiseObserved + avgGestureStrength) / 2f
            recommended.coerceIn(15f, 45f)
        }
        
        chopThreshold = finalThreshold
        prefs.edit { putFloat(KEY_THRESHOLD, finalThreshold) }
        Log.i(TAG, "Calibration finalized. New threshold: $finalThreshold")

        val intent = Intent(CALIBRATION_RESULT_BROADCAST).apply {
            putExtra(EXTRA_CALIBRATED_THRESHOLD, finalThreshold)
            setPackage(packageName)
        }
        sendBroadcast(intent)
        startAsForeground() 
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Gesture Service", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }
}
