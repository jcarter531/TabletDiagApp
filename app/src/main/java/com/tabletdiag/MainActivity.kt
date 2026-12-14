package com.tabletdiag
import android.os.Bundle
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.material3.*
class MainActivity:ComponentActivity() {
 private lateinit var hardware:UsbHardwareManager
 private lateinit var serial:SerialConsoleManager
 private var revision by mutableIntStateOf(0)
 private var log by mutableStateOf("")
 private var hex by mutableStateOf("")
 private var status by mutableStateOf("Disconnected")
 override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); WindowCompat.setDecorFitsSystemWindows(window,false); immersive(); hardware=UsbHardwareManager(this){ runOnUiThread { revision++ } }; serial=SerialConsoleManager(this,hardware,{ b -> runOnUiThread { log=(log+b.toString(Charsets.UTF_8)).takeLast(100000); hex=(hex+b.joinToString(" "){ "%02X".format(it.toInt() and 255) }+" ").takeLast(300000) } },{ s -> runOnUiThread { status=s } }); setContent { MaterialTheme(colorScheme=darkColorScheme(primary=androidx.compose.ui.graphics.Color(0xFF00E676), onPrimary=androidx.compose.ui.graphics.Color(0xFF00382B), background=androidx.compose.ui.graphics.Color(0xFF070B09), surface=androidx.compose.ui.graphics.Color(0xFF101B15), primaryContainer=androidx.compose.ui.graphics.Color(0xFF10452F), onPrimaryContainer=androidx.compose.ui.graphics.Color(0xFFB6F8E3), outline=androidx.compose.ui.graphics.Color(0xFF10B981), surfaceVariant=androidx.compose.ui.graphics.Color(0xFF122019)), typography=Typography(bodyLarge=TextStyle(fontSize=18.sp),bodyMedium=TextStyle(fontSize=16.sp),bodySmall=TextStyle(fontSize=15.sp),labelLarge=TextStyle(fontSize=15.sp),titleLarge=TextStyle(fontSize=22.sp),headlineMedium=TextStyle(fontSize=26.sp),headlineLarge=TextStyle(fontSize=32.sp))) { DashboardScreen(hardware,serial,revision,log,hex,status,{status=it}) } } }
 private fun immersive(){ WindowCompat.getInsetsController(window,window.decorView).apply { systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsetsCompat.Type.systemBars()) } }
 override fun onWindowFocusChanged(hasFocus:Boolean){super.onWindowFocusChanged(hasFocus);if(hasFocus) immersive()}
 override fun onDestroy(){ WriteGate.disarm(); serial.close(); hardware.close(); super.onDestroy() }
}
