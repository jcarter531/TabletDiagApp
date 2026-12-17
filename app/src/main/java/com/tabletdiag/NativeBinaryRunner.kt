package com.tabletdiag
import android.content.Context
import android.hardware.usb.UsbDevice
import java.io.File
class NativeBinaryRunner(private val context: Context, private val coordinator:StudioBox25Coordinator?=null) {
 fun available(tool:String):Boolean { require(tool in listOf("adb","fastboot")); return File(context.applicationInfo.nativeLibraryDir,"lib$tool.so").canExecute() }
 internal fun bundledFileIntegrity(tool:String):BundledToolIntegrity {
  require(tool in listOf("adb","fastboot"))
  val present=available(tool)
  val expected=runCatching { context.assets.open("bundled-tools.sha256").use(::parseBundledToolManifest) }.getOrNull()?.get(tool)
  return checkBundledToolIntegrity(present,expected) {
   File(context.applicationInfo.nativeLibraryDir,"lib$tool.so").inputStream()
  }
 }
 private fun quote(s:String)="'"+s.replace("'","'\\''")+"'"
 companion object {
  internal fun streamSensitivity(args:List<String>):PersistentLoggingEngine.Sensitivity =
   if(args==listOf("version")) PersistentLoggingEngine.Sensitivity.NORMAL else PersistentLoggingEngine.Sensitivity.SECRET
  internal fun capture(input:java.io.InputStream,journal:PersistentLoggingEngine,sensitivity:PersistentLoggingEngine.Sensitivity,output:(String)->Unit) {
   val tapped=object:java.io.FilterInputStream(input) {
    override fun read():Int {
     val n=super.read()
     if(n>=0) journal.transfer(PersistentLoggingEngine.Direction.RX,byteArrayOf(n.toByte()),1,sensitivity=sensitivity)
     return n
    }
    override fun read(b:ByteArray,off:Int,len:Int):Int {
     val n=input.read(b,off,len)
     if(n>0) journal.transfer(PersistentLoggingEngine.Direction.RX,b,n,off,sensitivity)
     return n
    }
   }
   tapped.bufferedReader().useLines { it.forEach(output) }
  }
  /** Bound both output capture and process exit. */
  internal fun awaitNativeProcess(process:Process, timeoutMillis:Long, readOutput:()->Unit):Int {
   require(timeoutMillis > 0)
   val task=java.util.concurrent.FutureTask<Int> { readOutput();process.waitFor() }
   val worker=Thread(task,"studiobox-native-output").apply { isDaemon=true }
   try {
    worker.start()
    return task.get(timeoutMillis,java.util.concurrent.TimeUnit.MILLISECONDS)
   } catch(e:java.util.concurrent.TimeoutException) {
    throw java.io.IOException("Native process timed out; operation not verified",e)
   } catch(e:java.util.concurrent.ExecutionException) {
    throw (e.cause ?: e)
   } catch(e:InterruptedException) {
    Thread.currentThread().interrupt()
    throw java.io.IOException("Native process interrupted",e)
   } finally {
    if(!task.isDone) task.cancel(true)
    if(process.isAlive) process.destroyForcibly()
   }
  }
  internal fun recordExit(journal:PersistentLoggingEngine,code:Int):Int {
   journal.operation("Native process exit=$code")
   if(code!=0) journal.error("Native process nonzero exit=$code")
   return code
  }
 }
 fun execute(tool:String,args:List<String>,root:Boolean,output:(String)->Unit):Int =
  executeLogged(tool,args,root,output,null)
 private fun executeLogged(tool:String,args:List<String>,root:Boolean,output:(String)->Unit,identity:String?):Int {
  // Native subprocesses run on the tablet, even when their diagnostic targets USB hardware.
  val journal=coordinator?.openNativeHostJournal { available(tool) }
   ?: PersistentLoggingEngine(context.noBackupFilesDir,"tablet-host-native")
  if(identity!=null) journal.operation("Native diagnostic has an explicitly selected USB target")
  val safeTool=if(tool in listOf("adb","fastboot")) tool else "unknown"
  journal.operation("Native command attempt tool=$safeTool root=$root kind="+if(args==listOf("version")) "version" else "targeted")
  try {
   require(SecurityPolicy.nativeAllowed(tool,args)){"Native command blocked by read-only policy"}; check(available(tool));val dir=context.applicationInfo.nativeLibraryDir;val tmp=context.cacheDir.absolutePath;val argv=listOf(File(dir,"lib$tool.so").absolutePath)+args
   val cmd=if(root){check(RootHardwareManager(context.applicationContext).detect());listOf("su","-c","export LD_LIBRARY_PATH=${quote(dir)} TMPDIR=${quote(tmp)}; exec "+argv.joinToString(" "){quote(it)})}else argv
   val builder=ProcessBuilder(cmd).redirectErrorStream(true);builder.environment()["LD_LIBRARY_PATH"]=dir;builder.environment()["TMPDIR"]=tmp
   val p=builder.start()
   try {
    journal.operation("Native process started; stdout/stderr merged")
    val code=awaitNativeProcess(p,30_000L){capture(p.inputStream,journal,streamSensitivity(args),output)}
    return recordExit(journal,code)
   } finally { if(p.isAlive) p.destroy() }
  } catch(e:Exception) { journal.error("Native execution failed: "+e.javaClass.simpleName); throw e }
 }
 fun runVersion(tool:String,output:(String)->Unit)=execute(tool,listOf("version"),false,output)
 fun diagnostic(hw:UsbHardwareManager,device:UsbDevice,tool:String,command:String,root:Boolean,output:(String)->Unit){
  require(tool in listOf("adb","fastboot"));if(root){val args=if(tool=="adb")listOf("shell",command) else listOf("getvar",command);check(executeLogged(tool,target(hw,device)+args,true,output,WriteGate.identity(device))==0);return}
  val connection=hw.open(device);try{UsbBulkTransport(context,connection,device,if(tool=="adb")1 else 3).use{if(tool=="adb")it.adbShell(command,output) else it.fastboot("getvar:$command",log=output)}}finally{connection.close()}
 }
 private fun target(hw:UsbHardwareManager,device:UsbDevice):List<String>{
  check(hw.usb.hasPermission(device)){"Grant USB permission first"}
  check(hw.devices().any{it.deviceName==device.deviceName && it.deviceId==device.deviceId}){"Selected device disconnected"}
  val serial=device.serialNumber?.takeIf{it.isNotBlank()} ?: error("Selected device has no serial number; rooted command refused")
  check(hw.devices().count{runCatching{it.serialNumber==serial}.getOrDefault(false)}==1){"Ambiguous USB serial"}
  return listOf("-s",serial)
 }
 fun fastbootAction(hw:UsbHardwareManager,device:UsbDevice,action:String,partition:String,image:File?,root:Boolean,token:String,output:(String)->Unit){
  WriteGate.checkDevice(context,device); check(!root){"Use USB host for active operations"}
  require(action in listOf("flash","erase","reboot","boot","oem unlock","flashing unlock","flashing lock")); check(Confirmation.consume(token,WriteGate.identity(device),action+":"+partition)){"Confirmation missing or consumed"}
  if(action in listOf("flash","erase")) require(partition.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}"))){"Invalid partition"}
  check(hw.devices().any{it.deviceName==device.deviceName && it.deviceId==device.deviceId}){"Selected device disconnected"}
  check(hw.usb.hasPermission(device)){"Grant USB permission first"}
  if(action in listOf("flash","boot")) require(image!=null && image.isFile && image.length() in 1..0xffffffffL){"Invalid image"}
  if(root){val args=when(action){"flash"->listOf(action,partition,image!!.absolutePath);"erase"->listOf(action,partition);else->listOf(action)};check(execute("fastboot",target(hw,device)+args,true,output)==0){"Fastboot failed"};return}
  val connection=hw.open(device)
  try{UsbBulkTransport(context,connection,device,3).use{transport->when(action){"flash"->image!!.inputStream().use{transport.fastboot("flash:$partition",it,image.length(),output)};"erase"->transport.fastboot("erase:$partition",log=output);"boot"->image!!.inputStream().use{transport.fastboot("boot",it,image.length(),output)};else->transport.fastboot(action,log=output)}}}finally{connection.close()}
 }
}
