package com.tabletdiag

import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.LinkOption
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock

/** Private offline metadata. Reloaded evidence never grants hardware authorization. */
class DeviceIntelligenceDatabase(private val root: File) {
    /** Historical definition only. No tokens, live target addresses or execution grants. */
    data class StoredTemplate(
        val selection: DynamicDeviceControlInterface.Selection,
        val template: VerifiedOperationRegistry.Template
    ) {
        val requiresCurrentSessionRevalidation: Boolean get() = true
    }
    data class Snapshot(val record: DeviceIntelligenceRecord, val firmwareVersion: String?,
        val templates: List<StoredTemplate> = emptyList())
    companion object { private const val MAX_BYTES = 4 * 1024 * 1024; private const val TEMPLATE_SCHEMA = 1 }
    private fun JSONObject.optional(key: String): String? = if (isNull(key)) null else getString(key)
    private fun <T> JSONArray.items(max: Int, decode: (JSONObject)->T): List<T> {
        require(length() <= max)
        return (0 until length()).map { decode(getJSONObject(it)) }
    }
    private fun JSONArray.strings(max: Int): List<String> {
        require(length() <= max)
        return (0 until length()).map { getString(it).also { s -> require(s.length <= 512) } }
    }
    private fun directory(identity: DeviceIdentity): File {
        require(identity.folderName.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val base = root.canonicalFile
        require(base.isDirectory || base.mkdirs())
        val folder = File(base,identity.folderName)
        require(!Files.isSymbolicLink(folder.toPath()))
        require(folder.isDirectory || folder.mkdir())
        require(folder.canonicalFile.parentFile == base)
        return folder
    }
    private fun target(identity: DeviceIdentity): File = File(directory(identity),DeviceIntelligenceRecord.FILE_NAME).also {
        require(!Files.isSymbolicLink(it.toPath()))
        require(!it.exists() || Files.isRegularFile(it.toPath(),LinkOption.NOFOLLOW_LINKS))
    }
    private fun evidence(e: IntelligenceEvidence) = JSONObject()
        .put("tier",e.tier.name).put("source",e.source)
        .put("observedAt",e.observedAt?.toString()).put("sessionId",e.sessionId?.toString())
        .put("firmwareSha256",e.firmwareSha256).put("sourceOffset",e.sourceOffset)
        .put("responseSha256",e.responseSha256)
    private fun evidence(j: JSONObject) = IntelligenceEvidence(
        IntelligenceEvidenceTier.valueOf(j.getString("tier")),j.getString("source"),
        j.optional("observedAt")?.let { Instant.parse(it) },
        j.optional("sessionId")?.let { UUID.fromString(it) },j.optional("firmwareSha256"),
        if(j.isNull("sourceOffset")) null else j.getLong("sourceOffset"),j.optional("responseSha256"))
    private fun identity(t: IntelligenceTarget?) = t?.let { JSONObject()
        .put("storageFolder",it.storageFolder).put("model",it.model)
        .put("fingerprint",it.fingerprint).put("confidence",it.confidence.name) }
    private fun identity(j: JSONObject?) = j?.let { IntelligenceTarget(it.getString("storageFolder"),
        it.optional("model"),it.optional("fingerprint"),IntelligenceConfidence.valueOf(it.getString("confidence"))) }
    private fun runtime(r: VerifiedRuntimeIdentity) = JSONObject()
        .put("targetModel",r.targetModel).put("firmwareVersion",r.firmwareVersion)
        .put("serialOrNodeFingerprint",r.serialOrNodeFingerprint)
        .put("verifiedAt",r.verifiedAt.toString()).put("sessionId",r.sessionId.toString())
    private fun runtime(j: JSONObject) = VerifiedRuntimeIdentity(
        j.getString("targetModel"),j.getString("firmwareVersion"),
        j.getString("serialOrNodeFingerprint"),Instant.parse(j.getString("verifiedAt")),
        UUID.fromString(j.getString("sessionId")))
    private fun sameRuntime(a: VerifiedRuntimeIdentity?, b: VerifiedRuntimeIdentity?): Boolean =
        a != null && b != null && a.targetModel == b.targetModel &&
            a.firmwareVersion == b.firmwareVersion &&
            a.serialOrNodeFingerprint == b.serialOrNodeFingerprint
    private fun framing(f: IntelligenceFraming) = JSONObject()
        .put("settings",f.framing?.let { JSONObject().put("baud",it.baud).put("bits",it.bits)
            .put("parity",it.parity.name).put("stops",it.stops) })
        .put("confidence",f.confidence.name).put("evidence",JSONArray(f.evidence.map { evidence(it) }))
        .put("limitations",JSONArray(f.limitations))
    private fun framing(j: JSONObject) = IntelligenceFraming(j.optJSONObject("settings")?.let {
        SerialBleConnectionEngine.Framing(it.getInt("baud"),it.getInt("bits"),
            SerialBleConnectionEngine.Parity.valueOf(it.getString("parity")),it.getInt("stops"))
    },IntelligenceConfidence.valueOf(j.getString("confidence")),
        j.getJSONArray("evidence").items(64) { evidence(it) },j.getJSONArray("limitations").strings(32))
    private fun hardware(h: HardwareIntelligenceProfile) = JSONObject()
        .put("adapter",identity(h.adapter)).put("downstream",identity(h.downstream))
        .put("directDevice",identity(h.directDevice)).put("vendorId",h.vendorId).put("productId",h.productId)
        .put("usbInterfaces",JSONArray(h.usbInterfaces.map { i -> JSONObject().put("id",i.id)
            .put("class",i.interfaceClass).put("subclass",i.subclass).put("protocol",i.protocol)
            .put("endpoints",JSONArray(i.endpoints.map { e -> JSONObject().put("address",e.address)
                .put("type",e.transferType).put("packet",e.maxPacketSize) })) }))
        .put("gattServices",JSONArray(h.gattServices.map { s -> JSONObject().put("uuid",s.uuid.toString())
            .put("characteristics",JSONArray(s.characteristics.map { c -> JSONObject()
                .put("uuid",c.uuid.toString()).put("properties",c.properties) })) }))
        .put("transports",JSONArray(h.transportCandidates.map { it.name }))
        .put("framing",framing(h.framing)).put("limitations",JSONArray(h.limitations))
    private fun hardware(j: JSONObject) = HardwareIntelligenceProfile(
        identity(j.optJSONObject("adapter")),identity(j.optJSONObject("downstream")),identity(j.optJSONObject("directDevice")),
        if(j.isNull("vendorId")) null else j.getInt("vendorId"),if(j.isNull("productId")) null else j.getInt("productId"),
        j.getJSONArray("usbInterfaces").items(256) { i -> IntelligenceUsbInterface(i.getInt("id"),i.getInt("class"),
            i.getInt("subclass"),i.getInt("protocol"),i.getJSONArray("endpoints").items(32) { e ->
                IntelligenceEndpoint(e.getInt("address"),e.getInt("type"),e.getInt("packet")) }) },
        j.getJSONArray("gattServices").items(128) { s -> IntelligenceGattService(UUID.fromString(s.getString("uuid")),
            s.getJSONArray("characteristics").items(128) { c -> IntelligenceGattCharacteristic(
                UUID.fromString(c.getString("uuid")),c.getInt("properties")) }) },
        j.getJSONArray("transports").strings(6).map { IntelligenceTransport.valueOf(it) }.toSet(),
        framing(j.getJSONObject("framing")),j.getJSONArray("limitations").strings(32))
    private fun operation(o: IntelligenceOperation) = JSONObject()
        .put("id",o.control.operationId).put("label",o.control.label).put("description",o.control.description)
        .put("kind",o.control.kind.name).put("effect",o.control.effect.name)
        .put("choices",JSONArray(o.control.choices.map { JSONObject().put("id",it.id).put("label",it.label) }))
        .put("transport",o.transport.name).put("evidence",JSONArray(o.evidence.map { evidence(it) }))
        .put("firmwareSha256",o.firmwareSha256).put("needsRevalidation",o.needsRevalidation)
    private fun operation(j: JSONObject) = IntelligenceOperation(
        IntelligenceControlSpec(j.getString("id"),j.getString("label"),j.getString("description"),
            IntelligenceControlKind.valueOf(j.getString("kind")),IntelligenceEffect.valueOf(j.getString("effect")),
            j.getJSONArray("choices").items(128) { IntelligenceChoice(it.getString("id"),it.getString("label")) }),
        IntelligenceTransport.valueOf(j.getString("transport")),j.getJSONArray("evidence").items(64) { evidence(it) },
        j.optional("firmwareSha256"),true) // Persisted records must be revalidated in the current session.
    private fun parameter(p: CommandParameter) = JSONObject()
        .put("name",p.name).put("type",p.type.name).put("required",p.required)
        .put("minimum",p.minimum).put("maximum",p.maximum).put("choices",JSONArray(p.choices))
        .put("easyEnglish",p.easyEnglish).put("originalSignature",p.originalSignature)
    private fun parameter(j: JSONObject) = CommandParameter(j.getString("name"),
        ParameterType.valueOf(j.getString("type")),j.getBoolean("required"),
        if(j.isNull("minimum")) null else j.getLong("minimum"),
        if(j.isNull("maximum")) null else j.getLong("maximum"),
        j.getJSONArray("choices").strings(128),j.getString("easyEnglish"),j.getString("originalSignature"))
    private fun commandEvidence(e: CommandEvidence) = JSONObject()
        .put("tier",e.tier.name).put("source",e.source).put("observedAt",e.observedAtUtc?.toString())
        .put("sessionId",e.sessionId?.toString()).put("responseDigest",e.responseDigest)
    private fun commandEvidence(j: JSONObject) = CommandEvidence(EvidenceTier.valueOf(j.getString("tier")),
        j.getString("source"),j.optional("observedAt")?.let { Instant.parse(it) },
        j.optional("sessionId")?.let { UUID.fromString(it) },j.optional("responseDigest"))
    private fun template(t: StoredTemplate): JSONObject {
        val v = t.template
        val c = v.command
        return JSONObject().put("operationId",t.selection.operationId).put("choiceId",t.selection.choiceId)
            .put("requiresCurrentSessionRevalidation",true)
            .put("syntax",c.syntax).put("groupPath",JSONArray(c.groupPath))
            .put("easyEnglish",c.easyEnglish).put("effect",c.effect.name).put("transport",c.transport.name)
            .put("parameterRules",JSONArray(c.parameters.map { parameter(it) }))
            .put("parameterMappings",JSONObject(v.parameters))
            .put("commandEvidence",JSONArray(c.evidence.map { commandEvidence(it) }))
            .put("evidence",evidence(v.evidence)).put("lineEnding",v.lineEnding.name)
            .put("framing",v.framing?.let { JSONObject().put("baud",it.baud).put("bits",it.bits)
                .put("parity",it.parity.name).put("stops",it.stops) })
    }
    private fun template(j: JSONObject): StoredTemplate {
        val command = DiscoveredCommand(j.getString("syntax"),j.getJSONArray("groupPath").strings(8),
            j.getJSONArray("parameterRules").items(32) { parameter(it) },j.getString("easyEnglish"),
            CommandEffect.valueOf(j.getString("effect")),
            j.getJSONArray("commandEvidence").items(64) { commandEvidence(it) },
            DiscoveryTransport.valueOf(j.getString("transport")))
        val mappings = j.getJSONObject("parameterMappings")
        require(mappings.length() <= 32)
        val values = mappings.keys().asSequence().associateWith { mappings.getString(it) }
        val settings = j.optJSONObject("framing")?.let {
            SerialBleConnectionEngine.Framing(it.getInt("baud"),it.getInt("bits"),
                SerialBleConnectionEngine.Parity.valueOf(it.getString("parity")),it.getInt("stops"))
        }
        return StoredTemplate(DynamicDeviceControlInterface.Selection(j.getString("operationId"),j.optional("choiceId")),
            VerifiedOperationRegistry.Template(command,values,CommandLineEnding.valueOf(j.getString("lineEnding")),
                settings,evidence(j.getJSONObject("evidence"))))
    }
    private fun validateTemplates(record: DeviceIntelligenceRecord, templates: List<StoredTemplate>) {
        require(templates.size <= 4096 && templates.map { it.selection }.distinct().size == templates.size)
        val formatter = CommandCenterEngine()
        for (stored in templates) {
            val v = stored.template
            val c = v.command
            val op = record.operations.single { it.control.operationId == stored.selection.operationId }
            val digest = record.firmwareSha256
            require(digest != null || record.runtimeIdentity != null)
            if (digest == null) require(v.evidence.sessionId == record.runtimeIdentity?.sessionId)
            require(op.firmwareSha256 == digest && v.evidence.firmwareSha256 == digest &&
                v.evidence in op.evidence && v.evidence.tier == IntelligenceEvidenceTier.ExecutionVerified)
            require(c.evidence.any { it.tier == EvidenceTier.EXECUTION_VERIFIED &&
                it.sessionId == v.evidence.sessionId && it.responseDigest == v.evidence.responseSha256 })
            require(when(op.control.effect) {
                IntelligenceEffect.READ_ONLY -> c.effect == CommandEffect.READ
                IntelligenceEffect.MODIFICATION -> c.effect == CommandEffect.WRITE
                IntelligenceEffect.UNKNOWN -> false
            })
            require(if(op.control.kind == IntelligenceControlKind.BUTTON) stored.selection.choiceId == null
                else op.control.choices.any { it.id == stored.selection.choiceId })
            require(when(op.transport) {
                IntelligenceTransport.USB_SERIAL -> c.transport == DiscoveryTransport.USB_SERIAL &&
                    v.framing != null && v.framing == record.hardware.framing.framing &&
                    record.hardware.framing.confidence == IntelligenceConfidence.Verified
                IntelligenceTransport.BLE -> c.transport == DiscoveryTransport.BLE_UART && v.framing == null
                else -> false
            })
            v.framing?.validate()
            require(v.parameters.keys == c.parameters.map { it.name }.toSet())
            require(c.parameters.none { it.type == ParameterType.UNKNOWN })
            val inputs = c.parameters.map { formatter.validate(it,v.parameters.getValue(it.name)) }
            require(inputs.all { it.state == CommandInputState.VALID && it.value.isNotEmpty() })
            formatter.preview(CommandCenterSelection(c,inputs,lineEnding=v.lineEnding))
        }
    }
    private fun validateVersion(version: String?) {
        require(version == null || (version.length in 1..128 && version.none { it.isISOControl() }))
    }
    @Synchronized fun save(identity: DeviceIdentity, snapshot: Snapshot): File {
        val r = snapshot.record
        require(r.deviceFolder == identity.folderName)
        validateVersion(snapshot.firmwareVersion)
        validateTemplates(r,snapshot.templates)
        val bytes = JSONObject().put("schemaVersion",r.schemaVersion).put("deviceFolder",r.deviceFolder)
            .put("firmwareVersion",snapshot.firmwareVersion).put("firmwareSha256",r.firmwareSha256)
            .put("runtimeIdentity",r.runtimeIdentity?.let { runtime(it) })
            .put("updatedAt",r.updatedAt.toString()).put("hardware",hardware(r.hardware))
            .put("operations",JSONArray(r.operations.map { operation(it) }))
            .put("templateSchemaVersion",TEMPLATE_SCHEMA)
            .put("verifiedTemplates",JSONArray(snapshot.templates.map { template(it) })).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        val dest = target(identity)
        val tmp = File.createTempFile("intelligence-",".tmp",dest.parentFile)
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
        return dest
    }
    @Synchronized fun load(identity: DeviceIdentity): Snapshot? {
        val file = target(identity)
        if (!file.exists()) return null
        val bytes = file.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while(true) {
                val n = input.read(buffer)
                if(n < 0) break
                require(n > 0 && n <= MAX_BYTES-out.size())
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
        val j = JSONObject(bytes.toString(Charsets.UTF_8))
        require(j.getInt("schemaVersion") == DeviceIntelligenceRecord.CURRENT_SCHEMA)
        require(j.getString("deviceFolder") == identity.folderName)
        val version = j.optional("firmwareVersion")
        validateVersion(version)
        val record = DeviceIntelligenceRecord(identity.folderName,j.optional("firmwareSha256"),
            hardware(j.getJSONObject("hardware")),j.getJSONArray("operations").items(512) { operation(it) },
            Instant.parse(j.getString("updatedAt")),
            runtimeIdentity=j.optJSONObject("runtimeIdentity")?.let { runtime(it) })
        val templates = if(j.has("templateSchemaVersion")) {
            require(j.getInt("templateSchemaVersion") == TEMPLATE_SCHEMA)
            j.getJSONArray("verifiedTemplates").items(4096) { template(it) }
        } else {
            require(!j.has("verifiedTemplates"))
            emptyList()
        }
        validateTemplates(record,templates)
        return Snapshot(record,version,templates)
    }
    /** Call with freshly observed firmware metadata; missing evidence fails closed. */
    @Synchronized fun reconcile(identity: DeviceIdentity, observedVersion: String?,
        observedSha256: String?, now: Instant = Instant.now(),
        observedRuntime: VerifiedRuntimeIdentity? = null): Snapshot? {
        validateVersion(observedVersion)
        require(observedSha256 == null || observedSha256.matches(Regex("[a-f0-9]{64}")))
        val old = load(identity) ?: return null
        val runtimeChanged = if (old.record.runtimeIdentity != null || observedRuntime != null)
            !sameRuntime(old.record.runtimeIdentity,observedRuntime) else false
        val changed = runtimeChanged || observedVersion != old.firmwareVersion ||
            observedSha256 != old.record.firmwareSha256 ||
            (observedRuntime == null && (observedVersion == null || observedSha256 == null))
        // Retained templates are historical: their evidence belongs to the original session.
        val retainedRuntime = if (!changed) old.record.runtimeIdentity ?: observedRuntime else observedRuntime
        var record = old.record.forFirmware(observedSha256,now).copy(runtimeIdentity=retainedRuntime,
            operations=old.record.operations.map { it.copy(needsRevalidation=true) })
        if(changed) record = record.copy(
            operations=record.operations.map { it.copy(needsRevalidation=true) },
            hardware=record.hardware.copy(framing=IntelligenceFraming(null,IntelligenceConfidence.Unknown,
                limitations=listOf("Firmware changed or could not be verified; framing requires revalidation."))))
        return Snapshot(record,observedVersion,if(changed) emptyList() else old.templates).also { save(identity,it) }
    }

    // Separate v3 store: legacy per-device files and their API remain unchanged.
    private val offlineMutex = kotlinx.coroutines.sync.Mutex()
    private val offlineRecords = LinkedHashMap<String, DeviceFingerprintRecord>()
    private var quarantined = 0
    private var loadedOffline = false
    private var offlineBlocked = false
    private var activeProfile: SessionRevalidatedProfile? = null
    private var currentSession: CentralSessionSnapshot? = null
    private var currentEpoch = -1L
    private val offlineState = kotlinx.coroutines.flow.MutableStateFlow(
        OfflineIntelligenceSnapshot(emptyList(),null,0,3,System.currentTimeMillis()))
    val intelligenceSnapshot: kotlinx.coroutines.flow.StateFlow<OfflineIntelligenceSnapshot> = offlineState.asStateFlow()
    private val offlineLimit = 5 * 1024 * 1024
    private val offlineCountLimit = 500

    private fun publishOffline() {
        offlineState.value = OfflineIntelligenceSnapshot(offlineRecords.values.toList(),activeProfile,
            quarantined,OFFLINE_INTELLIGENCE_SCHEMA_VERSION,System.currentTimeMillis())
    }
    private fun offlineFile(): File {
        val base=root.canonicalFile
        require(base.isDirectory || base.mkdirs())
        return File(base,"Offline_Intelligence_v3.json").also {
            require(!Files.isSymbolicLink(it.toPath()))
            require(!it.exists() || Files.isRegularFile(it.toPath(),LinkOption.NOFOLLOW_LINKS))
        }
    }
    private fun encodeFingerprint(r:DeviceFingerprintRecord)=JSONObject()
        .put("fingerprintId",r.fingerprintId).put("schemaVersion",r.schemaVersion)
        .put("vidPid",r.vidPid).put("adapterIdentity",r.adapterIdentity)
        .put("downstreamTargetFamily",r.downstreamTargetFamily).put("firmwareVersion",r.firmwareVersion)
        .put("verifiedProtocolName",r.verifiedProtocolName).put("candidateFraming",r.candidateFraming)
        .put("verifiedFraming",r.verifiedFraming).put("verifiedCommandIds",JSONArray(r.verifiedCommandIds.sorted()))
        .put("capabilities",JSONArray(r.capabilities.sorted())).put("knownErrorSignatures",JSONArray(r.knownErrorSignatures))
        .put("recoveryProcedures",JSONArray(r.recoveryProcedures)).put("evidenceProvenance",r.evidenceProvenance)
        .put("limitations",JSONArray(r.limitations)).put("recordSha256",r.recordSha256)
        .put("updatedEpochMs",r.updatedEpochMs).put("requiresCurrentSessionRevalidation",r.requiresCurrentSessionRevalidation)
    private fun decodeFingerprint(j:JSONObject)=DeviceFingerprintRecord(
        j.getString("fingerprintId"),j.getInt("schemaVersion"),j.optional("vidPid"),j.optional("adapterIdentity"),
        j.optional("downstreamTargetFamily"),j.optional("firmwareVersion"),j.optional("verifiedProtocolName"),
        j.optional("candidateFraming"),j.optional("verifiedFraming"),j.getJSONArray("verifiedCommandIds").strings(128).toSet(),
        j.getJSONArray("capabilities").strings(128).toSet(),j.getJSONArray("knownErrorSignatures").strings(128),
        j.getJSONArray("recoveryProcedures").strings(128),j.getString("evidenceProvenance"),
        j.getJSONArray("limitations").strings(128),j.getString("recordSha256"),j.getLong("updatedEpochMs"),
        j.getBoolean("requiresCurrentSessionRevalidation"))
    private fun boundedFingerprint(r:DeviceFingerprintRecord):Boolean {
        val scalars=listOf(r.fingerprintId,r.vidPid,r.adapterIdentity,r.downstreamTargetFamily,r.firmwareVersion,
            r.verifiedProtocolName,r.candidateFraming,r.verifiedFraming,r.evidenceProvenance)
        val lists=listOf(r.verifiedCommandIds,r.capabilities,r.knownErrorSignatures,r.recoveryProcedures,r.limitations)
        return scalars.all { it==null || (it.length<=512 && it.none { c->c.isISOControl() }) } &&
            lists.all { it.size<=128 && it.all { s->s.length<=512 && s.none { c->c.isISOControl() } } }
    }
    private fun validFingerprint(r:DeviceFingerprintRecord)=boundedFingerprint(r) &&
        r.recordSha256.matches(Regex("[a-fA-F0-9]{64}")) &&
        r.recordSha256.equals(r.computeCanonicalSha256(),ignoreCase=true)
    private fun digestOffline(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
    private fun signedFingerprint(r:DeviceFingerprintRecord):DeviceFingerprintRecord {
        val j=encodeFingerprint(r)
        j.put("recordSha256",r.computeCanonicalSha256())
        return decodeFingerprint(j)
    }
    private fun migrateFingerprint(r:DeviceFingerprintRecord):DeviceFingerprintRecord =
        signedFingerprint(DeviceFingerprintRecord(r.fingerprintId,3,r.vidPid,r.adapterIdentity,
            r.downstreamTargetFamily,r.firmwareVersion,null,r.candidateFraming,null,emptySet(),emptySet(),
            emptyList(),emptyList(),"Migrated legacy metadata; fresh evidence required",
            listOf("Legacy verification discarded"),"",r.updatedEpochMs,true))
    private fun persistOffline(records:Collection<DeviceFingerprintRecord>, quarantineCount:Int=quarantined) {
        require(!offlineBlocked && records.size<=offlineCountLimit)
        val bytes=JSONObject().put("schemaVersion",3).put("quarantinedCount",quarantineCount)
            .put("records",JSONArray(records.map { encodeFingerprint(it) })).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=offlineLimit)
        val dest=offlineFile()
        val tmp=File.createTempFile("offline-intelligence-",".tmp",dest.parentFile)
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    private fun readOfflineBounded(file:File):ByteArray = file.inputStream().use { input ->
        val out=java.io.ByteArrayOutputStream()
        val buffer=ByteArray(8192)
        while(true) {
            val n=input.read(buffer)
            if(n<0) break
            require(n>0 && n<=offlineLimit-out.size())
            out.write(buffer,0,n)
        }
        out.toByteArray()
    }
    /** Quarantine excludes invalid entries from the usable store. A malformed
     * or future-schema container is left untouched and blocks further writes.
     */
    /** A bounded, read-only check. Never load into the live cache or migrate the file. */
    internal suspend fun inspectOfflineArchive(): OfflineArchiveCheck = offlineMutex.withLock {
        try {
            val file = File(root, "Offline_Intelligence_v3.json")
            require(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(file.toPath()))
            if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                return@withLock OfflineArchiveCheck.ABSENT
            require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            val document = JSONObject(readOfflineBounded(file).toString(Charsets.UTF_8))
            require(document.getInt("schemaVersion") == 3)
            if (document.has("quarantinedCount")) require(document.getInt("quarantinedCount") == 0)
            val records = document.getJSONArray("records")
            require(records.length() <= offlineCountLimit)
            val seen = HashSet<String>()
            for (i in 0 until records.length()) {
                val entry = records.getJSONObject(i)
                require(entry.getInt("schemaVersion") == 3)
                val record = decodeFingerprint(entry)
                require(validFingerprint(record) && seen.add(record.fingerprintId))
            }
            if (seen.isEmpty()) OfflineArchiveCheck.EMPTY else OfflineArchiveCheck.VERIFIED
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { OfflineArchiveCheck.UNVERIFIED }
    }

    private fun ensureOfflineLoaded():List<IntelligenceIntegrityStatus> {
        if(loadedOffline) return emptyList()
        loadedOffline=true
        val statuses=ArrayList<IntelligenceIntegrityStatus>()
        try {
            val file=offlineFile()
            if(file.exists()) {
                val j=JSONObject(readOfflineBounded(file).toString(Charsets.UTF_8))
                if(j.getInt("schemaVersion") !in 1..3) {
                    offlineBlocked=true
                    statuses.add(IntelligenceIntegrityStatus.REJECTED_SCHEMA_UNSUPPORTED)
                } else {
                    quarantined=j.optInt("quarantinedCount",0).coerceAtLeast(0)
                    val entries=j.getJSONArray("records")
                    require(entries.length()<=offlineCountLimit)
                    for(i in 0 until entries.length()) {
                        try {
                            val entry=entries.getJSONObject(i)
                            val schema=entry.getInt("schemaVersion")
                            if(schema !in 1..3) {
                                statuses.add(IntelligenceIntegrityStatus.REJECTED_SCHEMA_UNSUPPORTED)
                                offlineBlocked=true
                                continue
                            }
                            val r=decodeFingerprint(entry)
                            require(validFingerprint(r) && r.fingerprintId !in offlineRecords)
                            val migrated=if(schema<3) migrateFingerprint(r) else r
                            offlineRecords[migrated.fingerprintId]=migrated
                            statuses.add(if(schema<3) IntelligenceIntegrityStatus.MIGRATED_LEGACY else IntelligenceIntegrityStatus.VALID_VERIFIED)
                        } catch(_:Exception) {
                            if(quarantined<Int.MAX_VALUE) quarantined++
                            statuses.add(IntelligenceIntegrityStatus.QUARANTINED_CHECKSUM_MISMATCH)
                        }
                    }
                    // Keep original bytes for forensic inspection; do not overwrite
                    // a file containing corrupt or unsupported entries.
                    if(statuses.contains(IntelligenceIntegrityStatus.QUARANTINED_CHECKSUM_MISMATCH)) offlineBlocked=true
                    if(!offlineBlocked && (j.getInt("schemaVersion")<3 ||
                        statuses.contains(IntelligenceIntegrityStatus.MIGRATED_LEGACY))) persistOffline(offlineRecords.values)
                }
            }
        } catch(_:Exception) {
            offlineRecords.clear()
            offlineBlocked=true
            if(quarantined<Int.MAX_VALUE) quarantined++
            statuses.add(IntelligenceIntegrityStatus.QUARANTINED_CHECKSUM_MISMATCH)
        }
        publishOffline()
        return statuses
    }
    suspend fun loadOfflineRecords():List<IntelligenceIntegrityStatus> = offlineMutex.withLock {
        ensureOfflineLoaded()
    }
    suspend fun saveFingerprint(record:DeviceFingerprintRecord):IntelligenceIntegrityStatus = offlineMutex.withLock {
        ensureOfflineLoaded()
        if(record.schemaVersion !in 1..3) return@withLock IntelligenceIntegrityStatus.REJECTED_SCHEMA_UNSUPPORTED
        if(!validFingerprint(record)) {
            if(quarantined<Int.MAX_VALUE) quarantined++
            publishOffline()
            return@withLock IntelligenceIntegrityStatus.QUARANTINED_CHECKSUM_MISMATCH
        }
        val r=if(record.schemaVersion<3) migrateFingerprint(record) else record
        val next=LinkedHashMap(offlineRecords)
        next[r.fingerprintId]=r
        persistOffline(next.values)
        offlineRecords.clear(); offlineRecords.putAll(next)
        activeProfile=null
        publishOffline()
        if(record.schemaVersion<3) IntelligenceIntegrityStatus.MIGRATED_LEGACY else IntelligenceIntegrityStatus.VALID_VERIFIED
    }

    /** Host must forward authoritative session and authorization epoch transitions. */
    suspend fun onOfflineSessionTransition(session:CentralSessionSnapshot,authorizationEpoch:Long):Boolean = offlineMutex.withLock {
        val old=currentSession
        if(authorizationEpoch<0 || session.generation<0 || (old!=null &&
            (session.generation<old.generation || authorizationEpoch<currentEpoch ||
                (session.generation==old.generation && (session.lastUpdatedEpochMs<old.lastUpdatedEpochMs ||
                    session.sessionId!=old.sessionId || session.targetDeviceId!=old.targetDeviceId ||
                    (old.connectionState!=CentralConnectionState.CONNECTED &&
                        old.connectionState!=CentralConnectionState.ATTACHING &&
                        session.connectionState==CentralConnectionState.CONNECTED)))))) return@withLock false
        if(old==null || old.generation!=session.generation || currentEpoch!=authorizationEpoch ||
            old.authorizationState!=session.authorizationState || session.authorizationState!=CentralAuthorizationState.ARMED ||
            session.connectionState!=CentralConnectionState.CONNECTED || session.uncertainInFlightOperationId!=null)
            activeProfile=null
        currentSession=session
        currentEpoch=authorizationEpoch
        publishOffline()
        true
    }

    /** Evidence is supplied by a trusted live backend, not derived from disk. */
    data class OfflineRevalidationEvidence(
        val fingerprintId:String,val sessionId:String,val generation:Long,val authorizationEpoch:Long,
        val targetDeviceId:String,val vidPid:String?,val adapterIdentity:String?,
        val downstreamTargetFamily:String,val firmwareVersion:String,val protocolName:String?,
        val verifiedFraming:String?,val verifiedCommandIds:Set<String>,val responseSha256:String,
        val responseStructureValidated:Boolean,val observedEpochMs:Long
    )
    suspend fun revalidateForSession(evidence:OfflineRevalidationEvidence,responseBytes:ByteArray,
        nowEpochMs:Long=System.currentTimeMillis()):SessionRevalidatedProfile? = offlineMutex.withLock {
        ensureOfflineLoaded()
        val s=currentSession ?: return@withLock null
        val r=offlineRecords[evidence.fingerprintId] ?: return@withLock null
        if(s.connectionState!=CentralConnectionState.CONNECTED || s.authorizationState!=CentralAuthorizationState.ARMED ||
            s.uncertainInFlightOperationId!=null || s.sessionId.isBlank() || s.targetDeviceId.isNullOrBlank() ||
            evidence.sessionId!=s.sessionId || evidence.generation!=s.generation || evidence.authorizationEpoch!=currentEpoch ||
            evidence.targetDeviceId!=s.targetDeviceId || !validFingerprint(r) ||
            r.downstreamTargetFamily.isNullOrBlank() || r.firmwareVersion.isNullOrBlank() ||
            r.downstreamTargetFamily!=evidence.downstreamTargetFamily || r.firmwareVersion!=evidence.firmwareVersion ||
            r.vidPid!=evidence.vidPid || r.adapterIdentity!=evidence.adapterIdentity ||
            r.verifiedProtocolName!=evidence.protocolName || r.verifiedFraming!=evidence.verifiedFraming ||
            !evidence.verifiedCommandIds.containsAll(r.verifiedCommandIds) ||
            !evidence.responseStructureValidated || responseBytes.size !in 1..65536 ||
            !digestOffline(responseBytes.copyOf()).equals(evidence.responseSha256,ignoreCase=true) ||
            evidence.observedEpochMs<0 || nowEpochMs<evidence.observedEpochMs ||
            nowEpochMs-evidence.observedEpochMs>30000) return@withLock null
        SessionRevalidatedProfile(r,s.sessionId,s.generation,currentEpoch,nowEpochMs,false).also {
            activeProfile=it
            publishOffline()
        }
    }

    /** Strict backup projection: discard all free-form and device-specific fields.
     * Keep only pseudonymous record IDs, standardized VID/PID and framing hints.
     * No raw response, command syntax, credentials or recovery text is exported.
     */
    private fun sanitizedFingerprint(r:DeviceFingerprintRecord):DeviceFingerprintRecord {
        val id=if(r.fingerprintId.matches(Regex("backup-[a-f0-9]{64}"))) r.fingerprintId
            else "backup-"+digestOffline(r.fingerprintId.toByteArray(Charsets.UTF_8))
        return signedFingerprint(DeviceFingerprintRecord(id,3,
            r.vidPid?.takeIf { it.matches(Regex("[a-fA-F0-9]{4}:[a-fA-F0-9]{4}")) },
            null,null,null,null,r.candidateFraming?.takeIf { it.matches(Regex("[0-9]{1,8} [5-8][NEOMS][12]")) },
            null,emptySet(),emptySet(),emptyList(),emptyList(),"Sanitized offline backup",
            listOf("Fresh hardware and response evidence required"),"",r.updatedEpochMs,true))
    }
    private fun backupDigest(schema:Int,epoch:Long,records:List<DeviceFingerprintRecord>):String {
        val canonical="StudioBox.Backup.v1\n"+schema+"\n"+epoch+"\ntrue\n"+
            records.map { it.computeCanonicalSha256() }.sorted().joinToString("\n")
        return digestOffline(canonical.toByteArray(Charsets.UTF_8))
    }
    suspend fun exportSanitizedBackup(exportedEpochMs:Long=System.currentTimeMillis()):IntelligenceBackupBundle = offlineMutex.withLock {
        ensureOfflineLoaded()
        val records=offlineRecords.values.map { sanitizedFingerprint(it) }.distinctBy { it.fingerprintId }
        IntelligenceBackupBundle(3,exportedEpochMs,records,backupDigest(3,exportedEpochMs,records),true)
    }
    suspend fun importValidatedBackup(bundle:IntelligenceBackupBundle):Boolean = offlineMutex.withLock {
        ensureOfflineLoaded()
        if(offlineBlocked || bundle.schemaVersion!=3 || !bundle.sanitized || bundle.records.size>offlineCountLimit ||
            bundle.records.any { it.schemaVersion!=3 || !validFingerprint(it) ||
                sanitizedFingerprint(it).computeCanonicalSha256()!=it.computeCanonicalSha256() } ||
            !backupDigest(bundle.schemaVersion,bundle.exportedEpochMs,bundle.records).equals(bundle.bundleSha256,ignoreCase=true))
            return@withLock false
        val next=LinkedHashMap(offlineRecords)
        for(r in bundle.records) {
            val existing=next[r.fingerprintId]
            if(existing==null || r.updatedEpochMs>existing.updatedEpochMs) next[r.fingerprintId]=r
        }
        if(next.size>offlineCountLimit) return@withLock false
        try { persistOffline(next.values) } catch(_:Exception) { return@withLock false }
        offlineRecords.clear(); offlineRecords.putAll(next)
        activeProfile=null
        publishOffline()
        true
    }
}

internal enum class OfflineArchiveCheck { ABSENT, EMPTY, VERIFIED, UNVERIFIED }
