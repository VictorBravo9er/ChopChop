package com.victor.flash.chop_chop

import android.Manifest
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.victor.flash.chop_chop.ui.theme.ChopChopTheme

class MainActivity : ComponentActivity() {

    private var onVolumeEvent: ((Boolean) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChopChopTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    ChopChopScreen(Modifier.padding(innerPadding)) { listener ->
                        onVolumeEvent = listener
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            onVolumeEvent?.invoke(true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            onVolumeEvent?.invoke(false)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

@Composable
fun ChopChopScreen(modifier: Modifier = Modifier, setVolumeListener: ((Boolean) -> Unit) -> Unit) {
    val context = LocalContext.current
    var isEnabled by remember { mutableStateOf(isServiceRunning(context)) }
    var currentThreshold by remember { mutableStateOf(25f) }
    var showCalibration by remember { mutableStateOf(false) }

    // Required permissions
    val permissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.all { it }) {
            startGestureService(context)
            isEnabled = true
        }
    }

    if (showCalibration) {
        CalibrationScreen(
            onComplete = { newThreshold ->
                currentThreshold = newThreshold
                showCalibration = false
            },
            onCancel = { showCalibration = false },
            setVolumeListener = setVolumeListener
        )
    } else {
        Column(
            modifier = modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Chop-Chop Flashlight", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(32.dp))
            
            Card(
                modifier = Modifier.padding(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(if (isEnabled) "Gesture Detection Active" else "Gesture Detection Disabled", style = MaterialTheme.typography.titleMedium)
                            Text(if (isEnabled) "Current Sensitivity: ${"%.1f".format(currentThreshold)}" else "Service stopped", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
                                        startGestureService(context)
                                        isEnabled = true
                                    } else {
                                        launcher.launch(permissions)
                                    }
                                } else {
                                    context.stopService(Intent(context, FlashlightService::class.java))
                                    isEnabled = false
                                }
                            }
                        )
                    }

                    if (isEnabled) {
                        Spacer(Modifier.height(24.dp))
                        
                        Button(
                            onClick = { showCalibration = true },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                        ) {
                            Icon(Icons.Default.Build, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Calibrate Gesture")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CalibrationScreen(
    onComplete: (Float) -> Unit, 
    onCancel: () -> Unit,
    setVolumeListener: ((Boolean) -> Unit) -> Unit
) {
    val context = LocalContext.current
    var gestureCount by remember { mutableIntStateOf(0) }
    var calibratedThreshold by remember { mutableStateOf(25f) }
    var isDone by remember { mutableStateOf(false) }

    // Start calibration in service
    DisposableEffect(Unit) {
        val intent = Intent(context, FlashlightService::class.java).apply {
            action = FlashlightService.ACTION_START_CALIBRATION
        }
        context.startService(intent)
        Log.d("MainActivity", "Sent START_CALIBRATION")

        setVolumeListener { isPressed ->
            val volIntent = Intent(context, FlashlightService::class.java).apply {
                action = FlashlightService.ACTION_VOLUME_BUTTON_EVENT
                putExtra(FlashlightService.EXTRA_IS_PRESSED, isPressed)
            }
            context.startService(volIntent)
        }

        onDispose {
            setVolumeListener { }
        }
    }

    // Listen for results
    val receiver = remember {
        object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                Log.d("MainActivity", "Received Broadcast: ${intent?.action}")
                
                val threshold = intent?.getFloatExtra(FlashlightService.EXTRA_CALIBRATED_THRESHOLD, -1f) ?: -1f
                if (threshold > 0) {
                    Log.d("MainActivity", "New Calibrated Threshold: $threshold")
                    calibratedThreshold = threshold
                    isDone = true
                }
                
                val count = intent?.getIntExtra(FlashlightService.EXTRA_GESTURE_COUNT, 0) ?: 0
                if (count > gestureCount) {
                    Log.d("MainActivity", "Gestures recorded: $count")
                    gestureCount = count
                }
            }
        }
    }

    DisposableEffect(Unit) {
        val filter = IntentFilter(FlashlightService.CALIBRATION_RESULT_BROADCAST)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        onDispose { context.unregisterReceiver(receiver) }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Gesture Calibration", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(24.dp)) {
                Text("Step 1: Move phone naturally (walk, pick up, pocket) to record background noise.", fontSize = 14.sp)
                Spacer(Modifier.height(16.dp))
                Text("Step 2: Press & HOLD a Volume button, then perform the Chop-Chop gesture.", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        
        Spacer(Modifier.height(32.dp))
        
        CircularProgressIndicator(
            progress = { (gestureCount / 3f).coerceIn(0f, 1f) },
            modifier = Modifier.size(100.dp),
            strokeWidth = 8.dp,
            color = if (gestureCount >= 3) Color.Green else MaterialTheme.colorScheme.primary
        )
        
        Spacer(Modifier.height(16.dp))
        Text("Gestures Recorded: $gestureCount / 3", fontSize = 18.sp, fontWeight = FontWeight.Medium)

        Spacer(Modifier.height(48.dp))

        if (isDone) {
            Button(
                onClick = { onComplete(calibratedThreshold) },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Complete Calibration")
            }
        } else {
            OutlinedButton(
                onClick = { 
                    if (gestureCount >= 3) {
                        val intent = Intent(context, FlashlightService::class.java).apply {
                            action = FlashlightService.ACTION_FINISH_CALIBRATION
                        }
                        context.startService(intent)
                    } else {
                        onCancel()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text(if (gestureCount >= 3) "Finish & Calculate" else "Stop Calibration")
            }
        }
    }
}

private fun startGestureService(context: Context) {
    val intent = Intent(context, FlashlightService::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
    } else {
        context.startService(intent)
    }
}

private fun isServiceRunning(context: Context): Boolean {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    @Suppress("DEPRECATION")
    return manager.getRunningServices(Int.MAX_VALUE).any { 
        it.service.className == FlashlightService::class.java.name 
    }
}
