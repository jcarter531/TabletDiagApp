package com.tabletdiag

import org.junit.Test
import org.junit.Assert.*
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.lang.reflect.Proxy

class BulkTransferAndAdbTest {
 @Test fun bulkConfirmationIsBoundAndSingleUse() {
  val target="usb-test"
  val action=PayloadAction.bulk(0,2,false,2,byteArrayOf(1,2))
  WriteGate.arm(target)
  try {
   val wrong=Confirmation.issue(target,action)
   assertFalse(Confirmation.consume(wrong,target,PayloadAction.bulk(0,2,false,2,byteArrayOf(1,3))))
   assertFalse(Confirmation.consume(wrong,target,action))
   val token=Confirmation.issue(target,action)
   assertTrue(Confirmation.consume(token,target,action))
   assertFalse(Confirmation.consume(token,target,action))
   val detached=Confirmation.issue(target,action)
   assertFalse(WriteGate.allowed(target,false))
   assertFalse(Confirmation.consume(detached,target,action))
  } finally { WriteGate.disarm() }
 }

 @Test fun toolOutputSurvivesLoggerRecreation() {
  val values=mutableMapOf<String,String>()
  val editor=Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,arrayOf(SharedPreferences.Editor::class.java)){proxy,method,args->
   when(method.name){
    "putString"->{values[args!![0] as String]=args[1] as String;proxy}
    "commit"->true
    else->error("Unexpected editor call: "+method.name)
   }
  } as SharedPreferences.Editor
  val prefs=Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,arrayOf(SharedPreferences::class.java)){_,method,args->
   when(method.name){
    "getString"->values[args!![0] as String] ?: args[1]
    "edit"->editor
    else->error("Unexpected preferences call: "+method.name)
   }
  } as SharedPreferences
  val context=object:ContextWrapper(null){
   override fun getApplicationContext():Context=this
   override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences=prefs
  }
  PersistentToolOutput(context).append("adb","device ready")
  PersistentToolOutput(context).append("fastboot","OKAY")
  assertEquals("[adb] device ready\n[fastboot] OKAY\n",PersistentToolOutput(context).read())
 }
}
