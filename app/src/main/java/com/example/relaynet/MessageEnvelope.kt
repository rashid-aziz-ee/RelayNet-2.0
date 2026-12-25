package com.example.relaynet

import java.util.UUID

data class MessageEnvelope(
    val messageId: String = UUID.randomUUID().toString(),
    val senderId: String,       // Phone ka unique network ID
    val senderName: String,     // User ka naam (e.g., "Phone A")
    val payload: String,        // Asli text / voice message
    val timestamp: Long = System.currentTimeMillis(),
    val ttl: Int = 3,           // Dynamic adaptive TTL remaining
    val recipientId: String = "",
    val isE2EE: Boolean = false,
    val initialTtl: Int = 3     // Original TTL at originator for accurate hopCount math
)
