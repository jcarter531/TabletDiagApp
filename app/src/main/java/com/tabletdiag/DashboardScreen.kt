package com.tabletdiag
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
@Composable fun DashboardScreen(hw:UsbHardwareManager,serial:SerialConsoleManager,revision:Int,log:String,hex:String,status:String,setStatus:(String)->Unit, sharedSessionController:CentralSessionController? = null, sharedCoordinator:StudioBox25Coordinator? = null, sharedIntelligenceCoordinator:StudioBox26Coordinator? = null,
 bluetoothStatusLabel:String = "Bluetooth status unavailable", onBluetoothStatusAction:(()->Unit)? = null) {
 val rootContext=LocalContext.current.applicationContext
 val sessionController=sharedSessionController ?: remember { CentralSessionController() }
 val centralSnapshot by sessionController.state.collectAsState()
 var auditReportSaved by remember { mutableStateOf(false) }
 var auditSerialOpened by remember { mutableStateOf(false) }
 val workspaceReads=remember { mutableStateMapOf<WorkspaceReadEvidence,Boolean>() }
 fun recordWorkspaceRead(read:WorkspaceReadEvidence){ workspaceReads[read]=true }
 var auditOpen by remember { mutableStateOf(false) }
 var learningEvidence by remember { mutableStateOf<Triple<String,String,Int?>?>(null) }
 val auditVisits=remember { mutableStateMapOf<ProfessionalDestination,Boolean>() }
 val ownsCoordinatorLifecycle = (sharedCoordinator == null)
 val coordinator=sharedCoordinator ?: remember(rootContext){StudioBox25Coordinator(rootContext)}
 val intelligenceCoordinator=sharedIntelligenceCoordinator ?: remember(rootContext,coordinator){StudioBox26Coordinator(coordinator,java.io.File(rootContext.noBackupFilesDir,"device-intelligence"))}
 val rootManager=remember(rootContext,coordinator) { RootHardwareManager(rootContext,coordinator) }
 var rooted by remember { mutableStateOf<Boolean?>(null) }
 var rootEnabled by remember { mutableStateOf(false) }
 var rootOutput by remember { mutableStateOf("") }
 var streaming by remember { mutableStateOf(false) }
 LaunchedEffect(Unit) { rooted=withContext(Dispatchers.IO){runCatching{rootManager.detect()}.getOrDefault(false)} }
 LaunchedEffect(streaming,rootEnabled,rooted) {
   while(streaming && rootEnabled && rooted==true) {
     rootOutput=withContext(Dispatchers.IO){runCatching{rootManager.inspect(RootHardwareManager.Diagnostic.KERNEL_USB)}.getOrElse{it.message ?: "Kernel read failed"}}
     kotlinx.coroutines.delay(2000)
   }
 }
 val context=LocalContext.current; val scope=rememberCoroutineScope(); var refresh by remember { mutableIntStateOf(0) }; val devices=remember(revision,refresh){hw.devices()}; var selected by remember { mutableStateOf("") }; val device=devices.firstOrNull{it.deviceName==selected}; var baud by remember { mutableStateOf("115200") }; var input by remember { mutableStateOf("") }; var raw by remember { mutableStateOf(false) }; var address by remember { mutableStateOf("") }; var page by remember { mutableStateOf("Dashboard") }
 var shared by remember { mutableStateOf<StudioBox25Coordinator.Scope?>(null) }
 var capabilityStatus by remember { mutableStateOf("OFFLINE_ONLY") }
 var reportLoggingHealthy by remember { mutableStateOf<Boolean?>(null) }
 var attachmentKey by remember { mutableStateOf<String?>(null) }
 var cleanupEpoch by remember { mutableIntStateOf(0) }
 DisposableEffect(coordinator, intelligenceCoordinator, sessionController, ownsCoordinatorLifecycle){onDispose{
   if(sharedIntelligenceCoordinator == null) intelligenceCoordinator.cancel()
   if(ownsCoordinatorLifecycle) coordinator.close()
   if(sharedSessionController == null) kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch { sessionController.shutdown() }
 }}
 val back=remember{mutableStateListOf<String>()}; val forward=remember{mutableStateListOf<String>()}
 fun navigate(target:String){if(target!=page && professionalDestinationForPage(target)!=null){back.add(page);forward.clear();page=target}}
 fun goBack(){if(back.isNotEmpty()){forward.add(page);page=back.removeAt(back.lastIndex)}}
 fun goForward(){if(forward.isNotEmpty()){back.add(page);page=forward.removeAt(forward.lastIndex)}}
 androidx.activity.compose.BackHandler(enabled=back.isNotEmpty()){goBack()}
 val scrolls=remember{mutableMapOf<String,ScrollState>()}
 fun task(block:()->Unit){scope.launch { try { withContext(Dispatchers.IO){block()} } catch(e:Exception){setStatus(e.message ?: "Operation failed")} }}
 var active by remember { mutableStateOf<StudioBox25Coordinator.LiveBinding?>(null) }
 var ownedLog by remember { mutableStateOf("") }; var ownedHex by remember { mutableStateOf("") }
 fun receiveOwned(bytes:ByteArray){ownedLog=(ownedLog+bytes.toString(Charsets.UTF_8)).takeLast(50000);ownedHex=(ownedHex+bytes.joinToString(" "){"%02X".format(it)}+" ").takeLast(100000)}
 var lastInventory by remember(coordinator){mutableStateOf<ControlInventory?>(null)}
 val rxOwner by coordinator.transportObservation.collectAsState()
 var rxSample by remember(coordinator){mutableStateOf<PassiveRxSample?>(null)}
 val analyzingRx=remember(coordinator){java.util.concurrent.atomic.AtomicBoolean(false)}
 val currentRx=rxSample?.takeIf{it.current(centralSnapshot,rxOwner)}
 fun attachWithSample(attach: ((ByteArray)->Unit)->StudioBox25Coordinator.Scope){
   val source=java.util.concurrent.atomic.AtomicReference<String?>(null)
   val attached=attach { bytes ->
     receiveOwned(bytes)
     val id=source.get()
     val snapshot=sessionController.state.value
     val owner=coordinator.transportObservation.value
     if(bytes.size in 1..PassiveRxSample.LIMIT && PassiveRxSample.eligible(id,snapshot,owner) &&
         analyzingRx.compareAndSet(false,true)){
       val copy=bytes.copyOf()
       scope.launch {
         try {
           val result=withContext(Dispatchers.Default){PassiveRxSample.analyze(id,snapshot,owner,copy)}
           if(result!=null && result.current(sessionController.state.value,coordinator.transportObservation.value))
             rxSample=result
         } catch(e:kotlinx.coroutines.CancellationException){throw e}
         catch(_:Exception){rxSample=null}
       }.invokeOnCompletion{copy.fill(0);analyzingRx.set(false)}
     }
   }
   source.set(attached.sessionId.toString())
 }
 var bleTarget by remember { mutableStateOf<String?>(null) }
 var bleArmed by remember { mutableStateOf(false) }
 var serialTarget by remember { mutableStateOf<String?>(null) }
 var liveState by remember { mutableStateOf(SerialBleConnectionEngine.State.Disconnected) }
 var connectingTransport by remember { mutableStateOf(false) }
 var bits by remember { mutableIntStateOf(8) }
 var stops by remember { mutableIntStateOf(1) }
 var parity by remember { mutableStateOf(SerialBleConnectionEngine.Parity.NONE) }
 val scanEngine=remember { SerialBleConnectionEngine(BluetoothAuthorization()) }
 var scanRows by remember { mutableStateOf<List<SerialBleConnectionEngine.ScanResult>>(emptyList()) }
 data class BleAdvertisement(val name:String?,val companies:List<Int>,val services:List<String>)
 val advertisements=remember { mutableStateMapOf<String,BleAdvertisement>() }
 var scanning by remember { mutableStateOf(false) }
 var showManualBleAddress by remember { mutableStateOf(false) }
 var scanCallback by remember { mutableStateOf<android.bluetooth.le.ScanCallback?>(null) }
 var scanner by remember { mutableStateOf<android.bluetooth.le.BluetoothLeScanner?>(null) }
 var scanToken by remember { mutableStateOf(0L) }
 val main=remember { android.os.Handler(android.os.Looper.getMainLooper()) }
 fun stopScan() {
   scanEngine.stopScan(scanToken)
   scanCallback?.let { cb ->
      if(Build.VERSION.SDK_INT<31 || androidx.core.content.ContextCompat.checkSelfPermission(context,Manifest.permission.BLUETOOTH_SCAN)==android.content.pm.PackageManager.PERMISSION_GRANTED) {
        try { scanner?.stopScan(cb) } catch(_:SecurityException) { setStatus("Bluetooth scan permission revoked") }
      }
    }
   scanCallback=null; scanner=null; scanning=false
 }
 fun startScan() {
   stopScan()
   try {
     val adapter=context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
     check(adapter.isEnabled) {"Bluetooth disabled"}
     val source=adapter.bluetoothLeScanner ?: error("BLE scanner unavailable")
     val token=scanEngine.startScan(); scanToken=token; scanRows=emptyList(); advertisements.clear()
     val cb=object:android.bluetooth.le.ScanCallback(){
       override fun onScanResult(callbackType:Int,result:android.bluetooth.le.ScanResult){
         val mac=try { result.device.address } catch(_:SecurityException) { return }
         val record=result.scanRecord
         val companies=record?.manufacturerSpecificData?.let{data->(0 until data.size()).map{data.keyAt(it)}}.orEmpty()
         val advertisement=BleAdvertisement(record?.deviceName,companies,record?.serviceUuids?.map{it.uuid.toString()}.orEmpty())
         main.post {
           if(scanning && scanToken==token && scanEngine.scanResult(token,mac,result.rssi)){
             advertisements[mac.uppercase(java.util.Locale.ROOT)]=advertisement
             scanRows=scanEngine.scanSnapshot()
           }
         }
       }
       override fun onScanFailed(errorCode:Int){main.post { if(scanToken==token && scanning){stopScan();setStatus("BLE scan failed: "+errorCode)} }}
     }
     scanner=source;scanCallback=cb;scanning=true;source.startScan(cb)
   } catch(e:Exception){stopScan();setStatus(e.message ?: "BLE scan unavailable")}
 }
 fun connectBluetooth(mac:String) {
   if(!canStartTransportConnection(connectingTransport,liveState)) return
   connectingTransport=true
   stopScan(); bleArmed=false; serialTarget=null; bleTarget=null
   val target=mac.uppercase(java.util.Locale.ROOT)
   scope.launch {
     try {
       withContext(Dispatchers.IO){serial.close();attachWithSample{receive->coordinator.attachBle(target,DeviceIdentity.usb(0,0,"BLE UART",null,false,java.util.UUID.randomUUID()),hw,receive,setStatus)}}
       shared=coordinator.state().scope;active=coordinator.activeBinding()
       liveState=active?.let{runCatching{coordinator.serialManager(it).connectionState()}.getOrNull()} ?: SerialBleConnectionEngine.State.Disconnected
       bleTarget=target.takeIf{liveState!=SerialBleConnectionEngine.State.Disconnected}
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
       catch(e:Exception){setStatus(e.message ?: "BLE connection failed")}
       finally{connectingTransport=false}
   }
 }
 var permissionAction by remember { mutableStateOf("") }
 val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ grants ->
   val action=permissionAction;permissionAction=""
   if(grants.values.all{it}) { if(action=="scan") startScan() else if(action.startsWith("connect:")) connectBluetooth(action.removePrefix("connect:")) }
   else {stopScan();setStatus("Bluetooth permission denied")}
 }
 fun requestBle(action:String){
   val needed=if(Build.VERSION.SDK_INT>=31) arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
   val missing=needed.filter{androidx.core.content.ContextCompat.checkSelfPermission(context,it)!=android.content.pm.PackageManager.PERMISSION_GRANTED}
   if(missing.isEmpty()){if(action=="scan")startScan() else connectBluetooth(action.removePrefix("connect:"))}
   else if(permissionAction.isEmpty()){permissionAction=action;permission.launch(missing.toTypedArray())}
 }
 LaunchedEffect(scanning,scanToken){if(scanning){kotlinx.coroutines.delay(10000);stopScan()}}
 DisposableEffect(Unit){onDispose{stopScan();serial.close()}}
 LaunchedEffect(Unit){while(true){
   active=coordinator.activeBinding()
   val manager=active?.let{runCatching{coordinator.serialManager(it)}.getOrNull()}
   val state=manager?.connectionState() ?: SerialBleConnectionEngine.State.Disconnected
   liveState=state
   bleArmed=bleTarget?.let{manager?.bluetoothArmed(it)}==true && state==SerialBleConnectionEngine.State.UserAuthorized
   if(state==SerialBleConnectionEngine.State.Disconnected){bleTarget=null;serialTarget=null}
   val usbTarget=serialTarget
   if(usbTarget!=null && hw.devices().none{WriteGate.identity(it)==usbTarget && hw.usb.hasPermission(it)}){coordinator.reset();serialTarget=null}
   if(scanning && ((try { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled } catch(_:SecurityException) { false })!=true ||
      (Build.VERSION.SDK_INT>=31 && androidx.core.content.ContextCompat.checkSelfPermission(context,Manifest.permission.BLUETOOTH_SCAN)!=android.content.pm.PackageManager.PERMISSION_GRANTED))) stopScan()
   kotlinx.coroutines.delay(250)
 } }
 var bleArmDialog by remember { mutableStateOf(false) }
 if(bleArmDialog) AlertDialog(onDismissRequest={bleArmDialog=false},title={Text("Authorize BLE writes?")},text={Text(bleTarget ?: "No target")},dismissButton={TextButton(onClick={bleArmDialog=false}){Text("Cancel")}},confirmButton={Button(onClick={bleArmDialog=false;val target=bleTarget;val expected=shared;task{check(target!=null);coordinator.armBle(checkNotNull(expected))}}){Text("Authorize")}})


 var fileWriteText by remember{mutableStateOf("")}; var fileWriteUri by remember{mutableStateOf<android.net.Uri?>(null)}; var fileWriteConfirm by remember{mutableStateOf(false)}; var fileLocation by remember{mutableStateOf("No folder selected")}
 var fileEntries by remember{mutableStateOf(listOf<String>())}
 val fileDestination=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){fileWriteUri=it}; val fileTree=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
   if(uri!=null && uri.scheme=="content" && android.provider.DocumentsContract.isTreeUri(uri)) scope.launch {
     fileLocation="Selected document folder"
     val listing=withContext(Dispatchers.IO){runCatching{
       val children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(uri,android.provider.DocumentsContract.getTreeDocumentId(uri))
       val rows=mutableListOf<String>()
       context.contentResolver.query(children,arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,android.provider.DocumentsContract.Document.COLUMN_SIZE),null,null,null)?.use{c->while(c.moveToNext() && rows.size<5000){rows.add(SecurityPolicy.displayName(c.getString(0) ?: "")+" • "+(c.getString(1) ?: "").take(128)+" • "+(if(c.isNull(2)) "Unknown size" else c.getLong(2).coerceAtLeast(0).toString()+" bytes"))}} ?: error("Provider unavailable")
       rows.toList()
     }}
     if(listing.isSuccess)recordWorkspaceRead(WorkspaceReadEvidence.FOLDER)
     fileEntries=listing.getOrElse{listOf("Cannot read folder: "+it.message)}
   }
 }
 val runner=remember(context,coordinator){NativeBinaryRunner(context,coordinator)}
 val outputLogger=remember{PersistentToolOutput(context)}
 var toolOutput by remember{mutableStateOf(outputLogger.read())}
 fun appendToolOutput(tool:String,line:String){
   val snapshot=outputLogger.append(tool,line)
   android.os.Handler(android.os.Looper.getMainLooper()).post{toolOutput=snapshot}
 }

 var partition by remember{mutableStateOf("")}
 var imageUri by remember{mutableStateOf<android.net.Uri?>(null)}
 var busy by remember{mutableStateOf(false)}
 data class Pending(val action:String,val device:android.hardware.usb.UsbDevice,val partition:String,val uri:android.net.Uri?,val root:Boolean)
 var pending by remember{mutableStateOf<Pending?>(null)}
 var armed by remember{mutableStateOf(false)}
 var armDialog by remember{mutableStateOf(false)}
 LaunchedEffect(selected,revision,refresh){
   val d=device
   val key=d?.let{WriteGate.identity(it)}
   if(key!=attachmentKey){coordinator.reset();shared=null;attachmentKey=key;cleanupEpoch++;armed=false;pending=null}
   while(true){
     val state=coordinator.state()
     if(shared!=null && state.scope==null && bleTarget==null){shared=null;cleanupEpoch++;armed=false;pending=null;selected="";break}
     if(d!=null && bleTarget==null && shared==null && hw.usb.hasPermission(d) && hw.devices().any{WriteGate.identity(it)==key}){
       shared=runCatching{coordinator.attach(d,hw.identify(d))}.getOrNull()
     }
     val now=coordinator.state()
     shared=now.scope
     reportLoggingHealthy=now.scope?.let { now.loggingHealthy }
     capabilityStatus=if(d!=null && !hw.usb.hasPermission(d)) "USB_PERMISSION_MISSING" else now.capability.name
     armed=now.authorization==StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED
     if(!armed) pending=null
     kotlinx.coroutines.delay(250)
   }
 }
 LaunchedEffect(page,shared){
   val workspace=when(page){
     "Discovery"->StudioBox25Coordinator.Workspace.COMMAND_DISCOVERY
     "Command Center"->StudioBox25Coordinator.Workspace.COMMAND_CENTER
     "W960T"->StudioBox25Coordinator.Workspace.W960_THERMOSTAT
     "Memory Explorer"->StudioBox25Coordinator.Workspace.MEMORY_EXPLORER
     "Session History","Export","Reports"->StudioBox25Coordinator.Workspace.SESSION_HISTORY_EXPORT
     else->null
   }
   if(workspace!=null) coordinator.enter(workspace)
   else shared?.logger?.operation("Workspace entered: "+page)
 }
 DisposableEffect(coordinator){
   val receiver=object:android.content.BroadcastReceiver(){
     override fun onReceive(c:android.content.Context?,intent:android.content.Intent?){
       if(intent?.action!=android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)return
       @Suppress("DEPRECATION")
       val detached=intent.getParcelableExtra<android.hardware.usb.UsbDevice>(android.hardware.usb.UsbManager.EXTRA_DEVICE) ?: return
       val snap=sessionController.state.value
       coordinator.onDetach(detached)
       if(snap.transportType?.startsWith("USB", ignoreCase=true)==true && snap.targetDeviceId==WriteGate.identity(detached)) {
         scope.launch { sessionController.onTransportDisconnected(snap.generation, "usb_detached") }
       }
       if(attachmentKey==WriteGate.identity(detached)){shared=null;attachmentKey=null;selected="";cleanupEpoch++;armed=false;pending=null}
     }
   }
   val filter=android.content.IntentFilter(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
   androidx.core.content.ContextCompat.registerReceiver(rootContext,receiver,filter,androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
   onDispose{rootContext.unregisterReceiver(receiver)}
 }
 LaunchedEffect(armed){while(armed){kotlinx.coroutines.delay(250);val d=device;if(d==null || !WriteGate.allowed(WriteGate.identity(d),hw.devices().any{WriteGate.identity(it)==WriteGate.identity(d)} && hw.usb.hasPermission(d))){armed=false;pending=null}}}
 var serialConfirm by remember{mutableStateOf(false)}; var confirmedTarget by remember{mutableStateOf<String?>(null)}; var confirmedBle by remember{mutableStateOf(false)}; var confirmedInput by remember{mutableStateOf("")}; var confirmedRaw by remember{mutableStateOf(false)}; var controlSpec by remember{mutableStateOf("40 01 0000 0000")}
 var controlData by remember{mutableStateOf("")}
 var controlConfirm by remember{mutableStateOf(false)}
 fun clearPendingConfirmations(){
   pending=null; armDialog=false; bleArmDialog=false; fileWriteConfirm=false; serialConfirm=false; controlConfirm=false
   confirmedTarget=null; confirmedBle=false; confirmedInput=""; confirmedRaw=false
 }
 fun disarmDashboard(){
   WriteGate.disarm(); armed=false
   coordinator.disarmWrites()
   serial.disarmBluetooth()
   bleArmed=false
   if(bleTarget!=null){bleTarget=null;shared=null;active=null;liveState=SerialBleConnectionEngine.State.Disconnected}
   intelligenceCoordinator.cancel(); clearPendingConfirmations()
   scope.launch { sessionController.disarmAndRevoke("user_disarm") }
 }

 // The professional pages reuse the actual attachment and authorization owner.
 val professionalHealthController=remember(sessionController,coordinator,intelligenceCoordinator){
   StudioBox30ShellController(sessionController,coordinator,intelligenceCoordinator,
     java.io.File(rootContext.noBackupFilesDir,"professional-health"))
 }
 val professionalHealth by professionalHealthController.healthSnapshot.collectAsState()
 val professionalIncidents by professionalHealthController.incidentSnapshot.collectAsState()
 val resourceSampler=remember(rootContext){ProfessionalResourceSampler(rootContext)}
 var professionalResourceSamples by remember { mutableStateOf<List<ProfessionalHealthSample>>(emptyList()) }
 // Read Android system observations only while Health Center is visible; do not poll hardware.
 LaunchedEffect(page,resourceSampler){
   if(page=="Health Center"){
     while(true){
       val observation=withContext(Dispatchers.IO){resourceSampler.sample()}
       if(observation!=null)professionalResourceSamples=professionalAppendResourceSample(professionalResourceSamples,observation)
       kotlinx.coroutines.delay(30000)
     }
   }
 }
 val latestResourceMetrics=professionalResourceSamples.lastOrNull()?.takeIf{
   System.currentTimeMillis()-it.epochMs in 0L..65000L
 }?.metrics
 var professionalHealthReady by remember { mutableStateOf(false) }
 var professionalHealthBusy by remember { mutableStateOf(false) }
 DisposableEffect(professionalHealthController){onDispose{
   kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch { professionalHealthController.shutdown() }
 }}
 fun refreshProfessionalHealth(announce:Boolean=true){
   val s=sessionController.state.value
   if(professionalHealthBusy || busy || s.isOperationInFlight || s.uncertainInFlightOperationId!=null ||
      s.authorizationState==CentralAuthorizationState.ARMED ||
      coordinator.state().authorization!=StudioBox25Coordinator.Authorization.LOCKED) return
   professionalHealthBusy=true
   scope.launch {
     try {
       withContext(Dispatchers.IO){professionalHealthController.onRefreshHealthAndAdapters()}
       professionalHealthReady=true
       if(announce)setStatus("Available service observations refreshed; physical verification not performed")
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){professionalHealthReady=false;if(announce)setStatus("Health observations unavailable")}
     finally{professionalHealthBusy=false}
   }
 }
 // Initialize passive adapter observations once, without transmitting or arming.
 LaunchedEffect(professionalHealthController){refreshProfessionalHealth(false)}
 val professionalReportHistory=remember(rootContext){
   ProfessionalReportHistory(java.io.File(rootContext.noBackupFilesDir,"professional-reports"))
 }
 val professionalSupport=remember { OperationsSupportEngine() }
 var supportView by remember { mutableStateOf<SupportView?>(null) }
 var supportEvidence by remember { mutableStateOf(LocalSupportEvidence()) }
 var showUsbHints by remember { mutableStateOf(false) }
 var usbHintsEnabled by remember { mutableStateOf(true) }
 var usbHintStatus by remember { mutableStateOf<ExtensionPackStatus?>(null) }
 if(showUsbHints){
   val keys=devices.map{UsbHintPack.key(it.vendorId,it.productId)}
   val enabled=usbHintsEnabled
   var result by remember(keys,enabled,refresh,revision){mutableStateOf<UsbHintPack.Result?>(null)}
   var failed by remember(keys,enabled,refresh,revision){mutableStateOf(false)}
   LaunchedEffect(keys,enabled,refresh,revision){
     usbHintStatus=null
     try {
       val report=withContext(Dispatchers.Default){UsbHintPack.inspect(keys,enabled)}
       result=report
       usbHintStatus=report.status
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){failed=true}
   }
   AlertDialog(onDismissRequest={showUsbHints=false},title={Text("USB compatibility")},
     text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
       Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
         Text("Show hints this session",Modifier.weight(1f))
         Switch(checked=enabled,onCheckedChange={usbHintStatus=null;usbHintsEnabled=it})
       }
       Text("USB IDs suggest a transport. A bridge cannot identify the device behind it.")
       val report=result
       when {
         failed -> Text("Compatibility check unavailable. Refresh to try again.")
         report==null -> Text("Checking bundled profiles…")
         report.status==ExtensionPackStatus.DISABLED_BY_USER -> Text("Hints are off.")
         report.status!=ExtensionPackStatus.ENABLED_VERIFIED -> Text("Pack validation failed. Hints withheld.")
         else -> {
           Text("Bundled profiles · "+report.profiles+" · Checksum verified")
           if(report.rows.isEmpty())Text("No USB devices listed.")
           report.rows.forEach{row->
             Text(row.usb+" · "+(row.family?.let{"Possible "+it} ?: "No matching profile"))
           }
         }
       }
     }},
     confirmButton={TextButton(onClick={showUsbHints=false}){Text("Close")}},
     dismissButton={TextButton(onClick={refresh++}){Text("Refresh USB")}})
 }
 supportView?.let { view ->
   LocalSupportDialog(view,professionalSupport,hw,runner,centralSnapshot,professionalHealth,
     revision,{supportEvidence=it},supportEvidence,{supportView=null})
 }
 var professionalReports by remember { mutableStateOf<List<SanitizedDiagnosticReport>?>(null) }
 var professionalReportBusy by remember { mutableStateOf(false) }
 var professionalReportReload by remember { mutableIntStateOf(0) }
 var professionalReportMessage by remember { mutableStateOf("Loading report history") }
 var inspectedReport by remember { mutableStateOf<SanitizedDiagnosticReport?>(null) }
 var pendingReportExport by remember { mutableStateOf<SanitizedDiagnosticReport?>(null) }
 var professionalExportBusy by remember { mutableStateOf(false) }
 LaunchedEffect(professionalReportHistory,professionalReportReload){
   professionalReportBusy=true
   try {
     professionalReports=withContext(Dispatchers.IO){professionalReportHistory.load()}
     professionalReportMessage="Local report history loaded"
   } catch(e:kotlinx.coroutines.CancellationException){throw e}
   catch(_:Exception){professionalReports=null;professionalReportMessage="Report archive could not be read; existing data was not replaced"}
   finally{professionalReportBusy=false}
 }
 fun generateProfessionalReport(){
   if(professionalReportBusy || professionalReports==null)return
   professionalReportBusy=true
   scope.launch {
     try {
       val observed=coordinator.state()
       val topology=when(observed.capability){
         StudioBox25Coordinator.Capability.USB_CONNECTED_UNVERIFIED,StudioBox25Coordinator.Capability.USB_SERIAL_READY -> "USB connected"
         StudioBox25Coordinator.Capability.BLE_READY -> "Bluetooth connected"
         else -> "Unknown"
       }
       val now=System.currentTimeMillis()
       val coverage=if(professionalHealthReady) professionalHealthCoverage(professionalHealth,now) else null
       val health=when{
         coverage==null -> "Unknown"
         coverage.warnings>0 || coverage.faults>0 -> "Degraded"
         coverage.total>0 && coverage.operational==coverage.total -> "Healthy"
         else -> "Unknown"
       }
       val summaries=mutableListOf<String>()
       if(sessionController.state.value.uncertainInFlightOperationId!=null) summaries.add("Uncertain write pending")
       if(professionalHealthReady){
         val unresolved=professionalIncidents.incidents.filter{it.resolutionState!=IncidentResolutionState.RESOLVED}
         if(unresolved.isEmpty() && summaries.isEmpty()) summaries.add("No incidents")
         else unresolved.take(255).forEach{
           summaries.add(if(it.resolutionState==IncidentResolutionState.ESCALATED_MANUAL) "Manual review required" else "Unknown")
         }
       }
       val report=professionalSupport.generateSanitizedReport("local",now,topology,health,summaries)
       professionalReports=withContext(Dispatchers.IO){professionalReportHistory.append(report)}
       auditReportSaved=true
       professionalReportMessage="Sanitized report saved locally; operation outcome is unknown"
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){professionalReportMessage="Report generation or storage failed; no success claimed"}
     finally{professionalReportBusy=false}
   }
 }
 val professionalReportDestination=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
   val report=pendingReportExport
   pendingReportExport=null
   if(uri==null || report==null){professionalReportMessage="Export cancelled";professionalExportBusy=false}
   else if(uri.scheme!="content"){professionalReportMessage="Unsupported report destination";professionalExportBusy=false}
   else scope.launch {
     try {
       withContext(Dispatchers.IO){
         val bytes=professionalReportJson(report).toString(2).toByteArray(Charsets.UTF_8)
         context.contentResolver.openOutputStream(uri,"wt")?.use{it.write(bytes)} ?: error("Destination unavailable")
       }
       professionalReportMessage="Sanitized report exported"
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){professionalReportMessage="Report export failed; inspect the selected destination"}
     finally{professionalExportBusy=false}
   }
 }
 inspectedReport?.let{report->
   AlertDialog(onDismissRequest={inspectedReport=null},title={Text("Sanitized diagnostic report")},
     text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
       Text(professionalReportJson(report).toString(2),fontFamily=FontFamily.Monospace)
     }},confirmButton={TextButton(onClick={inspectedReport=null}){Text("Close")}})
 }
 val professionalBuildLabel=remember(context){
   runCatching{context.packageManager.getPackageInfo(context.packageName,0).versionName}.getOrNull()
 }
 val professionalGateArmed=armed || bleArmed || centralSnapshot.authorizationState==CentralAuthorizationState.ARMED
 // This preference only controls optional guidance; all hardware/security paths stay identical.
 val guidancePreferences=remember(rootContext){runCatching{rootContext.getSharedPreferences("professional-ui",android.content.Context.MODE_PRIVATE)}.getOrNull()}
 var guidedMode by remember { mutableStateOf<Boolean?>(null) }
 var guidanceSaving by remember { mutableStateOf(false) }
 LaunchedEffect(guidancePreferences){
   guidedMode=withContext(Dispatchers.IO){runCatching{guidancePreferences?.getBoolean("guided-mode",true)}.getOrNull()}
 }
 fun changeGuidance(enabled:Boolean){
   if(guidanceSaving || guidedMode==null)return
   val preferences=guidancePreferences ?: return
   guidanceSaving=true
   scope.launch {
     try {
       val saved=withContext(Dispatchers.IO){preferences.edit().putBoolean("guided-mode",enabled).commit()}
       if(saved){guidedMode=enabled;setStatus("Guidance preference saved")}
       else setStatus("Could not save guidance preference")
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){setStatus("Could not save guidance preference")}
     finally{guidanceSaving=false}
   }
 }
 val guidanceHost=remember(professionalBuildLabel){
   professionalBuildLabel?.takeIf{v->v.isNotBlank() && v.none{it.isISOControl()}}?.let{GuidanceSnapshot(it)}
 }
 var checkpoint by remember(guidanceHost){ mutableStateOf<ConfigurationSnapshotRecord?>(null) }
 var showCheckpoint by remember { mutableStateOf(false) }
 val verifiedGuidance=remember(guidanceHost,checkpoint){checkpoint?.let{guidanceHost?.read(it)}}
 if(showCheckpoint && guidanceHost!=null){
   val record=checkpoint
   val current=guidedMode
   val changed=remember(record,current,guidanceHost){
     if(record!=null && current!=null)guidanceHost.changed(record,current) else null
   }
   fun label(value:Boolean?)=when(value){true->"On";false->"Off";null->"Unavailable"}
   AlertDialog(onDismissRequest={showCheckpoint=false},title={Text("Guidance snapshot")},
     text={Column(Modifier.verticalScroll(rememberScrollState())){
       Text("Saves one guidance setting in memory for this app session. Device settings and permissions stay unchanged.")
       Text("Current guidance · "+label(current))
       if(record!=null){
         Text("Saved guidance · "+label(verifiedGuidance))
         Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(record.capturedEpochMs)))
         Text(when(changed){true->"Checksum verified. Restoring changes guidance only."
           false->"Checksum verified. No difference."
           null->"Cannot verify or compare this snapshot."})
       }
       TextButton(enabled=current!=null && !guidanceSaving,onClick={
         if(!guidanceSaving)guidedMode?.let{checkpoint=guidanceHost.capture(it,System.currentTimeMillis())}
       }){Text(if(record==null)"Save snapshot" else "Replace snapshot with current setting")}
     }},
     confirmButton={if(record!=null && changed==true){
       Button(enabled=!guidanceSaving,onClick={
         if(checkpoint===record)guidanceHost.restoreValue(record,guidedMode,guidanceSaving)?.let{value->
           showCheckpoint=false
           changeGuidance(value)
         }
       }){Text("Restore guidance · "+label(verifiedGuidance))}
     }},
     dismissButton={TextButton(onClick={showCheckpoint=false}){Text("Close")}})
 }
 var savedProfileObservation by remember { mutableStateOf<Pair<java.util.UUID,String>?>(null) }
 LaunchedEffect(active?.generation){
   savedProfileObservation=null
   if(active!=null){
     val observed=active
     if(observed!=null){
       try {
         val label=withContext(Dispatchers.IO){
           if(!coordinator.currentBinding(observed)) "Saved metadata unavailable: device changed"
           else {
             val restored=intelligenceCoordinator.refresh()?.takeIf{
               it.record.deviceFolder==observed.scope.identity.folderName
             }
             if(coordinator.currentBinding(observed)) professionalSavedProfileLabel(restored)
             else "Saved metadata unavailable: device changed"
           }
         }
         if(active?.generation==observed.generation){
           savedProfileObservation=observed.generation to label
         }
       } catch(e:kotlinx.coroutines.CancellationException){throw e}
       catch(_:Exception){
         if(active?.generation==observed.generation){
           savedProfileObservation=observed.generation to "Saved metadata unavailable"
         }
       }
     }
   }
 }
 val professionalProfileLabel=active?.let { binding ->
   savedProfileObservation?.takeIf{it.first==binding.generation}?.second ?: "Checking saved metadata"
 } ?: "No active device profile"

 // Inventory combines actual Android USB enumeration with observed BLE advertisements.
 // A descriptor or advertisement is not evidence of a verified downstream device.
 val professionalRows=devices.map{d->
   val permitted=runCatching{hw.usb.hasPermission(d)}.getOrNull()
   val name=runCatching{listOfNotNull(d.manufacturerName,d.productName).joinToString(" ").trim()}.getOrNull()
   ProfessionalDeviceRow("usb:"+d.deviceName,name?.takeIf{it.isNotBlank()} ?: "%04X:%04X".format(d.vendorId,d.productId),
     deviceKind(d),"USB",when(permitted){true->"Attached · permitted";false->"Attached · permission required";null->"Permission unknown"})
 }+scanRows.map{row->
   val ad=advertisements[row.address.uppercase(java.util.Locale.ROOT)]
   val ready=bleTarget==row.address && liveState in setOf(SerialBleConnectionEngine.State.TransportReady,SerialBleConnectionEngine.State.UserAuthorized)
   ProfessionalDeviceRow("ble:"+row.address,ad?.name?.takeIf{it.isNotBlank()} ?: row.address,
     "BLE advertisement","Bluetooth",if(ready)"Transport ready · target unverified" else "Observed in scan",
     advertisementRssiDbm=row.rssi)
 }
 fun inspectProfessionalDevice(id:String){
   val usb=hw.devices().firstOrNull{"usb:"+it.deviceName==id}
   if(usb!=null){selected=usb.deviceName;navigate("USB");return}
   val ble=scanRows.firstOrNull{"ble:"+it.address==id}
   if(ble!=null){address=ble.address;navigate("BLE");return}
   setStatus("Device observation expired; refresh inventory")
 }
 val professionalBindings=professionalHostToolBindings(::navigate,{refresh++})
 val auditPage=page
 SideEffect {
   ProfessionalDestination.values().firstOrNull { professionalPageForDestination(it)==auditPage }
     ?.let { if(auditVisits[it]!=true) auditVisits[it]=true }
 }
 LaunchedEffect(page){ if(page!="Health Center")auditOpen=false }

 // Private project metadata is deliberately independent from the device/session owner.
 val projectStore=remember(rootContext){ProfessionalProjectStore(java.io.File(rootContext.noBackupFilesDir,"professional-projects"))}
 var projectArchive by remember { mutableStateOf<ProfessionalProjectArchive?>(null) }
 var projectBusy by remember { mutableStateOf(false) }
 var projectReload by remember { mutableIntStateOf(0) }
 var projectMessage by remember { mutableStateOf("Loading local projects") }
 var createProjectDialog by remember { mutableStateOf(false) }
 var editProjectTarget by remember { mutableStateOf<ProfessionalProjectRecord?>(null) }
 var openProjectDialog by remember { mutableStateOf(false) }
 var projectName by remember { mutableStateOf("") }
 var projectObjective by remember { mutableStateOf("") }
 LaunchedEffect(projectStore,projectReload){
   projectBusy=true
   try {
     projectArchive=withContext(Dispatchers.IO){projectStore.load()}
     projectMessage="Projects stored locally on this tablet"
   } catch(e:kotlinx.coroutines.CancellationException){throw e}
   catch(_:Exception){projectArchive=null;projectMessage="Project archive unavailable; existing data was not replaced"}
   finally{projectBusy=false}
 }
 fun changeLocalProject(action:()->ProfessionalProjectArchive){
   if(projectBusy || projectArchive==null)return
   projectBusy=true
   scope.launch {
     try {
       projectArchive=withContext(Dispatchers.IO){action()}
       projectMessage="Local project change saved"
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){projectMessage="Project change could not be saved; existing archive retained"}
     finally{projectBusy=false}
   }
 }
 if(createProjectDialog || editProjectTarget!=null){
   val editing=editProjectTarget
   val dismissProjectEditor={createProjectDialog=false;editProjectTarget=null}
   val valid=projectName.trim().isNotBlank() && projectName.trim().length<=80 &&
     projectName.none{it.isISOControl()} && projectObjective.trim().length<=512 && projectObjective.none{it.isISOControl()}
   AlertDialog(onDismissRequest=dismissProjectEditor,title={Text(if(editing==null)"New local project" else "Edit local project")},
     text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
       OutlinedTextField(projectName,{projectName=it.take(80)},label={Text("Project name")},singleLine=true)
       OutlinedTextField(projectObjective,{projectObjective=it.take(512)},label={Text("Objective (optional)")},singleLine=true)
       Text("Project metadata does not connect or authorize a device.")
     }},dismissButton={TextButton(onClick=dismissProjectEditor){Text("Cancel")}},
     confirmButton={Button(enabled=valid && !projectBusy && projectArchive!=null,onClick={
       val name=projectName;val objective=projectObjective;dismissProjectEditor()
       if(editing==null)changeLocalProject{projectStore.create(name,objective)}
       else changeLocalProject{projectStore.update(editing,name,objective)}
     }){Text(if(editing==null)"Create" else "Save changes")}})
 }
 if(openProjectDialog){
   AlertDialog(onDismissRequest={openProjectDialog=false},title={Text("Open local project")},
     text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
       val state=projectArchive
       if(state==null)Text("Project archive unavailable")
       else if(state.projects.isEmpty())Text("No saved projects; create one in Workspace.")
       else state.projects.forEach{project->
         TextButton(enabled=!projectBusy,onClick={
           openProjectDialog=false;changeLocalProject{projectStore.select(project.id)}
         }){Text(project.name+if(state.activeId==project.id) " · Active" else "")}
       }
     }},confirmButton={TextButton(onClick={openProjectDialog=false}){Text("Cancel")}})
 }

 var activityHistory by remember { mutableStateOf<List<ProfessionalActivityEvent>?>(null) }
 var activityLoading by remember { mutableStateOf(false) }
 var activityReload by remember { mutableIntStateOf(0) }
 LaunchedEffect(page,activityReload){
   if(page=="Activity"){
     activityHistory=null;activityLoading=true
     try {
       activityHistory=withContext(Dispatchers.IO){
         coordinator.history.search(HistorySearchQuery(maxResults=200,maxScanBytes=8L*1024*1024))
           .map(::professionalHistoryEvent)
       }
     } catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:Exception){activityHistory=null;setStatus("Recorded activity unavailable")}
     finally{activityLoading=false}
   }
 }
 val activityIncidents=professionalIncidents.takeIf{professionalHealthReady}
 val activityEvents=if(activityHistory==null && activityIncidents==null)null else
   activityHistory.orEmpty()+activityIncidents?.incidents.orEmpty().map(::professionalIncidentEvent)
 val recoveryInfo by professionalHealthController.recoverySnapshot.collectAsState()
 var detailIncidentId by remember { mutableStateOf<String?>(null) }
 detailIncidentId?.let{id->
   val incident=professionalIncidents.incidents.firstOrNull{it.incidentId==id}
   var checkNotice by remember(id){mutableStateOf<String?>(null)}
   var checkTime by remember(id){mutableStateOf(System.currentTimeMillis())}
   LaunchedEffect(id,recoveryInfo){
     checkTime=System.currentTimeMillis()
     val until=recoveryInfo.nextEligibleEpochMs[id] ?: return@LaunchedEffect
     while(checkTime<until){
       kotlinx.coroutines.delay((until-checkTime).coerceIn(1L,1000L))
       checkTime=System.currentTimeMillis()
     }
   }
   AlertDialog(onDismissRequest={detailIncidentId=null},title={Text("Incident details")},
     text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
       if(incident==null)Text("Incident evidence no longer available")
       else{
         Text(incident.category.name);Text(incident.severity.name);Text(incident.resolutionState.name)
         Text(incident.evidenceSummary);Text("Known reason: "+(incident.knownReason ?: "Unknown"))
         Text("Recovery: "+incident.recoveryStatus);Text("Next action: "+incident.recommendedNextAction)
         val block=recheckBlock(incident,centralSnapshot,rxOwner,recoveryInfo,checkTime)
         val previous=recoveryInfo.attempts.lastOrNull{it.incidentId==id}
         Text("Recheck local services only. No commands are resent and no device settings change.")
         previous?.let{Text(it.checkMessage())}
         if(block!=null)Text(block) else if(professionalGateArmed)Text("Disarm writes before checking.")
         checkNotice?.let{Text(it)}
         TextButton(enabled=block==null && !professionalGateArmed && !professionalHealthBusy && !busy,
           onClick={
             if(!professionalHealthBusy && !busy && !armed && !bleArmed){
               professionalHealthBusy=true
               checkNotice="Checking services…"
               scope.launch {
                 try {
                   val attempt=withContext(Dispatchers.IO){professionalHealthController.recheckIncident(incident)}
                   checkNotice=if(attempt==null)"Incident or access changed. Review the current status." else null
                 } catch(e:kotlinx.coroutines.CancellationException){throw e}
                 catch(_:Exception){checkNotice="Recheck unavailable. Review the incident manually."}
                 finally{professionalHealthBusy=false}
               }
             }
           }){Text("Recheck services")}

       }
     }},confirmButton={TextButton(onClick={detailIncidentId=null}){Text("Close")}})
 }
 if(controlConfirm) AlertDialog(onDismissRequest={controlConfirm=false},title={Text("Confirm outbound USB control")},text={Text("Target: "+device?.let{WriteGate.identity(it)}+"\nSetup: "+controlSpec+"\nPayload: "+controlData)},dismissButton={TextButton(onClick={controlConfirm=false}){Text("Cancel")}},confirmButton={Button(onClick={controlConfirm=false;val d=device;val spec=controlSpec;val data=controlData;task{check(d!=null);val a=spec.trim().split(Regex(" +")).map{it.toInt(16)};require(a.size==4);val b=data.trim().split(Regex(" +")).filter{it.isNotEmpty()}.map{require(it.length==2);it.toInt(16).toByte()}.toByteArray();val writer=UsbControlWriter(context);val token=Confirmation.issue(WriteGate.identity(d),writer.action(a[0],a[1],a[2],a[3],b));writer.write(hw,d,a[0],a[1],a[2],a[3],b,token);setStatus("Control transfer completed")}}){Text("Send")}})
 if(armDialog) AlertDialog(onDismissRequest={armDialog=false},title={Text("Arm USB writes?")},text={Text(device?.let{ "Target: "+WriteGate.identity(it)+" • "+runCatching{it.serialNumber}.getOrNull() } ?: "No target")},confirmButton={Button(onClick={device?.let{if(hw.usb.hasPermission(it)){WriteGate.arm(WriteGate.identity(it));armed=true}};armDialog=false}){Text("Arm")}},dismissButton={TextButton(onClick={armDialog=false}){Text("Cancel")}})

 val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){imageUri=it}
 pending?.let{ request -> AlertDialog(onDismissRequest={pending=null},title={Text("Confirm ${request.action}")},text={Text("Device: ${WriteGate.identity(request.device)}\nPartition: ${request.partition}\nImage: ${request.uri ?: "none"}\nMode: ${if(request.root) "root" else "USB host"}\nThis may erase data or render the target unusable.")},dismissButton={TextButton(onClick={pending=null}){Text("Cancel")}},confirmButton={Button(onClick={val token=Confirmation.issue(WriteGate.identity(request.device),request.action+":"+request.partition);pending=null;busy=true;scope.launch{try{withContext(Dispatchers.IO){var temp:java.io.File?=null;try{check(hw.supportsFastboot(request.device));if(request.action in listOf("flash","boot")){temp=java.io.File.createTempFile("firmware-",".img",context.cacheDir);context.contentResolver.openInputStream(request.uri!!)?.use{source->temp!!.outputStream().use{dest->val buffer=ByteArray(65536);var total=0L;while(true){val n=source.read(buffer);if(n<0)break;total+=n;check(total<=0xffffffffL){"Image too large"};dest.write(buffer,0,n)}}}?:error("Cannot read image")};runner.fastbootAction(hw,request.device,request.action,request.partition,temp,request.root,token){line->android.os.Handler(android.os.Looper.getMainLooper()).post{rootOutput=(rootOutput+line+"\n").takeLast(50000);appendToolOutput("fastboot",line)}}}finally{temp?.delete()}};setStatus("Fastboot ${request.action} completed")}catch(e:Exception){setStatus(e.message?:"Fastboot failed")}finally{busy=false}}}){Text("Confirm")}}) }
 // The professional shell is the only top-level navigation surface. All guarded
 // legacy workspaces remain in this host so selecting tabs does not re-own hardware.
 StudioBoxProfessionalShell(
   selected=professionalDestinationForPage(page) ?: ProfessionalDestination.DASHBOARD,
   onSelect={navigate(professionalPageForDestination(it))},
   snapshot=centralSnapshot,gateArmed=professionalGateArmed,
   systemStatus=capabilityStatus,bluetoothStatus=bluetoothStatusLabel,
   onBluetoothAction=onBluetoothStatusAction,onDisarm=::disarmDashboard,
   profileLabel=professionalProfileLabel,buildLabel=professionalBuildLabel
 ) { _ -> Column(Modifier.fillMaxSize()) {
 Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
   OutlinedButton(enabled=back.isNotEmpty(),onClick={goBack()}){Text("‹ Back")}
   OutlinedButton(enabled=forward.isNotEmpty(),onClick={goForward()}){Text("Forward ›")}
   OutlinedButton(onClick={navigate("Dashboard")}){Text("Home")}
   OutlinedButton(enabled=device!=null && bleTarget==null && !professionalGateArmed && !busy,onClick={armDialog=true}){Text("Arm USB target")}
   OutlinedButton(onClick={val generation=sessionController.state.value.generation;WriteGate.disarm();intelligenceCoordinator.cancel();clearPendingConfirmations();coordinator.reset();shared=null;attachmentKey=null;selected="";cleanupEpoch++;armed=false;pending=null;stopScan();task{serial.close()};scope.launch { sessionController.onTransportDisconnected(generation, "user_disconnect") };setStatus("Disconnected")}){Text("Disconnect")}
 }
 Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
   Text("Transport: "+professionalCapabilityLabel(capabilityStatus),color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
   Text(device?.let{"USB %04X:%04X".format(it.vendorId,it.productId)} ?: "No USB target selected",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
   Text(when(rooted){true->"Root access available";false->"USB host · no root access";null->"Checking root access"},color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
 }
 Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
 val professionalPage=page in setOf("Reports","Settings","Health Center","Professional Tools","Workspace","Activity")
 Column(Modifier.weight(1f).fillMaxHeight().then(if(professionalPage) Modifier else Modifier.verticalScroll(scrolls.getOrPut(page){ScrollState(0)})),verticalArrangement=Arrangement.spacedBy(8.dp)) { Text(if(page=="USB") (if(device==null) "Select a USB device" else deviceKind(device)) else status,color=MaterialTheme.colorScheme.primary); if(guidedMode==true){professionalWorkspaceGuidance(page)?.let{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}}; when(page){
  "Dashboard" -> {
    ProfessionalDashboard(centralSnapshot,professionalRows.size,null,null,null,
      onScan={refresh++;navigate("Devices")},onTools={navigate("Professional Tools")})
    ProfessionalPanel("System observations",Modifier.fillMaxWidth()){
      Text("USB / BLE capability: "+professionalCapabilityLabel(capabilityStatus))
      Text("Hardware certification: pending")
      Text("ADB bundled: "+runner.available("adb"));Text("Fastboot bundled: "+runner.available("fastboot"))
      Text("Available local storage: "+context.filesDir.usableSpace+" bytes")
      ProfessionalAction("Device intelligence / Learn commands",true,{navigate("Intelligence")})
      ProfessionalAction("Session history and export",true,{navigate("Export")})
    }
  }
  "Devices" -> {
    ProfessionalDevices(professionalRows,onScan={refresh++},onInspect=::inspectProfessionalDevice,
      onBluetoothScan={navigate("BLE");requestBle("scan")})
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
      TextButton(onClick={supportView=SupportView.MAP}){Text("USB map")}
      TextButton(onClick={showUsbHints=true}){Text("USB compatibility")}
      TextButton(onClick={navigate("USB")}){Text("Open USB controls")}
      TextButton(onClick={navigate("BLE")}){Text("Open Bluetooth controls")}
    }
  }
  "Professional Tools" -> {
    // These links retain all the existing specialized workspaces; none executes a hardware command.
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)){
      TextButton(onClick={supportView=SupportView.HELP}){Text("Offline help")}
      TextButton(onClick={supportView=SupportView.TOOLS}){Text("Bundled tools")}
      listOf("BLE","Root","W960T","USB Control","Intelligence","Command Center","Session History").forEach{target->
        TextButton(onClick={navigate(target)}){Text(target)}
      }
    }
    ProfessionalTools(professionalBindings,modifier=Modifier.weight(1f).fillMaxWidth())
  }
  "Activity" -> {
    Text(if(activityLoading)"Loading recorded activity" else "Bounded sanitized history and available incident evidence")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
      TextButton(onClick={navigate("Session History")}){Text("Open device session history")}
      TextButton(onClick={navigate("Export")}){Text("Open sanitized export")}
    }
    ProfessionalActivity(activityEvents,activityIncidents,
      onRefresh=if(!activityLoading)({activityReload++})else null,
      onSanitizedExport={navigate("Export")},modifier=Modifier.weight(1f).fillMaxWidth())
  }
  "Files" -> {Text("Device file explorer",style=MaterialTheme.typography.headlineMedium);Text("Android document provider • explicit destination")
 Button(enabled=armed,onClick={fileDestination.launch(arrayOf("*/*"))}){Text("Choose existing file to edit")}
 Text(if(fileWriteUri!=null) "Document selected" else "No destination selected")
 OutlinedTextField(fileWriteText,{fileWriteText=it},label={Text("Replacement UTF-8 content")})
 Button(enabled=armed && device!=null && fileWriteUri!=null,onClick={fileWriteConfirm=true}){Text("Confirm file replacement")}
 if(fileWriteConfirm) AlertDialog(onDismissRequest={fileWriteConfirm=false},title={Text("Replace document contents?")},text={Text("Armed USB: "+device?.let{WriteGate.identity(it)}+"\nDestination: "+fileWriteUri+"\nExisting content will be replaced. Provider destination is independently selected.")},dismissButton={TextButton(onClick={fileWriteConfirm=false}){Text("Cancel")}},confirmButton={Button(onClick={fileWriteConfirm=false;val d=device;val uri=fileWriteUri;val bytes=fileWriteText.toByteArray();task{check(d!=null && uri!=null);val writer=DocumentWriter(context);val token=Confirmation.issue(WriteGate.identity(d),writer.action(uri,bytes));writer.replace(d,uri,bytes,token);setStatus("Document written")}}){Text("Replace")}})
 ; Button(onClick={fileTree.launch(null)}){Text("Choose accessible document folder")}; Text(fileLocation); fileEntries.forEach{entry->Text(entry)}}
  "Export" -> { SessionHistoryWorkspace(coordinator) }
  "Reports" -> {
    StudioBoxProfessionalTheme {
      Column(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(professionalReportMessage)
        if(professionalReports==null && !professionalReportBusy)
          TextButton(onClick={professionalReportReload++}){Text("Reload report history")}
        ProfessionalReports(
          reports=professionalReports?.map(::professionalReportEntry),
          onGenerate=if(!professionalReportBusy && professionalReports!=null) ({generateProfessionalReport()}) else null,
          onView={id->inspectedReport=professionalReports?.firstOrNull{it.reportId==id}},
          onExport=if(!professionalExportBusy) ({id->
            professionalReports?.firstOrNull{it.reportId==id}?.let{report->
              professionalExportBusy=true
              pendingReportExport=report
              try {professionalReportDestination.launch(report.reportId+".json")}
              catch(_:Exception){pendingReportExport=null;professionalExportBusy=false;professionalReportMessage="Report destination picker unavailable"}
            }
          }) else null,
          modifier=Modifier.weight(1f).fillMaxWidth())
        TextButton(onClick={navigate("Session History")}){Text("Open existing device session history")}
      }
    }
  }
  "Health Center" -> {
    StudioBoxProfessionalTheme {
      Column(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        val foregroundEvidence by ForegroundMonitor.evidence.collectAsState()
        Text(foregroundEvidence?.message ?: "Checking the previous foreground session…",
          style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={auditOpen=true}){Text("Feature audit")}
        if(auditOpen){
          val auditOwner by coordinator.transportObservation.collectAsState()
          val archiveCheck by produceState<OfflineArchiveCheck?>(null,intelligenceCoordinator){
            value=withContext(Dispatchers.IO){intelligenceCoordinator.inspectOfflineArchive()}
          }
          var auditTime by remember { mutableStateOf(System.currentTimeMillis()) }
          LaunchedEffect(Unit){while(true){kotlinx.coroutines.delay(5000);auditTime=System.currentTimeMillis()}}
          ProfessionalAuditDialog(ProfessionalAuditInputs(
            visited=auditVisits.keys.toSet(),
            toolsBound=ProfessionalToolRoute.values().all{professionalBindings.has(it)},
            healthInitialized=professionalHealthReady,
            freshComponents=if(professionalHealthReady) professionalHealthCoverage(professionalHealth,auditTime).observed else 0,
            reportsLoaded=professionalReports!=null && !professionalReportBusy,
            reportGenerated=auditReportSaved,
            sessionObserved=centralSnapshot.ownerBindingId!=null && centralSnapshot.ownerBindingId==auditOwner.bindingId,
            serialConnected=matchingSerialOwner(centralSnapshot,auditOwner),
            serialVisited=auditSerialOpened,
            writePending=centralSnapshot.isOperationInFlight || auditOwner.activeWriteId!=null,
            deliveryUncertain=centralSnapshot.uncertainInFlightOperationId!=null || auditOwner.uncertainWriteId!=null,
            learningCount=learningEvidence?.let{currentLearningCount(it.first,it.second,it.third,centralSnapshot,auditOwner)},
            offlineCheck=archiveCheck,
            registeredEngines=professionalHealthController.registeredEngineCount,
            workspaceReads=workspaceReads.keys.toSet(),support=supportEvidence,
            guidanceSnapshotVerified=verifiedGuidance!=null,
            rxSample=currentRx?.takeIf{it.current(centralSnapshot,auditOwner)},
            inventory=lastInventory?.takeIf{it.current(centralSnapshot,auditOwner)},
            foreground=foregroundEvidence,
            usbHintStatus=usbHintStatus,
            lastRecheck=recoveryInfo.attempts.lastOrNull()
          )){auditOpen=false}
        }
        Text("Refresh checks available service adapters only; physical diagnostics require their existing workspaces.")
        Text("Resource samples are collected while Health Center is visible; gaps do not indicate zero use.")
        ProfessionalHealthCenter(
          health=professionalHealth.takeIf{professionalHealthReady},
          incidents=professionalIncidents.takeIf{professionalHealthReady},
          snapshot=centralSnapshot,
          devices=professionalRows,metrics=latestResourceMetrics,samples=professionalResourceSamples,
          onRefresh=if(!professionalHealthBusy && !busy && !professionalGateArmed && !centralSnapshot.isOperationInFlight &&
            centralSnapshot.uncertainInFlightOperationId==null) ({refreshProfessionalHealth()}) else null,
          onIncidentDetails={detailIncidentId=it},
          modifier=Modifier.weight(1f).fillMaxWidth())
      }
    }
  }
  "Intelligence" -> IntelligenceWorkspaceScreen(intelligenceCoordinator,coordinator,hw,device,refreshKey=revision+refresh,bleAddress=bleTarget,
    controlSummary={live,record,ids->
      val state=centralSnapshot
      val observed=rxOwner
      var inventory by remember(live,record,ids,state,observed){mutableStateOf<ControlInventory?>(null)}
      LaunchedEffect(live,record,ids,state,observed){
        lastInventory=null
        if(live!=null && record!=null && coordinator.currentBinding(live)){
          try {
            val result=withContext(Dispatchers.Default){
              ControlInventory.inspect(live.generation.toString(),live.scope.sessionId.toString(),
                state,observed,record,ids)
            }
            if(result!=null && coordinator.currentBinding(live) &&
                result.current(sessionController.state.value,coordinator.transportObservation.value)){
              inventory=result
              lastInventory=result
            }
          } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(_:Exception){inventory=null}
        }
      }
      inventory?.let{report->
        Text(report.summary,style=MaterialTheme.typography.bodySmall)
        if(report.verifiedHere<report.total)
          Text("Some saved commands still need a verified response from this connection.")
        else if(report.listed<report.total)
          Text("Some verified commands lack current access. Check connection and authorization.")
      }
    },
    onLearningEvidence={bindingId,sessionId,count->learningEvidence=Triple(bindingId,sessionId,count)})
  "Discovery" -> { LiveSerialWorkspace("Discovery",serial,hw,device,serialTarget,bleTarget,armed,bleArmed,liveState,coordinator); CommandDiscoveryWorkspace(hw,device,revision,log,coordinator,shared) }
  "Command Center" -> { LiveSerialWorkspace("Command Center",serial,hw,device,serialTarget,bleTarget,armed,bleArmed,liveState,coordinator); UniversalCommandCenterWorkspace(hw,device,revision,armed,coordinator,shared) }
  "W960T" -> { LiveSerialWorkspace("W960T",serial,hw,device,serialTarget,bleTarget,armed,bleArmed,liveState,coordinator); W960ControlCenterWorkspace(hw,device,revision,armed,coordinator,shared) }
  "Memory Explorer" -> { key(cleanupEpoch){FlashMemoryExplorerWorkspace(hw,device,revision,coordinator,::recordWorkspaceRead)} }
  "Session History" -> { SessionHistoryWorkspace(coordinator) }
  "Workspace" -> {
    Text("Private app storage • document pickers for imports and exports · "+context.filesDir.usableSpace+" bytes available")
    Text(projectMessage)
    if(projectArchive?.projects?.size==ProfessionalProjectStore.MAX_PROJECTS)Text("Local project capacity reached")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
      if(projectArchive==null && !projectBusy)TextButton(onClick={projectReload++}){Text("Reload projects")}
      if(projectArchive?.activeProject!=null){
        TextButton(enabled=!projectBusy,onClick={
          projectArchive?.activeProject?.let{project->
            projectName=project.name;projectObjective=project.objective.orEmpty()
            editProjectTarget=project
          }
        }){Text("Edit project")}
        TextButton(enabled=!projectBusy,onClick={changeLocalProject{projectStore.closeProject()}}){Text("Close project")}
      }
    }
    ProfessionalWorkspace(centralSnapshot,professionalBindings,project=projectArchive?.activeProject?.context(),
      onNewProject=if(!projectBusy && projectArchive?.projects?.size?.let{it<ProfessionalProjectStore.MAX_PROJECTS}==true)
        ({projectName="";projectObjective="";editProjectTarget=null;createProjectDialog=true})else null,
      onOpenProject=if(!projectBusy && projectArchive!=null)({openProjectDialog=true})else null,
      onViewHistory={navigate("Session History")},modifier=Modifier.weight(1f).fillMaxWidth())
  }
  "Settings" -> {
     StudioBoxProfessionalTheme {
       ProfessionalSettings(
         ProfessionalSettingsState(professionalBuildLabel,professionalProfileLabel,professionalGateArmed,
           shared?.let{true},guidedMode,reportLoggingHealthy),
         onGuidedMode=if(!guidanceSaving && guidedMode!=null) ({enabled->changeGuidance(enabled)}) else null,
         onDisarm=::disarmDashboard,onOpenDiagnostics={navigate("Health Center")},
         modifier=Modifier.weight(1f).fillMaxWidth(),
         onOpenProfiles={navigate("Session History")},onOpenIntelligence={navigate("Intelligence")})
     }
     Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
       TextButton(onClick={navigate("USB Control")}){Text("Open guarded USB control")}
       TextButton(enabled=guidanceHost!=null && guidedMode!=null && !guidanceSaving,
         onClick={showCheckpoint=true}){Text("Guidance snapshot")}
     }
   }
   "USB Control" -> {Text("Guarded USB control");Text(if(armed) "USB writes armed" else "Physical writes locked")
 OutlinedTextField(controlSpec,{controlSpec=it},label={Text("USB control: type request value index (hex)")})
 OutlinedTextField(controlData,{controlData=it},label={Text("Outbound payload (hex bytes)")})
 Button(enabled=armed && device!=null,onClick={controlConfirm=true}){Text("Confirm USB control transfer")};Text("StudioBox 3.0 — Professional Edition")}
  "USB" -> { Button(onClick={refresh++}){Text("Refresh USB")}; devices.forEach { d -> OutlinedButton(onClick={selected=d.deviceName}){Text(deviceKind(d)+" • "+"%04X:%04X".format(d.vendorId,d.productId))} }; device?.let { d -> Text(deviceKind(d), color=MaterialTheme.colorScheme.primary); var expanded by remember(d.deviceName){mutableStateOf(false)}; Text("VID %04X  PID %04X".format(d.vendorId,d.productId)); Text(listOfNotNull(d.manufacturerName,d.productName).joinToString(" ")); if(d.vendorId==0x10c4 && d.productId==0xea60){Text("Silicon Labs CP210x USB-to-UART bridge");Text("Downstream target: unknown until independently identified")}; Button(onClick={navigate("Intelligence")}){Text("Identify hardware / Learn commands")}; TextButton(onClick={expanded=!expanded}){Text(if(expanded) "Hide USB details" else "Show USB details")}; if(expanded) { var details by remember(d.deviceName){mutableStateOf(hw.inspect(d))}; LaunchedEffect(d.deviceName,revision){val observed=withContext(Dispatchers.IO){var count=-1;val description=hw.inspectWithStatus(d){count=it};description to count};details=observed.first;if(usbStatusObserved(observed.second))recordWorkspaceRead(WorkspaceReadEvidence.USB_STATUS)};Text(details) }; Button(onClick={hw.request(d)}){Text("Grant USB access")}; if(hw.supportsSerial(d)){ val portCount=remember(d.deviceName,d.deviceId,revision,refresh){hw.serialPortCount(d)}; var selectedPort by remember(d.deviceName,d.deviceId,portCount,revision){mutableStateOf<Int?>(null)}; if(portCount>1){Text("Select USB serial port"); (0 until portCount).forEach{index->OutlinedButton(onClick={selectedPort=index}){Text(if(selectedPort==index) "Port ${index+1} (selected)" else "Port ${index+1}")}}}; OutlinedTextField(baud,{baud=it},label={Text("Baud rate")}); Row { TextButton(onClick={bits=if(bits==8)7 else 8}){Text("Data: "+bits)}; TextButton(onClick={parity=SerialBleConnectionEngine.Parity.values()[(parity.ordinal+1)%3]}){Text("Parity: "+parity.name)}; TextButton(onClick={stops=if(stops==1)2 else 1}){Text("Stop: "+stops)} }; Button(enabled=(portCount==1 || selectedPort!=null) && canStartTransportConnection(connectingTransport,liveState),onClick={val requestedPort=selectedPort;val framing=runCatching{SerialBleConnectionEngine.Framing(baud.toInt(),bits,parity,stops).validate()}.getOrElse{setStatus("Unsupported serial framing");null};if(framing!=null && canStartTransportConnection(connectingTransport,liveState)){connectingTransport=true;bleTarget=null;bleArmed=false;serialTarget=null;scope.launch{try{withContext(Dispatchers.IO){serial.close();attachWithSample{receive->coordinator.attachUsbSerial(d,hw.identify(d),hw,framing,requestedPort,receive,setStatus)}};shared=coordinator.state().scope;active=coordinator.activeBinding();serialTarget=WriteGate.identity(d)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){setStatus(e.message ?: "Serial connection failed")}finally{connectingTransport=false}}}}){Text("Connect serial")} } else { Text("Serial not supported by this device. Use its compatible protocol.") } ; BulkHexPanel(d,armed,busy,setStatus,hw,coordinator,active) } }; "BLE" -> { Row { Button(enabled=!scanning,onClick={requestBle("scan")}){Text("Start BLE scan")}; OutlinedButton(enabled=scanning,onClick={stopScan()}){Text("Stop scan")} }; Text(if(scanning)"Scanning advertisements…" else "Latest scan results")
 if(scanRows.isEmpty())Text("No scan results. Start a BLE scan to select a device.")
 scanRows.forEach{row->OutlinedButton(onClick={address=row.address;showManualBleAddress=false;stopScan()}){Column {
 val ad=advertisements[row.address.uppercase(java.util.Locale.ROOT)]
 Text((ad?.name ?: "Unknown BLE device")+if(row.address.equals(address,true))" · Selected" else "")
 Text(row.address)
 ProfessionalBleSignal(row.rssi)
 Text("Manufacturer: "+(ad?.companies?.takeIf{it.isNotEmpty()}?.joinToString { id -> when(id){76->"Apple (0x004C)";6->"Microsoft (0x0006)";117->"Samsung (0x0075)";224->"Google (0x00E0)";else->"Company ID %04X".format(id)} } ?: "Not advertised"))
 ad?.services.orEmpty().forEach{Text("Advertised service: "+it)}
 }}}
 val chosen=professionalBleConnectAddress(address,scanRows.map{it.address},showManualBleAddress)
 val observation=scanRows.firstOrNull{it.address.equals(chosen,true)}
 Text("Selected device: "+(observation?.let{advertisements[it.address.uppercase(java.util.Locale.ROOT)]?.name?.takeIf{n->n.isNotBlank()} ?: it.address}
   ?: chosen ?: "Choose a scan result"))
 TextButton(onClick={showManualBleAddress=!showManualBleAddress}){Text(if(showManualBleAddress)"Hide manual address" else "Manual address (optional)")}
 if(showManualBleAddress)OutlinedTextField(address,{address=it.take(17)},label={Text("BLE MAC address")},singleLine=true)
 Button(enabled=chosen!=null && permissionAction.isEmpty() && canStartTransportConnection(connectingTransport,liveState),onClick={
   val current=professionalBleConnectAddress(address,scanRows.map{it.address},showManualBleAddress)
   if(current!=null && android.bluetooth.BluetoothAdapter.checkBluetoothAddress(current))requestBle("connect:"+current)
   else setStatus("Select a current scan result or enter a valid manual address")
 }){Text("Connect Nordic UART")}
 Text("Scan RSSI is not a live connection measurement.")
 Text("Connected target: "+(bleTarget ?: "None")); Button(onClick={navigate("Intelligence")}){Text("Device intelligence / Learn commands")};Text("Transport: "+liveState.name);Text("Nordic UART requires compatible GATT characteristics and notifications."); Button(enabled=bleTarget!=null && !bleArmed,onClick={bleArmDialog=true}){Text("Authorize BLE writes")}; OutlinedButton(enabled=bleTarget!=null,onClick={coordinator.reset();shared=null;active=null;bleTarget=null;bleArmed=false}){Text("Disarm / disconnect BLE")} }; "Root" -> {
 Text("Privileged diagnostics (read only)")
 Row { Switch(checked=rootEnabled,onCheckedChange={rootEnabled=it;if(!it) streaming=false},enabled=rooted==true); Text("Enable root diagnostics") }
 Text("Root diagnostics require actual root access. USB serial uses Android USB Host; root does not establish downstream flash access.")
 RootHardwareManager.Diagnostic.values().forEach { diagnostic ->
 Button(enabled=rootEnabled && !streaming,onClick={scope.launch { rootOutput=withContext(Dispatchers.IO){runCatching{rootManager.inspect(diagnostic)}.getOrElse{it.message ?: "Diagnostic failed"}} }}){Text(diagnostic.name)}
 }
 Button(enabled=rootEnabled,onClick={streaming=!streaming}){Text(if(streaming) "Stop kernel updates" else "Live USB kernel log")}
 Text(rootOutput,fontFamily=FontFamily.Monospace)
 }; "Tools" -> { Text("Native tools"); Text("ADB and Fastboot require their respective USB interfaces; serial bridges do not provide either."); Text("USB writes require armed target and confirmation", color=MaterialTheme.colorScheme.tertiary); listOf("adb","fastboot").forEach { tool -> Text("$tool: ${if(runner.available(tool)) "Installed" else "Not bundled"}"); Button(enabled=runner.available(tool) && device?.let{if(tool=="adb")hw.supportsAdb(it) else hw.supportsFastboot(it)}==true,onClick={task{runner.runVersion(tool){line->android.os.Handler(android.os.Looper.getMainLooper()).post{setStatus(line);appendToolOutput(tool,line)}}}}){Text("Version")} }; devices.forEach { d -> OutlinedButton(onClick={selected=d.deviceName}){Text(deviceKind(d)+" • "+"%04X:%04X".format(d.vendorId,d.productId))} }; device?.let { d -> Button(onClick={hw.request(d)}){Text("Grant USB access")}; listOf("adb","fastboot").forEach { tool -> Button(enabled=!busy && (if(tool=="adb") hw.supportsAdb(d) else hw.supportsFastboot(d)),onClick={task{check(if(tool=="adb") hw.supportsAdb(d) else hw.supportsFastboot(d));runner.diagnostic(hw,d,tool,if(tool=="adb") "getprop" else "product",rootEnabled && rooted==true){line->android.os.Handler(android.os.Looper.getMainLooper()).post{rootOutput=(rootOutput+line+"\n").takeLast(50000);appendToolOutput(tool,line)}}}}){Text(if(tool=="adb") "ADB properties" else "Fastboot product")} } }; device?.takeIf{hw.supportsAdb(it)}?.let{d->ActiveAdbPanel(d,armed,busy,setStatus){line->appendToolOutput("adb",line)}}; ToolOutputConsole(toolOutput); Text(rootOutput,fontFamily=FontFamily.Monospace); OutlinedTextField(partition,{partition=it},label={Text("Fastboot partition")},enabled=!busy && device?.let{hw.supportsFastboot(it)}==true)
 Button(enabled=!busy && device?.let{hw.supportsFastboot(it)}==true,onClick={picker.launch(arrayOf("*/*"))}){Text("Select .img file")}
 Text(imageUri?.lastPathSegment ?: "No image selected")
 listOf("flash","erase","reboot","boot","oem unlock","flashing unlock","flashing lock").forEach{action->Button(enabled=armed && !busy && device?.let{hw.supportsFastboot(it)}==true && (action !in listOf("flash","erase") || partition.isNotBlank()) && (action !in listOf("flash","boot") || imageUri!=null),onClick={device?.let{pending=Pending(action,it,partition,imageUri,false)}}){Text(action.replaceFirstChar{it.uppercase()})}}
 if(busy) Text("Fastboot operation running") } } }
 if(page=="BLE" || (page=="USB" && device!=null && hw.supportsSerial(device))) Column(Modifier.weight(2f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(8.dp)) { SideEffect { auditSerialOpened=true }; currentRx?.takeIf{it.transport==(if(page=="BLE")"BLE" else "USB_SERIAL")}?.let{sample->Text(sample.transport+" · "+sample.label)}; Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(8.dp)){ Column(Modifier.weight(1f).fillMaxHeight().border(1.dp,MaterialTheme.colorScheme.outline).padding(12.dp)){Text("ASCII / UTF-8"); Text(ownedLog,Modifier.weight(1f).verticalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace) }; Column(Modifier.weight(1f).fillMaxHeight().border(1.dp,MaterialTheme.colorScheme.outline).padding(12.dp)){Text("HEX"); Text(ownedHex,Modifier.weight(1f).verticalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace) } }; Row { Checkbox(raw,{raw=it}); Text("Hex input") }; OutlinedTextField(input,{input=it},Modifier.fillMaxWidth(),label={Text("Transmit")}); Button(enabled=(page=="BLE" && bleArmed && bleTarget!=null) || (page=="USB" && armed && serialTarget!=null && serialTarget==device?.let{WriteGate.identity(it)}),onClick={confirmedBle=page=="BLE";confirmedTarget=if(confirmedBle)bleTarget else serialTarget;confirmedInput=input;confirmedRaw=raw;serialConfirm=true}){Text("Confirm serial TX")}; if(serialConfirm) AlertDialog(onDismissRequest={serialConfirm=false},title={Text("Confirm serial transmission")},text={Text("Target: "+confirmedTarget+"\n"+confirmedInput)},dismissButton={TextButton(onClick={serialConfirm=false}){Text("Cancel")}},confirmButton={Button(onClick={serialConfirm=false;val target=confirmedTarget;val value=confirmedInput; val isRaw=confirmedRaw;val isBle=confirmedBle; task { val bytes=if(isRaw) value.trim().split(Regex("\\s+")).filter{it.isNotEmpty()}.map{require(it.length==2);it.toInt(16).toByte()}.toByteArray() else value.toByteArray(); check(target!=null);val identity=if(isBle){check(bleTarget==target && active?.let{coordinator.serialManager(it).bluetoothArmed(target)}==true);BluetoothAuthorization.identity(target)}else{check(serialTarget==target && device?.let{WriteGate.identity(it)}==target);target};val token=Confirmation.issue(identity,PayloadAction.serial(bytes));coordinator.sendSerial(checkNotNull(shared),bytes,token) }}){Text("Send bytes")}}) }
 }
}

}
}

private fun deviceKind(d:android.hardware.usb.UsbDevice):String {
  val interfaces=(0 until d.interfaceCount).map{d.getInterface(it)}
  return when {
    d.vendorId==0x05ac -> "Apple USB device"
    interfaces.any{it.interfaceClass==255 && it.interfaceSubclass==66 && it.interfaceProtocol==1} -> "Android ADB"
    interfaces.any{it.interfaceClass==255 && it.interfaceSubclass==66 && it.interfaceProtocol==3} -> "Fastboot"
    interfaces.any{it.interfaceClass==8} -> "USB storage"
    com.hoho.android.usbserial.driver.UsbSerialProber.getDefaultProber().probeDevice(d)!=null -> "USB serial"
    interfaces.any{it.interfaceClass==6} -> "PTP/MTP device"
    else -> "Generic USB device"
  }
}

class PersistentToolOutput(context:android.content.Context) {
 private val prefs=context.applicationContext.getSharedPreferences("studio_tool_output",android.content.Context.MODE_PRIVATE)
 fun read():String=synchronized(lock){prefs.getString("output","") ?: ""}
 fun append(tool:String,line:String):String=synchronized(lock){
  val next=(read()+"["+tool+"] "+line+"\n").takeLast(50000)
  check(prefs.edit().putString("output",next).commit()){"Cannot persist tool output"}
  next
 }
 companion object {private val lock=Any()}
}
@Composable private fun ToolOutputConsole(output:String){
 OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
  Text("Persistent ADB / Fastboot output")
  Text(output.ifEmpty{"No output yet"},Modifier.fillMaxWidth().heightIn(min=100.dp,max=240.dp).verticalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace)
 }}
}
@Composable private fun BulkHexPanel(d:android.hardware.usb.UsbDevice,armed:Boolean,busy:Boolean,status:(String)->Unit,hw:UsbHardwareManager,coordinator:StudioBox25Coordinator,binding:StudioBox25Coordinator.LiveBinding?){
 val context=LocalContext.current
 val scope=rememberCoroutineScope()
 var index by remember(d.deviceName){mutableIntStateOf(0)}
 var endpoint by remember(d.deviceName){mutableIntStateOf(-1)}
 var count by remember(d.deviceName){mutableStateOf("1")}
 var hex by remember(d.deviceName){mutableStateOf("")}
 var running by remember{mutableStateOf(false)}
 var confirm by remember(d.deviceName){mutableStateOf(false)}
 var result by remember(d.deviceName,binding){mutableStateOf("")}
 val ready=binding!=null && binding.transport==StudioBox25Coordinator.Transport.USB && coordinator.currentBinding(binding) && hw.usb.hasPermission(d)
 LaunchedEffect(binding,ready){if(!ready){confirm=false;result=""}}
 val endpoints=if(index in 0 until d.interfaceCount) d.getInterface(index).let{f->(0 until f.endpointCount).map{f.getEndpoint(it)}.filter{it.type==android.hardware.usb.UsbConstants.USB_ENDPOINT_XFER_BULK}} else emptyList()
 val ep=endpoints.firstOrNull{it.address==endpoint}
 val inbound=ep?.direction==android.hardware.usb.UsbConstants.USB_DIR_IN
 val n=count.toIntOrNull()
 val clean=hex.filterNot{it.isWhitespace()}
 val valid=n!=null && n in 1..16384 && ep!=null && (if(inbound) clean.isEmpty() else clean.length==n*2 && clean.all{it in "0123456789abcdefABCDEF"})
 OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
  Text("USB Bulk IN / OUT (Hex)")
  if(!ready) Text("Requires current USB attachment, permission and armed write gate. Disconnect serial/native session before raw bulk.")
  for(i in 0 until d.interfaceCount){OutlinedButton(enabled=!running,onClick={index=i;endpoint=-1}){Text((if(index==i) "Selected: " else "")+"Interface "+i)}}
  endpoints.forEach{e->OutlinedButton(enabled=!running,onClick={endpoint=e.address;hex=""}){Text((if(endpoint==e.address) "Selected: " else "")+"0x%02X".format(e.address)+if(e.direction==128) " IN" else " OUT")}}
  OutlinedTextField(count,{count=it.take(5)},label={Text("Bytes (1–16384)")},enabled=!running)
  if(!inbound) OutlinedTextField(hex,{hex=it.take(65536)},label={Text("Outbound HEX")},enabled=!running)
  Button(enabled=ready && armed && !busy && !running && valid,onClick={confirm=true}){Text("Confirm bulk transfer")}
  if(running) LinearProgressIndicator(Modifier.fillMaxWidth())
  Text(result,fontFamily=FontFamily.Monospace)
 }}
 if(confirm && ready && valid && n!=null) AlertDialog(onDismissRequest={confirm=false},title={Text("Confirm USB bulk transfer")},text={Text("Target: "+WriteGate.identity(d)+"\nInterface: "+index+" Endpoint: "+endpoint+"\nBytes: "+n+" "+if(inbound) "IN" else "OUT\n"+clean)},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}},confirmButton={Button(onClick={
  confirm=false;running=true;result=""
  val i=index;val e=endpoint;val h=clean;val size=n;val read=inbound
  val expected=binding
  scope.launch{try{
   val measured=withContext(Dispatchers.IO){
    val b=requireNotNull(expected)
    check(coordinator.currentBinding(b) && b.transport==StudioBox25Coordinator.Transport.USB)
    val payload=if(read) byteArrayOf() else ByteArray(size){h.substring(it*2,it*2+2).toInt(16).toByte()}
    WriteGate.checkDevice(context,d)
    val token=Confirmation.issue(WriteGate.identity(d),PayloadAction.bulk(i,e,read,size,payload))
    UsbBulkTransport.performMeasuredBulkTransfer(context,d,i,e,read,size,h,token,coordinator,b,hw)
   }
   val snapshot=measured.snapshot
   val counts=if(snapshot==null) "TX unavailable / RX unavailable" else
    "TX "+snapshot.transmittedByteCount+" / RX "+snapshot.receivedByteCount+" bytes"
   val summary=if(measured.failure!=null || snapshot?.completed!=true) "Transfer incomplete: "+(measured.failure ?: "Unknown completion") else "Transfer completed"
   if(expected!=null && coordinator.currentBinding(expected)) {
    result=summary+"\n"+counts
    if(snapshot!=null) {
     if(snapshot.authenticationBytesExcluded) result+="\nRaw ADB payload suppressed; A_AUTH credentials excluded from capture. Wire counts include transferred bytes."
     else if(read) {
      val bytes=snapshot.response
      result+="\nASCII: "+bytes.joinToString(""){val v=it.toInt() and 255;if(v in 32..126) v.toChar().toString() else "."}+
       "\nHEX: "+bytes.joinToString(" "){"%02X".format(it.toInt() and 255)}
      if(snapshot.responseTruncated) result+="\nResponse capture truncated."
     } else result+="\nOutbound transfer; no response read."
    }
   }
   status(summary+": "+counts)
  }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){result="Transfer failed; exact counts unavailable";status("Bulk transfer failed: "+e.javaClass.simpleName)}finally{running=false}}

 }){Text("Transfer")}})
}
@Composable private fun ActiveAdbPanel(d:android.hardware.usb.UsbDevice,armed:Boolean,busy:Boolean,status:(String)->Unit,log:(String)->Unit){
 val context=LocalContext.current;val scope=rememberCoroutineScope()
 var command by remember(d.deviceName){mutableStateOf("getprop")}
 var running by remember{mutableStateOf(false)}
 var confirm by remember(d.deviceName){mutableStateOf(false)}
 val supported=(0 until d.interfaceCount).any{d.getInterface(it).let{f->f.interfaceClass==255 && f.interfaceSubclass==66 && f.interfaceProtocol==1}}
 val active=!SecurityPolicy.adbAllowed(command)
 fun execute(cmd:String){running=true;scope.launch{try{val measured=withContext(Dispatchers.IO){
  val token=if(!SecurityPolicy.adbAllowed(cmd)){WriteGate.checkDevice(context,d);Confirmation.issue(WriteGate.identity(d),"adb:shell:"+cmd)}else null
  val usb=context.getSystemService(android.hardware.usb.UsbManager::class.java)
  val connection=usb.openDevice(d) ?: error("Cannot open ADB device")
  try{UsbBulkTransport(context,connection,d,1).use{it.adbShell(cmd,token,log);it.transferSnapshot()}}finally{connection.close()}
 };status("ADB shell completed: TX "+measured.transmittedByteCount+" / RX "+measured.receivedByteCount+" bytes")}catch(e:Exception){status(e.message ?: "ADB shell failed")}finally{running=false}}}
 OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
  Text("Active ADB Shell")
  OutlinedTextField(command,{command=it.take(1024)},label={Text("ADB shell command")},enabled=!running)
  Button(enabled=supported && !busy && !running && (!active || armed) && command.matches(Regex("[A-Za-z0-9_./: =,-]+")),onClick={if(active) confirm=true else execute(command)}){Text(if(active) "Confirm shell command" else "Run shell")}
 }}
 if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Confirm ADB shell")},text={Text(WriteGate.identity(d)+"\n"+command)},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}},confirmButton={Button(onClick={confirm=false;execute(command)}){Text("Execute")}})
}


/** Offline catalog and passive parsing only. Existing transport controls retain their guards. */
@Composable
private fun CommandDiscoveryWorkspace(hw:UsbHardwareManager,device:android.hardware.usb.UsbDevice?,revision:Int,serialLog:String,coordinator:StudioBox25Coordinator,shared:StudioBox25Coordinator.Scope?) {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val engine=coordinator.commandDiscovery
    val target= device?.let { WriteGate.identity(it) }
    var packs by remember { mutableStateOf<List<CommandDiscoveryEngine.Pack>>(emptyList()) }
    var selectedPack by remember(target) { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    var detected by remember(target,revision) { mutableStateOf<List<DiscoveredCommand>>(emptyList()) }
    var session by remember(target,revision,shared) { mutableStateOf(shared?.sessionId ?: java.util.UUID.randomUUID()) }
    var started by remember(target,revision) { mutableStateOf(java.time.Instant.now()) }
    var status by remember(target,revision) { mutableStateOf("Offline catalog; no automatic hardware commands.") }
    var job by remember(target,revision) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var busy by remember(target,revision) { mutableStateOf(false) }
    DisposableEffect(target,revision) {
        onDispose { job?.cancel() }
    }
    LaunchedEffect(engine) {
        try { packs=withContext(Dispatchers.IO) { engine.load(context) } }
        catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(e:Exception) { status="Catalog unavailable: "+e.javaClass.simpleName }
    }
    Text("Universal Command Discovery",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
    Text("Offline command packs and passive serial usage parsing. No command is transmitted from this workspace.")
    Text("Target: "+(device?.let { "%04X:%04X".format(it.vendorId,it.productId) } ?: "None"))
    Text(status)
    packs.forEach { pack ->
        OutlinedButton(enabled=!busy,onClick={selectedPack=pack.id}) {
            Text((if(selectedPack==pack.id) "Selected: " else "")+pack.id+" ("+pack.commands.size+")")
        }
    }
    OutlinedTextField(value=filter,onValueChange={filter=it.take(128)},label={Text("Search commands")},modifier=Modifier.fillMaxWidth())
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button(enabled=!busy && device!=null && serialLog.isNotBlank(),onClick={
            val snapshot=serialLog.takeLast(16000)
            val currentSession=java.util.UUID.randomUUID()
            session=currentSession; started=java.time.Instant.now(); busy=true
            job=scope.launch {
                try {
                    // The existing console buffer is not target-bound. Do not claim detected
                    // evidence or persist it under the selected device until transport integration.
                    val parsed=withContext(Dispatchers.Default) {
                        engine.parseUsage(snapshot,currentSession,DiscoveryTransport.USB_SERIAL)
                    }
                    detected=parsed.map { it.copy(evidence=emptyList()) }
                    status="Parsed "+detected.size+" unbound console candidates; not verified for this target."
                } catch(e:kotlinx.coroutines.CancellationException) { throw e }
                catch(e:Exception) { status="Parsing failed: "+e.javaClass.simpleName }
                finally { busy=false }
            }
        }) { Text("Inspect console usage") }
        OutlinedButton(enabled=busy,onClick={job?.cancel();status="Discovery cancelled"}) { Text("Cancel Discovery") }
    }
    val catalog=packs.firstOrNull { it.id==selectedPack }?.commands.orEmpty()
    val visible=(catalog+detected).filter { it.syntax.contains(filter,true) || it.easyEnglish.contains(filter,true) }
    visible.groupBy { it.groupPath.joinToString(" / ").ifBlank { "General" } }.forEach { (group,commands) ->
        Text(group,style=MaterialTheme.typography.titleMedium)
        commands.forEach { command ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(command.syntax,fontFamily=FontFamily.Monospace)
                    Text(engine.explain(command))
                    Text("Effect: "+command.effect.name)
                    Text("Evidence: "+command.evidence.joinToString { it.tier.name }.ifBlank { "Unbound candidate" },
                        color=MaterialTheme.colorScheme.primary)
                    command.parameters.forEach { p ->
                        Text(p.name+" : "+p.type.name+" "+p.originalSignature)
                        Text(p.easyEnglish)
                    }
                    if(command.effect!=CommandEffect.READ) Text("Execution unavailable here. Existing programming controls require authorization.")
                }
            }
        }
    }
    Button(enabled=!busy && device!=null && catalog.isNotEmpty(),onClick={
        val d=device ?: return@Button
        val pack=selectedPack
        val entries=catalog.toList()
        busy=true
        job=scope.launch {
            try {
                val file=withContext(Dispatchers.IO) {
                    check(hw.devices().any { WriteGate.identity(it)==WriteGate.identity(d) })
                    val binding=shared ?: error("No shared attachment")
                    check(coordinator.current(binding))
                    val identity=binding.identity
                    val profile=DiscoveredCommandProfile(identity.folderName,binding.sessionId,DiscoveryTransport.OFFLINE,started,
                        ungroupedCommands=entries.map { it.copy(groupPath=emptyList()) },protocolPackIds=listOf(pack))
                    engine.save(context.noBackupFilesDir,identity,profile)
                }
                status="Offline catalog saved: "+file.name
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { status="Save failed: "+e.javaClass.simpleName }
            finally { busy=false }
        }
    }) { Text("Save offline catalog for target") }
    Text("Use the live discovery panel above for explicitly confirmed serial queries.")
}


@Composable
private fun UniversalCommandCenterWorkspace(hw:UsbHardwareManager,device:android.hardware.usb.UsbDevice?,revision:Int,armed:Boolean,coordinator:StudioBox25Coordinator,shared:StudioBox25Coordinator.Scope?) {
    val context=LocalContext.current.applicationContext
    val engine=coordinator.commandCenter
    val discovery=coordinator.commandDiscovery
    val target=device?.let { WriteGate.identity(it) }
    var packs by remember { mutableStateOf<List<CommandDiscoveryEngine.Pack>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var packId by remember { mutableStateOf("") }
    var selected by remember(target,revision) { mutableStateOf<DiscoveredCommand?>(null) }
    var values by remember(selected,target,revision) { mutableStateOf<List<String>>(selected?.parameters?.map { "" }.orEmpty()) }
    var ending by remember(selected) { mutableStateOf(CommandLineEnding.NONE) }
    var response by remember(target,revision) { mutableStateOf<CommandCenterEngine.NativeCommandResult?>(null) }
    var status by remember(target,revision) { mutableStateOf("No device response received") }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    val cancellation=remember(target,revision) { java.util.concurrent.atomic.AtomicBoolean(false) }
    val session=remember(target,revision,shared) { shared?.sessionId ?: java.util.UUID.randomUUID() }
    val currentSession=remember { java.util.concurrent.atomic.AtomicReference(session) }
    SideEffect { currentSession.set(session) }
    DisposableEffect(target,revision) { onDispose { cancellation.set(true) } }
    LaunchedEffect(Unit) {
        try { packs=withContext(Dispatchers.IO) { discovery.load(context) } }
        catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(e:Exception) { status="Catalog unavailable: "+e.javaClass.simpleName }
    }
    Text("Universal Command Center",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
    Text("Target: "+(device?.let { "%04X:%04X".format(it.vendorId,it.productId) } ?: "None"))
    Text(if(armed) "Existing write gate: ARMED" else "Existing write gate: LOCKED")
    Text("This catalog panel executes policy-approved ADB/Fastboot diagnostics. Use the live serial panel above for USB/BLE.")
    OutlinedTextField(query,{query=it.take(256)},label={Text("Search commands")},modifier=Modifier.fillMaxWidth())
    packs.forEach { p -> OutlinedButton(enabled=!busy,onClick={packId=p.id;selected=null}) { Text(p.id) } }
    val catalog=packs.filter { packId.isEmpty() || it.id==packId }.flatMap { it.commands }
    engine.groups(engine.search(catalog,CommandCatalogFilter(query))).forEach { (group,commands) ->
        Text(group.joinToString(" / ").ifBlank { "General" },style=MaterialTheme.typography.titleMedium)
        commands.forEach { command ->
            OutlinedButton(enabled=!busy,onClick={selected=command;response=null}) { Text(command.syntax) }
        }
    }
    selected?.let { command ->
        Text(command.syntax,style=MaterialTheme.typography.titleMedium)
        Text(discovery.explain(command))
        Text("Evidence: "+command.evidence.joinToString { it.tier.name })
        val inputs=command.parameters.mapIndexed { i,p -> engine.validate(p,values.getOrElse(i){""}) }
        inputs.forEachIndexed { i,input ->
            OutlinedTextField(input.value,{v->values=command.parameters.indices.map { j -> if(j==i) v.take(4096) else values.getOrElse(j){""} }},
                label={Text(input.spec.name+" ("+input.spec.type.name+")")},enabled=!busy,
                isError=input.state==CommandInputState.INVALID,modifier=Modifier.fillMaxWidth())
            Text(input.message)
            Text(input.spec.easyEnglish)
            Text("Type limits are not verified safe device operating ranges.")
        }
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            CommandLineEnding.values().forEach { e -> OutlinedButton(enabled=!busy,onClick={ending=e}) { Text(if(ending==e) "["+e.name+"]" else e.name) } }
        }
        val preview=runCatching { engine.preview(CommandCenterSelection(command,inputs,lineEnding=ending)) }.getOrNull()
        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text("ASCII preview");Text(preview?.ascii ?: "Awaiting valid parameters",fontFamily=FontFamily.Monospace)
        } }
        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text("HEX preview");Text(preview?.hex ?: "Awaiting valid parameters",fontFamily=FontFamily.Monospace)
        } }
        val protocol=when(command.transport) { DiscoveryTransport.ADB -> 1; DiscoveryTransport.FASTBOOT -> 3; else -> -1 }
        val permitted=command.effect==CommandEffect.READ && command.parameters.isEmpty() && ending==CommandLineEnding.NONE &&
            when(protocol) { 1 -> SecurityPolicy.adbAllowed(command.syntax); 3 -> SecurityPolicy.fastbootAllowed(if(command.syntax=="getvar product") "getvar:product" else command.syntax); else -> false }
        val supported=device!=null && protocol>0 && (0 until device.interfaceCount).any { i -> device.getInterface(i).let { it.interfaceClass==255 && it.interfaceSubclass==66 && it.interfaceProtocol==protocol } }
        val ready=permitted && supported && device!=null && hw.usb.hasPermission(device) && preview!=null && shared!=null
        Text(if(ready) "Read-only diagnostic available" else "Transmission unavailable: policy, transport, permission or input restriction")
        Button(enabled=!busy && ready,onClick={
            val d=device ?: return@Button
            val payload=preview ?: return@Button
            cancellation.set(false);busy=true;response=null;status="Executing diagnostic"
            scope.launch {
                try {
                    val result=withContext(Dispatchers.IO) {
                        val transport=if(protocol==1) StudioBox25Coordinator.Transport.ADB else StudioBox25Coordinator.Transport.FASTBOOT
                        val attached=coordinator.activeBinding()?.takeIf{it.transport==transport && coordinator.currentBinding(it)} ?: coordinator.attachNative(d,hw.identify(d),hw,transport)
                        val binding=CommandTargetBinding(attached.scope.identity.folderName,WriteGate.identity(d),attached.scope.sessionId,command.transport)
                        engine.executeActiveNative(coordinator,attached,context,hw,d,CommandExecutionRequest(binding,command,payload),cancelled={cancellation.get()})
                    }
                    if(!cancellation.get() && coordinator.activeBinding()?.scope?.sessionId==result.response.target.connectionSession) { response=result;status=result.response.sanitizedSummary }
                } catch(e:kotlinx.coroutines.CancellationException) { cancellation.set(true);throw e }
                catch(e:Exception) { status="Execution failed: "+e.javaClass.simpleName }
                finally { busy=false }
            }
        }) { Text("Run read-only diagnostic") }
        OutlinedButton(enabled=busy,onClick={cancellation.set(true);status="Cancellation requested; waiting for transport"}) { Text("Cancel") }
    }
    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
        Text("Device Response",style=MaterialTheme.typography.titleMedium)
        Text(status)
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        response?.takeIf { coordinator.activeBinding()?.scope?.sessionId==it.response.target.connectionSession }?.let { measured ->
            val result=measured.response
            Text("Transport result: "+result.state.name)
            Text("Started: "+result.startedAtUtc)
            Text("Ended: "+result.endedAtUtc)
            Text("Wire TX: "+(measured.exactTransmittedByteCount?.let{"$it bytes"} ?: "Unavailable"))
            Text("Wire RX: "+(measured.exactReceivedByteCount?.let{"$it bytes"} ?: "Unavailable"))
            if(measured.ascii!=null || measured.hex!=null) Text("Captured response: "+result.receivedByteCount+" bytes"+(if(measured.responseTruncated) " (truncated)" else ""))
            if(measured.authenticationBytesExcluded) Text("ADB A_AUTH authentication payloads excluded from response capture; wire counts include transferred authentication bytes.")
            Text("Response ASCII")
            Text(measured.ascii ?: "Unavailable",fontFamily=FontFamily.Monospace)
            Text("Response HEX")
            Text(measured.hex ?: "Unavailable",fontFamily=FontFamily.Monospace)
        }
    } }
}


@Composable
private fun W960ControlCenterWorkspace(hw:UsbHardwareManager,device:android.hardware.usb.UsbDevice?,revision:Int,armed:Boolean,coordinator:StudioBox25Coordinator,shared:StudioBox25Coordinator.Scope?) {
    val context=LocalContext.current.applicationContext
    val engine=coordinator.thermostat
    val key=device?.let { WriteGate.identity(it) }
    var target by remember(key,revision) { mutableStateOf(W960Target()) }
    var tools by remember { mutableStateOf<List<W960Tool>>(emptyList()) }
    var catalogStatus by remember { mutableStateOf("Loading bundled catalog") }
    var group by remember { mutableStateOf(W960ToolGroup.DEVICE_INFO) }
    var selected by remember(key,revision) { mutableStateOf<W960Tool?>(null) }
    var heating by remember(key,revision) { mutableStateOf("") }
    var cooling by remember(key,revision) { mutableStateOf("") }
    var unit by remember(key,revision) { mutableStateOf(W960Unit.CELSIUS) }
    var validation by remember(key,revision) { mutableStateOf("Verified operating bounds unavailable") }
    LaunchedEffect(Unit) {
        try {
            tools=withContext(Dispatchers.IO) { engine.catalog(context) }
            catalogStatus="Bundled catalog loaded; EC Tool definitions not independently verified"
        } catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(e:Exception) { catalogStatus="Catalog unavailable: "+e.javaClass.simpleName }
    }
    LaunchedEffect(key,revision,shared) {
        val d=device ?: return@LaunchedEffect
        val attached=shared ?: return@LaunchedEffect
        val session=attached.sessionId
        while(true) {
            val snapshot=withContext(Dispatchers.IO) {
                if(!hw.devices().any { WriteGate.identity(it)==key } || !hw.usb.hasPermission(d)) W960Target()
                else if(d.vendorId!=0x10C4 || d.productId!=0xEA60) W960Target()
                else coordinator.activeBinding()?.let{engine.activeTarget(coordinator,it,WriteGate.identity(d))} ?: W960Target()
            }
            target=snapshot
            kotlinx.coroutines.delay(500)
        }
    }
    Text("W960T Control Center",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text("Device profile",style=MaterialTheme.typography.titleMedium)
        Text(if(target.isCp210xBridge) "CP210x USB bridge · 10C4:EA60" else "No authorized CP210x bridge detected")
        Text(if(target.state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE) "Downstream thermostat: observed W960T MG12 Zigbee" else "Downstream thermostat: unconfirmed")
        Text("USB presence does not establish an open serial port or W960T identity.")
        Text("Existing write gate: "+if(armed) "ARMED" else "LOCKED")
        Text("Live version diagnostic is available in the panel above when serial is connected and armed.")
    } }
    val telemetry=W960Telemetry(target)
    val kinds=W960TelemetryKind.values().toList()
    kinds.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            pair.forEach { kind ->
                OutlinedCard(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) {
                    Text(when(kind) {
                        W960TelemetryKind.TEMPERATURE -> "Temperature"
                        W960TelemetryKind.HUMIDITY -> "Humidity"
                        W960TelemetryKind.HEATING_SETPOINT -> "Heating setpoint"
                        W960TelemetryKind.COOLING_SETPOINT -> "Cooling setpoint"
                    })
                    val reading=telemetry.reading(kind)
                    Text(reading?.let { it.value.toString()+" "+it.unit.name } ?: "—",style=MaterialTheme.typography.headlineSmall)
                    Text("Awaiting verified serial data")
                } }
            }
        }
    }
    Text("Thermostat tools",style=MaterialTheme.typography.titleMedium)
    W960ToolGroup.values().forEach { g ->
        FilledTonalButton(onClick={group=g;selected=null},modifier=Modifier.fillMaxWidth()) {
            Text(if(group==g) "[ "+g.title+" ]" else g.title)
        }
    }
    Text(catalogStatus)
    val visible=if(group==W960ToolGroup.COMMAND_LIBRARY) tools else tools.filter { it.group==group }
    if(visible.isEmpty()) Text("No verified commands available in this category.")
    visible.forEach { tool ->
        OutlinedButton(onClick={selected=tool},modifier=Modifier.fillMaxWidth()) { Text(tool.command.syntax) }
    }
    selected?.let { tool ->
        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text(tool.command.syntax,fontFamily=FontFamily.Monospace)
            Text(tool.command.easyEnglish)
            Text("Evidence: "+tool.evidence.tier.name)
            Text(tool.evidence.source)
            Text("Reference catalog; use the live diagnostic panel above.")
        } }
    }
    if(group==W960ToolGroup.SETPOINT_CONFIG) {
        OutlinedTextField(heating,{heating=it.take(16);validation="Not validated"},label={Text("Proposed heating setpoint")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(cooling,{cooling=it.take(16);validation="Not validated"},label={Text("Proposed cooling setpoint")},modifier=Modifier.fillMaxWidth())
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(W960Unit.CELSIUS,W960Unit.FAHRENHEIT).forEach { u ->
                OutlinedButton(onClick={unit=u;validation="Not validated"}) { Text(if(unit==u) "["+u.name+"]" else u.name) }
            }
        }
        Button(onClick={
            val h=heating.toDoubleOrNull();val c=cooling.toDoubleOrNull()
            validation=if(h==null || c==null || !h.isFinite() || !c.isFinite()) "Invalid numeric input"
            else if(engine.setpointDecision(target,W960SetpointProposal(h,c,unit),null)==W960ConfigDecision.BLOCKED)
                "Blocked: confirmed thermostat, verified firmware-specific bounds and deadband required"
            else "Validation only; transmission unavailable"
        }) { Text("Validate proposal") }
        Text(validation,color=MaterialTheme.colorScheme.error)
        Text("Compressor protection configuration is not writable.")
        Text("No setpoint or compressor configuration is sent from this workspace.")
    }
    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
        Text("Device Response",style=MaterialTheme.typography.titleMedium)
        Text("See live diagnostic response above; this reference panel does not capture RX.")
        Text("Existing console output is not attributed to this device without serial session binding.")
    } }
}


@Composable
private fun FlashMemoryExplorerWorkspace(hw:UsbHardwareManager,device:android.hardware.usb.UsbDevice?,revision:Int,coordinator:StudioBox25Coordinator,onRead:(WorkspaceReadEvidence)->Unit) {
    val activity=LocalContext.current as? MainActivity
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val root=context.noBackupFilesDir
    val engine=remember(root) { MemoryExplorerEngine(DumpStorageManager(root)) }
    val session=remember { java.util.UUID.randomUUID() }
    val identity=remember(session) { DeviceIdentity.usb(0,0,"Imported image",null,false,session) }
    var file by remember { mutableStateOf<java.io.File?>(null) }
    var analysis by remember { mutableStateOf<MemoryExplorerEngine.Analysis?>(null) }
    var slice by remember { mutableStateOf<HexViewerSlice?>(null) }
    var offset by remember { mutableStateOf("0") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Select a local firmware image") }
    var dumps by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
    var dumpStatus by remember { mutableStateOf("") }
    var capability by remember(device,revision) { mutableStateOf(MemoryAccessState.NO_TARGET) }
    val active=remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) { active.set(true);onDispose { active.set(false);file?.delete() } }
    LaunchedEffect(device,revision) {
        while(true) {
            capability=withContext(Dispatchers.IO) {
                val d=device
                when {
                    d==null -> MemoryAccessState.NO_TARGET
                    !hw.devices().any { WriteGate.identity(it)==WriteGate.identity(d) } -> MemoryAccessState.DISCONNECTED
                    !hw.usb.hasPermission(d) -> MemoryAccessState.PERMISSION_REQUIRED
                    else -> MemoryAccessState.UNSUPPORTED
                }
            }
            kotlinx.coroutines.delay(500)
        }
    }
    fun refreshDumps():List<java.io.File> {
        val base=java.io.File(root,"hardware-logs").canonicalFile
        return base.walkTopDown().maxDepth(6).onEnter { it.canonicalFile==it.absoluteFile && it.canonicalFile.toPath().startsWith(base.toPath()) }
            .filter { it.isFile && it.canonicalFile==it.absoluteFile && it.name.endsWith("_metadata.json") &&
                it.parentFile?.name in listOf("Firmware_Dumps","Memory_Dumps") }.take(500).toList()
    }
    fun work(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { block() }
            catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { status="Operation failed: "+e.javaClass.simpleName }
            finally { busy=false }
        }
    }
    var liveText by remember(device,revision) { mutableStateOf("") }
    var inventoryResult by remember(device,revision) { mutableStateOf<MemoryExplorerEngine.HostInventoryResult?>(null) }
    var liveRunning by remember { mutableStateOf(false) }
    var hostReport by remember { mutableStateOf(MemoryExplorerEngine.CapabilityReport(MemoryExplorerEngine.LiveCapability.NO_TARGET)) }
    var usbReport by remember(device,revision) { mutableStateOf(MemoryExplorerEngine.CapabilityReport(MemoryExplorerEngine.LiveCapability.NO_TARGET)) }
    var liveBinding by remember(device,revision) { mutableStateOf<StudioBox25Coordinator.LiveBinding?>(null) }
    var rootReady by remember { mutableStateOf(false) }
    var fastbootReady by remember(device,revision) { mutableStateOf(false) }
    val liveCancel=remember(device,revision) { java.util.concurrent.atomic.AtomicBoolean(false) }
    DisposableEffect(device,revision) { onDispose { liveCancel.set(true) } }
    LaunchedEffect(device,revision) {
        while(true) {
            val readiness=withContext(Dispatchers.IO) {
                val d=device
                val rootOk=runCatching { com.topjohnwu.superuser.Shell.getShell().isRoot }.getOrDefault(false)
                val fastbootOk=d!=null && !(d.vendorId==0x10c4 && d.productId==0xea60) &&
                    hw.devices().any { WriteGate.identity(it)==WriteGate.identity(d) } &&
                    hw.usb.hasPermission(d) && hw.supportsFastboot(d)
                rootOk to fastbootOk
            }
            rootReady=readiness.first;fastbootReady=readiness.second
            val b=coordinator.activeBinding()
            val current=b!=null && coordinator.currentBinding(b)
            hostReport=engine.liveCapability(StudioBox25Coordinator.Transport.ROOT,true,rootReady,
                current && b?.transport==StudioBox25Coordinator.Transport.ROOT)
            val d=device
            val bridge=d!=null && (d.vendorId==0x10c4 && d.productId==0xea60 || hw.supportsSerial(d))
            usbReport=engine.liveCapability(if(d==null) null else StudioBox25Coordinator.Transport.FASTBOOT,
                capability!=MemoryAccessState.DISCONNECTED,d!=null && hw.usb.hasPermission(d),
                current && b?.transport==StudioBox25Coordinator.Transport.FASTBOOT,fastbootReady,bridge)
            liveBinding?.let { b ->
                if(!coordinator.currentBinding(b) ||
                    (b.transport==StudioBox25Coordinator.Transport.ROOT && !rootReady) ||
                    (b.transport==StudioBox25Coordinator.Transport.FASTBOOT && !fastbootReady)) {
                    liveText="";inventoryResult=null;liveBinding=null
                }
            }
            kotlinx.coroutines.delay(500)
        }
    }
    fun inspectHost(inventory:MemoryExplorerEngine.HostInventory) {
        work {
            liveCancel.set(false);liveText="";inventoryResult=null;liveBinding=null
            liveRunning=true
            try {
            status="Reading host kernel metadata"
            val (binding,result)=withContext(Dispatchers.IO) {
                val available={com.topjohnwu.superuser.Shell.getShell().isRoot}
                check(available()) { "Root permission unavailable" }
                val b=coordinator.attachRoot(DeviceIdentity.usb(0,0,"Tablet_Host_Root",null,false,java.util.UUID.randomUUID()),available)
                b to engine.inspectHostInventory(coordinator,b,inventory,cancelled={liveCancel.get() || !active.get()})
            }
            if(active.get() && !liveCancel.get() && coordinator.currentBinding(binding)) {
                liveBinding=binding;inventoryResult=result
                if(result.lines.any { it.isNotBlank() })onRead(WorkspaceReadEvidence.ROOT_INVENTORY)
                status="Host "+inventory.name+" metadata received (not a flash dump)"
            } else status="Inspection cancelled or session changed"
            } catch(e:java.util.concurrent.CancellationException) { if(!active.get()) throw e;status="Inspection cancelled" }
            finally { liveRunning=false }
        }
    }
    fun inspectProduct() {
        val d=device ?: return
        work {
            liveCancel.set(false);liveText="";inventoryResult=null;liveBinding=null
            liveRunning=true
            try {
            status="Querying Fastboot product"
            val (binding,result)=withContext(Dispatchers.IO) {
                check(!(d.vendorId==0x10c4 && d.productId==0xea60) && hw.usb.hasPermission(d) && hw.supportsFastboot(d))
                val command=coordinator.commandDiscovery.load(context).flatMap { it.commands }.firstOrNull {
                    it.transport==DiscoveryTransport.FASTBOOT && it.effect==CommandEffect.READ &&
                    it.parameters.isEmpty() && it.syntax in setOf("getvar product","getvar:product")
                } ?: error("Approved product command unavailable")
                val payload=coordinator.commandCenter.preview(CommandCenterSelection(command,emptyList(),lineEnding=CommandLineEnding.NONE))
                val b=coordinator.attachNative(d,hw.identify(d),hw,StudioBox25Coordinator.Transport.FASTBOOT)
                val target=CommandTargetBinding(b.scope.identity.folderName,WriteGate.identity(d),b.scope.sessionId,command.transport)
                b to engine.inspectFastbootMetadata(coordinator,b,context,hw,d,CommandExecutionRequest(target,command,payload),cancelled={liveCancel.get() || !active.get()})
            }
            if(active.get() && !liveCancel.get() && coordinator.currentBinding(binding)) {
                liveBinding=binding;liveText=result.ascii ?: "No response payload available"
                if(fastbootReadObserved(result.response.state==CommandResponseState.COMPLETED,result.ascii))
                    onRead(WorkspaceReadEvidence.FASTBOOT)
                status="Fastboot product identification: "+result.response.sanitizedSummary
            } else status="Inspection cancelled or session changed"
            } catch(e:java.util.concurrent.CancellationException) { if(!active.get()) throw e;status="Inspection cancelled" }
            finally { liveRunning=false }
        }
    }
    var importId by remember { mutableStateOf<String?>(null) }
    var importName by remember { mutableStateOf("") }
    var progressText by remember { mutableStateOf("") }
    val importCancel=remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id=importId
        importId=null
        if(id==null) { status="Select firmware again"; return@rememberLauncherForActivityResult }
        if(activity?.acceptSafResult(id,uri,false)!=true || uri==null) { status="Import cancelled or document access unavailable"; return@rememberLauncherForActivityResult }
        if(!busy) work {
            importCancel.set(false)
            val pendingFile=java.util.concurrent.atomic.AtomicReference<java.io.File?>(null)
            try {
                val imported=withContext(Dispatchers.IO) {
                    engine.importFromSaf(context,uri,cancelled={ !active.get() || importCancel.get() },
                        progress={ count,total -> android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if(active.get()) progressText="$count / "+(total?.toString() ?: "unknown")+" bytes"
                        } }).also { pendingFile.set(it.file) }
                }
                file?.delete();file=imported.file;pendingFile.set(null)
                importName=imported.metadata.displayName;analysis=null;slice=null;offset="0"
                status="Imported "+imported.actualSize+" bytes"
                activity?.finishSafOperation(id,true)
            } catch(e:MemoryExplorerEngine.ImportAccessException) {
                activity.finishSafOperation(id,false,true);status="Document access revoked; select again"
            } catch(e:java.util.concurrent.CancellationException) {
                activity.finishSafOperation(id,false);status="Import cancelled"
                if(!active.get()) throw e
            } catch(e:Exception) {
                activity.finishSafOperation(id,false);status="Firmware import failed"
            } finally { pendingFile.getAndSet(null)?.delete();progressText="" }
        }
    }
    LaunchedEffect(Unit) { dumps=withContext(Dispatchers.IO) { refreshDumps() } }
    Text("Flash Memory & Firmware Explorer",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
        Text("READ-ONLY MODE",color=MaterialTheme.colorScheme.primary)
        Text("Selected USB target: "+(device?.let { "%04X:%04X".format(it.vendorId,it.productId) } ?: "None"))
        Text("Raw flash access: "+capability.name)
        Text("Host metadata capability: "+hostReport.capability.name)
        Text("USB metadata capability: "+usbReport.capability.name)
        Text("Live flash reads unavailable. A serial bridge does not establish memory access.")
        Text("Host metadata requires root. Starting an inspection switches the active session.")
        Text(if(rootReady) "Root available" else "Root unavailable")
        OutlinedButton(enabled=!busy && rootReady,onClick={inspectHost(MemoryExplorerEngine.HostInventory.BLOCK)}) { Text("Inspect /proc/partitions") }
        OutlinedButton(enabled=!busy && rootReady,onClick={inspectHost(MemoryExplorerEngine.HostInventory.MTD)}) { Text("Inspect /proc/mtd") }
        Text("Fastboot product identification only — not partition enumeration or flash dumping.")
        OutlinedButton(enabled=!busy && fastbootReady,onClick={inspectProduct()}) { Text("Fastboot getvar product") }
        if(device?.vendorId==0x10c4 && device.productId==0xea60) Text("CP210x serial bridge: flash access blocked.")
        if(liveRunning) { LinearProgressIndicator(Modifier.fillMaxWidth());OutlinedButton(onClick={liveCancel.set(true);status="Cancellation requested; waiting for transport"}) { Text("Cancel live inspection") } }
        inventoryResult?.let { inventory ->
            Text("Host "+inventory.inventory.name+" inventory: "+inventory.entries.size+" entries (metadata only)")
            inventory.entries.take(100).forEach { entry ->
                Text(entry.name+" · "+entry.sizeBytes+" bytes"+(entry.major?.let { " · "+it+":"+entry.minor } ?: "")+(entry.mtdIndex?.let { " · mtd"+it+" · erase "+entry.eraseSizeBytes+" bytes" } ?: ""),fontFamily=FontFamily.Monospace)
            }
            if(inventory.entries.size>100) Text("Showing first 100 entries")
        }
        if(liveText.isNotEmpty()) Text(liveText,fontFamily=FontFamily.Monospace)

    } }
    Button(enabled=!busy && importId==null,onClick={
        try { importId=activity?.beginSafOperation("firmware-import") ?: error("Activity unavailable");picker.launch(arrayOf("*/*")) }
        catch(e:Exception) { importId?.let { activity?.finishSafOperation(it,false) };importId=null;status="Document picker unavailable" }
    }) { Text("Import firmware image") }
    if(progressText.isNotEmpty()) { Text(progressText);OutlinedButton(onClick={importCancel.set(true)}) { Text("Cancel import") } }
    if(busy && !liveRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(status)
    val f=file
    if(f!=null) {
        Text("Local image: "+importName+" · "+f.length()+" bytes")
        Button(enabled=!busy,onClick={work {
            val inspected=withContext(Dispatchers.IO) { engine.inspect(f) }
            analysis=inspected
            if(active.get())localImageEvidence(inspected.checksum.byteCount.toLong(),inspected.checksum.digest,
                inspected.partitionError==null && inspected.partitions?.structureValidated==true,
                inspected.partitions?.entries?.size ?: 0).forEach(onRead)
            status="Offline analysis completed"
        }}) { Text("Analyze firmware") }
        Button(enabled=!busy && f.length()>0,onClick={work {
            val result=withContext(Dispatchers.IO) {
                engine.captureImported(f,identity,session,DumpKind.FIRMWARE,
                    MemoryRegionDescriptor("Imported image",0,f.length(),MemorySource.IMPORTED_IMAGE),cancelled={!active.get()})
            }
            status="Saved dump: "+result.record.verification.name
            dumps=withContext(Dispatchers.IO) { refreshDumps() }
        }}) { Text("Save verified local firmware copy") }
    }
    Text("Firmware analysis summary",style=MaterialTheme.typography.titleMedium)
    analysis?.let { a ->
        Text("SHA-256: "+a.checksum.digest,fontFamily=FontFamily.Monospace)
        Text("Bytes: "+a.checksum.byteCount)
        a.signatures.take(100).forEach { Text(it.format.name+" @ "+it.offset+" · "+it.confidence.name) }
        if(a.signatures.size>100) Text("Showing first 100 signature candidates")
        a.partitionError?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    } ?: Text("No analysis loaded")
    Text("Partition browser",style=MaterialTheme.typography.titleMedium)
    analysis?.partitions?.let { table ->
        Text(table.scheme.name+" · "+table.entries.size+" entries · full structure validated: "+table.structureValidated)
        table.entries.take(100).forEach { p ->
            Text("#"+p.index+" "+p.name+" · LBA "+p.firstLba+"–"+p.lastLba+" · "+p.byteLength+" bytes")
        }
        if(table.entries.size>100) Text("Showing first 100 entries")
    } ?: Text("No partition table available")
    Text("Saved dump manager",style=MaterialTheme.typography.titleMedium)
    OutlinedButton(enabled=!busy,onClick={work { dumps=withContext(Dispatchers.IO) { refreshDumps() } }}) { Text("Refresh saved dumps") }
    if(dumps.isEmpty()) Text("No saved dump manifests")
    dumps.take(100).forEach { manifest ->
        Text(manifest.name,fontFamily=FontFamily.Monospace)
        OutlinedButton(enabled=!busy,onClick={work {
            dumpStatus=withContext(Dispatchers.IO) {
                require(manifest.length()<=65536)
                val m=org.json.JSONObject(manifest.readText())
                val name=m.getString("binary")
                require(name.matches(Regex("[0-9a-fA-F-]{36}\\.bin")))
                if(m.optString("status")!="COMPLETE" || m.optString("verification")!="VERIFIED") "NOT_VERIFIED"
                else {
                    val binary=java.io.File(manifest.parentFile!!,name)
                    require(binary.canonicalFile==binary.absoluteFile && binary.isFile)
                    val checksum=m.getJSONObject("captureChecksum")
                    val expected=Sha256ChecksumRecord(checksum.getString("sha256"),checksum.getLong("byteCount"),
                        java.time.Instant.parse(checksum.getString("calculatedAtUtc")))
                    require(expected.byteCount==m.getLong("requestedBytes") && expected.byteCount==m.getLong("actualBytes"))
                    engine.verify(binary,expected).name
                }
            }
            dumpStatus=manifest.name+": "+dumpStatus
        }}) { Text("Recheck SHA-256") }
    }
    Text(dumpStatus)
    Text("OFFSET / HEX / ASCII",style=MaterialTheme.typography.titleMedium)
    OutlinedTextField(offset,{offset=it.take(20)},label={Text("Decimal byte offset")},modifier=Modifier.fillMaxWidth())
    fun loadPage(at:Long) {
        val source=file ?: return
        work { slice=withContext(Dispatchers.IO) { engine.page(source,at,256,8) };offset=at.toString() }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled=!busy && f!=null,onClick={offset.toLongOrNull()?.let { loadPage(it) } ?: run { status="Invalid offset" }}) { Text("Load") }
        OutlinedButton(enabled=!busy && (slice?.offset ?: 0)>0,onClick={loadPage(((slice?.offset ?: 0)-256).coerceAtLeast(0))}) { Text("Previous") }
        OutlinedButton(enabled=!busy && slice?.nextOffset!=null,onClick={slice?.nextOffset?.let { loadPage(it) }}) { Text("Next") }
    }
    slice?.let { p ->
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Text("OFFSET            HEX                      ASCII",fontFamily=FontFamily.Monospace)
            p.rows().forEach { row ->
                Text("%016X  ".format(row.offset)+row.hex.padEnd(23)+"  "+row.ascii,fontFamily=FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun SessionHistoryWorkspace(coordinator:StudioBox25Coordinator) {
    val context=LocalContext.current
    val history=coordinator.history
    val exporter=coordinator.exports
    val activity=context as? MainActivity
    var exportId by remember { mutableStateOf<String?>(null) }
    var treeMode by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    var profiles by remember { mutableStateOf<List<HistoryDeviceProfile>>(emptyList()) }
    var sessions by remember { mutableStateOf<List<HistorySessionEntry>>(emptyList()) }
    var folder by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Set<HistorySessionRef>>(emptySet()) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<HistorySearchHit>>(emptyList()) }
    var dumps by remember { mutableStateOf<List<HistoryDumpSummary>>(emptyList()) }
    var format by remember { mutableStateOf(HistoryExportFormat.ZIP) }
    var kinds by remember { mutableStateOf(setOf(HistoryLogKind.COMPLETE_SESSION,HistoryLogKind.ERRORS)) }
    var preview by remember { mutableStateOf<SessionExportManager.Prepared?>(null) }
    var pendingSave by remember { mutableStateOf<SessionExportManager.Prepared?>(null) }
    var saved by remember { mutableStateOf<Pair<SessionExportManager.Prepared,android.net.Uri>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Read-only local history") }
    fun work(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { block() }
            catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { message="History operation failed: "+e.javaClass.simpleName }
            finally { busy=false }
        }
    }
    fun reload() {
        work {
            val snapshot=withContext(Dispatchers.IO) { history.profiles() to history.sessions() }
            profiles=snapshot.first; sessions=snapshot.second
            selected=selected.intersect(sessions.map { it.ref }.toSet())
            hits=emptyList(); dumps=emptyList(); preview=null
            message="History refreshed"
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val p=pendingSave
        pendingSave=null
        val uri=result.data?.data
        val id=exportId;exportId=null
        val tree=treeMode
        if(id!=null && activity?.acceptSafResult(id,if(result.resultCode==android.app.Activity.RESULT_OK) uri else null,true)==true && p!=null && uri!=null) {
            work {
                try {
                    val destination=withContext(Dispatchers.IO) { if(tree) exporter.saveToSafTree(context,p,p.preview.previewId,uri) else { exporter.saveToSaf(context,p,p.preview.previewId,uri);uri } }
                    saved=p to destination
                    activity?.finishSafOperation(id,true)
                    message="Approved sanitized snapshot saved and verified"
                } catch(e:Exception) { activity?.finishSafOperation(id,false);throw e }
            }
        } else message="Export cancelled"
    }
    LaunchedEffect(Unit) { reload() }
    Text("Session History, Profiles & Export",style=MaterialTheme.typography.headlineMedium)
    Text("Read-only history. Export never arms hardware or authorizes device writes.")
    Text(message)
    OutlinedButton(enabled=!busy && pendingSave==null,onClick={reload()}) { Text("Refresh history") }
    Text("Device profiles",style=MaterialTheme.typography.titleLarge)
    OutlinedButton(enabled=!busy,onClick={folder=null;hits=emptyList();dumps=emptyList()}) { Text("All devices") }
    profiles.forEach { p ->
        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text(p.deviceFolder+" · "+p.kind.name)
            Text("Model: "+(p.model ?: "Unknown")+" · Firmware: "+(p.firmwareVersion ?: "Unknown"))
            Text("VID/PID: "+(p.vendorId?.let { "%04X".format(it) } ?: "?")+":"+(p.productId?.let { "%04X".format(it) } ?: "?"))
            Text("First seen: "+(p.firstDetectedUtc?.toString() ?: "Unknown")+" · Last seen: "+(p.lastConnectedUtc?.toString() ?: "Unknown"))
            OutlinedButton(enabled=!busy,onClick={folder=p.deviceFolder;hits=emptyList();dumps=emptyList()}) { Text("Browse sessions") }
        } }
    }
    Text("Sessions — "+(folder ?: "All devices"),style=MaterialTheme.typography.titleLarge)
    val visible=sessions.filter { folder==null || it.ref.deviceFolder==folder }
    if(visible.isEmpty()) Text("No sessions found")
    visible.groupBy { it.startedUtc?.toString()?.take(10) ?: "Undated legacy sessions" }.forEach { (day,items) ->
        Text(day,style=MaterialTheme.typography.titleMedium)
        items.forEach { s ->
            OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Row {
                    Checkbox(checked=s.ref in selected,enabled=!busy && pendingSave==null,onCheckedChange={ checked ->
                        if(!checked) selected=selected-s.ref
                        else if(selected.size<100) selected=selected+s.ref
                        else message="Select at most 100 sessions"
                    })
                    Column { Text(s.ref.deviceFolder+" · "+s.ref.sessionId);Text(s.startedUtc?.toString() ?: "Unknown start") }
                }
                Text(s.layout.name+" · "+s.logs.joinToString { it.name }+" · Dumps: "+(s.dumpCount ?: 0))
                OutlinedButton(enabled=!busy,onClick={work {
                    dumps=withContext(Dispatchers.IO) { history.dumps(s.ref) }
                    message="Loaded "+dumps.size+" dump manifests for "+s.ref.sessionId
                }}) { Text("View dump manifests") }
            } }
        }
    }
    Text("Dump manifests",style=MaterialTheme.typography.titleLarge)
    if(dumps.isEmpty()) Text("No manifests loaded")
    dumps.forEach { d ->
        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text(d.dumpId.toString()+" · "+d.kind.name+" · "+d.source.name)
            Text(d.status.name+" · Recorded verification: "+d.recordedVerification.name)
            Text("Offset: "+d.offset+" · Bytes: "+d.actualBytes+"/"+d.requestedBytes)
            Text("Capture SHA-256: "+(d.captureSha256 ?: "Unavailable"),fontFamily=FontFamily.Monospace)
            Text("Readback SHA-256: "+(d.readbackSha256 ?: "Unavailable"),fontFamily=FontFamily.Monospace)
        } }
    }
    Text("Full-text log search",style=MaterialTheme.typography.titleLarge)
    OutlinedTextField(query,{query=it.filterNot { c->c.isISOControl() }.take(512)},label={Text("Search original local logs")},modifier=Modifier.fillMaxWidth(),singleLine=true)
    Button(enabled=!busy && query.isNotBlank(),onClick={val q=query;val f=folder;work {
        hits=withContext(Dispatchers.IO) { history.search(HistorySearchQuery(text=q,deviceFolder=f)) }
        message="Found "+hits.size+" matches (bounded search; snippets sanitized)"
    }}) { Text("Search logs") }
    hits.forEach { h ->
        Text(h.session.deviceFolder+" · "+h.session.sessionId+" · "+h.logKind.name+" #"+h.lineNumber)
        Text(h.sanitizedText,fontFamily=FontFamily.Monospace)
    }
    Text("Sanitized export",style=MaterialTheme.typography.titleLarge)
    Text("Selected sessions: "+selected.size+" (including other device filters)")
    OutlinedButton(enabled=!busy && pendingSave==null,onClick={selected=emptySet()}) { Text("Clear selection") }
    HistoryExportFormat.values().forEach { f ->
        Row { RadioButton(selected=format==f,enabled=!busy && pendingSave==null,onClick={format=f});Text(f.name) }
    }
    listOf(HistoryLogKind.COMPLETE_SESSION,HistoryLogKind.OPERATIONS,HistoryLogKind.ERRORS).forEach { k ->
        Row { Checkbox(checked=k in kinds,enabled=!busy && pendingSave==null,onCheckedChange={kinds=if(it) kinds+k else kinds-k});Text(k.name) }
    }
    Text("Includes sanitized profile/session summaries and dump manifests. Raw binaries and free-form payloads are excluded.")
    Button(enabled=!busy && pendingSave==null && selected.isNotEmpty(),onClick={
        val options=HistoryExportOptions(selected.toSet(),format,logKinds=kinds.toSet())
        work { preview=withContext(Dispatchers.IO) { exporter.prepare(options) } }
    }) { Text("Prepare export preview") }
    saved?.let { (p,uri) ->
        OutlinedButton(enabled=!busy && pendingSave==null,onClick={work {
            val intent=withContext(Dispatchers.IO) { exporter.shareSavedDocument(context,p,p.preview.previewId,uri) }
            context.startActivity(intent)
        }}) { Text("Share previously approved saved export") }
    }
    preview?.let { p ->
        AlertDialog(onDismissRequest={preview=null},title={Text("Review exact export snapshot")},text={
            Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
                Row { Checkbox(checked=treeMode,onCheckedChange={treeMode=it});Text("Choose destination folder instead of file") }
                Text(p.preview.state.name+" · "+p.preview.entries.size+" entries · "+p.preview.totalBytes+" staged bytes")
                p.preview.entries.forEach { e ->
                    Text(e.archiveName+" · "+e.byteCount+" bytes")
                    Text(e.sha256,fontFamily=FontFamily.Monospace)
                }
                p.preview.exclusions.forEach { Text("Excluded: "+it) }
                p.preview.warnings.forEach { Text("Warning: "+it) }
            }
        },dismissButton={TextButton(onClick={preview=null}) { Text("Cancel") }},
        confirmButton={Button(enabled=p.preview.state==HistoryPreviewState.READY && !busy && pendingSave==null,onClick={
            try {
                val intent=if(treeMode) exporter.openDocumentTreeIntent(p,p.preview.previewId) else exporter.createDocumentIntent(p,p.preview.previewId)
                exportId=activity?.beginSafOperation("diagnostic-export") ?: error("Activity unavailable")
                pendingSave=p;preview=null;saved=null
                picker.launch(intent)
            } catch(e:Exception) { exportId?.let { activity?.finishSafOperation(it,false) };exportId=null;pendingSave=null;message="Document picker unavailable" }
        }) { Text("Approve and choose destination") }})
    }
}

 
@Composable
private fun LiveSerialWorkspace(mode:String, serial:SerialConsoleManager, hw:UsbHardwareManager,
    device:android.hardware.usb.UsbDevice?, usbTarget:String?, bleTarget:String?, armed:Boolean,
    bleArmed:Boolean, state:SerialBleConnectionEngine.State, coordinator:StudioBox25Coordinator) {
    val scope=rememberCoroutineScope()
    val usbReady=usbTarget!=null && device!=null && WriteGate.identity(device)==usbTarget &&
        state==SerialBleConnectionEngine.State.TransportReady && armed && hw.usb.hasPermission(device)
    val bleReady=mode!="W960T" && bleTarget!=null && bleArmed && state==SerialBleConnectionEngine.State.UserAuthorized
    val identity=if(usbReady) usbTarget else if(bleReady) bleTarget?.let{BluetoothAuthorization.identity(it)} else null
    val active=coordinator.activeBinding()
    val binding=remember(identity,mode,active) {
        identity?.let { if(active==null) null else CommandTargetBinding(active.scope.identity.folderName,it,active.scope.sessionId,
            if(usbReady) DiscoveryTransport.USB_SERIAL else DiscoveryTransport.BLE_UART) }
    }
    val current=remember { java.util.concurrent.atomic.AtomicReference<CommandTargetBinding?>(null) }
    SideEffect { current.set(binding) }
    val cancel=remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    DisposableEffect(binding) { onDispose { current.set(null);cancel.set(true) } }
    var command by remember(mode,binding) { mutableStateOf(if(mode=="W960T") "custom CheckVersion" else "help") }
    var ending by remember(mode,binding) { mutableStateOf(CommandLineEnding.LF) }
    var pending by remember(binding) { mutableStateOf<CommandPayloadPreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(binding) { mutableStateOf("No live response") }
    var ascii by remember(binding) { mutableStateOf("") }
    var hex by remember(binding) { mutableStateOf("") }
    var counts by remember(binding) { mutableStateOf("") }
    var discovered by remember(binding) { mutableStateOf<List<DiscoveredCommand>>(emptyList()) }
    var telemetry by remember(binding) { mutableStateOf<W960Telemetry?>(null) }
    Text("Live "+mode,style=MaterialTheme.typography.titleLarge)
    Text("Active authorized target: "+(identity ?: "None — connect and arm in USB or BLE"))
    if(mode=="W960T") {
        val observed=if(active!=null && identity!=null) coordinator.thermostat.activeTarget(coordinator,active,identity) else W960Target()
        val confirmed=observed.state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE
        Text(if(confirmed) "Downstream W960T identity observed in this session" else "Downstream W960T identity unconfirmed. CP210x is a bridge, not thermostat identification.")
        Text("Version query available; other diagnostics and telemetry require verified downstream identity.")
        listOf("custom CheckVersion","custom usbConfigGet","custom readSN","custom CheckSHTC3").forEach { cmd ->
            OutlinedButton(enabled=!busy && (cmd=="custom CheckVersion" || confirmed),onClick={command=cmd}) { Text(cmd) }
        }
        W960TelemetryKind.values().forEach { kind ->
            OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(8.dp)) {
                Text(kind.name)
                Text(telemetry?.reading(kind)?.let{it.value.toString()+" "+it.unit.name} ?: "— Awaiting verified data")
            } }
        }
        Text("Setpoint/configuration writes remain blocked.")
    } else {
        if(mode=="Discovery") listOf("help","?","custom ?").forEach { cmd ->
            OutlinedButton(enabled=!busy,onClick={command=cmd}) { Text(cmd) }
        } else OutlinedTextField(command,{command=it.take(4096)},enabled=!busy,label={Text("Exact command")})
        Row { CommandLineEnding.values().forEach { e ->
            TextButton(enabled=!busy,onClick={ending=e}) { Text(if(e==ending) "["+e.name+"]" else e.name) }
        } }
    }
    val preview=runCatching { CommandPayloadPreview.fromAscii(command,if(mode=="W960T") CommandLineEnding.LF else ending) }.getOrNull()
    Text("TX HEX: "+(preview?.hex ?: "Invalid input"))
    Button(enabled=!busy && binding!=null && preview!=null,onClick={pending=preview}) { Text("Review and confirm live query") }
    pending?.let { payload ->
        AlertDialog(onDismissRequest={pending=null},title={Text("Confirm exact serial transmission")},
            text={Text("Target: "+identity+"\nASCII: "+payload.ascii+"\nHEX: "+payload.hex+"\nDevice effects may be unknown.")},
            dismissButton={TextButton(onClick={pending=null}){Text("Cancel")}},
            confirmButton={Button(onClick={
                pending=null
                val target=binding ?: return@Button
                val syntax=payload.ascii.removeSuffix(payload.lineEnding.ascii)
                val token=Confirmation.issue(target.authorizationIdentity,PayloadAction.serial(payload.bytes()))
                val d=device
                cancel.set(false);busy=true;ascii="";hex="";counts="";discovered=emptyList();telemetry=null
                scope.launch {
                    try {
                        val attached=checkNotNull(active)
                        val stop={cancel.get() || current.get()!=target || !coordinator.currentBinding(attached)}
                        val result=withContext(Dispatchers.IO) {
                            check(!stop())
                            val c=DiscoveredCommand(syntax,effect=if(mode=="Command Center") CommandEffect.UNKNOWN else CommandEffect.READ,transport=target.transport)
                            when(mode) {
                                "Discovery" -> {
                                    val result=coordinator.commandDiscovery.probeSerial(coordinator.serialManager(attached),target,{current.get()},
                                        listOf(CommandDiscoveryEngine.SerialProbe(c,token)),payload.lineEnding,cancelled=stop).singleOrNull()
                                    val e=result?.exchange ?: error("No eligible probe")
                                    val raw=e.rx
                                    val a=raw.toString(Charsets.US_ASCII)
                                    val h=coordinator.commandCenter.hex(raw)
                                    LivePanelResult(a,h,"TX "+e.txBytes+" / RX "+e.rxBytes+" bytes; TX success="+e.txSucceeded,e.end.name,result.commands,null)
                                }
                                "W960T" -> {
                                    val live=coordinator.thermostat.executeActiveDiagnostic(coordinator,attached,target.authorizationIdentity,syntax,token,cancelled=stop)
                                    val e=live.result
                                    LivePanelResult(e.ascii,e.hex,"TX "+e.transmittedByteCount+" / RX "+e.receivedByteCount+" bytes; TX success="+e.txSucceeded,e.response.state.name,emptyList(),live.telemetry)
                                }
                                else -> {
                                    val e=coordinator.commandCenter.executeActiveSerial(coordinator,attached,CommandExecutionRequest(target,c,payload),token,cancelled=stop)
                                    LivePanelResult(e.ascii,e.hex,"TX "+e.transmittedByteCount+" / RX "+e.receivedByteCount+" bytes; TX success="+e.txSucceeded,e.response.state.name,emptyList(),null)
                                }
                            }
                        }
                        if(current.get()==target) { ascii=result.ascii;hex=result.hex;counts=result.counts;message=result.status;discovered=result.commands;telemetry=result.telemetry }
                    } catch(e:kotlinx.coroutines.CancellationException) { cancel.set(true);throw e }
                    catch(e:Exception) { message="Live execution failed: "+e.javaClass.simpleName }
                    finally { busy=false }
                }
            }) { Text("Transmit confirmed bytes") }})
    }
    OutlinedButton(enabled=busy,onClick={cancel.set(true)}) { Text("Cancel live request") }
    Text(message);Text(counts)
    Text("ASCII RX");Text(ascii.ifEmpty{"No captured bytes"},fontFamily=FontFamily.Monospace)
    Text("HEX RX");Text(hex.ifEmpty{"No captured bytes"},fontFamily=FontFamily.Monospace)
    discovered.groupBy{it.groupPath.joinToString(" / ").ifBlank{"General"}}.forEach { (group,commands) ->
        Text(group,style=MaterialTheme.typography.titleMedium)
        commands.forEach { c -> Text(c.syntax+" — effect unknown");c.parameters.forEach{p->Text(p.name+" "+p.originalSignature)} }
    }
}
private data class LivePanelResult(val ascii:String,val hex:String,val counts:String,val status:String,
    val commands:List<DiscoveredCommand>,val telemetry:W960Telemetry?)
