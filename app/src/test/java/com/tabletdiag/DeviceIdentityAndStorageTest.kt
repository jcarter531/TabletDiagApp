package com.tabletdiag

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.util.UUID
import java.security.MessageDigest

class DeviceIdentityAndStorageTest {
    @get:Rule val temp = TemporaryFolder()
    private val instant = Instant.parse("2026-12-14T12:34:56Z")
    private fun id(serial:String?="unique-123", unique:Boolean=true, nonce:UUID=UUID.randomUUID(), model:String="Test", vid:Int=0x1234, pid:Int=0x5678) =
        DeviceIdentity.usb(vid,pid,model,serial,unique,nonce)
    private fun logger(identity:DeviceIdentity=id(), session:UUID=UUID.randomUUID(), time:Instant=instant) =
        PersistentLoggingEngine(temp.root,"test-device",session,utc={time},identity=identity)
    private fun profile(l:PersistentLoggingEngine)=File(l.directory.parentFile!!.parentFile!!,"Device_Profile.json")
    private fun log(l:PersistentLoggingEngine)=File(l.directory,"Complete_Session.txt")

    @Test fun stableIds() {
        val a=id(); val b=id(model="Changed")
        assertTrue(a.stable); assertEquals(a.folderName,b.folderName)
        assertTrue(a.folderName.contains("1234_5678"))
    }
    @Test fun serialFingerprint() {
        val a=id("private-serial")
        assertEquals(64,a.serialFingerprint!!.length)
        assertFalse(a.folderName.contains("private-serial"))
    }
    @Test fun missingSerialIsolation() {
        val a=id(null); val b=id(null)
        assertFalse(a.stable); assertNotEquals(a.folderName,b.folderName)
    }
    @Test fun duplicateSerialIsolation() {
        val a=id(unique=false); val b=id(unique=false)
        assertFalse(a.stable); assertNotEquals(a.folderName,b.folderName)
    }
    @Test fun placeholderSerialIsolation() {
        assertFalse(id("000000").stable); assertFalse(id("unknown").stable)
    }
    @Test fun reconnectStableIdentity() {
        assertEquals(id(nonce=UUID.randomUUID()).folderName,id(nonce=UUID.randomUUID()).folderName)
    }
    @Test fun attachmentIdentityConsistency() {
        val nonce=UUID.randomUUID()
        assertEquals(id(null,false,nonce).folderName,id(null,false,nonce).folderName)
    }
    @Test fun folderSanitization() {
        val a=id(model="../bad:name\\device")
        assertTrue(a.model.matches(Regex("[A-Za-z0-9_-]+")))
        assertTrue(a.folderName.matches(Regex("[A-Za-z0-9_-]+")))
    }
    @Test fun pathTraversal() {
        val l=logger(id(serial="../../escape",model="../../outside"))
        assertTrue(l.operation("safe"))
        assertTrue(l.directory.canonicalFile.toPath().startsWith(File(temp.root,"hardware-logs").canonicalFile.toPath()))
    }
    @Test fun bridgeNotDownstream() {
        val a=id(vid=0x10c4,pid=0xea60,model="W960T")
        assertEquals(DeviceIdentity.Kind.USB_BRIDGE,a.kind); assertNull(a.downstreamModel)
    }
    @Test fun confirmedDownstreamIsolation() {
        val a=DeviceIdentity.usb(0x10c4,0xea60,"CP210x","adapter-1",true,UUID.randomUUID(),confirmedDownstreamModel="W960T")
        assertEquals(DeviceIdentity.Kind.CONFIRMED_DOWNSTREAM,a.kind)
        assertEquals("W960T",a.downstreamModel); assertFalse(a.stable)
        assertNotEquals(id(vid=0x10c4,pid=0xea60,serial="adapter-1").folderName,a.folderName)
    }
    @Test fun datedSessionTimestamp() {
        val l=logger()
        assertTrue(l.operation("clock"))
        assertEquals("2026-12-14",l.directory.parentFile!!.name)
        assertTrue(l.directory.name.startsWith("12-34-56_UTC+0000_"))
        assertTrue(log(l).readText().contains(instant.toString()))
    }
    @Test fun simultaneousDevices() {
        val a=logger(id("serial-a")); val b=logger(id("serial-b"))
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val x=pool.submit<Boolean>{a.operation("alpha")}
            val y=pool.submit<Boolean>{b.operation("beta")}
            assertTrue(x.get(10,java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(y.get(10,java.util.concurrent.TimeUnit.SECONDS))
        } finally { pool.shutdownNow() }
        assertNotEquals(a.directory,b.directory)
        assertFalse(log(a).readText().contains("beta")); assertFalse(log(b).readText().contains("alpha"))
    }
    @Test fun sessionIsolation() {
        val a=id(); val x=logger(a); val y=logger(a)
        assertTrue(x.operation("first")); assertTrue(y.operation("second"))
        assertNotEquals(x.directory,y.directory); assertFalse(log(y).readText().contains("first"))
    }
    @Test fun metadataPersistence() {
        val a=id(); val l=logger(a)
        assertTrue(l.operation("metadata"))
        val p=profile(l); val m=File(l.directory,"Session_Metadata.json")
        assertTrue(p.isFile); assertTrue(m.isFile)
        assertTrue(p.readText().contains(a.folderName)); assertTrue(p.readText().contains(a.serialFingerprint!!))
        assertTrue(m.readText().contains(instant.toString()))
        val before=p.readBytes(); assertTrue(l.operation("again")); assertArrayEquals(before,p.readBytes())
    }
    @Test fun dumpDirectories() {
        val l=logger(); assertTrue(l.operation("directories"))
        assertTrue(l.firmwareDumps.isDirectory); assertTrue(l.memoryDumps.isDirectory); assertTrue(l.diagnostics.isDirectory)
    }
    @Test fun hostFolderSeparation() {
        val a=PersistentLoggingEngine(temp.root,"tablet-host-root",utc={instant})
        val b=PersistentLoggingEngine(temp.root,"tablet-host-native",utc={instant})
        assertTrue(a.operation("root")); assertTrue(b.operation("native"))
        assertEquals("Tablet_Host_Root",a.directory.parentFile!!.parentFile!!.name)
        assertEquals("Tablet_Host_Native",b.directory.parentFile!!.parentFile!!.name)
    }
    @Test fun reopenAcrossDates() {
        val a=id(); val session=UUID.randomUUID(); val l=logger(a,session)
        assertTrue(l.operation("first"))
        val next=logger(a,session,instant.plusSeconds(86400))
        assertEquals(l.directory,next.directory); assertTrue(next.operation("second"))
        assertTrue(log(next).readText().contains("first"))
    }
    @Test fun existingLegacyLogPreservation() {
        val device="legacy-device"; val session=UUID.randomUUID()
        val hash=MessageDigest.getInstance("SHA-256").digest(device.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        val dir=File(File(File(temp.root,"hardware-logs"),hash),session.toString())
        assertTrue(dir.mkdirs())
        val file=File(dir,"Complete_Session.txt"); file.writeText("legacy entry\n")
        val l=PersistentLoggingEngine(temp.root,device,session,utc={instant})
        assertEquals(dir,l.directory); assertTrue(l.operation("new entry"))
        assertTrue(file.readText().startsWith("legacy entry\n"))
    }
    @Test fun storageFailure() {
        val blocked=temp.newFile()
        val l=PersistentLoggingEngine(blocked,"blocked",utc={instant},identity=id())
        assertFalse(l.operation("cannot write")); assertTrue(l.storageFailure)
    }
}
