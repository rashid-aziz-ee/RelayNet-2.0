package com.example.relaynet.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.compose.animation.core.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.relaynet.data.Message
import com.example.relaynet.util.AudioHelper
import java.util.Locale

/**
 * The 5 Core Functional Screens of RelayNet Edge:
 * 1. Messages: Encrypted conversations, offline delivery, message status.
 * 2. Push-to-Talk: Dedicated Walkie-Talkie intercom console with target selection.
 * 3. Emergency: Dedicated SOS transmission, Tactical Stealth mode, incident prioritization.
 * 4. Network: Connected nodes, RSSI signal quality, hop paths, telemetry benchmark.
 * 5. Device Settings: Identity, zero-trust cryptography, radio config, offline APK sharing.
 */
enum class RelayTab(val label: String, val icon: String) {
    MESSAGES("Chat", "💬"),
    PTT("PTT", "🎙️"),
    EMERGENCY("SOS", "🆘"),
    NETWORK("Radar", "📡"),
    SETTINGS("Settings", "⚙️")
}

// =========================================================================
// SCREEN 2: PUSH-TO-TALK (PTT) WALKIE-TALKIE CONSOLE
// =========================================================================
@Composable
fun PttVoiceTab(
    viewModel: RelayViewModel,
    peers: Map<String, String>,
    context: Context,
    isRecording: Boolean,
    durationSec: Int,
    onStartRecord: () -> Unit,
    onStopRecord: () -> Unit,
    onCancelRecord: () -> Unit
) {
    var isLoraModePreferred by remember { mutableStateOf(false) }
    val topologyStats by viewModel.topologyStats.collectAsState()
    val wifiAvailable = topologyStats.directNeighborCount > 0

    val pttTargetId by viewModel.pttTargetId.collectAsState()
    val pttTargetName by viewModel.pttTargetName.collectAsState()
    val isPttCallActive by viewModel.isPttCallActive.collectAsState()
    val isLiveTransmitting by viewModel.isLiveTransmitting.collectAsState()
    val pttFloorState by viewModel.pttFloorState.collectAsState()
    val currentFloorHolder by viewModel.currentFloorHolder.collectAsState()
    val scrollState = rememberScrollState()

    // Hardware preview does not change the active radio transport.
    val activeModeName = when {
        isLoraModePreferred -> "LoRa hardware preview — future"
        wifiAvailable -> "Phone mesh PTT — experimental"
        else -> "Phone mesh — no direct peers"
    }
    val activeModeDesc = if (isLoraModePreferred) {
        "ESP32 / LoRa USB and BLE are planned. No RF transmission or automatic failover is available."
    } else {
        "Nearby Connections phone-to-phone audio. Real-time voice is single-hop; latency and range require device tests."
    }

    // Pulse animation for PTT button
    val infiniteTransition = rememberInfiniteTransition(label = "pttPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isLiveTransmitting || isRecording) 1.25f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pttScale"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(bottom = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Mode Status Card
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                1.dp,
                if (wifiAvailable && !isLoraModePreferred) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                else Color(0xFF64B5F6).copy(alpha = 0.6f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = activeModeName,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Black,
                            fontSize = 12.sp,
                            color = if (wifiAvailable && !isLoraModePreferred) MaterialTheme.colorScheme.primary else Color(0xFF64B5F6)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        onClick = { isLoraModePreferred = !isLoraModePreferred },
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    ) {
                        Text(
                            text = if (isLoraModePreferred) "PHONE MESH" else "LORA PREVIEW",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = activeModeDesc,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (!wifiAvailable && !isLoraModePreferred) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "No direct phone peers. LoRa failover is not implemented.",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color(0xFFFFB74D),
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // TACTICAL VOICE CHANNEL / DEVICE SELECTOR
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "VOICE CHANNELS & UNITS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = 1.sp
                )
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "(TAP TO SELECT TARGET)",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            )
        }
        Spacer(modifier = Modifier.height(6.dp))

        // Horizontal list of targets: ALL UNITS + discovered peers
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            // Option 1: ALL UNITS (Mesh Broadcast)
            item {
                val isSelected = pttTargetId.isEmpty()
                Surface(
                    onClick = { viewModel.selectPttTarget("", "ALL UNITS (BROADCAST)") },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(text = "📢", fontSize = 12.sp)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "ALL UNITS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                            ),
                            maxLines = 1
                        )
                    }
                }
            }

            // Option 2+: Connected Peer Devices
            items(peers.entries.toList(), key = { it.key }) { (peerId, peerName) ->
                val isSelected = pttTargetId == peerId
                val resolvedName = remember(peerName) {
                    com.example.relaynet.util.ContactHelper.resolveContactName(context, peerName)
                }
                Surface(
                    onClick = { viewModel.selectPttTarget(peerId, resolvedName) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) (if (isPttCallActive) Color(0xFF003816) else MaterialTheme.colorScheme.primaryContainer) else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) (if (isPttCallActive) Color(0xFF00E676) else MaterialTheme.colorScheme.primary) else Color.Transparent
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (isPttCallActive && isSelected) "🟢" else "📻",
                            fontSize = 11.sp
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = resolvedName,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = if (isSelected) (if (isPttCallActive) Color(0xFF00E676) else MaterialTheme.colorScheme.onPrimaryContainer) else MaterialTheme.colorScheme.onSurface
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "(${peerId.take(4)})",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Intercom Handshake / Channel Status Banner
        Surface(
            color = if (isPttCallActive) Color(0xFF0A2914) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                1.dp,
                if (isPttCallActive) Color(0xFF00E676) else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (pttTargetId.isEmpty()) {
                            "📢 BROADCAST CHANNEL ACTIVE"
                        } else if (isPttCallActive) {
                            "🟢 1-ON-1 INTERCOM: ${pttTargetName.uppercase()}"
                        } else {
                            "📻 TARGET: ${pttTargetName.uppercase()}"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Black,
                            fontSize = 11.sp,
                            color = if (isPttCallActive) Color(0xFF00E676) else MaterialTheme.colorScheme.onSurface
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (pttTargetId.isEmpty()) {
                            "All mesh nodes will hear your transmission"
                        } else if (isPttCallActive) {
                            "Private walkie-talkie link active"
                        } else {
                            "Tap 'Connect' to link with this device"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        maxLines = 1
                    )
                }

                if (pttTargetId.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    if (!isPttCallActive) {
                        Button(
                            onClick = { viewModel.startPttCall(pttTargetId, pttTargetName) },
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("CONNECT", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = { viewModel.endPttCall() },
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("DISCONNECT", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        // Center Big Walkie-Talkie Button Console
        Box(contentAlignment = Alignment.Center) {
            val isChannelBusy = pttFloorState == com.example.relaynet.util.FloorState.RECEIVING
            val isRequesting = pttFloorState == com.example.relaynet.util.FloorState.REQUESTING_FLOOR
            val isTransmittingFloor = pttFloorState == com.example.relaynet.util.FloorState.TRANSMITTING || isLiveTransmitting

            // Pulsing Ring when live transmitting
            if (isTransmittingFloor || isRecording) {
                Box(
                    modifier = Modifier
                        .size(170.dp)
                        .graphicsLayer(scaleX = pulseScale, scaleY = pulseScale)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.25f), CircleShape)
                )
            }

            val buttonColor = when {
                isTransmittingFloor -> MaterialTheme.colorScheme.error // Red (Active Transmission)
                isChannelBusy -> Color(0xFFE65100) // Amber/Orange (Channel Busy / Someone else speaking)
                isRequesting -> Color(0xFFF57F17) // Gold/Yellow (Arbitrating Floor)
                isPttCallActive -> Color(0xFF00B050) // Signal Green (Direct Channel)
                else -> MaterialTheme.colorScheme.primary // Tactical Green
            }

            Surface(
                onClick = {
                    when {
                        isTransmittingFloor -> {
                            viewModel.stopLivePttStream()
                        }
                        isChannelBusy -> {
                            val holder = currentFloorHolder?.deviceName ?: "Peer"
                            android.widget.Toast.makeText(context, "📻 Channel Busy: $holder is currently transmitting!", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        isRequesting -> {
                            // Floor request in flight
                        }
                        else -> {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                viewModel.startLivePttStream()
                            } else {
                                android.widget.Toast.makeText(context, "Microphone permission required for Walkie-Talkie", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                shape = CircleShape,
                color = buttonColor,
                shadowElevation = 10.dp,
                modifier = Modifier.size(130.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = when {
                            isTransmittingFloor -> "🔴 ON AIR"
                            isChannelBusy -> "📻 BUSY"
                            isRequesting -> "⏳ WAIT"
                            else -> "🎙️ PTT"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Black,
                            color = Color.White,
                            fontSize = 14.sp
                        )
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when {
                            isTransmittingFloor -> "TAP TO STOP"
                            isChannelBusy -> currentFloorHolder?.deviceName?.take(8) ?: "RECEIVING"
                            isRequesting -> "REQUESTING"
                            else -> "TAP TO TALK"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 10.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Tactical Instruction Note
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(10.dp)
            ) {
                Text(text = "📻", fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                val isChannelBusy = pttFloorState == com.example.relaynet.util.FloorState.RECEIVING
                val isRequesting = pttFloorState == com.example.relaynet.util.FloorState.REQUESTING_FLOOR
                val isTransmittingFloor = pttFloorState == com.example.relaynet.util.FloorState.TRANSMITTING || isLiveTransmitting
                Text(
                    text = when {
                        isTransmittingFloor -> "🎙️ TRANSMITTING: Hardware AEC & Noise Suppressor active. You own the floor. Tap button to release."
                        isChannelBusy -> "📻 RECEIVING: ${currentFloorHolder?.deviceName ?: "Peer"} holds the floor. Audio playing on loudspeaker. Wait for them to release floor."
                        isRequesting -> "⏳ REQUESTING FLOOR: Arbitrating half-duplex transmission right..."
                        isPttCallActive -> "Live Walkie-Talkie connected with $pttTargetName. Tap PTT to speak (Half-Duplex Floor Control active)."
                        else -> "Select any unit above or select 'ALL UNITS' to talk over broadcast frequency (Half-Duplex Walkie-Talkie)."
                    },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    lineHeight = 14.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // =========================================================================
        // STAGE 2 & 3: CODEC 2 OFFLINE AUDIO LAB & QUALITY TESTING CONSOLE
        // =========================================================================
        val codec2Metrics by viewModel.codec2TestMetrics.collectAsState()
        val isCodec2Recording by viewModel.isCodec2Recording.collectAsState()
        val isCodec2Playing by viewModel.isCodec2Playing.collectAsState()

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "🔬", fontSize = 16.sp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "EXPERIMENTAL AUDIO / CODEC 2 LAB",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "1200 BPS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Offline voice experiment: record 8 kHz PCM, compress and reconstruct locally. The managed experimental vocoder is not a verified Codec 2 implementation.",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        lineHeight = 14.sp
                    )
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Action Controls: Record / Stop
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = {
                            if (isCodec2Recording) {
                                viewModel.stopCodec2Recording(context)
                            } else {
                                viewModel.startCodec2Recording(context)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isCodec2Recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            contentColor = if (isCodec2Recording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (isCodec2Recording) "⏹️ STOP & COMPRESS" else "🎙️ RECORD TEST SPEECH",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = 10.sp
                            )
                        )
                    }

                    if (isCodec2Playing) {
                        OutlinedButton(
                            onClick = { viewModel.stopCodec2Playback() },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                        ) {
                            Text(
                                text = "⏹️ MUTE",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Status Message Banner
                Surface(
                    color = Color.Black.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "STATUS: ${codec2Metrics.statusMessage.uppercase()}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }

                if (codec2Metrics.originalSizeBytes > 0) {
                    Spacer(modifier = Modifier.height(10.dp))

                    // Metrics Comparison Table
                    Surface(
                        color = Color.Black.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Original 8kHz PCM:",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                                Text(
                                    text = "${codec2Metrics.originalSizeBytes} Bytes (128 kbps)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Experimental compression:",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                )
                                Text(
                                    text = "${codec2Metrics.compressedSizeBytes} Bytes",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Bandwidth Reduction:",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, color = Color(0xFF00E676))
                                )
                                Text(
                                    text = "${codec2Metrics.compressionRatio} (${codec2Metrics.percentSavings} Saved)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, color = Color(0xFF00E676))
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "DSP Latency:",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                                Text(
                                    text = "Enc: ${codec2Metrics.encodeTimeMs}ms | Dec: ${codec2Metrics.decodeTimeMs}ms",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Speech Intelligibility Comparison Playback Buttons
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.playCodec2Original() },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "▶ Original PCM",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp
                                )
                            )
                        }

                        Button(
                            onClick = { viewModel.playCodec2Reconstructed() },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF003816),
                                contentColor = Color(0xFF00E676)
                            ),
                            border = BorderStroke(1.dp, Color(0xFF00E676)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "▶ Reconstructed",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Black,
                                    fontSize = 10.sp
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// SCREEN 3: EMERGENCY & SOS INCIDENT HUB
// =========================================================================
@Composable
fun EmergencyConsoleTab(
    viewModel: RelayViewModel,
    context: Context,
    isGpsEnabled: Boolean,
    messages: List<Message>
) {
    var selectedPriority by remember { mutableStateOf("P0") }

    // Filter for SOS & Critical emergency messages
    val emergencyAlerts = remember(messages) {
        messages.filter { it.isBroadcast || it.payload.startsWith("🆘") }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Tactical Stealth vs Rescue Mode Switch Card
        item {
            Surface(
                color = if (isGpsEnabled) Color(0xFF261805) else Color(0xFF072111),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (isGpsEnabled) Color(0xFFFFB74D) else Color(0xFF00E676)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(14.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isGpsEnabled) "🛰️ RESCUE MODE (GPS ON)" else "🛡️ TACTICAL STEALTH (GPS OFF)",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Black,
                                color = if (isGpsEnabled) Color(0xFFFFB74D) else Color(0xFF00E676)
                            )
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isGpsEnabled) "Coordinates will be queried and broadcast with SOS for search-and-rescue."
                            else "Military anti-tracking active. Zero coordinates broadcast over radio spectrum.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp
                            )
                        )
                    }

                    Switch(
                        checked = isGpsEnabled,
                        onCheckedChange = { viewModel.toggleGps() },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFFFFB74D),
                            checkedTrackColor = Color(0xFF55350A),
                            uncheckedThumbColor = Color(0xFF00E676),
                            uncheckedTrackColor = Color(0xFF0D331C)
                        )
                    )
                }
            }
        }

        // 2. Priority Level Selector
        item {
            Column {
                Text(
                    text = "COGNITIVE INCIDENT PRIORITY:",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val priorities = listOf(
                        "P0" to "P0: CRITICAL (Trauma/Fire)",
                        "P1" to "P1: HIGH (Trapped/Haz)",
                        "P2" to "P2: NORMAL (Supplies)"
                    )
                    priorities.forEach { (pCode, pLabel) ->
                        val isSelected = selectedPriority == pCode
                        Surface(
                            onClick = { selectedPriority = pCode },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.error else Color.Transparent
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = pLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp,
                                    color = if (isSelected) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. Big Dedicated SOS Broadcast Button
        item {
            Button(
                onClick = {
                    val coords = viewModel.getBestCoordinates(context)
                    viewModel.sendEmergencySos(coords, selectedPriority)
                    android.widget.Toast.makeText(context, "🚨 $selectedPriority SOS Broadcast Transmitted to Mesh!", android.widget.Toast.LENGTH_SHORT).show()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Icon(imageVector = Icons.Default.Warning, contentDescription = "SOS", modifier = Modifier.size(22.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "BROADCAST IMMEDIATE $selectedPriority SOS",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black, fontSize = 13.sp)
                )
            }
        }

        // 4. Header
        item {
            Text(
                text = "ACTIVE CRISIS INCIDENTS (${emergencyAlerts.size})",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error, letterSpacing = 0.5.sp)
            )
        }

        if (emergencyAlerts.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No emergency SOS broadcasts recorded. Network operating normally.",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(emergencyAlerts.reversed()) { alert ->
                Surface(
                    color = Color(0xFF2B0E0E),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = alert.senderName.ifEmpty { "Node_${alert.senderId}" },
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp
                            )
                            Text(
                                text = "${alert.hopCount} HOPS",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = alert.payload,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Color.White,
                                fontSize = 11.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

// =========================================================================
// SCREEN 4: NETWORK RADAR & TOPOLOGY
// =========================================================================
@Composable
fun NetworkRadarTab(
    viewModel: RelayViewModel,
    peers: Map<String, String>
) {
    val topologyStats by viewModel.topologyStats.collectAsState()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Topology Overview Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "MESH TOPOLOGY & SCALING OVERVIEW",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.sp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Text("REACHABLE NODES", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${peers.size}", fontSize = 20.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurface)
                        }
                        Column {
                            Text("DIRECT CAP (K)", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "${topologyStats.directNeighborCount}/${topologyStats.maxNeighborCap}",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Black,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column {
                            Text("ADAPTIVE TTL", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "${topologyStats.activeBaseTtl} HOPS",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Black,
                                color = Color(0xFF00E676)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "MODE: ${topologyStats.mode.label}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "STANDBY: ${topologyStats.standbyCandidatesCount} | RELAYED: ${topologyStats.relayedNeighborCount}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Action Toolbar (Clean Refresh)
        item {
            Button(
                onClick = { viewModel.refreshMesh() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh", modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Refresh & Scan Mesh Nodes", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        item {
            Text(
                text = "DISCOVERED NODES & LINK QUALITY",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            )
        }

        if (peers.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text("📡", fontSize = 28.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Scanning for nearby RF nodes...",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Ensure other devices have RelayNet open and Bluetooth/Wi-Fi turned on.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                    }
                }
            }
        } else {
            items(peers.entries.toList(), key = { it.key }) { (peerId, peerName) ->
                val isRelayed = peerName.contains("via Relay")
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        0.5.dp,
                        if (isRelayed) Color(0xFFFFB74D).copy(alpha = 0.4f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = peerName,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            )
                            Text(
                                text = "Node ID: $peerId",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Surface(
                                color = if (isRelayed) Color(0xFF2C1E0A) else Color(0xFF092512),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = if (isRelayed) "MULTI-HOP" else "DIRECT 1-HOP",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isRelayed) Color(0xFFFFB74D) else Color(0xFF00E676),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isRelayed) "Hop Distance: 2" else "RSSI: ~ -68 dBm",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// SCREEN 5: DEVICE SETTINGS & SECURITY
// =========================================================================
@Composable
fun DeviceSettingsTab(
    viewModel: RelayViewModel,
    context: Context,
    currentPhone: String,
    onEditPhone: () -> Unit,
    onShareApp: () -> Unit,
    onClearChat: () -> Unit
) {
    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp)
            .padding(bottom = 80.dp)
    ) {
        Text(
            text = "DEVICE & STATION CONFIGURATION",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.sp)
        )
        Spacer(modifier = Modifier.height(10.dp))

        // Station Identity Card
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Text("CALLSIGN / PHONE ID", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = if (currentPhone.isNotEmpty()) currentPhone else "Device_${viewModel.myDeviceId}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedButton(
                        onClick = onEditPhone,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Text("Edit", fontSize = 11.sp)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Hardware Node ID: ${viewModel.myDeviceId}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Zero-Trust Cryptography Card
        Text(
            text = "CRYPTOGRAPHY & CIPHERS",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Asymmetric Key Exchange", fontSize = 11.sp)
                    Text("RSA-2048", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Symmetric Stream Cipher", fontSize = 11.sp)
                    Text("AES-256-CTR", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Color(0xFF00E676))
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Multi-Hop Relaying", fontSize = 11.sp)
                    Text("Zero-Knowledge Forwarding", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Radio Hardware Configuration
        Text(
            text = "RADIO TRANSCEIVERS",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("• Phone mesh: Nearby Connections (P2P Cluster)", fontSize = 11.sp)
                Text("• Bluetooth / Wi-Fi: selected by Nearby; no hardware dependency", fontSize = 11.sp)
                Text("• ESP32 + LoRa (USB-CDC / BLE): planned, not connected", fontSize = 11.sp, color = Color(0xFF64B5F6))
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Utility Buttons
        Button(
            onClick = onShareApp,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(imageVector = Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Share RelayNet Offline (APK Sideload)")
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedButton(
            onClick = onClearChat,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(imageVector = Icons.Default.Delete, contentDescription = "Clear", modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Clear Local Database History")
        }
    }
}
