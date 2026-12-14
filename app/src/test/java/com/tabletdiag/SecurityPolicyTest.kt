package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class SecurityPolicyTest {
  @Test fun versions(){assertTrue(SecurityPolicy.nativeAllowed("adb",listOf("version")))}
  @Test fun flashBlocked(){assertFalse(SecurityPolicy.nativeAllowed("fastboot",listOf("-s","abc","flash","boot")));assertFalse(SecurityPolicy.fastbootAllowed("flash:boot"))}
  @Test fun shellInjection(){assertFalse(SecurityPolicy.nativeAllowed("adb",listOf("-s","a;id","shell","getprop")));assertFalse(SecurityPolicy.adbAllowed("getprop;id"))}
  @Test fun rawBlockBlocked(){assertFalse(SecurityPolicy.adbAllowed("dd if=/dev/zero of=/dev/block/x"))}
  @Test fun diagnostics(){assertTrue(SecurityPolicy.adbAllowed("getprop"));assertTrue(SecurityPolicy.fastbootAllowed("getvar:product"))}
  @Test fun traversal(){assertEquals(".._secret",SecurityPolicy.displayName("../secret"));assertEquals("_",SecurityPolicy.displayName(".."))}
}
