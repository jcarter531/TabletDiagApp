package com.tabletdiag

import java.util.Collections

enum class TopologyNodeRole {
    HOST_TABLET, OTG_HUB_OR_ADAPTER, USB_UART_BRIDGE, DIRECT_USB_DEVICE,
    BLUETOOTH_ADAPTER, BLE_PERIPHERAL, ADB_ENDPOINT, FASTBOOT_ENDPOINT,
    ETHERNET_ADAPTER, DOWNSTREAM_TARGET
}

/** Evidence provenance, not an authorization or capability grant. */
enum class EvidenceBasis {
    OBSERVED_HARDWARE, CANDIDATE_INFERRED, VERIFIED_SESSION, UNKNOWN_UNVERIFIED
}

private fun <T> topologyFrozen(values: List<T>): List<T> =
    Collections.unmodifiableList(ArrayList(values))

/** Immutable descriptor. Candidate and applied framing are not verified framing.
 * Producers must invalidate session verification when its evidence expires.
 */
class TopologyNode(
    val nodeId: String,
    val role: TopologyNodeRole,
    val displayName: String,
    val evidenceBasis: EvidenceBasis,
    val vidPid: String?,
    val manufacturer: String?,
    val productName: String?,
    val usbClassSummary: String?,
    val interfaceCount: Int,
    val endpointSummary: String?,
    val appliedFraming: String?,
    val candidateFraming: String?,
    val verifiedFraming: String?,
    availableMethods: List<String>,
    missingPermissions: List<String>,
    limitations: List<String>,
    val matchedIntelligenceFamily: String?,
    val isVerifiedDownstreamTarget: Boolean
) {
    val availableMethods: List<String> = topologyFrozen(availableMethods)
    val missingPermissions: List<String> = topologyFrozen(missingPermissions)
    val limitations: List<String> = topologyFrozen(limitations)

    init {
        require(nodeId.isNotBlank())
        require(interfaceCount >= 0)
        require(!isVerifiedDownstreamTarget ||
            (role == TopologyNodeRole.DOWNSTREAM_TARGET && evidenceBasis == EvidenceBasis.VERIFIED_SESSION))
        require(verifiedFraming == null || evidenceBasis == EvidenceBasis.VERIFIED_SESSION)
    }
}

/** A link describes evidence, not permission to communicate. */
data class TopologyLink(
    val linkId: String,
    val fromNodeId: String,
    val toNodeId: String,
    val transportLabel: String,
    val healthState: EngineHealthState,
    val evidenceBasis: EvidenceBasis,
    val faultPointSummary: String?
) {
    init {
        require(linkId.isNotBlank() && fromNodeId.isNotBlank() && toNodeId.isNotBlank())
        require(fromNodeId != toNodeId)
        require(healthState != EngineHealthState.OPERATIONAL ||
            evidenceBasis == EvidenceBasis.OBSERVED_HARDWARE ||
            evidenceBasis == EvidenceBasis.VERIFIED_SESSION)
    }
}

/** Published topology is detached from mutable discovery collections.
 * Adapter and candidate counts are supplied by the discovery producer;
 * verified target count must agree with the actual node evidence.
 */
class HardwareTopologySnapshot(
    nodes: List<TopologyNode>,
    links: List<TopologyLink>,
    val observedAdapterCount: Int,
    val verifiedTargetCount: Int,
    val unverifiedCandidateCount: Int,
    val generatedEpochMs: Long
) {
    val nodes: List<TopologyNode> = topologyFrozen(nodes)
    val links: List<TopologyLink> = topologyFrozen(links)

    init {
        require(observedAdapterCount >= 0 && unverifiedCandidateCount >= 0)
        require(generatedEpochMs >= 0)
        val ids = this.nodes.map { it.nodeId }.toSet()
        require(ids.size == this.nodes.size) { "Duplicate topology node ID" }
        require(this.links.map { it.linkId }.toSet().size == this.links.size) { "Duplicate topology link ID" }
        require(this.links.all { it.fromNodeId in ids && it.toNodeId in ids }) { "Unknown link endpoint" }
        require(verifiedTargetCount == this.nodes.count { it.isVerifiedDownstreamTarget }) {
            "Verified target count must match node evidence"
        }
        require(observedAdapterCount <= this.nodes.size && unverifiedCandidateCount <= this.nodes.size)
    }
}
