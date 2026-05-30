package com.victor.flash.chop_chop

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.victor.flash.chop_chop.ui.theme.ChopChopTheme
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChopChopTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    ChopChopScreen(Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
fun ChopChopScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ChopChopPrefs", Context.MODE_PRIVATE) }
    
    var isEnabled by remember { mutableStateOf(isServiceRunning(context)) }
    // Initialize sensitivity from prefs, defaulting to 25
    var sensitivity by remember { mutableIntStateOf(prefs.getFloat("threshold", 25f).roundToInt()) }

    // Required permissions
    val permissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.all { it }) {
            startGestureService(context, sensitivity.toFloat())
            isEnabled = true
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Chop-Chop Flashlight", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Side-to-side shake with a wrist pivot",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.secondary,
        )
        
        Spacer(Modifier.height(32.dp))
        
        Card(
            modifier = Modifier.padding(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            if (isEnabled) "Gesture Detection Active" else "Gesture Detection Disabled",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (isEnabled) "Listening for motion..." else "Service stopped",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    
                    Switch(
                        checked = isEnabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
                                    startGestureService(context, sensitivity.toFloat())
                                    isEnabled = true
                                } else {
                                    launcher.launch(permissions)
                                }
                            } else {
                                context.stopService(Intent(context, FlashlightService::class.java))
                                isEnabled = false
                            }
                        },
                    )
                }

                if (isEnabled) {
                    Spacer(Modifier.height(32.dp))
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text("Sensitivity", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Level: $sensitivity",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    
                    Slider(
                        value = sensitivity.toFloat(),
                        onValueChange = { 
                            val newValue = it.roundToInt()
                            if (newValue != sensitivity) {
                                sensitivity = newValue
                                updateServiceSensitivity(context, newValue.toFloat())
                            }
                        },
                        valueRange = 10f..60f,
                        steps = 49, // Creates integer steps for range 10-60
                    )
                    
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Sensitive (10)", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                        Text("Firm (60)", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }
}

private fun startGestureService(context: Context, sensitivity: Float) {
    val intent = Intent(context, FlashlightService::class.java).apply {
        action = FlashlightService.ACTION_UPDATE_SENSITIVITY
        putExtra(FlashlightService.EXTRA_SENSITIVITY, sensitivity)
    }
    context.startForegroundService(intent)
}

private fun updateServiceSensitivity(context: Context, sensitivity: Float) {
    val intent = Intent(context, FlashlightService::class.java).apply {
        action = FlashlightService.ACTION_UPDATE_SENSITIVITY
        putExtra(FlashlightService.EXTRA_SENSITIVITY, sensitivity)
    }
    context.startService(intent)
}

private fun isServiceRunning(context: Context): Boolean {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    @Suppress("DEPRECATION")
    return manager.getRunningServices(Int.MAX_VALUE).any { 
        it.service.className == FlashlightService::class.java.name 
    }
}
