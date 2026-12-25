package com.example.relaynet

import com.example.relaynet.mesh.TopologyController
import com.example.relaynet.mesh.TopologyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TopologyControllerTest {

    @Test
    fun `outbound connection cap blocks beyond K=4 neighbors`() {
        assertTrue(TopologyController.canInitiateOutboundConnection(activeDirectCount = 0, inFlightCount = 0))
        assertTrue(TopologyController.canInitiateOutboundConnection(activeDirectCount = 3, inFlightCount = 0))
        assertFalse(TopologyController.canInitiateOutboundConnection(activeDirectCount = 4, inFlightCount = 0))
        assertFalse(TopologyController.canInitiateOutboundConnection(activeDirectCount = 2, inFlightCount = 2))
    }

    @Test
    fun `inbound connection ceiling allows 5th bridge node then rejects`() {
        assertTrue(TopologyController.canAcceptInboundConnection(activeDirectCount = 4))
        assertFalse(TopologyController.canAcceptInboundConnection(activeDirectCount = 5))
    }

    @Test
    fun `density classification scales from sparse to mega crowd`() {
        assertEquals(TopologyMode.SPARSE, TopologyController.classifyDensity(directPeers = 2, totalKnownPeers = 3))
        assertEquals(TopologyMode.BALANCED, TopologyController.classifyDensity(directPeers = 3, totalKnownPeers = 6))
        assertEquals(TopologyMode.DENSE_CROWD, TopologyController.classifyDensity(directPeers = 4, totalKnownPeers = 15))
        assertEquals(TopologyMode.MEGA_CROWD, TopologyController.classifyDensity(directPeers = 4, totalKnownPeers = 30))
    }

    @Test
    fun `adaptive TTL boosts sparse range and throttles mega crowd normal chat`() {
        val sparseNormal = TopologyController.computeAdaptiveTtl("Hello team", isDirected = false, directPeers = 1, totalKnownPeers = 2)
        val crowdNormal = TopologyController.computeAdaptiveTtl("Hello team", isDirected = false, directPeers = 4, totalKnownPeers = 40)
        assertEquals(4, sparseNormal)
        assertEquals(2, crowdNormal)
    }

    @Test
    fun `adaptive TTL prioritizes emergency SOS and Edge AI alerts over normal chat`() {
        val crowdSos = TopologyController.computeAdaptiveTtl("🆘 [P0-CRITICAL] SOS", isDirected = false, directPeers = 4, totalKnownPeers = 40)
        val crowdAiAlert = TopologyController.computeAdaptiveTtl("Chhat gir gayi hai madad chahiye", isDirected = false, directPeers = 4, totalKnownPeers = 40)
        val crowdNormal = TopologyController.computeAdaptiveTtl("Just checking in", isDirected = false, directPeers = 4, totalKnownPeers = 40)

        assertEquals(4, crowdSos)
        assertEquals(4, crowdAiAlert)
        assertTrue(crowdSos > crowdNormal)
    }

    @Test
    fun `adaptive TTL limits transient PTT voice streams to low hop counts`() {
        val sparsePtt = TopologyController.computeAdaptiveTtl("🎤 PTT_STREAM:abc:dev1:Ali::0:123:data", isDirected = false, directPeers = 1, totalKnownPeers = 2)
        val crowdPtt = TopologyController.computeAdaptiveTtl("🎤 PTT_STREAM:abc:dev1:Ali::0:123:data", isDirected = false, directPeers = 4, totalKnownPeers = 25)
        assertEquals(2, sparsePtt)
        assertEquals(1, crowdPtt)
    }
}
