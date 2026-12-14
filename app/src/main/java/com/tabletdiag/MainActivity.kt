package com.tabletdiag
import android.os.Bundle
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
 override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); hardware=UsbHardwareManager(this){ runOnUiThread { revision++ } }; serial=SerialConsoleManager(this,hardware,{ b -> runOnUiThread { log=(log+b.toString(Charsets.UTF_8)).takeLast(100000); hex=(hex+b.joinToString(" "){ "%02X".format(it.toInt() and 255) }+" ").takeLast(300000) } },{ s -> runOnUiThread { status=s } }); setContent { MaterialTheme(colorScheme=darkColorScheme(primary=androidx.compose.ui.graphics.Color(0xFF39FF70), onPrimary=androidx.compose.ui.graphics.Color(0xFF00382B), background=androidx.compose.ui.graphics.Color(0xFF080F0D), surface=androidx.compose.ui.graphics.Color(0xFF10251B), primaryContainer=androidx.compose.ui.graphics.Color(0xFF164D40), onPrimaryContainer=androidx.compose.ui.graphics.Color(0xFFB6F8E3))) { DashboardScreen(hardware,serial,revision,log,hex,status,{status=it}) } } }
 override fun onDestroy(){ WriteGate.disarm(); serial.close(); hardware.close(); super.onDestroy() }
}
