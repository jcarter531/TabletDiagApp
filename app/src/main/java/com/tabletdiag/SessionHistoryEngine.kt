package com.tabletdiag

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.json.JSONObject

/** Read-only history index. Never opens hardware or changes original records. */
class SessionHistoryEngine(root:File, additionalRoots:List<File> = emptyList()) {
    /** Explicit app-private storage roots only; never discover arbitrary external paths. */
    private val bases=(listOf(root)+additionalRoots).map { File(it,"hardware-logs").absoluteFile }.distinct()
    private val folderPattern=Regex("[A-Za-z0-9_-]{1,128}")
    private val dated=Regex("(\\d{2}-\\d{2}-\\d{2})_UTC\\+0000_([0-9a-fA-F-]{36})")
    private val dayPattern=Regex("\\d{4}-\\d{2}-\\d{2}")
    private val logNames=mapOf(HistoryLogKind.COMPLETE_SESSION to "Complete_Session.txt",
        HistoryLogKind.OPERATIONS to "Operations.txt",HistoryLogKind.ERRORS to "Errors.txt")
    private fun safe(f:File):Boolean = runCatching {
        val p=f.absoluteFile.toPath().normalize()
        if(bases.none { p.startsWith(it.toPath()) } || f.absoluteFile.toPath()!=p || f.canonicalFile!=f.absoluteFile) return@runCatching false
        var current:java.nio.file.Path?=p
        while(current!=null) {
            if(Files.isSymbolicLink(current)) return@runCatching false
            current=current.parent
        }
        true
    }.getOrDefault(false)
    private fun children(f:File):List<File> =
        if(safe(f) && f.isDirectory) f.listFiles().orEmpty().asSequence().filter(::safe).take(10000).toList().sortedBy { it.name } else emptyList()
    private fun regular(f:File)=safe(f) && Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS)
    private fun json(f:File):JSONObject?=runCatching {
        if(!regular(f) || f.length()>65536) return@runCatching null
        f.inputStream().use { input ->
            val bytes=input.readHistoryBounded(65537)
            require(bytes.size<=65536)
            JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }.getOrNull()
    private fun str(j:JSONObject?,key:String):String? =
        (j?.opt(key) as? String)?.takeIf { it.length<=256 && it.none { c->c.isISOControl() } }
    private fun time(j:JSONObject?,key:String)=runCatching { Instant.parse(str(j,key)) }.getOrNull()
    private fun uuid(s:String)=runCatching { UUID.fromString(s).takeIf { it.toString().equals(s,true) } }.getOrNull()
    private fun kind(folder:String,j:JSONObject?):HistoryDeviceKind=when {
        folder in setOf("Tablet_Host_Root","Tablet_Host_Native")->HistoryDeviceKind.TABLET_HOST
        folder.matches(Regex("[0-9a-f]{64}"))->HistoryDeviceKind.LEGACY
        else->runCatching { HistoryDeviceKind.valueOf(str(j,"kind").orEmpty()) }.getOrDefault(HistoryDeviceKind.UNKNOWN)
    }
    private fun profileDirectories()=bases.flatMap { children(it) }.filter { it.isDirectory && folderPattern.matches(it.name) }
    private fun profile(d:File):HistoryDeviceProfile? {
        if(!safe(d)) return null
        val j=json(File(d,"Device_Profile.json"))?.takeIf { str(it,"deviceFolder")==d.name }
        return runCatching { HistoryDeviceProfile(d.name,kind(d.name,j),str(j,"model"),
            (j?.opt("vendorId") as? Int),(j?.opt("productId") as? Int),j?.opt("stable") as? Boolean,
            time(j,"firstDetectedUtc"),time(j,"lastConnectedUtc"),str(j,"downstreamModel"),str(j,"firmwareVersion")) }.getOrNull()
    }
    fun profiles():List<HistoryDeviceProfile> = profileDirectories().mapNotNull(::profile)
        .groupBy { it.deviceFolder }.values.map { group ->
            // Conflicting metadata is not merged or used to establish identity.
            if(group.distinct().size==1) group.first()
            else HistoryDeviceProfile(group.first().deviceFolder,kind(group.first().deviceFolder,null))
        }.sortedBy { it.deviceFolder }

    private fun connectionType(folder:String,j:JSONObject?):String? {
        val recorded=str(j,"connectionType")?.takeIf { it.length<=64 }
        if(recorded!=null && recorded!="UNKNOWN") return recorded
        return when(folder) {
            "Tablet_Host_Root" -> "HOST_ROOT"
            "Tablet_Host_Native" -> "HOST_NATIVE"
            else -> recorded
        }
    }
    private data class Located(val entry:HistorySessionEntry,val dir:File)
    private fun located():List<Located> {
        val result=mutableListOf<Located>()
        for(device in profileDirectories()) {
            val profile=profile(device) ?: continue
            fun add(dir:File,id:UUID,layout:HistorySessionLayout,start:Instant?) {
                val ref=HistorySessionRef(profile.deviceFolder,id)
                val j=json(File(dir,"Session_Metadata.json"))?.takeIf {
                    str(it,"deviceFolder")==ref.deviceFolder && str(it,"sessionId")==id.toString()
                }
                val began=time(j,"startedUtc") ?: start
                val ended=time(j,"endedUtc")?.takeIf { began==null || !it.isBefore(began) }
                val logs=logNames.filterValues { regular(File(dir,it)) }.keys.toMutableSet()
                if(diagnosticFiles(dir).isNotEmpty()) logs.add(HistoryLogKind.DIAGNOSTICS)
                if(!safe(dir)) return
                result.add(Located(HistorySessionEntry(ref,layout,profile.kind,began,ended,connectionType(profile.deviceFolder,j),logs,
                    manifestFiles(dir).size,j!=null),dir))
            }
            for(d in children(device).filter { it.isDirectory }) {
                val legacy=uuid(d.name)
                if(legacy!=null) add(d,legacy,HistorySessionLayout.LEGACY,null)
                else if(dayPattern.matches(d.name)) for(s in children(d).filter { it.isDirectory }) {
                    val match=dated.matchEntire(s.name) ?: continue
                    val id=uuid(match.groupValues[2]) ?: continue
                    val start=runCatching { LocalDateTime.parse(d.name+"T"+match.groupValues[1],
                        DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH-mm-ss").withResolverStyle(java.time.format.ResolverStyle.STRICT)).toInstant(ZoneOffset.UTC) }.getOrNull() ?: continue
                    add(s,id,HistorySessionLayout.DATED,start)
                }
            }
        }
        // Ambiguous references are not silently merged.
        return result.groupBy { it.entry.ref }.values.filter { it.size==1 }.map { it.single() }
            .sortedByDescending { it.entry.startedUtc ?: Instant.MIN }
    }
    fun sessions(deviceFolder:String?=null):List<HistorySessionEntry> {
        require(deviceFolder==null || folderPattern.matches(deviceFolder))
        return located().map { it.entry }.filter { deviceFolder==null || it.ref.deviceFolder==deviceFolder }
    }
    private fun manifestFiles(dir:File)=listOf("Firmware_Dumps","Memory_Dumps").flatMap { children(File(dir,it)) }
        .filter { regular(it) && it.name.matches(Regex("[0-9a-fA-F-]{36}_metadata\\.json")) }
    private fun diagnosticFiles(dir:File)=children(File(dir,"Diagnostics")).filter { regular(it) && it.name.endsWith(".txt",true) }
    fun dumps(ref:HistorySessionRef):List<HistoryDumpSummary> {
        val dir=located().singleOrNull { it.entry.ref==ref }?.dir ?: return emptyList()
        return manifestFiles(dir).mapNotNull { f -> runCatching {
            val j=json(f) ?: error("Invalid manifest")
            require(str(j,"deviceFolder")==ref.deviceFolder && str(j,"sessionId")==ref.sessionId.toString())
            val id=uuid(j.getString("dumpId")) ?: error("Invalid ID")
            require(f.name==id.toString()+"_metadata.json")
            HistoryDumpSummary(ref,id,DumpKind.valueOf(j.getString("kind")),MemorySource.valueOf(j.getString("source")),
                DumpStatus.valueOf(j.getString("status")),DumpVerification.valueOf(j.getString("verification")),
                j.getLong("requestedBytes"),j.getLong("actualBytes"),j.getLong("offset"),
                str(j.optJSONObject("captureChecksum"),"sha256"),str(j.optJSONObject("readbackChecksum"),"sha256"),
                time(j,"startedAtUtc"),time(j,"endedAtUtc"))
        }.getOrNull() }
    }
    /** Conservative allowlist: arbitrary payload text, HEX, diagnostic content and
     * free-form messages are withheld, including fragments spanning multiple events.
     * No attempt is made to reconstruct secrets. */
    fun sanitizeForExport(text:String):String {
        val stamp=Regex("^([0-9T:.Z+\\-]{10,40}) mono_ns=(-?\\d{1,20})(?: (TX|RX) count=(\\d{1,10}))?.*$")
        return text.lineSequence().take(100000).joinToString("\n") { line ->
            val m=stamp.matchEntire(line)
            val instant=m?.groupValues?.get(1)?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if(m==null || instant==null) "[REDACTED EVENT]"
            else instant.toString()+" mono_ns="+m.groupValues[2]+
                (if(m.groupValues[3].isNotEmpty()) " "+m.groupValues[3]+" count="+m.groupValues[4] else "")+" [REDACTED CONTENT]"
        }
    }
    /** Search original text locally; returned snippets are conservative sanitized summaries. */
    fun search(query:HistorySearchQuery):List<HistorySearchHit> {
        var remaining=query.maxScanBytes
        val hits=mutableListOf<HistorySearchHit>()
        for(item in located()) {
            val ref=item.entry.ref
            if(query.deviceFolder!=null && ref.deviceFolder!=query.deviceFolder || query.session!=null && ref!=query.session) continue
            for(k in query.logKinds) {
                val files=if(k==HistoryLogKind.DIAGNOSTICS) diagnosticFiles(item.dir) else listOfNotNull(logNames[k]?.let { File(item.dir,it) }).filter(::regular)
                for(f in files) {
                    if(remaining<=0 || hits.size>=query.maxResults) return hits
                    val limit=minOf(remaining,f.length()).toInt()
                    val bytes=f.inputStream().use { it.readHistoryBounded(limit) }
                    remaining-=bytes.size
                    val text=bytes.toString(Charsets.UTF_8)
                    for((i,line) in text.lineSequence().withIndex()) {
                        if(hits.size>=query.maxResults) return hits
                        if(!line.contains(query.text,ignoreCase=!query.caseSensitive)) continue
                        val observed=runCatching { Instant.parse(line.substringBefore(' ')) }.getOrNull()
                        val direction=when {
                            Regex("^\\S+ mono_ns=-?\\d+ TX count=").containsMatchIn(line)->HistoryDirection.TX
                            Regex("^\\S+ mono_ns=-?\\d+ RX count=").containsMatchIn(line)->HistoryDirection.RX
                            else->HistoryDirection.EVENT
                        }
                        if(direction !in query.directions) continue
                        if(query.fromUtc!=null && (observed==null || observed.isBefore(query.fromUtc))) continue
                        if(query.throughUtc!=null && (observed==null || observed.isAfter(query.throughUtc))) continue
                        hits.add(HistorySearchHit(ref,k,i.toLong()+1,direction,sanitizeForExport(line).take(8192),observed))
                    }
                }
            }
        }
        return hits
    }
    /** Only explicitly selected text logs are eligible. Raw dumps and raw TX/RX
     * are never read by this export source. Bundle staging/preview is separate. */
    fun sanitizedLogs(ref:HistorySessionRef,kinds:Set<HistoryLogKind>,maxBytes:Int=8*1024*1024):Map<String,String> {
        require(maxBytes in 1..16*1024*1024)
        val dir=located().singleOrNull { it.entry.ref==ref }?.dir ?: return emptyMap()
        var remaining=maxBytes
        val result=linkedMapOf<String,String>()
        for(k in kinds) {
            val name=logNames[k] ?: continue
            val f=File(dir,name)
            if(!regular(f)) continue
            require(f.length()<=remaining)
            val bytes=f.inputStream().use { it.readHistoryBounded(remaining+1) }
            require(bytes.size<=remaining)
            remaining-=bytes.size
            result[name]=sanitizeForExport(bytes.toString(Charsets.UTF_8))
        }
        return result
    }
}


// Android API 26-compatible equivalent of InputStream.readNBytes(int).
private fun java.io.InputStream.readHistoryBounded(limit: Int): ByteArray {
    require(limit >= 0)
    val output = java.io.ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(minOf(limit, 8192))
    var remaining = limit
    while (remaining > 0) {
        val count = read(buffer, 0, minOf(buffer.size, remaining))
        if (count < 0) break
        if (count == 0) {
            val single = read()
            if (single < 0) break
            output.write(single)
            remaining--
        } else {
            output.write(buffer, 0, count)
            remaining -= count
        }
    }
    return output.toByteArray()
}
