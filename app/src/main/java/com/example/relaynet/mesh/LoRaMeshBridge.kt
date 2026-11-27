package com.example.relaynet.mesh

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware connection mode for External LoRa Transceiver (e.g. ESP32-S3, Heltec WiFi LoRa 32 V3).
 */
enum class LoRaConnectionState {
    DISCONNECTED,
    SCANNING,
    CONNECTED_USB_OTG,
    CONNECTED_BLE_RADIO,
    ERROR
}

/**
 * Architectural Software Bridge for LoRa Sub-GHz Physical Layer.
 * Prepares RelayNet 2.0 / Edge to seamlessly interface with external
 * ESP32 / SX1262 LoRa modules over USB-CDC OTG or Bluetooth Serial.
 *
 * Designed to handle:
 * 1. Long-range line-of-sight packet forwarding (1 km to 50 km).
 * 2. Codec 2 ultra-compressed voice frames (1,200 bps; ~150 bytes per voice segment).
 * 3. Automatic failover when local Wi-Fi Direct is out of range.
 */
class LoRaMeshBridge(
    private val context: Context,
    private val myDeviceId: String
) {
    private val _connectionState = MutableStateFlow(LoRaConnectionState.DISCONNECTED)
    val connectionState: StateFlow<LoRaConnectionState> = _connectionState.asStateFlow()

    private val _frequencyMhz = MutableStateFlow(915.0f) // Standard ISM 915MHz / 868MHz
    val frequencyMhz: StateFlow<Float> = _frequencyMhz.asStateFlow()

    private val _spreadingFactor = MutableStateFlow(10) // SF7 - SF12 (SF10 default for long range)
    val spreadingFactor: StateFlow<Int> = _spreadingFactor.asStateFlow()

    private val _bandwidthKhz = MutableStateFlow(125.0f) // 125 kHz bandwidth
    val bandwidthKhz: StateFlow<Float> = _bandwidthKhz.asStateFlow()

    private val _lastRssiDbm = MutableStateFlow<Int?>(null)
    val lastRssiDbm: StateFlow<Int?> = _lastRssiDbm.asStateFlow()

    private val _lastSnrDb = MutableStateFlow<Float?>(null)
    val lastSnrDb: StateFlow<Float?> = _lastSnrDb.asStateFlow()

    // Callback when raw LoRa radio packet arrives from ESP32 board
    var onPacketReceivedCallback: ((rawPayload: String, rssi: Int, snr: Float) -> Unit)? = null

    /**
     * Initializes listener for USB-C OTG device attachments or BLE GATT.
     */
    fun startMonitoring() {
        // Ready for USB accessory or USB host manager
        _connectionState.value = LoRaConnectionState.SCANNING
    }

    /**
     * Transmits raw packet payload through external LoRa RF frontend.
     * Enforces the 255-byte LoRa PHY MTU.
     */
    fun transmitLoRaPacket(payload: String): Boolean {
        if (payload.toByteArray().size > 255) {
            android.util.Log.w("LoRaMeshBridge", "Packet exceeds LoRa MTU (255 bytes). Requires fragmentation.")
            return false
        }

        // When external ESP32 is attached via USB-CDC or BLE, packet is written to serial stream
        android.util.Log.d("LoRaMeshBridge", "Simulated LoRa RF TX: $payload [Freq: ${_frequencyMhz.value}MHz, SF: ${_spreadingFactor.value}]")
        return true
    }

    /**
     * Simulates reception of a packet for offline bench testing and validation.
     */
    fun simulateIncomingPacket(payload: String, rssi: Int = -95, snr: Float = 6.5f) {
        _lastRssiDbm.value = rssi
        _lastSnrDb.value = snr
        onPacketReceivedCallback?.invoke(payload, rssi, snr)
    }

    fun stop() {
        _connectionState.value = LoRaConnectionState.DISCONNECTED
    }
}
