package com.tabletdiag

import java.time.Instant
import java.util.UUID

enum class HistoryDeviceKind { USB_DEVICE, USB_BRIDGE, CONFIRMED_DOWNSTREAM, TABLET_HOST, LEGACY, UNKNOWN }
enum class HistorySessionLayout { DATED, LEGACY }
enum class HistoryLogKind { COMPLETE_SESSION, OPERATIONS, ERRORS, DIAGNOSTICS }
enum class HistoryDirection { TX, RX, EVENT }
enum class HistoryExportFormat { TEXT, ZIP }
enum class HistoryExportKind { SANITIZED_LOG, PROFILE_SUMMARY, SESSION_SUMMARY, DUMP_MANIFEST, RAW_BINARY }
enum class HistoryPreviewState { READY, BLOCKED }

private fun historyFolder(value:String) {
    require(value.matches(Regex("[A-Za-z0-9_-]{1,128}")))
}
private fun historyLabel(value:String,max:Int=256) {
    require(value.length<=max && value.none { it.isISOControl() })
}

/** Storage references are not hardware authorization or arbitrary filesystem paths. */
data class HistoryDeviceProfile(
    val deviceFolder:String,
    val kind:HistoryDeviceKind=HistoryDeviceKind.UNKNOWN,
    val model:String?=null,
    val vendorId:Int?=null,
    val productId:Int?=null,
    val stableIdentity:Boolean?=null,
    val firstDetectedUtc:Instant?=null,
    val lastConnectedUtc:Instant?=null,
    val downstreamModel:String?=null,
    val firmwareVersion:String?=null
) {
    init {
        historyFolder(deviceFolder)
        listOfNotNull(model,downstreamModel,firmwareVersion).forEach { historyLabel(it) }
        require(vendorId==null || vendorId in 0..65535)
        require(productId==null || productId in 0..65535)
        require(firstDetectedUtc==null || lastConnectedUtc==null || !lastConnectedUtc.isBefore(firstDetectedUtc))
    }
}

data class HistorySessionRef(val deviceFolder:String,val sessionId:UUID) {
    init { historyFolder(deviceFolder) }
}

data class HistorySessionEntry(
    val ref:HistorySessionRef,
    val layout:HistorySessionLayout,
    val deviceKind:HistoryDeviceKind=HistoryDeviceKind.UNKNOWN,
    val startedUtc:Instant?=null,
    val endedUtc:Instant?=null,
    val connectionType:String?=null,
    val logs:Set<HistoryLogKind> = emptySet(),
    val dumpCount:Int?=null,
    val metadataAvailable:Boolean=false
) {
    init {
        require(layout!=HistorySessionLayout.DATED || startedUtc!=null)
        require(startedUtc==null || endedUtc==null || !endedUtc.isBefore(startedUtc))
        connectionType?.let { historyLabel(it,64) }
        require(dumpCount==null || dumpCount>=0)
    }
}

data class HistoryDumpSummary(
    val session:HistorySessionRef,
    val dumpId:UUID,
    val kind:DumpKind,
    val source:MemorySource,
    val status:DumpStatus,
    val recordedVerification:DumpVerification,
    val requestedBytes:Long,
    val actualBytes:Long,
    val offset:Long,
    val captureSha256:String?=null,
    val readbackSha256:String?=null,
    val startedUtc:Instant?=null,
    val endedUtc:Instant?=null
) {
    init {
        require(requestedBytes>0 && actualBytes in 0..requestedBytes && offset>=0 && offset<=Long.MAX_VALUE-requestedBytes)
        listOfNotNull(captureSha256,readbackSha256).forEach { require(it.matches(Regex("[0-9a-fA-F]{64}"))) }
        require(startedUtc==null || endedUtc==null || !endedUtc.isBefore(startedUtc))
        if(recordedVerification==DumpVerification.VERIFIED) {
            require(status==DumpStatus.COMPLETE && actualBytes==requestedBytes)
            require(captureSha256!=null && readbackSha256!=null && captureSha256.equals(readbackSha256,ignoreCase=true))
        }
    }
}

data class HistorySearchQuery(
    val text:String="",
    val deviceFolder:String?=null,
    val session:HistorySessionRef?=null,
    val logKinds:Set<HistoryLogKind> = HistoryLogKind.values().toSet(),
    val directions:Set<HistoryDirection> = HistoryDirection.values().toSet(),
    val fromUtc:Instant?=null,
    val throughUtc:Instant?=null,
    val caseSensitive:Boolean=false,
    val maxResults:Int=200,
    val maxScanBytes:Long=8L*1024*1024
) {
    init {
        historyLabel(text,512)
        deviceFolder?.let(::historyFolder)
        require(session==null || deviceFolder==null || session.deviceFolder==deviceFolder)
        require(logKinds.isNotEmpty() && directions.isNotEmpty())
        require(fromUtc==null || throughUtc==null || !throughUtc.isBefore(fromUtc))
        require(maxResults in 1..2000 && maxScanBytes in 1..64L*1024*1024)
    }
}

data class HistorySearchHit(
    val session:HistorySessionRef,
    val logKind:HistoryLogKind,
    val lineNumber:Long,
    val direction:HistoryDirection,
    val sanitizedText:String,
    val observedUtc:Instant?=null
) {
    init { require(lineNumber>0 && sanitizedText.length<=8192) }
}

data class HistoryExportOptions(
    val sessions:Set<HistorySessionRef>,
    val format:HistoryExportFormat=HistoryExportFormat.ZIP,
    val logKinds:Set<HistoryLogKind> = setOf(HistoryLogKind.COMPLETE_SESSION,HistoryLogKind.ERRORS),
    val includeProfiles:Boolean=true,
    val includeSessionMetadata:Boolean=true,
    val includeDumpManifests:Boolean=true,
    val includeRawBinary:Boolean=false,
    val maxBundleBytes:Long=16L*1024*1024
) {
    init {
        require(sessions.size in 1..100)
        require(maxBundleBytes in 1..64L*1024*1024)
        // Raw captures cannot be guaranteed credential-free. Reserved for a separate future workflow.
        require(!includeRawBinary) { "Raw binary is not supported in safe diagnostic exports" }
    }
}

data class HistoryExportPreviewEntry(
    val session:HistorySessionRef,
    val kind:HistoryExportKind,
    val archiveName:String,
    val byteCount:Long,
    val sha256:String
) {
    init {
        require(kind!=HistoryExportKind.RAW_BINARY)
        require(archiveName.length in 1..512 && archiveName.split('/').all {
            it.matches(Regex("[A-Za-z0-9_.-]{1,128}")) && it!="." && it!=".."
        })
        require(byteCount in 0..64L*1024*1024)
        require(sha256.matches(Regex("[0-9a-fA-F]{64}")))
    }
}

/** Preview describes sanitized staged bytes, not permission to share or a guarantee of anonymity. */
data class HistoryExportPreview(
    val previewId:UUID,
    val createdUtc:Instant,
    val options:HistoryExportOptions,
    val entries:List<HistoryExportPreviewEntry>,
    val exclusions:List<String> = emptyList(),
    val warnings:List<String> = emptyList(),
    val state:HistoryPreviewState=HistoryPreviewState.BLOCKED
) {
    val totalBytes:Long get()=entries.sumOf { it.byteCount }
    init {
        require(entries.size<=2000 && entries.map { it.archiveName }.distinct().size==entries.size)
        require(entries.all { it.session in options.sessions })
        require(totalBytes<=options.maxBundleBytes)
        require(exclusions.size<=2000 && warnings.size<=2000)
        (exclusions+warnings).forEach { historyLabel(it,1024) }
        require(state!=HistoryPreviewState.READY || entries.isNotEmpty())
    }
}
