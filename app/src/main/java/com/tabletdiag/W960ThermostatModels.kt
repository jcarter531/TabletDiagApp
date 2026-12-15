package com.tabletdiag

import java.time.Instant
import java.util.UUID

enum class W960TargetState { NO_TARGET, SERIAL_BRIDGE_ONLY, DOWNSTREAM_CANDIDATE, CONFIRMED_W960T_MG12_ZIGBEE }
enum class W960EvidenceTier { DOCUMENTED, OBSERVED, EXECUTION_VERIFIED, UNVERIFIED_RESEARCH }
enum class W960ToolGroup(val title:String) {
    DEVICE_INFO("Device Info"), SENSOR_DIAGNOSTICS("Sensor Diagnostics"),
    LCD_DIAGNOSTICS("LCD Diagnostics"), SETPOINT_CONFIG("Setpoint Config"),
    FIRMWARE_OTA("Firmware/OTA"), STARTUP_LOGO_RESEARCH("Startup Logo Research"),
    COMMAND_LIBRARY("Command Library")
}
data class W960Evidence(
    val tier:W960EvidenceTier,
    val source:String,
    val observedAt:Instant?=null,
    val session:UUID?=null,
    val responseDigest:String?=null
) {
    init {
        require(source.isNotBlank() && source.length<=2048)
        require(responseDigest==null || responseDigest.matches(Regex("[a-fA-F0-9]{64}")))
        if(tier==W960EvidenceTier.OBSERVED || tier==W960EvidenceTier.EXECUTION_VERIFIED)
            require(observedAt!=null && session!=null)
        if(tier==W960EvidenceTier.EXECUTION_VERIFIED) require(responseDigest!=null)
    }
}
data class W960Target(
    val binding:CommandTargetBinding?=null,
    val vendorId:Int?=null,
    val productId:Int?=null,
    val state:W960TargetState=W960TargetState.NO_TARGET,
    val downstreamModel:String?=null,
    val firmwareVersion:String?=null,
    val evidence:List<W960Evidence> = emptyList()
) {
    val isCp210xBridge:Boolean get()=vendorId==0x10C4 && productId==0xEA60
    init {
        require((vendorId==null)==(productId==null))
        require(vendorId==null || vendorId in 0..65535)
        require(productId==null || productId in 0..65535)
        require(evidence.size<=64)
        require(binding==null || binding.transport==DiscoveryTransport.USB_SERIAL)
        require((state==W960TargetState.NO_TARGET)==(binding==null))
        if(state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE) {
            require(downstreamModel=="W960T MG12 Zigbee")
            require(evidence.any { it.tier==W960EvidenceTier.EXECUTION_VERIFIED &&
                it.session==binding?.connectionSession })
        }
    }
}
enum class W960TelemetryKind { TEMPERATURE, HUMIDITY, HEATING_SETPOINT, COOLING_SETPOINT }
enum class W960Unit { CELSIUS, FAHRENHEIT, PERCENT_RELATIVE_HUMIDITY }
data class W960Reading(
    val kind:W960TelemetryKind,
    val value:Double,
    val unit:W960Unit,
    val observedAt:Instant,
    val evidence:W960Evidence
) {
    init {
        require(value.isFinite())
        require(if(kind==W960TelemetryKind.HUMIDITY)
            unit==W960Unit.PERCENT_RELATIVE_HUMIDITY && value in 0.0..100.0
            else unit!=W960Unit.PERCENT_RELATIVE_HUMIDITY)
        require(evidence.tier==W960EvidenceTier.OBSERVED || evidence.tier==W960EvidenceTier.EXECUTION_VERIFIED)
        require(evidence.observedAt==observedAt)
    }
}
data class W960Telemetry(
    val target:W960Target,
    val readings:List<W960Reading> = emptyList()
) {
    init {
        require(readings.map { it.kind }.distinct().size==readings.size)
        require(readings.isEmpty() || target.state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
        require(readings.all { it.evidence.session==target.binding?.connectionSession })
    }
    fun reading(kind:W960TelemetryKind)=readings.firstOrNull { it.kind==kind }
}
data class W960Tool(
    val group:W960ToolGroup,
    val command:DiscoveredCommand,
    val evidence:W960Evidence,
    val researchOnly:Boolean=true
)
/** No guessed HVAC limits. Values must be established for the exact firmware
 * and installation before a setpoint proposal can pass validation.
 * This model does not authorize or transmit any hardware command. */
data class W960OperatingBounds(
    val unit:W960Unit,
    val heatingMin:Double,
    val heatingMax:Double,
    val coolingMin:Double,
    val coolingMax:Double,
    val minimumDeadband:Double,
    val firmwareVersion:String,
    val evidence:W960Evidence
) {
    init {
        require(unit!=W960Unit.PERCENT_RELATIVE_HUMIDITY)
        require(listOf(heatingMin,heatingMax,coolingMin,coolingMax,minimumDeadband).all { it.isFinite() })
        require(heatingMin<=heatingMax && coolingMin<=coolingMax && minimumDeadband>0)
        require(coolingMax-heatingMin>=minimumDeadband)
        require(firmwareVersion.isNotBlank())
        require(evidence.tier==W960EvidenceTier.EXECUTION_VERIFIED)
    }
}
enum class W960ConfigDecision { BLOCKED, ELIGIBLE_FOR_CONFIRMATION }
data class W960SetpointProposal(val heating:Double,val cooling:Double,val unit:W960Unit) {
    fun assess(target:W960Target,bounds:W960OperatingBounds?):W960ConfigDecision {
        if(bounds==null || target.state!=W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE ||
            target.firmwareVersion!=bounds.firmwareVersion ||
            bounds.evidence.session!=target.binding?.connectionSession ||
            unit!=bounds.unit || !heating.isFinite() || !cooling.isFinite() ||
            heating !in bounds.heatingMin..bounds.heatingMax ||
            cooling !in bounds.coolingMin..bounds.coolingMax ||
            cooling-heating<bounds.minimumDeadband) return W960ConfigDecision.BLOCKED
        return W960ConfigDecision.ELIGIBLE_FOR_CONFIRMATION
    }
}
/** Compressor protection is deliberately excluded from writable proposals.
 * Existing protection must remain unchanged; no bypass or reduction API. */
object W960CompressorProtection {
    const val configurationWritable:Boolean=false
}
