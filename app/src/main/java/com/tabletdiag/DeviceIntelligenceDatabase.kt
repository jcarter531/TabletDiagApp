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
}
