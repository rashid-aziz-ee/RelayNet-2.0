package com.example.relaynet

import java.util.Base64
import java.util.UUID

/** Versioned, bounded frame. UTF-8 fields use base64 rather than lossy delimiter substitution. */
data class MeshWire(
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val payload: String,
    val timestamp: Long,
    val ttl: Int,
    val recipientId: String,
    val recipientName: String,
    val initialTtl: Int,
    val transient: Boolean
) {
    // Mutable remaining TTL is intentionally excluded; relays decrement it.
    fun associatedData(): String = "MSG2|$messageId|$senderId|${b64(senderName)}|$recipientId|${b64(recipientName)}|$timestamp|$initialTtl|$transient"
    fun encode(): String = listOf(
        "MSG2", messageId, senderId, b64(senderName), b64(payload), timestamp.toString(),
        ttl.toString(), recipientId, b64(recipientName), initialTtl.toString(), transient.toString()
    ).joinToString("|")

    companion object {
        const val MAX_WIRE_BYTES = 30_000
        private fun b64(value: String) = Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
        private fun decode64(value: String) = String(Base64.getDecoder().decode(value), Charsets.UTF_8)
        private fun validId(value: String) = value.length in 1..128 && value.all { it.isLetterOrDigit() || it == '-' || it == '_' }

        fun decode(raw: String): MeshWire? {
            if (raw.toByteArray(Charsets.UTF_8).size > MAX_WIRE_BYTES) return null
            return try {
                val fields = raw.split('|')
                if (fields.size != 11 || fields[0] != "MSG2") return null
                if (UUID.fromString(fields[1]).toString() != fields[1] || !validId(fields[2])) return null
                if (fields[7].isNotEmpty() && !validId(fields[7])) return null
                val ttl = fields[6].toInt()
                val initialTtl = fields[9].toInt()
                if (initialTtl !in 1..5 || ttl !in 1..initialTtl) return null
                val timestamp = fields[5].toLong()
                if (timestamp <= 0) return null
                if (fields[10] != "true" && fields[10] != "false") return null
                MeshWire(fields[1], fields[2], decode64(fields[3]), decode64(fields[4]), timestamp,
                    ttl, fields[7], decode64(fields[8]), initialTtl, fields[10] == "true")
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
