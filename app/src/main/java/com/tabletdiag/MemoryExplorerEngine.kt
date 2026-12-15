package com.tabletdiag

import java.io.File
import java.io.RandomAccessFile
import java.io.InputStream
import java.util.UUID

/** Read-only image analysis and capability-gated live metadata inspection. No live dump adapter. */
class MemoryExplorerEngine(private val storage:DumpStorageManager) {
    private val analyzer=FirmwareAnalyzerEngine()
    companion object { const val MAX_IMPORT_BYTES=512L*1024*1024 }
    data class ImportMetadata(val displayName:String,val declaredSize:Long?)
    data class ImportedFirmware(val file:File,val metadata:ImportMetadata,val actualSize:Long)
    class ImportAccessException(cause:SecurityException):java.io.IOException("Document access denied or revoked; select the document again",cause)
    private fun requireContentUri(uri:android.net.Uri) {
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank()) { "SAF content URI required" }
    }
    fun resolveImportMetadata(resolver:android.content.ContentResolver,uri:android.net.Uri):ImportMetadata {
        requireContentUri(uri)
        try {
            var name="Imported firmware"
            var size:Long?=null
            resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME,android.provider.OpenableColumns.SIZE),null,null,null)?.use { cursor ->
                if(cursor.moveToFirst()) {
                    val n=cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val z=cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if(n>=0 && !cursor.isNull(n)) name=SecurityPolicy.displayName(cursor.getString(n)).take(255).ifBlank { "Imported firmware" }
                    if(z>=0 && !cursor.isNull(z)) size=cursor.getLong(z).takeIf { it>=0 }
                }
            }
            return ImportMetadata(name,size)
        } catch(e:SecurityException) { throw ImportAccessException(e) }
    }
    /** Worker-thread only. Copies into private cache; never opens a hardware transport. */
    fun importFromSaf(context:android.content.Context,uri:android.net.Uri,
                      cancelled:()->Boolean={false},progress:(Long,Long?)->Unit={_,_->}):ImportedFirmware {
        requireContentUri(uri)
        fun checkCancelled() { if(cancelled() || Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("Firmware import cancelled") }
        checkCancelled()
        val resolver=context.contentResolver
        val metadata=resolveImportMetadata(resolver,uri)
        require(metadata.declaredSize==null || metadata.declaredSize<=MAX_IMPORT_BYTES) { "Firmware exceeds 512 MiB limit" }
        checkCancelled()
        val directory=File(context.cacheDir,"firmware-imports")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create import directory" }
        val file=File.createTempFile("firmware-",".img",directory)
        var complete=false
        try {
            var total=0L
            progress(0,metadata.declaredSize)
            checkCancelled()
            val input=resolver.openInputStream(uri) ?: throw java.io.IOException("Document input unavailable")
            input.use { source ->
                file.outputStream().buffered().use { destination ->
                    val buffer=ByteArray(64*1024)
                    while(true) {
                        checkCancelled()
                        val count=source.read(buffer)
                        if(count<0) break
                        if(count==0) throw java.io.IOException("Document provider returned an empty read")
                        require(count.toLong()<=MAX_IMPORT_BYTES-total) { "Firmware exceeds 512 MiB limit" }
                        checkCancelled()
                        destination.write(buffer,0,count)
                        total+=count
                        progress(total,metadata.declaredSize)
                    }
                }
            }
            checkCancelled()
            require(total>0) { "Firmware image is empty" }
            require(metadata.declaredSize==null || metadata.declaredSize==total) { "Document size changed or import incomplete" }
            check(file.length()==total) { "Imported file length mismatch" }
            complete=true
            return ImportedFirmware(file,metadata,total)
        } catch(e:SecurityException) { throw ImportAccessException(e) }
        finally { if(!complete) file.delete() }
    }
    data class Analysis(val checksum:Sha256ChecksumRecord,val signatures:List<FirmwareSignature>,
                        val partitions:MemoryPartitionTable?,val partitionError:String?)
    fun hardwareState(target:CommandTargetBinding?,connected:Boolean,permission:Boolean):MemoryExplorerState =
        MemoryExplorerState(access=when {
            target==null -> MemoryAccessState.NO_TARGET
            !connected -> MemoryAccessState.DISCONNECTED
            !permission -> MemoryAccessState.PERMISSION_REQUIRED
            else -> MemoryAccessState.UNSUPPORTED
        },target=target)
    /** Metadata only: these observations do not establish raw memory access. */
    enum class HostInventory { BLOCK, MTD }
    enum class LiveCapability { NO_TARGET, DISCONNECTED, PERMISSION_REQUIRED, SESSION_REQUIRED,
        HOST_ROOT_METADATA, FASTBOOT_PRODUCT_ONLY, SERIAL_BRIDGE_UNSUPPORTED, UNSUPPORTED }
    data class CapabilityReport(val capability:LiveCapability) {
        val hostMetadataAvailable get()=capability==LiveCapability.HOST_ROOT_METADATA
        val fastbootProductAvailable get()=capability==LiveCapability.FASTBOOT_PRODUCT_ONLY
        val liveDumpAvailable get()=false
    }
    /** Observed inputs describe readiness only; execution independently rechecks authorization. */
    fun liveCapability(transport:StudioBox25Coordinator.Transport?,connected:Boolean,
                       permission:Boolean,sessionValid:Boolean,compatibleFastboot:Boolean=false,
                       serialBridge:Boolean=false):CapabilityReport = CapabilityReport(when {
        serialBridge || transport==StudioBox25Coordinator.Transport.USB_SERIAL ||
            transport==StudioBox25Coordinator.Transport.BLE -> LiveCapability.SERIAL_BRIDGE_UNSUPPORTED
        transport==null -> LiveCapability.NO_TARGET
        !connected -> LiveCapability.DISCONNECTED
        !permission -> LiveCapability.PERMISSION_REQUIRED
        !sessionValid -> LiveCapability.SESSION_REQUIRED
        transport==StudioBox25Coordinator.Transport.ROOT -> LiveCapability.HOST_ROOT_METADATA
        transport==StudioBox25Coordinator.Transport.FASTBOOT && compatibleFastboot &&
            SecurityPolicy.fastbootAllowed("getvar:product") -> LiveCapability.FASTBOOT_PRODUCT_ONLY
        else -> LiveCapability.UNSUPPORTED
    })
    data class HostPartitionMetadata(val name:String,val sizeBytes:Long,
        val major:Int?=null,val minor:Int?=null,val mtdIndex:Int?=null,val eraseSizeBytes:Long?=null)
    data class HostInventoryResult(val inventory:HostInventory,val lines:List<String>,
        val entries:List<HostPartitionMetadata> = emptyList())
    /** Parse kernel inventory, not a GPT/MBR table: offsets and parent relationships are unknown. */
    fun parseHostInventory(inventory:HostInventory,lines:List<String>):List<HostPartitionMetadata> {
        require(lines.size<=4096 && lines.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong()+1 }<=65536L)
        require(lines.all { line -> line.none { it.isISOControl() && it!='\t' } })
        val rows=lines.map { it.trim() }.filter { it.isNotEmpty() }
        require(rows.isNotEmpty()) { "Missing inventory header" }
        val header=rows.first().split(Regex("\\s+"))
        val expected=when(inventory) {
            HostInventory.BLOCK -> listOf("major","minor","#blocks","name")
            HostInventory.MTD -> listOf("dev:","size","erasesize","name")
        }
        require(header==expected) { "Invalid inventory header" }
        val seen=HashSet<String>()
        val block=Regex("([0-9]+)\\s+([0-9]+)\\s+([0-9]+)\\s+([A-Za-z0-9_.!+-]{1,256})")
        val mtd=Regex("mtd([0-9]+):\\s+([0-9a-fA-F]{1,16})\\s+([0-9a-fA-F]{1,16})\\s+\"([^\"\\\\]{1,256})\"")
        return rows.drop(1).map { row ->
            when(inventory) {
                HostInventory.BLOCK -> {
                    val g=requireNotNull(block.matchEntire(row)) { "Malformed block entry" }.groupValues
                    val major=requireNotNull(g[1].toIntOrNull())
                    val minor=requireNotNull(g[2].toIntOrNull())
                    val blocks=requireNotNull(g[3].toLongOrNull())
                    require(blocks<=Long.MAX_VALUE/1024 && seen.add("$major:$minor")) { "Invalid or duplicate block entry" }
                    HostPartitionMetadata(g[4],blocks*1024,major,minor)
                }
                HostInventory.MTD -> {
                    val g=requireNotNull(mtd.matchEntire(row)) { "Malformed MTD entry" }.groupValues
                    val index=requireNotNull(g[1].toIntOrNull())
                    val size=requireNotNull(g[2].toLongOrNull(16))
                    val erase=requireNotNull(g[3].toLongOrNull(16))
                    require(size>0 && erase>0 && erase<=size && seen.add(index.toString())) { "Invalid or duplicate MTD entry" }
                    HostPartitionMetadata(g[4],size,mtdIndex=index,eraseSizeBytes=erase)
                }
            }
        }
    }
    /** Worker-thread only. Fixed kernel metadata paths; no caller-controlled shell input. */
    fun inspectHostInventory(coordinator:StudioBox25Coordinator,binding:StudioBox25Coordinator.LiveBinding,
                             inventory:HostInventory,cancelled:()->Boolean={false}):HostInventoryResult {
        require(binding.transport==StudioBox25Coordinator.Transport.ROOT)
        val journal=coordinator.rootJournal(binding)
        val shell=com.topjohnwu.superuser.Shell.getShell()
        fun verify() {
            if(cancelled() || Thread.currentThread().isInterrupted)
                throw java.util.concurrent.CancellationException("Inventory cancelled")
            check(shell.isRoot && coordinator.currentBinding(binding)) { "Root session unavailable" }
        }
        try {
            verify()
            val command=when(inventory) {
                HostInventory.BLOCK -> "test -r /proc/partitions && head -c 65537 /proc/partitions"
                HostInventory.MTD -> "test -r /proc/mtd && head -c 65537 /proc/mtd"
            }
            val out=ArrayList<String>()
            val err=ArrayList<String>()
            val result=shell.newJob().add(command).to(out,err).exec()
            verify()
            check(result.code==0) { "Kernel inventory unavailable" }
            check(out.size<=4096 && out.sumOf{it.toByteArray(Charsets.UTF_8).size.toLong()+1}<=65536L) {
                "Kernel inventory exceeds limit"
            }
            check(out.isNotEmpty()) { "Empty kernel inventory" }
            check(err.isEmpty()) { "Kernel inventory returned diagnostics" }
            val entries=parseHostInventory(inventory,out)
            verify()
            journal.operation("Host "+inventory.name+" metadata inspected; lines="+out.size+" entries="+entries.size)
            coordinator.recordTransport(binding,true)
            return HostInventoryResult(inventory,out.toList(),entries)
        } catch(e:Exception) {
            journal.error("Host inventory failed: "+e.javaClass.simpleName)
            coordinator.recordTransport(binding,false)
            throw e
        }
    }

    /** Only the existing policy-approved Fastboot query is available.
     * Product identification is not partition enumeration or flash readback. */
    fun inspectFastbootMetadata(coordinator:StudioBox25Coordinator,binding:StudioBox25Coordinator.LiveBinding,
                                context:android.content.Context,hardware:UsbHardwareManager,
                                device:android.hardware.usb.UsbDevice,
                                request:CommandExecutionRequest,cancelled:()->Boolean={false}):CommandCenterEngine.NativeCommandResult {
        require(binding.transport==StudioBox25Coordinator.Transport.FASTBOOT)
        require(request.target.transport==DiscoveryTransport.FASTBOOT)
        require(request.command.syntax=="getvar product" || request.command.syntax=="getvar:product")
        check(SecurityPolicy.fastbootAllowed("getvar:product"))
        check(coordinator.currentBinding(binding) && hardware.usb.hasPermission(device) &&
            hardware.supportsFastboot(device)) { "Fastboot interface unavailable" }
        require(!(device.vendorId==0x10c4 && device.productId==0xea60)) { "CP210x serial bridge is not a flash interface" }
        return coordinator.commandCenter.executeActiveNative(coordinator,binding,context,hardware,device,request,cancelled)
    }

    fun importedState(file:File):MemoryExplorerState =
        MemoryExplorerState(access=if(file.isFile && file.canRead()) MemoryAccessState.READ_AVAILABLE
            else MemoryAccessState.UNSUPPORTED,source=MemorySource.IMPORTED_IMAGE)
    private fun readable(file:File) { require(file.isFile && file.canRead()) { "Readable local file required" } }
    fun inspect(file:File,blockSize:Int=512):Analysis {
        readable(file)
        val before=analyzer.checksum(file)
        val partitions=try { analyzer.partitions(file,blockSize) to null }
            catch(e:IllegalArgumentException) { null to "Partition structure rejected" }
        val signatures=analyzer.signatures(file)
        check(before.matches(analyzer.checksum(file))) { "Image changed during inspection" }
        return Analysis(before,signatures,partitions.first,partitions.second)
    }
    fun partitions(file:File,blockSize:Int=512):MemoryPartitionTable? {
        readable(file);return analyzer.partitions(file,blockSize)
    }
    fun strings(file:File,minLength:Int=4,maxScanBytes:Long=16L*1024*1024):List<FirmwareAnalyzerEngine.AsciiString> {
        readable(file);return analyzer.strings(file,minLength,maxScanBytes)
    }
    fun page(file:File,offset:Long,pageBytes:Int=4096,bytesPerRow:Int=16):HexViewerSlice {
        readable(file);return analyzer.page(file,offset,pageBytes,bytesPerRow)
    }
    fun checksum(file:File):Sha256ChecksumRecord { readable(file);return analyzer.checksum(file) }
    fun verify(file:File,expected:Sha256ChecksumRecord):DumpVerification =
        if(expected.matches(checksum(file))) DumpVerification.VERIFIED else DumpVerification.MISMATCH
    fun verifyDump(file:File,record:MemoryDumpRecord):DumpVerification {
        if(record.status!=DumpStatus.COMPLETE || record.verification!=DumpVerification.VERIFIED)
            return DumpVerification.NOT_VERIFIED
        return verify(file,requireNotNull(record.captureChecksum))
    }
    /** Explicit local import only. Hardware source adapters are not yet available.
     * The supplied identity labels the destination; it is not proof of image origin. */
    fun captureImported(file:File,identity:DeviceIdentity,session:UUID,kind:DumpKind,
                        region:MemoryRegionDescriptor,cancelled:()->Boolean={false}):DumpStorageManager.Result {
        readable(file)
        require(region.source==MemorySource.IMPORTED_IMAGE)
        RandomAccessFile(file,"r").use { source ->
            require(region.endExclusive<=source.length())
            source.seek(region.offset)
            val input=object:InputStream() {
                override fun read():Int=source.read()
                override fun read(b:ByteArray,off:Int,len:Int):Int=source.read(b,off,len)
            }
            return storage.capture(identity,"imported-image:"+identity.folderName,session,kind,region,input,
                cancelled=cancelled)
        }
    }
}
