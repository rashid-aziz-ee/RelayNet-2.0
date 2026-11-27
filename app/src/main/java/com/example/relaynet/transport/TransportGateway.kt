package com.example.relaynet.transport

import android.util.Log

enum class TransportType {
    WIFI_DIRECT_MANET,
    LORA_SERIAL_BRIDGE,
    LORA_BLE_BRIDGE
}

enum class PacketType(val code: Byte) {
    PLAINTEXT_GROUP(0x01),
    E2EE_DIRECT_MESSAGE(0x02),
    EMERGENCY_SOS(0x03),
    CODEC2_VOICE_FRAME(0x04),
    NODE_DISCOVERY_BEACON(0x05);

    companion object {
        fun fromCode(code: Byte): PacketType = entries.find { it.code == code } ?: PLAINTEXT_GROUP
    }
}

/**
 * Universal binary packet structure ready for both Wi-Fi Direct and LoRa Sub-GHz RF.
 * Binary layout:
 * [MAGIC: 2B (0x524E) | TYPE: 1B | TTL: 1B | MSG_ID: 16B | SENDER: 6B | RECIPIENT: 6B | LEN: 2B | PAYLOAD | CRC: 2B]
 */
data class TacticalPacket(
    val packetType: PacketType,
    val messageId: String,
    val senderId: String,
    val recipientId: String,
    val ttl: Int = 3,
    val payload: ByteArray,
    val timestamp: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as TacticalPacket
        return messageId == other.messageId
    }

    override fun hashCode(): Int = messageId.hashCode()

    fun toBinary(): ByteArray {
        val payloadLen = payload.size
        val totalSize = 2 + 1 + 1 + 16 + 6 + 6 + 2 + payloadLen + 2
        val buffer = java.nio.ByteBuffer.allocate(totalSize)

        buffer.put(0x52.toByte()) // 'R'
        buffer.put(0x4E.toByte()) // 'N'
        buffer.put(packetType.code)
        buffer.put(ttl.toByte())

        // Truncate/pad UUID to 16 bytes
        val uuidBytes = messageId.replace("-", "").take(16).toByteArray(Charsets.US_ASCII)
        val padUuid = ByteArray(16)
        System.arraycopy(uuidBytes, 0, padUuid, 0, minOf(uuidBytes.size, 16))
        buffer.put(padUuid)

        // Sender 6B
        val sBytes = senderId.take(6).toByteArray(Charsets.US_ASCII)
        val padS = ByteArray(6)
        System.arraycopy(sBytes, 0, padS, 0, minOf(sBytes.size, 6))
        buffer.put(padS)

        // Recipient 6B
        val rBytes = recipientId.take(6).toByteArray(Charsets.US_ASCII)
        val padR = ByteArray(6)
        System.arraycopy(rBytes, 0, padR, 0, minOf(rBytes.size, 6))
        buffer.put(padR)

        buffer.putShort(payloadLen.toShort())
        buffer.put(payload)

        // CRC-16 (CCITT)
        val crc = calculateCrc16(payload)
        buffer.putShort(crc.toShort())

        return buffer.array()
    }

    companion object {
        fun calculateCrc16(bytes: ByteArray): Int {
            var crc = 0xFFFF
            for (b in bytes) {
                crc = ((crc ushr 8) or (crc shl 8)) and 0xFFFF
                crc = crc xor (b.toInt() and 0xFF)
                crc = crc xor ((crc and 0xFF) shr 4)
                crc = crc xor ((crc shl 12) and 0xFFFF)
                crc = crc xor (((crc and 0xFF) shl 5) and 0xFFFF)
            }
            return crc and 0xFFFF
        }
    }
}

/**
 * Transport-independent Gateway Interface (Stage 5).
 * Allows RelayNet to transparently route packets over Wi-Fi Direct MANET,
 * USB Serial LoRa Transceiver, or BLE Gateway.
 */
interface ITransportGateway {
    val transportType: TransportType
    fun isAvailable(): Boolean
    fun sendPacket(packet: TacticalPacket): Boolean
    fun setPacketReceiver(receiver: (TacticalPacket) -> Unit)
}

/**
 * Multi-Transport Strategic Router.
 * Automatically chooses local Wi-Fi Direct when peer is in close proximity,
 * or switches to LoRa Sub-GHz RF for long-distance (15 - 50 km) telemetry and voice.
 */
class StrategicTransportRouter(
    private val wifiGateway: ITransportGateway,
    private val loraGateway: ITransportGateway
) {
    fun routeOutbound(packet: TacticalPacket): Boolean {
        // High-bandwidth local link preferred if peer is on Wi-Fi Direct
        if (wifiGateway.isAvailable()) {
            return wifiGateway.sendPacket(packet)
        }
        // Fallback to Long-Range LoRa RF
        if (loraGateway.isAvailable()) {
            Log.d("Router", "Falling back to Sub-GHz LoRa gateway for packet ${packet.messageId}")
            return loraGateway.sendPacket(packet)
        }
        return false
    }
}
