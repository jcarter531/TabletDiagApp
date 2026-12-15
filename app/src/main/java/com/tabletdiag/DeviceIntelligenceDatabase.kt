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
    data class Snapshot(val record: DeviceIntelligenceRecord, val firmwareVersion: String?)
    companion object { private const val MAX_BYTES = 4 * 1024 * 1024 }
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
    private fun validateVersion(version: String?) {
        require(version == null || (version.length in 1..128 && version.none { it.isISOControl() }))
    }
    @Synchronized fun save(identity: DeviceIdentity, snapshot: Snapshot): File {
        val r = snapshot.record
        require(r.deviceFolder == identity.folderName)
        validateVersion(snapshot.firmwareVersion)
        val bytes = JSONObject().put("schemaVersion",r.schemaVersion).put("deviceFolder",r.deviceFolder)
            .put("firmwareVersion",snapshot.firmwareVersion).put("firmwareSha256",r.firmwareSha256)
            .put("updatedAt",r.updatedAt.toString()).put("hardware",hardware(r.hardware))
            .put("operations",JSONArray(r.operations.map { operation(it) })).toString().toByteArray(Charsets.UTF_8)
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
        return Snapshot(DeviceIntelligenceRecord(identity.folderName,j.optional("firmwareSha256"),
            hardware(j.getJSONObject("hardware")),j.getJSONArray("operations").items(512) { operation(it) },
            Instant.parse(j.getString("updatedAt"))),version)
    }
    /** Call with freshly observed firmware metadata; missing evidence fails closed. */
    @Synchronized fun reconcile(identity: DeviceIdentity, observedVersion: String?,
        observedSha256: String?, now: Instant = Instant.now()): Snapshot? {
        validateVersion(observedVersion)
        require(observedSha256 == null || observedSha256.matches(Regex("[a-f0-9]{64}")))
        val old = load(identity) ?: return null
        val changed = observedVersion == null || observedVersion != old.firmwareVersion ||
            observedSha256 == null || observedSha256 != old.record.firmwareSha256
        var record = old.record.forFirmware(observedSha256,now)
        if(changed) record = record.copy(
            operations=record.operations.map { it.copy(needsRevalidation=true) },
            hardware=record.hardware.copy(framing=IntelligenceFraming(null,IntelligenceConfidence.Unknown,
                limitations=listOf("Firmware changed or could not be verified; framing requires revalidation."))))
        return Snapshot(record,observedVersion).also { save(identity,it) }
    }
}
