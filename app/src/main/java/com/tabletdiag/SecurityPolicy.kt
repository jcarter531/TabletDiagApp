package com.tabletdiag
object SecurityPolicy {
  fun nativeAllowed(tool:String,args:List<String>):Boolean {
    if(tool !in listOf("adb","fastboot")) return false
    if(args==listOf("version")) return true
    if(args.size!=4 || args[0]!="-s" || !args[1].matches(Regex("[A-Za-z0-9_.:-]{1,128}"))) return false
    return if(tool=="adb") args.drop(2)==listOf("shell","getprop") else args.drop(2)==listOf("getvar","product")
  }
  fun adbAllowed(command:String)=command=="getprop"
  fun fastbootAllowed(command:String)=command=="getvar:product"
  fun displayName(name:String)=name.take(255).map{if(it.isISOControl() || it=='/' || it.code==92) '_' else it}.joinToString("").let{if(it=="." || it=="..") "_" else it}
}
