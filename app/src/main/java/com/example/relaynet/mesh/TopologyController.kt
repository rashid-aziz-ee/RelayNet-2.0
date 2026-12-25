package com.example.relaynet.mesh

import com.example.relaynet.ai.EmergencyTriageEngine

enum class TopologyMode(val label: String) {
    SPARSE("SPARSE (MAX REACH)"),
    BALANCED("BALANCED"),
    DENSE_CROWD("DENSE CROWD"),
    MEGA_CROWD("MEGA CROWD (THROTTLED)")
}

data class TopologyStats(
    val directNeighborCount: Int = 0,
    val maxNeighborCap: Int = TopologyController.MAX_DIRECT_NEIGHBORS,
    val relayedNeighborCount: Int = 0,
    val standbyCandidatesCount: Int = 0,
    val activeBaseTtl: Int = 3,
    val mode: TopologyMode = TopologyMode.SPARSE
)

/**
 * Distributed Topology Control & Adaptive TTL Engine for pure smartphone MANETs (Wi-Fi Direct / BLE)
 * and hybrid future transports (no external hardware required).
 *
 * Solves two fundamental scaling bottlenecks in dense crowds (e.g., 500 phones in a stadium/disaster):
 * 1. Bounded-Degree Neighbor Cap (K-Control): Prevents O(N^2) Wi-Fi Direct socket exhaustion and 8003 collisions
 *    by capping active direct links at MAX_DIRECT_NEIGHBORS (default K=4) while keeping extra discovered nodes
 *    in a standby pool for instant self-healing backfill if any active link drops.
 * 2. Density- & Priority-Aware Adaptive TTL: Dynamically expands hop reach in sparse chains (TTL 4-5)
 *    and throttles routine broadcast floods in dense crowds (TTL 2) while preserving high reach for SOS alerts.
 */
object TopologyController {

    /** Target maximum simultaneous direct P2P links maintained per node. */
    const val MAX_DIRECT_NEIGHBORS = 4

    /** Hard upper ceiling including inbound bridge connections from neighboring clusters. */
    const val MAX_HARD_NEIGHBORS = 5

    /** Default fallback TTL for legacy compatibility. */
    const val DEFAULT_TTL = 3

    /**
     * Outbound connection budget check: Only initiate new links below K target.
     */
    fun canInitiateOutboundConnection(activeDirectCount: Int, inFlightCount: Int): Boolean {
        return (activeDirectCount + inFlightCount) < MAX_DIRECT_NEIGHBORS
    }

    /**
     * Inbound connection ceiling check: Allows +1 bridge slot above target K to avoid cluster partitioning,
     * then rejects excess links to protect Wi-Fi Direct Group Owner stability.
     */
    fun canAcceptInboundConnection(activeDirectCount: Int): Boolean {
        return activeDirectCount < MAX_HARD_NEIGHBORS
    }

    /**
     * Computes network density mode from direct + multi-hop relayed peer count.
     */
    fun classifyDensity(directPeers: Int, totalKnownPeers: Int): TopologyMode {
        return when {
            totalKnownPeers >= 25 || directPeers >= MAX_HARD_NEIGHBORS -> TopologyMode.MEGA_CROWD
            totalKnownPeers >= 13 -> TopologyMode.DENSE_CROWD
            totalKnownPeers >= 5 || directPeers >= 3 -> TopologyMode.BALANCED
            else -> TopologyMode.SPARSE
        }
    }

    /**
     * Computes adaptive Time-To-Live (TTL) for data, voice, and SOS packets.
     *
     * @param payload Plaintext or signaling payload used to inspect priority/type.
     * @param isDirected True for 1-on-1 private encrypted messages.
     * @param directPeers Count of active 1-hop physical neighbors.
     * @param totalKnownPeers Count of all reachable nodes (direct + multi-hop relays).
     */
    fun computeAdaptiveTtl(
        payload: String,
        isDirected: Boolean,
        directPeers: Int,
        totalKnownPeers: Int
    ): Int {
        val isTransientVoice = payload.startsWith("📞") ||
                payload.startsWith("🎤 PTT_DIRECT_VOICE:") ||
                payload.startsWith("🎤 STREAM_") ||
                payload.startsWith("🎤 PTT_STREAM")

        val mode = classifyDensity(directPeers, totalKnownPeers)

        // 1. Real-time Walkie-Talkie stream & floor control: keep latency bounded, limit relay depth
        if (isTransientVoice) {
            return when (mode) {
                TopologyMode.MEGA_CROWD, TopologyMode.DENSE_CROWD -> 1
                TopologyMode.BALANCED, TopologyMode.SPARSE -> 2
            }
        }

        // 2. Check explicit SOS / Emergency broadcast or on-device Edge AI emergency urgency
        val isEmergency = payload.startsWith("🆘") ||
                payload.startsWith("⚠️") ||
                payload.contains("EMERGENCY BROADCAST") ||
                EmergencyTriageEngine.classifyEmergency(payload).isEmergency

        if (isEmergency) {
            return when (mode) {
                TopologyMode.MEGA_CROWD -> 4
                TopologyMode.DENSE_CROWD -> 4
                TopologyMode.BALANCED -> 5
                TopologyMode.SPARSE -> 5
            }
        }

        // 3. Private 1-on-1 encrypted messages
        if (isDirected) {
            return when (mode) {
                TopologyMode.MEGA_CROWD -> 3
                TopologyMode.DENSE_CROWD -> 3
                TopologyMode.BALANCED -> 4
                TopologyMode.SPARSE -> 5
            }
        }

        // 4. Normal public group chat broadcast
        return when (mode) {
            TopologyMode.MEGA_CROWD -> 2
            TopologyMode.DENSE_CROWD -> 2
            TopologyMode.BALANCED -> 3
            TopologyMode.SPARSE -> 4
        }
    }

    /**
     * Computes adaptive gossip TTL for PEER_ANNOUNCE control packets so topology metadata
     * reaches far in sparse networks without saturating dense crowds.
     */
    fun computeAnnounceTtl(directPeers: Int, totalKnownPeers: Int): Int {
        return when (classifyDensity(directPeers, totalKnownPeers)) {
            TopologyMode.MEGA_CROWD -> 1
            TopologyMode.DENSE_CROWD -> 1
            TopologyMode.BALANCED -> 2
            TopologyMode.SPARSE -> 3
        }
    }
}
