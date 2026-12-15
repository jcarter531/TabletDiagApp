package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.After
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONArray

/** JVM integration tests. Android lifecycle and physical transport require instrumentation. */
class FinalSystemRegressionTest {
    @get:Rule val temp=TemporaryFolder()
    private val session=UUID.randomUUID()
    private val identity=DeviceIdentity.usb(0x10c4,0xea60,"CP210x",null,false,session)
    private val target="fixture-usb"
    private val discovery=CommandDiscoveryEngine()
    private val center=CommandCenterEngine()
    private fun logger()=PersistentLoggingEngine(temp.root,target,session,identity=identity)
    private fun history()=SessionHistoryEngine(temp.root)
    private fun binding()=CommandTargetBinding(identity.folderName,target,session,DiscoveryTransport.USB_SERIAL)
    private fun source(name:String)=locate("src/main/java/com/tabletdiag/"+name+".kt").readText()
    private fun locate(path:String)=listOf(File(path),File("app",path)).first { it.isFile }
    private fun reject(block:()->Unit){try{block();fail("Expected rejection")}catch(_:IllegalArgumentException){}}
    private fun zip(p:SessionExportManager.Prepared):Map<String,ByteArray>{
        val result=linkedMapOf<String,ByteArray>()
        ZipInputStream(p.bytes().inputStream()).use { z ->
            while(true){val e=z.nextEntry ?: break;result[e.name]=z.readBytes();z.closeEntry()}
        }
        return result
    }
    private fun export():SessionExportManager.Prepared {
        val ref=HistorySessionRef(identity.folderName,session)
        return SessionExportManager(history()).prepare(HistoryExportOptions(setOf(ref),
            logKinds=setOf(HistoryLogKind.COMPLETE_SESSION),includeProfiles=false,
            includeSessionMetadata=false,includeDumpManifests=false))
    }
    private fun catalog()=discovery.parseKnowledge(locate("src/main/assets/studiobox/DiscoveryKnowledge.json").readText())
    private fun gitBlob(name:String):String {
        val bytes=locate("src/main/java/com/tabletdiag/"+name+".kt").readBytes()
        val md=MessageDigest.getInstance("SHA-1")
        md.update(("blob "+bytes.size+"\u0000").toByteArray(Charsets.UTF_8))
        return md.digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    @After fun lock(){WriteGate.disarm()}
    @Test fun identityToHistory(){
        assertTrue(logger().operation("fixture"))
        assertEquals(identity.folderName,history().profiles().single().deviceFolder)
        assertEquals(session,history().sessions().single().ref.sessionId)
    }
    @Test fun sharedLoggerDirectory(){
        val a=logger();assertTrue(a.operation("first"))
        val b=logger();assertEquals(a.directory,b.directory);assertTrue(b.operation("second"))
        assertEquals(1,history().sessions().size)
    }
    @Test fun attachmentIsolation(){
        val other=DeviceIdentity.usb(0x10c4,0xea60,"CP210x",null,false,UUID.randomUUID())
        assertNotEquals(identity.folderName,other.folderName)
        assertTrue(logger().operation("first"))
        assertTrue(PersistentLoggingEngine(temp.root,target,UUID.randomUUID(),identity=other).operation("second"))
        assertEquals(2,history().profiles().size)
    }
    @Test fun bridgeNotThermostat(){assertEquals(DeviceIdentity.Kind.USB_BRIDGE,identity.kind)}
    @Test fun usageToPreview(){
        val c=discovery.parseUsage("Usage: custom example <uint8_t>",session,DiscoveryTransport.USB_SERIAL).single()
        val input=center.validate(c.parameters.single(),"42")
        assertEquals(CommandInputState.VALID,input.state)
        assertEquals("custom example 42",center.preview(CommandCenterSelection(c,listOf(input),lineEnding=CommandLineEnding.NONE)).ascii)
        assertEquals(CommandEffect.UNKNOWN,c.effect)
    }
    @Test fun usageOverflowBlocked(){
        val c=discovery.parseUsage("Usage: custom example <uint8_t>",session,DiscoveryTransport.USB_SERIAL).single()
        val input=center.validate(c.parameters.single(),"256")
        assertEquals(CommandInputState.INVALID,input.state)
        reject { center.preview(CommandCenterSelection(c,listOf(input),lineEnding=CommandLineEnding.NONE)) }
    }
    @Test fun usageInjectionBlocked(){
        val c=discovery.parseUsage("Usage: custom example <uint8_t>",session,DiscoveryTransport.USB_SERIAL).single()
        assertEquals(CommandInputState.INVALID,center.validate(c.parameters.single(),"1;2").state)
    }
    @Test fun discoveryDoesNotAuthorize(){WriteGate.disarm();discovery.parseUsage("Usage: getprop",session,DiscoveryTransport.ADB);assertFalse(WriteGate.allowed(target,true))}
    @Test fun catalogEasyEnglish(){
        val packs=catalog();assertTrue(packs.isNotEmpty())
        assertTrue(packs.flatMap{it.commands}.all{it.easyEnglish.isNotBlank() && discovery.explain(it).isNotBlank()})
    }
    @Test fun assetDescriptionsExplicit(){
        val a=JSONArray(locate("src/main/assets/studiobox/DiscoveryKnowledge.json").readText())
        for(i in 0 until a.length()){val p=a.getJSONObject(i);val c=p.getJSONArray("commands")
            for(j in 0 until c.length())assertTrue(c.getJSONObject(j).getString("easyEnglish").isNotBlank())}
    }
    @Test fun catalogReadNotPolicyGrant(){
        val c=catalog().first{it.id=="adb"}.commands.first{it.syntax=="ls /system/bin"}
        assertEquals(CommandEffect.READ,c.effect);assertFalse(SecurityPolicy.adbAllowed(c.syntax))
    }
    @Test fun thermostatUnknownBounds(){
        assertEquals(W960ConfigDecision.BLOCKED,W960ThermostatEngine().setpointDecision(W960Target(),W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS),null))
    }
    @Test fun thermostatBridgeCannotPrepare(){
        val t=W960Target(binding(),identity.vendorId,identity.productId,W960TargetState.SERIAL_BRIDGE_ONLY)
        reject { W960ThermostatEngine().prepareDiagnostic(t,"custom CheckVersion") }
    }
    @Test fun thermostatBridgeNoTelemetry(){
        val t=W960Target(binding(),identity.vendorId,identity.productId,W960TargetState.SERIAL_BRIDGE_ONLY)
        assertNull(W960ThermostatEngine().parseTelemetry(t,"Temperature: 20 C".toByteArray(),true).reading(W960TelemetryKind.TEMPERATURE))
    }
    @Test fun bridgeNoMemoryAccess(){
        assertEquals(MemoryAccessState.UNSUPPORTED,MemoryExplorerEngine(DumpStorageManager(temp.root)).hardwareState(binding(),true,true).access)
    }
    @Test fun disconnectedNoMemoryAccess(){
        assertEquals(MemoryAccessState.DISCONNECTED,MemoryExplorerEngine(DumpStorageManager(temp.root)).hardwareState(binding(),false,true).access)
    }
    @Test fun permissionNoMemoryAccess(){
        assertEquals(MemoryAccessState.PERMISSION_REQUIRED,MemoryExplorerEngine(DumpStorageManager(temp.root)).hardwareState(binding(),true,false).access)
    }
    @Test fun dumpToHistory(){
        assertTrue(logger().operation("fixture"))
        val f=temp.newFile().apply{writeText("abcd")}
        val result=MemoryExplorerEngine(DumpStorageManager(temp.root)).captureImported(f,identity,session,DumpKind.FIRMWARE,MemoryRegionDescriptor("fixture",0,4,MemorySource.IMPORTED_IMAGE))
        assertEquals(DumpVerification.VERIFIED,result.record.verification)
        assertTrue(history().dumps(HistorySessionRef(identity.folderName,session)).isNotEmpty())
        assertEquals("abcd",f.readText())
    }
    @Test fun loggingToSanitizedExport(){
        assertTrue(logger().operation("password=PRIVATE_FIXTURE"))
        val p=export();assertEquals(HistoryPreviewState.READY,p.preview.state)
        assertFalse(zip(p).values.single().toString(Charsets.UTF_8).contains("PRIVATE_FIXTURE"))
    }
    @Test fun rawExcludedAcrossStages(){
        val l=logger();val b="RAW_FIXTURE".toByteArray()
        assertTrue(l.transfer(PersistentLoggingEngine.Direction.RX,b,b.size))
        assertTrue(File(l.directory,"Raw_TX_RX.bin").isFile)
        val z=zip(export());assertTrue(z.keys.none{it.contains("Raw_TX_RX")})
        assertTrue(z.values.none{it.toString(Charsets.UTF_8).contains("RAW_FIXTURE")})
    }
    @Test fun exportDoesNotArm(){WriteGate.disarm();assertTrue(logger().operation("fixture"));export();assertFalse(WriteGate.allowed(target,true))}
    @Test fun disconnectRevokesGrant(){WriteGate.arm(target);val token=Confirmation.issue(target,"fixture");assertFalse(WriteGate.allowed(target,false));assertFalse(Confirmation.consume(token,target,"fixture"))}
    @Test fun resetRevokesGrant(){WriteGate.arm(target);val token=Confirmation.issue(target,"fixture");WriteGate.disarm();WriteGate.arm(target);assertFalse(Confirmation.consume(token,target,"fixture"))}
    @Test fun grantSingleUse(){WriteGate.arm(target);val token=Confirmation.issue(target,"fixture");assertTrue(Confirmation.consume(token,target,"fixture"));assertFalse(Confirmation.consume(token,target,"fixture"))}
    @Test fun wrongActionConsumesGrant(){WriteGate.arm(target);val token=Confirmation.issue(target,"fixture");assertFalse(Confirmation.consume(token,target,"other"));assertFalse(Confirmation.consume(token,target,"fixture"))}
    @Test fun storageIdentityNotAuthorization(){WriteGate.arm(target);assertFalse(WriteGate.allowed(identity.folderName,true));assertFalse(WriteGate.allowed(target,true))}
    @Test fun nativePolicyUnchanged(){assertFalse(SecurityPolicy.nativeAllowed("adb",listOf("shell","dd")));assertFalse(SecurityPolicy.fastbootAllowed("flash:boot"));assertFalse(SecurityPolicy.adbAllowed("getprop;id"))}
    @Test fun writeGateBlobUnchanged(){assertEquals("a528e3d1f8f67c8c2d03b0eba205bbe01dfa790f",gitBlob("WriteGate"))}
    @Test fun confirmationBlobUnchanged(){assertEquals("57c47d2a428211fda0c3ffd4c2adc7d862b20c1c",gitBlob("Confirmation"))}
    @Test fun securityPolicyBlobUnchanged(){assertEquals("89ead1943afa0c5ffd4b6fad12e952377b012dd3",gitBlob("SecurityPolicy"))}
    // Source contracts only: Android receiver and filesystem lifecycle need device tests.
    @Test fun coordinatorResetContract(){val s=source("StudioBox25Coordinator").substringAfter("fun reset()").substringBefore("private fun cleanWorkingFiles");assertTrue(s.contains("WriteGate.disarm()"));assertTrue(s.contains("scope = null"));assertTrue(s.contains("cleanWorkingFiles()"))}
    @Test fun coordinatorCleanupScopeContract(){val s=source("StudioBox25Coordinator");assertTrue(s.contains("File(app.cacheDir"));assertTrue(s.contains("Files.walk(path)"));assertTrue(s.contains("val path = instanceRoot.toPath()"))}
    @Test fun dashboardDetachContract(){val s=source("DashboardScreen");assertTrue(s.contains("ACTION_USB_DEVICE_DETACHED"));assertTrue(s.contains("coordinator.onDetach(detached)"));assertTrue(s.contains("coordinator.close()"))}
}
