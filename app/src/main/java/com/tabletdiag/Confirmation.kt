package com.tabletdiag
object Confirmation {
  private data class Grant(val target:String,val action:String,val expires:Long)
  private val grants=mutableMapOf<String,Grant>()
  @Synchronized fun issue(target:String,action:String):String {
    check(WriteGate.allowed(target,true)); grants.clear()
    return java.util.UUID.randomUUID().toString().also{grants[it]=Grant(target,action,System.nanoTime()+60_000_000_000L)}
  }
  @Synchronized fun consume(token:String,target:String,action:String):Boolean {
    val g=grants.remove(token) ?: return false
    return g.target==target && g.action==action && System.nanoTime()<g.expires && WriteGate.allowed(target,true)
  }
  @Synchronized fun clear(){grants.clear()}
}
object FastbootFrame {
  fun command(s:String):ByteArray {
    require(s.matches(Regex("(getvar|flash|erase):[A-Za-z0-9_.:-]+|reboot|reboot-bootloader|boot|oem [A-Za-z0-9_-]+|flashing (unlock|lock)")))
    return s.toByteArray(Charsets.US_ASCII).also{require(it.size<=64)}
  }
  fun parse(b:ByteArray):Pair<String,String>{
    require(b.size in 4..64);val s=b.toString(Charsets.US_ASCII);val tag=s.take(4);val body=s.drop(4)
    require(tag in listOf("DATA","OKAY","FAIL","INFO"));if(tag=="DATA")require(body.matches(Regex("[0-9a-fA-F]{8}")))
    return tag to body
  }
  fun control(type:Int,request:Int,value:Int,index:Int,size:Int):Boolean =
    type in 0..127 && request in 0..255 && value in 0..65535 && index in 0..65535 && size in 0..16384
}
