package com.tabletdiag
import android.content.Context
import android.hardware.usb.UsbDevice
import java.io.File
class NativeBinaryRunner(private val context: Context) {
 fun available(tool:String):Boolean { require(tool in listOf("adb","fastboot")); return File(context.applicationInfo.nativeLibraryDir,"lib$tool.so").canExecute() }
 private fun quote(s:String)="'"+s.replace("'","'\\''")+"'"
 fun execute(tool:String,args:List<String>,root:Boolean,output:(String)->Unit):Int {
  require(SecurityPolicy.nativeAllowed(tool,args)){"Native command blocked by read-only policy"}; check(available(tool));val dir=context.applicationInfo.nativeLibraryDir;val tmp=context.cacheDir.absolutePath;val argv=listOf(File(dir,"lib$tool.so").absolutePath)+args
  val cmd=if(root){check(RootHardwareManager().detect());listOf("su","-c","export LD_LIBRARY_PATH=${quote(dir)} TMPDIR=${quote(tmp)}; exec "+argv.joinToString(" "){quote(it)})}else argv
  val builder=ProcessBuilder(cmd).redirectErrorStream(true);builder.environment()["LD_LIBRARY_PATH"]=dir;builder.environment()["TMPDIR"]=tmp;val p=builder.start();p.inputStream.bufferedReader().useLines{it.forEach(output)};return p.waitFor()
 }
 fun runVersion(tool:String,output:(String)->Unit)=execute(tool,listOf("version"),false,output)
 fun diagnostic(hw:UsbHardwareManager,device:UsbDevice,tool:String,command:String,root:Boolean,output:(String)->Unit){
  require(tool in listOf("adb","fastboot"));if(root){val args=if(tool=="adb")listOf("shell",command) else listOf("getvar",command);check(execute(tool,target(hw,device)+args,true,output)==0);return}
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
