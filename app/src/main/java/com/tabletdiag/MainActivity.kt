package com.tabletdiag
import android.os.Bundle
import android.os.Build
import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
class MainActivity:ComponentActivity() {
 private lateinit var hardware:UsbHardwareManager
 private lateinit var serial:SerialConsoleManager
 private lateinit var coordinator: StudioBox25Coordinator
 private lateinit var sessionController: CentralSessionController
 private lateinit var intelligenceCoordinator: StudioBox26Coordinator
 private var receiverRegistered = false
 private var bluetoothStatus by mutableStateOf("Bluetooth status unknown")
 private var permissionPending by mutableStateOf(false)
 private fun requiredBluetoothPermissions(): Array<String> =
     if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
     else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
 private fun missingBluetoothPermissions() = requiredBluetoothPermissions().filter {
     ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
 }
 private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
     permissionPending = false
     refreshBluetooth()
     if (missingBluetoothPermissions().isNotEmpty()) status = "Bluetooth permission denied; USB remains available"
 }
 private fun requestBluetooth() {
     val missing = missingBluetoothPermissions()
     if (missing.isNotEmpty() && !permissionPending) {
         permissionPending = true
         bluetoothPermission.launch(missing.toTypedArray())
     } else refreshBluetooth()
 }
 private fun refreshBluetooth() {
     val adapter = getSystemService(BluetoothManager::class.java)?.adapter
     val missing = missingBluetoothPermissions()
     val enabled = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
     bluetoothStatus = when {
         adapter == null -> "Bluetooth unavailable"
         missing.isNotEmpty() -> "Bluetooth permission required"
         !enabled -> "Bluetooth disabled"
         else -> "Bluetooth ready"
     }
     if (adapter == null || missing.isNotEmpty() || !enabled) {
         if (::serial.isInitialized) serial.disarmBluetooth()
         if (::coordinator.isInitialized) {
             val state = coordinator.state()
             if (state.capability in setOf(StudioBox25Coordinator.Capability.BLE_CONNECTING,
                 StudioBox25Coordinator.Capability.BLE_READY, StudioBox25Coordinator.Capability.BLE_PERMISSION_MISSING))
                 coordinator.reset()
         }
     }
 }
 private val bluetoothReceiver = object : BroadcastReceiver() {
     override fun onReceive(context: Context, intent: Intent) {
         if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
             refreshBluetooth()
             revision++
         }
     }
 }
 // Only non-sensitive operation descriptors survive recreation. Never restore a write arm,
 // confirmation token, URI, firmware payload, or approved export snapshot.
 enum class SafPhase { PICKING, RUNNING }
 data class SafOperation(val id:String,val kind:String,val phase:SafPhase)
 private var safOperation:SafOperation?=null
 fun beginSafOperation(kind:String):String {
     require(kind in setOf("firmware-import","diagnostic-export"))
     check(safOperation==null) { "Another document operation is pending" }
     val id=java.util.UUID.randomUUID().toString()
     safOperation=SafOperation(id,kind,SafPhase.PICKING)
     return id
 }
 fun acceptSafResult(id:String,uri:android.net.Uri?,write:Boolean):Boolean {
     val operation=safOperation ?: return false
     if(operation.id!=id || operation.phase!=SafPhase.PICKING) return false
     if(uri==null) { safOperation=null;status="Document selection cancelled";return false }
     val mode=if(write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else Intent.FLAG_GRANT_READ_URI_PERMISSION
     val permitted=try {
         uri.scheme=="content" && checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),mode)==PackageManager.PERMISSION_GRANTED
     } catch(_:SecurityException) { false }
     if(!permitted) { safOperation=null;status="Document access denied or revoked; select again";return false }
     safOperation=operation.copy(phase=SafPhase.RUNNING)
     return true
 }
 fun finishSafOperation(id:String,success:Boolean,permissionRevoked:Boolean=false) {
     if(safOperation?.id!=id) return
     safOperation=null
     status=when {
         permissionRevoked -> "Document access revoked; select again"
         success -> "Document operation completed"
         else -> "Document operation interrupted or failed; retry explicitly"
     }
 }
 fun pendingSafOperation():SafOperation?=safOperation
 override fun onSaveInstanceState(outState:Bundle) {
     safOperation?.let {
         outState.putString("saf.kind",it.kind)
         outState.putString("saf.phase",it.phase.name)
     }
     super.onSaveInstanceState(outState)
 }
 private fun recoverSafState(saved:Bundle?) {
     val kind=saved?.getString("saf.kind")
     val phase=saved?.getString("saf.phase")
     if(kind in setOf("firmware-import","diagnostic-export") && phase in setOf("PICKING","RUNNING")) {
         // Fail closed: an old result cannot authorize a new import or export.
         safOperation=null
         status="Document operation interrupted by activity recreation; select again and review export preview"
     }
 }
 private var revision by mutableIntStateOf(0)
 private var log by mutableStateOf("")
 private var hex by mutableStateOf("")
 private var status by mutableStateOf("Disconnected")
 override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); recoverSafState(savedInstanceState); WindowCompat.setDecorFitsSystemWindows(window,false); immersive(); sessionController=CentralSessionController.forTransportOwner(); coordinator=StudioBox25Coordinator(this); lifecycleScope.launch { coordinator.transportObservation.collect { sessionController.observeTransportOwner(it) } }; intelligenceCoordinator=StudioBox26Coordinator(coordinator,java.io.File(noBackupFilesDir,"device-intelligence")); hardware=UsbHardwareManager(this){ runOnUiThread { coordinator.onPermissionChanged(); revision++ } }; serial=SerialConsoleManager(this,hardware,{ b -> runOnUiThread { log=(log+b.toString(Charsets.UTF_8)).takeLast(100000); hex=(hex+b.joinToString(" "){ "%02X".format(it.toInt() and 255) }+" ").takeLast(300000) } },{ s -> runOnUiThread { status=s } }); ContextCompat.registerReceiver(this, bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED); receiverRegistered=true; refreshBluetooth(); setContent {
     StudioBoxProfessionalTheme {
         var splash by remember { mutableStateOf(true) }
         LaunchedEffect(Unit) { kotlinx.coroutines.delay(1200); splash=false }
         val bluetoothAction: (() -> Unit)? = when {
             bluetoothStatus == "Bluetooth permission required" && !permissionPending -> ({requestBluetooth()})
             bluetoothStatus == "Bluetooth disabled" -> ({startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))})
             else -> null
         }
         Box(Modifier.fillMaxSize()) {
             DashboardScreen(hardware,serial,revision,log,hex,status,{status=it},
                 sharedSessionController=sessionController,sharedCoordinator=coordinator,
                 sharedIntelligenceCoordinator=intelligenceCoordinator,
                 bluetoothStatusLabel=bluetoothStatus,onBluetoothStatusAction=bluetoothAction)
             if(splash) Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
                 Column(Modifier.fillMaxSize().padding(24.dp),
                     verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
                     StudioBoxProfessionalLogo(Modifier.size(144.dp))
                     Text("StudioBox 3.0 — Professional Edition",
                         color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.headlineMedium)
                 }
             }
         }
     }
 } }

 private fun immersive(){ WindowCompat.getInsetsController(window,window.decorView).apply { systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsetsCompat.Type.systemBars()) } }
 override fun onWindowFocusChanged(hasFocus:Boolean){super.onWindowFocusChanged(hasFocus);if(hasFocus) immersive()}
 private val foregroundOwner = Any()
 override fun onStart() {
     super.onStart()
     val marker = try { java.io.File(noBackupFilesDir,"foreground-session.bin") }
         catch (_: Exception) { null }
     ForegroundMonitor.start(foregroundOwner,marker)
 }
 override fun onStop() {
     ForegroundMonitor.stop(foregroundOwner)
     super.onStop()
 }
 override fun onResume() {
     super.onResume()
     refreshBluetooth()
     if (::coordinator.isInitialized) coordinator.onPermissionChanged()
     revision++
 }
 override fun onDestroy(){
     WriteGate.disarm()
     if(receiverRegistered) { unregisterReceiver(bluetoothReceiver); receiverRegistered=false }
     if(::intelligenceCoordinator.isInitialized) intelligenceCoordinator.cancel()
     if(::coordinator.isInitialized) coordinator.close()
     if(::serial.isInitialized) serial.close()
     if(::hardware.isInitialized) hardware.close()
     if(::sessionController.isInitialized) {
         kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default).launch {
             sessionController.shutdown()
         }
     }
     super.onDestroy()
 }
}
