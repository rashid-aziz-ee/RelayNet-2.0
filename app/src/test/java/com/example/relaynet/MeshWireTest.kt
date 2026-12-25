package com.example.relaynet

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class MeshWireTest {
    private val wire = MeshWire(UUID.randomUUID().toString(), "alice", "علی|A",
        "سیلاب | help ¦ now", 123L, 4, "bob", "باب", 4, false)

    @Test fun roundTripPreservesUnicodeAndDelimiters() {
        assertEquals(wire, MeshWire.decode(wire.encode()))
    }

    @Test fun relayDecrementDoesNotChangeAssociatedData() {
        assertEquals(wire.associatedData(), wire.copy(ttl = 3).associatedData())
    }

    @Test fun rejectsMalformedAndExcessiveTtl() {
        assertNull(MeshWire.decode(wire.copy(ttl = 5).encode()))
        assertNull(MeshWire.decode("SYNC_REQUEST|alice|1"))
        assertNull(MeshWire.decode(wire.copy(payload = "x".repeat(40_000)).encode()))
    }

    @Test fun recipientChangesAssociatedData() {
        assertNotEquals(wire.associatedData(), wire.copy(recipientId = "eve").associatedData())
    }
}
