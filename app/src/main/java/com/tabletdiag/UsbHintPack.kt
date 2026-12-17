package com.tabletdiag

import java.util.Locale

/** Pinned subset of the USB transport hints in DiscoveryKnowledge.json.
 * The CP210x identifier describes the adapter alone. No commands are imported. */
internal object UsbHintPack {
    private fun hint(id: String, family: String, usb: String) =
        DeclarativeDeviceProfile(id,family,setOf(usb),emptyList(),null,emptySet(),
            listOf("Transport hint only. Target identity remains unknown."))

    fun manifest() = ExtensionPackManifest("usb-hints","USB compatibility hints","1.0",1,
        listOf(
            hint("allwinner","Allwinner FEL","1F3A:EFE8"),
            hint("amlogic","Amlogic USB","1B8E:C003"),
            hint("cp210x","CP210x USB-to-UART bridge","10C4:EA60")
        ),emptyList(),emptyList(),
        "fb1ffebad5302820d1ff3e495420bc2cfff6ceea8ab90dd0876292f10eb03e9d")

    fun key(vendor: Int, product: Int): String {
        require(vendor in 0..65535 && product in 0..65535)
        return String.format(Locale.ROOT,"%04X:%04X",vendor,product)
    }

    data class Row(val usb: String, val family: String?)
    data class Result(val status: ExtensionPackStatus, val profiles: Int, val rows: List<Row>)

    suspend fun inspect(devices: List<String>, enabled: Boolean): Result {
        val engine = HardwareCompatibilityExtensionEngine()
        val pack = manifest()
        val admitted = engine.registerExtensionPack(pack)
        val status = if (!enabled && admitted == ExtensionPackStatus.ENABLED_VERIFIED)
            checkNotNull(engine.disablePack(pack.packId)) else admitted
        val count = engine.snapshot.value.candidateProfiles.size
        if (status != ExtensionPackStatus.ENABLED_VERIFIED) return Result(status,count,emptyList())
        val rows = devices.map { usb ->
            require(usb.matches(Regex("[0-9A-Fa-f]{4}:[0-9A-Fa-f]{4}")))
            Row(usb.uppercase(Locale.ROOT),engine.findCandidateProfilesForVidPid(usb).singleOrNull()?.hardwareFamily)
        }
        return Result(status,count,rows)
    }
}
