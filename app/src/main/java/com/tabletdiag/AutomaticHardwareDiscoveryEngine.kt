package com.tabletdiag

import android.hardware.usb.UsbDevice
import android.bluetooth.BluetoothGattService
import java.util.UUID

/** Passive classification only. No port opening, control transfers, GATT writes or probes. */
class AutomaticHardwareDiscoveryEngine {
    data class VerifiedSerialProfile(
        val vendorId: Int, val productId: Int,
        val downstreamFingerprint: String,
        val framing: SerialBleConnectionEngine.Framing,
        val evidence: IntelligenceEvidence
    ) {
        init {
            require(vendorId in 0..65535 && productId in 0..65535)
            require(downstreamFingerprint.matches(Regex("[a-f0-9]{64}")))
            framing.validate()
            require(evidence.tier == IntelligenceEvidenceTier.ExecutionVerified)
        }
    }

    private fun target(identity: DeviceIdentity, downstream: Boolean = false): IntelligenceTarget =
        IntelligenceTarget(identity.folderName,
            if (downstream) identity.downstreamModel else identity.model,
            if (downstream) identity.downstreamFingerprint else identity.serialFingerprint,
            IntelligenceConfidence.Observed)

    fun isKnownBridge(vid: Int, pid: Int): Boolean =
        (vid == 0x10c4 && pid == 0xea60) ||
        (vid == 0x0403 && pid in setOf(0x6001,0x6010,0x6011,0x6014,0x6015)) ||
        (vid == 0x1a86 && pid in setOf(0x7523,0x5523)) ||
        (vid == 0x067b && pid == 0x2303)

    fun inspectUsb(device: UsbDevice, identity: DeviceIdentity,
        adapterIdentity: DeviceIdentity? = null,
        profiles: List<VerifiedSerialProfile> = emptyList()): HardwareIntelligenceProfile {
        require(device.vendorId == identity.vendorId && device.productId == identity.productId)
        require(device.interfaceCount in 0..256)
        val interfaces = (0 until device.interfaceCount).map { index ->
            val i = device.getInterface(index)
            require(i.endpointCount in 0..32)
            IntelligenceUsbInterface(i.id,i.interfaceClass,i.interfaceSubclass,i.interfaceProtocol,
                (0 until i.endpointCount).map { e ->
                    val ep = i.getEndpoint(e)
                    IntelligenceEndpoint(ep.address,ep.type,ep.maxPacketSize)
                })
        }
        return classifyUsb(identity,interfaces,adapterIdentity,profiles)
    }

    /** Pure classification entry point for descriptor snapshots and JVM tests. */
    fun classifyUsb(identity: DeviceIdentity, interfaces: List<IntelligenceUsbInterface>,
        adapterIdentity: DeviceIdentity? = null,
        profiles: List<VerifiedSerialProfile> = emptyList()): HardwareIntelligenceProfile {
        require(interfaces.size <= 256 && profiles.size <= 512)
        val vid = identity.vendorId
        val pid = identity.productId
        val knownBridge = isKnownBridge(vid,pid)
        val bridge = knownBridge || identity.kind != DeviceIdentity.Kind.USB_DEVICE
        val confirmed = identity.kind == DeviceIdentity.Kind.CONFIRMED_DOWNSTREAM
        require(!confirmed || adapterIdentity != null)
        require(adapterIdentity == null || (confirmed &&
            adapterIdentity.kind == DeviceIdentity.Kind.USB_BRIDGE &&
            adapterIdentity.vendorId == vid && adapterIdentity.productId == pid &&
            adapterIdentity.serialFingerprint == identity.serialFingerprint &&
            adapterIdentity.folderName != identity.folderName))
        val transports = mutableSetOf(IntelligenceTransport.USB)
        val notes = mutableListOf<String>()
        fun bulkPair(i: IntelligenceUsbInterface): Boolean =
            i.endpoints.any { it.transferType == 2 && it.inbound } &&
            i.endpoints.any { it.transferType == 2 && !it.inbound }
        if (knownBridge && interfaces.any(::bulkPair)) transports.add(IntelligenceTransport.USB_SERIAL)
        if (!bridge) {
            if (interfaces.any { it.interfaceClass == 2 && it.subclass == 2 } &&
                interfaces.any { it.interfaceClass == 10 && bulkPair(it) })
                transports.add(IntelligenceTransport.USB_SERIAL)
            if (interfaces.any { it.interfaceClass == 255 && it.subclass == 66 && it.protocol == 1 && bulkPair(it) })
                transports.add(IntelligenceTransport.ADB)
            if (interfaces.any { it.interfaceClass == 255 && it.subclass == 66 && it.protocol == 3 && bulkPair(it) })
                transports.add(IntelligenceTransport.FASTBOOT)
        }
        if (bridge && !confirmed) notes.add("Serial adapter identified; downstream model and command protocol remain unknown.")
        if (bridge && !knownBridge) notes.add("Bridge identity supplied; driver compatibility not established by descriptors.")
        notes.add("Descriptor matches indicate candidate transports, not successful communication or authorization.")
        val framing = selectFraming(identity,profiles)
        val adapter = if (bridge) target(adapterIdentity ?: identity) else null
        return HardwareIntelligenceProfile(adapter,
            if (confirmed) target(identity,true) else null,
            if (!bridge) target(identity) else null,
            vid,pid,interfaces,transportCandidates=transports.toSet(),framing=framing,limitations=notes.toList())
    }

    /** A bridge VID/PID alone never determines downstream baud or framing. */
    fun selectFraming(identity: DeviceIdentity,
        profiles: List<VerifiedSerialProfile>): IntelligenceFraming {
        require(profiles.size <= 512)
        val fingerprint = identity.downstreamFingerprint
        val matches = if (identity.kind == DeviceIdentity.Kind.CONFIRMED_DOWNSTREAM &&
            identity.stable && fingerprint != null) profiles.filter {
            it.vendorId == identity.vendorId && it.productId == identity.productId &&
                it.downstreamFingerprint == fingerprint
        } else emptyList()
        if (matches.isNotEmpty() && matches.map { it.framing }.distinct().size == 1)
            return IntelligenceFraming(matches.first().framing,IntelligenceConfidence.Verified,
                matches.map { it.evidence }.distinct().take(64),
                listOf("Previously verified profile; current attachment communication is not yet verified."))
        return IntelligenceFraming(null,IntelligenceConfidence.Unknown,limitations=listOf(
            if (matches.isNotEmpty()) "Conflicting verified framing profiles; automatic selection withheld."
            else "Baud, parity, data bits and stop bits cannot be inferred from USB descriptors or BLE UUIDs.",
            "No automatic transmission or baud sweep performed."))
    }

    /** Inspect already discovered GATT metadata; does not initiate service discovery. */
    fun inspectBle(identity: DeviceIdentity, services: List<BluetoothGattService>): HardwareIntelligenceProfile {
        require(services.size <= 128)
        return classifyBle(identity,services.map { service ->
            require(service.characteristics.size <= 128)
            IntelligenceGattService(service.uuid,service.characteristics.map {
                IntelligenceGattCharacteristic(it.uuid,it.properties)
            })
        })
    }

    fun classifyBle(identity: DeviceIdentity, services: List<IntelligenceGattService>): HardwareIntelligenceProfile {
        require(identity.kind == DeviceIdentity.Kind.USB_DEVICE && services.size <= 128)
        val nordic = services.any { service ->
            service.uuid == SerialBleConnectionEngine.SERVICE &&
                service.characteristics.any { it.uuid == SerialBleConnectionEngine.RX && it.properties and 0x08 != 0 } &&
                service.characteristics.any { it.uuid == SerialBleConnectionEngine.TX && it.properties and 0x10 != 0 }
        }
        return HardwareIntelligenceProfile(null,null,target(identity),null,null,
            gattServices=services.toList(),
            transportCandidates=if (nordic) setOf(IntelligenceTransport.BLE) else emptySet(),
            limitations=listOf(
                if (nordic) "Nordic UART candidate; CCCD, notification readiness and authorization require existing transport checks."
                else "No supported Nordic UART characteristic pair identified.",
                "GATT metadata does not establish downstream identity, command semantics or serial framing."))
    }
}
