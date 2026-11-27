package com.example.relaynet.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.relaynet.data.Message
import com.example.relaynet.util.AudioHelper
import com.example.relaynet.util.BenchmarkSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(viewModel: RelayViewModel) {
    val messages by viewModel.messages.collectAsState()
    val peers by viewModel.connectedPeers.collectAsState()
    val selectedRecipientId by viewModel.selectedRecipientId.collectAsState()
    val selectedRecipientName by viewModel.selectedRecipientName.collectAsState()
    val unreadPrivateSenders by viewModel.unreadPrivateSenders.collectAsState()
    val isGpsEnabled by viewModel.isGpsEnabled.collectAsState()
    val incomingPttCallFrom by viewModel.incomingPttCallFrom.collectAsState()

    var currentTab by remember { mutableStateOf(RelayTab.MESSAGES) }
    var inputText by remember { mutableStateOf("") }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var showPhoneDialog by remember { mutableStateOf(false) }
    var showShareDialog by remember { mutableStateOf(false) }
    var showClearChatDialog by remember { mutableStateOf(false) }

    // Walkie-Talkie Voice State
    var isRecordingAudio by remember { mutableStateOf(false) }
    var recordingDurationSec by remember { mutableIntStateOf(0) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val started = AudioHelper.startRecording(context)
            if (started) {
                isRecordingAudio = true
                recordingDurationSec = 0
            }
        } else {
            android.widget.Toast.makeText(context, "Microphone permission required for Walkie-Talkie", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(isRecordingAudio) {
        if (isRecordingAudio) {
            while (isRecordingAudio) {
                delay(1000)
                recordingDurationSec++
            }
        }
    }


    val userPrefs = remember { context.getSharedPreferences("relaynet_user_prefs", android.content.Context.MODE_PRIVATE) }
    var currentPhone by remember { mutableStateOf(userPrefs.getString("user_phone", "") ?: "") }
    var phoneInput by remember { mutableStateOf(currentPhone) }

    // WhatsApp-Style Thread Separation:
    // When selectedRecipientId is empty -> SHOW ONLY PUBLIC GROUP CHAT
    // When selectedRecipientId is set -> SHOW ONLY 1-ON-1 CHAT WITH THAT SPECIFIC PEER
    val visibleMessages = remember(messages, selectedRecipientId, selectedRecipientName) {
        messages.filter { message ->
            // Never show intermediate encrypted ciphertext blobs on screen
            if (message.payload.startsWith("ENC:CTR:") && !message.isMine) {
                return@filter false
            }

            // Do NOT clutter chat feed with internal Walkie-Talkie call signaling or direct live audio
            if (message.payload.startsWith("📞 PTT_CALL_") || message.payload.startsWith("🎤 PTT_DIRECT_VOICE:")) {
                return@filter false
            }

            val isGlobalSos = message.payload.contains("EMERGENCY BROADCAST")

            if (selectedRecipientId.isEmpty()) {
                // PUBLIC GROUP CHAT:
                // Only show messages with empty recipient (broadcast/group) or emergency SOS broadcasts
                message.recipientId.isEmpty() || isGlobalSos
            } else {
                // 1-ON-1 PRIVATE CHAT with selected peer:
                // Strictly messages exchanged between me and this specific peer (NEVER general group messages!)
                val cleanSelectedName = selectedRecipientName.substringBefore(" (via").trim()
                !isGlobalSos && message.recipientId.isNotEmpty() && (
                    (message.isMine && (
                        message.recipientId == selectedRecipientId ||
                        (cleanSelectedName.isNotEmpty() && (
                            message.recipientName.equals(cleanSelectedName, ignoreCase = true) ||
                            message.recipientName.equals(selectedRecipientName, ignoreCase = true)
                        ))
                    )) ||
                    (!message.isMine && (
                        message.senderId == selectedRecipientId ||
                        (cleanSelectedName.isNotEmpty() && (
                            message.senderName.equals(cleanSelectedName, ignoreCase = true) ||
                            message.senderName.equals(selectedRecipientName, ignoreCase = true)
                        ))
                    ))
                )
            }
        }
    }

    // Auto scroll to bottom when new messages arrive
    LaunchedEffect(visibleMessages.size) {
        if (visibleMessages.isNotEmpty()) {
            listState.animateScrollToItem(visibleMessages.size - 1)
        }
    }

    // Connectivity indicator pulse animation
    val infiniteTransition = rememberInfiniteTransition(label = "connectivityPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseScale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.8f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseAlpha"
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = when (currentTab) {
                                    RelayTab.MESSAGES -> "RelayNet"
                                    RelayTab.PTT -> "Walkie-Talkie"
                                    RelayTab.EMERGENCY -> "Emergency Hub"
                                    RelayTab.NETWORK -> "Mesh Radar"
                                    RelayTab.SETTINGS -> "Settings"
                                },
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.5.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = when (currentTab) {
                                    RelayTab.MESSAGES -> "//MESH"
                                    RelayTab.PTT -> "//VOICE"
                                    RelayTab.EMERGENCY -> "//SOS"
                                    RelayTab.NETWORK -> "//NODES"
                                    RelayTab.SETTINGS -> "//CONFIG"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = 1
                            )
                        }
                        Text(
                            text = if (peers.isNotEmpty()) "${peers.size} NODES LINKED" else "SCANNING FOR RF NODES...",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                color = if (peers.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            ),
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    // Tactical Stealth / GPS Toggle Button
                    Surface(
                        onClick = {
                            viewModel.toggleGps()
                            val msg = if (!isGpsEnabled) "🛰️ RESCUE MODE: GPS Coordinates enabled for SOS" else "🛡️ STEALTH MODE: GPS Disabled. Anti-tracking active."
                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isGpsEnabled) Color(0xFF332005) else Color(0xFF0D2818),
                        border = BorderStroke(1.dp, if (isGpsEnabled) Color(0xFFFFB74D) else Color(0xFF00E676)),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .testTag("gps_stealth_toggle")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isGpsEnabled) "🛰️ GPS ON" else "🛡️ STEALTH",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = if (isGpsEnabled) Color(0xFFFFB74D) else Color(0xFF00E676)
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    // Clear Chat Button (Triggers dialog to clear current thread or all chats)
                    IconButton(
                        onClick = { showClearChatDialog = true },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Clear Chat",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(2.dp))

                    // Manual Mesh Refresh button
                    var isRefreshing by remember { mutableStateOf(false) }
                    val rotationAngle by animateFloatAsState(
                        targetValue = if (isRefreshing) 360f else 0f,
                        animationSpec = tween(durationMillis = 600, easing = LinearEasing),
                        label = "refreshRotation"
                    )
                    IconButton(
                        onClick = {
                            isRefreshing = true
                            viewModel.refreshMesh()
                            android.widget.Toast.makeText(context, "Scanning mesh nodes...", android.widget.Toast.LENGTH_SHORT).show()
                            coroutineScope.launch {
                                kotlinx.coroutines.delay(800)
                                isRefreshing = false
                            }
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Mesh Connections",
                            tint = if (isRefreshing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer(rotationZ = rotationAngle)
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    // Connected peers count badge (Protected single-line layout, prevents "1 \n PEE \n R" bug)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(
                            1.dp,
                            if (peers.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
                        ),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .clickable {
                                isRefreshing = true
                                viewModel.refreshMesh()
                                android.widget.Toast.makeText(context, "Scanning mesh nodes...", android.widget.Toast.LENGTH_SHORT).show()
                                coroutineScope.launch {
                                    kotlinx.coroutines.delay(800)
                                    isRefreshing = false
                                }
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(
                                        color = if (peers.isNotEmpty()) Color(0xFF00E676) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                        shape = CircleShape
                                    )
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "${peers.size} ${if (peers.size == 1) "PEER" else "PEERS"}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = if (peers.isNotEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier.border(
                    BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant)
                )
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    if (currentTab == RelayTab.MESSAGES) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            // Directed recipient alert banner
                            if (selectedRecipientId.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = "🔒", fontSize = 12.sp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "DIRECT 1-ON-1 E2EE: ${selectedRecipientName.uppercase()}",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    onClick = { viewModel.clearRecipient() },
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.padding(start = 6.dp)
                                ) {
                                    Text(
                                        text = "✕ BACK TO GROUP",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    } else if (peers.isEmpty()) {
                        // Warning if no peers are connected - Warm Amber style
                        Surface(
                            color = Color(0xFF1E150B),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.8f)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(10.dp)
                            ) {
                                Text(
                                    text = "⚠️ NO PEERS DETECTED. Messages will be saved in local storage and relayed automatically upon node connection.",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.secondary,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp
                                    )
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Red SOS button for Emergency Broadcast (ONLY in Public Group Chat!)
                        if (!isRecordingAudio && selectedRecipientId.isEmpty()) {
                            Button(
                                onClick = {
                                    val coords = viewModel.getBestCoordinates(context)
                                    viewModel.sendEmergencySos(coords)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.tertiary,
                                    contentColor = MaterialTheme.colorScheme.onTertiary
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(12.dp),
                                elevation = ButtonDefaults.buttonElevation(
                                    defaultElevation = 3.dp,
                                    pressedElevation = 1.dp
                                ),
                                modifier = Modifier
                                    .height(48.dp)
                                    .padding(end = 6.dp)
                                    .testTag("sos_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = "Emergency SOS",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "SOS",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Black,
                                        fontSize = 12.sp
                                    )
                                )
                            }
                        }

                        if (isRecordingAudio) {
                            // Active Walkie-Talkie Recording Bar
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.8f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        // Pulsing Red Recording Indicator
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .background(MaterialTheme.colorScheme.error, CircleShape)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "REC ${AudioHelper.formatDuration(recordingDurationSec)}",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.error,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp
                                            )
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Walkie-Talkie...",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 10.sp
                                            ),
                                            maxLines = 1
                                        )
                                    }

                                    // Cancel Recording Button
                                    IconButton(
                                        onClick = {
                                            AudioHelper.cancelRecording()
                                            isRecordingAudio = false
                                            recordingDurationSec = 0
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Text(
                                            text = "✕",
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Transmit Voice Note Button
                            IconButton(
                                onClick = {
                                    val result = AudioHelper.stopRecording()
                                    isRecordingAudio = false
                                    recordingDurationSec = 0
                                    if (result != null) {
                                        viewModel.sendVoiceNote(
                                            durationSeconds = result.durationSeconds,
                                            base64Audio = result.base64Data,
                                            localFilePath = result.localFile.absolutePath
                                        )
                                    } else {
                                        android.widget.Toast.makeText(context, "Recording too short", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Send,
                                    contentDescription = "Transmit Voice Note",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        } else {
                            TextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                placeholder = {
                                    Text(
                                        text = if (selectedRecipientId.isNotEmpty()) "Private msg..." else "Message or 🎙️...",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                            fontSize = 13.sp
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    disabledIndicatorColor = Color.Transparent,
                                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                                ),
                                singleLine = true,
                                maxLines = 1,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp)
                            )

                            Spacer(modifier = Modifier.width(6.dp))

                            val isInputEmpty = inputText.trim().isEmpty()

                            if (isInputEmpty) {
                                // Walkie-Talkie Push-to-Talk Mic Button
                                IconButton(
                                    onClick = {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                            val started = AudioHelper.startRecording(context)
                                            if (started) {
                                                isRecordingAudio = true
                                                recordingDurationSec = 0
                                            }
                                        } else {
                                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                ) {
                                    Text(
                                        text = "🎙️",
                                        fontSize = 18.sp
                                    )
                                }
                            } else {
                                IconButton(
                                    onClick = {
                                        if (!isInputEmpty) {
                                            viewModel.onSendMessage(inputText.trim())
                                            inputText = ""
                                        }
                                    },
                                    enabled = !isInputEmpty,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Send,
                                        contentDescription = "Send",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5-Tab Material 3 Tactical Navigation Bar (Always Visible Across All Screens)
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
            ) {
                RelayTab.values().forEach { tab ->
                    val isSelected = currentTab == tab
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = { currentTab = tab },
                        icon = {
                            Text(
                                text = tab.icon,
                                fontSize = if (isSelected) 18.sp else 16.sp
                            )
                        },
                        label = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                        )
                    )
                }
            }
        }
    }
}
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Live Incoming Walkie-Talkie Intercom Banner (Instant 1-on-1 Voice Call Alert)
            incomingPttCallFrom?.let { caller ->
                Surface(
                    color = Color(0xFF0F381E),
                    border = BorderStroke(1.5.dp, Color(0xFF00E676)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Text(text = "📻", fontSize = 20.sp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "INCOMING WALKIE-TALKIE CALL",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Black,
                                        color = Color(0xFF00E676),
                                        fontSize = 11.sp
                                    )
                                )
                                Text(
                                    text = "${caller.second} wants to connect on PTT Voice",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = Color.White,
                                        fontSize = 10.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = {
                                    viewModel.acceptPttCall(caller.first, caller.second)
                                    currentTab = RelayTab.PTT
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("ACCEPT", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                            }
                            OutlinedButton(
                                onClick = { viewModel.declinePttCall() },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF5252)),
                                border = BorderStroke(1.dp, Color(0xFFFF5252)),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("DECLINE", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (currentTab) {
                    RelayTab.MESSAGES -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            // Live Peers indicator horizontal row
                            if (peers.isNotEmpty()) {
                                PeersRow(
                                    peers = peers,
                                    selectedRecipientId = selectedRecipientId,
                                    unreadPrivateSenders = unreadPrivateSenders,
                                    onGroupClick = { viewModel.clearRecipient() },
                                    onPeerClick = { id, name ->
                                        if (selectedRecipientId == id) {
                                            viewModel.clearRecipient()
                                        } else {
                                            viewModel.selectRecipient(id, name)
                                        }
                                    }
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                            }

                            // Message list or empty state
                            if (visibleMessages.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                            shape = CircleShape,
                                            modifier = Modifier.size(72.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = if (selectedRecipientId.isNotEmpty()) "🔒" else "📡",
                                                    fontSize = 32.sp
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(16.dp))
                                        Text(
                                            text = if (selectedRecipientId.isNotEmpty()) "Private Chat: ${selectedRecipientName.ifEmpty { "Selected Peer" }}" else "No messages yet",
                                            modifier = Modifier.testTag("empty_state"),
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = if (selectedRecipientId.isNotEmpty()) "Direct 1-on-1 end-to-end encrypted thread. Messages exchanged here are strictly private between you and this device."
                                            else "Your device is scanning for nearby nodes. Send an SOS or type a message to cache it for mesh relay.",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                lineHeight = 20.sp
                                            ),
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            modifier = Modifier.padding(horizontal = 16.dp)
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp)
                                        .testTag("message_list"),
                                    contentPadding = PaddingValues(vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    items(visibleMessages, key = { it.messageId }) { message ->
                                        MessageBubble(
                                            message = message,
                                            myDeviceId = viewModel.myDeviceId,
                                            // NEW: long-press a bubble to delete just that message
                                            onLongPress = { viewModel.deleteMessage(message.messageId) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    RelayTab.PTT -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            PttVoiceTab(
                                viewModel = viewModel,
                                peers = peers,
                                context = context,
                                isRecording = isRecordingAudio,
                                durationSec = recordingDurationSec,
                                onStartRecord = {
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                        val started = AudioHelper.startRecording(context)
                                        if (started) {
                                            isRecordingAudio = true
                                            recordingDurationSec = 0
                                        }
                                    } else {
                                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                onStopRecord = {
                                    val result = AudioHelper.stopRecording()
                                    isRecordingAudio = false
                                    recordingDurationSec = 0
                                    if (result != null) {
                                        if (viewModel.isPttCallActive.value && viewModel.pttTargetId.value.isNotEmpty()) {
                                            viewModel.sendPttLiveVoice(result.durationSeconds, result.base64Data)
                                        } else {
                                            viewModel.sendVoiceNote(result.durationSeconds, result.base64Data)
                                        }
                                    } else {
                                        android.widget.Toast.makeText(context, "Recording too short", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onCancelRecord = {
                                    AudioHelper.cancelRecording()
                                    isRecordingAudio = false
                                    recordingDurationSec = 0
                                }
                            )
                        }
                    }
                    RelayTab.EMERGENCY -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            EmergencyConsoleTab(
                                viewModel = viewModel,
                                context = context,
                                isGpsEnabled = isGpsEnabled,
                                messages = messages
                            )
                        }
                    }
                    RelayTab.NETWORK -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            NetworkRadarTab(
                                viewModel = viewModel,
                                peers = peers
                            )
                        }
                    }
                    RelayTab.SETTINGS -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            DeviceSettingsTab(
                                viewModel = viewModel,
                                context = context,
                                currentPhone = currentPhone,
                                onEditPhone = { showPhoneDialog = true },
                                onShareApp = { showShareDialog = true },
                                onClearChat = {
                                    viewModel.clearAllMessages()
                                    android.widget.Toast.makeText(context, "Local chat database cleared", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
            }
        }
        if (showPhoneDialog) {
            AlertDialog(
                onDismissRequest = { showPhoneDialog = false },
                title = {
                    Text(
                        text = "Emergency Mesh Identity",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column {
                        Text(
                            text = "Set your Mobile Number. When you send messages or SOS offline, nearby friends will see your saved name from their phonebook, preventing impersonation attacks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = phoneInput,
                            onValueChange = { phoneInput = it },
                            label = { Text("Phone Number (e.g. 03001234567)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            userPrefs.edit().putString("user_phone", phoneInput.trim()).apply()
                            currentPhone = phoneInput.trim()
                            showPhoneDialog = false
                        }
                    ) {
                        Text("Save Identity")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showPhoneDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }

        if (showShareDialog) {
            AlertDialog(
                onDismissRequest = { showShareDialog = false },
                containerColor = MaterialTheme.colorScheme.surface,
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "SHARE RELAYNET OFFLINE",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Send RelayNet to nearby devices without internet. Choose transfer method:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Option 1: Fast Quick Share (Recommended)
                        Surface(
                            onClick = {
                                showShareDialog = false
                                com.example.relaynet.util.ApkShareUtil.shareAppFast(context)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = "⚡", fontSize = 22.sp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "Quick Share / Nearby",
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = "FAST",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = 8.sp,
                                                    fontWeight = FontWeight.Black,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                ),
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Wi-Fi Direct (1-2 sec) • Direct 1-tap install",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        // Option 2: Compressed ZIP (.zip)
                        Surface(
                            onClick = {
                                showShareDialog = false
                                com.example.relaynet.util.ApkShareUtil.shareAppAsZip(context)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = "📦", fontSize = 22.sp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Compressed ZIP (.zip)",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    )
                                    Text(
                                        text = "Deflate compressed archive • For extraction & backup",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        // Option 3: Classic Bluetooth (.apk)
                        Surface(
                            onClick = {
                                showShareDialog = false
                                com.example.relaynet.util.ApkShareUtil.shareAppViaBluetooth(context)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = "📶", fontSize = 22.sp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Classic Bluetooth (.apk)",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    )
                                    Text(
                                        text = "Standard Bluetooth OPP (150-250 KB/s - slower)",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showShareDialog = false }) {
                        Text("CLOSE", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }

        if (showClearChatDialog) {
            val isPrivateThread = selectedRecipientId.isNotEmpty()
            AlertDialog(
                onDismissRequest = { showClearChatDialog = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "🗑️", fontSize = 18.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isPrivateThread) "Clear Conversation" else "Clear Chat History",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                text = {
                    Text(
                        text = if (isPrivateThread) {
                            "Delete messages exchanged with $selectedRecipientName?"
                        } else {
                            "Delete all public group chat messages?"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showClearChatDialog = false
                            viewModel.clearCurrentChat()
                            android.widget.Toast.makeText(context, "Chat cleared", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text("CLEAR", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearChatDialog = false }) {
                        Text("CANCEL")
                    }
                }
            )
        }
    }
}

@Composable
fun PeersRow(
    peers: Map<String, String>,
    selectedRecipientId: String,
    unreadPrivateSenders: Set<String> = emptySet(),
    onGroupClick: () -> Unit = {},
    onPeerClick: (String, String) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "peerDot")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "peerPulseAlpha"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(vertical = 8.dp, horizontal = 12.dp)
            .testTag("peers_row")
    ) {
        Text(
            text = "CONNECTED MESH PEERS (TAP TO START DIRECT E2EE CHAT)",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.5.sp
            )
        )
        Spacer(modifier = Modifier.height(6.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            // First Chip: Public Emergency Mesh Group
            item {
                val isGroupSelected = selectedRecipientId.isEmpty()
                Surface(
                    onClick = onGroupClick,
                    color = if (isGroupSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        width = if (isGroupSelected) 1.5.dp else 1.dp,
                        color = if (isGroupSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(text = "📢", fontSize = 12.sp)
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "PUBLIC GROUP",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = if (isGroupSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                fontSize = 11.sp
                            )
                        )
                    }
                }
            }

            // Peer Chips
            items(peers.entries.toList(), key = { it.key }) { (endpointId, displayName) ->
                val isSelected = selectedRecipientId == endpointId
                val hasUnread = unreadPrivateSenders.contains(endpointId)
                val context = LocalContext.current
                val resolvedName = remember(displayName) {
                    com.example.relaynet.util.ContactHelper.resolveContactName(context, displayName)
                }

                Surface(
                    onClick = { onPeerClick(endpointId, resolvedName) },
                    color = if (hasUnread) Color(0xFF003816) else if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        width = if (hasUnread) 2.dp else if (isSelected) 1.5.dp else 1.dp,
                        color = if (hasUnread) Color(0xFF00E676) else if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (hasUnread) 9.dp else 6.dp)
                                .background(
                                    color = if (hasUnread) Color(0xFF00E676) else MaterialTheme.colorScheme.primary.copy(alpha = if (isSelected) 1f else pulseAlpha),
                                    shape = CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = resolvedName,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = if (hasUnread) Color(0xFF00E676) else MaterialTheme.colorScheme.onSurface
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "(${endpointId.take(4)})",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                color = if (hasUnread) Color(0xFF81C784) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        )
                        if (hasUnread) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                color = Color(0xFF00E676),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "NEW",
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Black,
                                    color = Color.Black,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// NEW: onLongPress parameter added - triggers deletion of this single message.
// @OptIn(ExperimentalFoundationApi::class) is required for combinedClickable (onLongClick).
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(message: Message, myDeviceId: String, onLongPress: () -> Unit = {}) {
    val isMe = message.isMine
    val isSosAlert = message.payload.startsWith("🆘") || message.payload.contains("EMERGENCY BROADCAST")

    val bubbleColor = if (isSosAlert) {
        MaterialTheme.colorScheme.tertiaryContainer // Alert red container ONLY for SOS!
    } else if (isMe) {
        MaterialTheme.colorScheme.primaryContainer // Signal green container
    } else {
        MaterialTheme.colorScheme.surfaceVariant // Slate grey container for normal received messages
    }

    val bubbleBorder = if (isSosAlert) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.tertiary) // Alert red border ONLY for SOS!
    } else if (isMe) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.15f))
    }

    val textColor = if (isSosAlert) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else if (isMe) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    val alignment = if (isMe) Alignment.End else Alignment.Start
    val shape = if (isMe) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 2.dp)
    } else {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 2.dp, bottomEnd = 16.dp)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalAlignment = alignment
    ) {
        // Sender Name (if not me)
        if (!isMe) {
            val context = LocalContext.current
            val resolvedSender = remember(message.senderName) {
                com.example.relaynet.util.ContactHelper.resolveContactName(context, message.senderName)
            }
            Text(
                text = resolvedSender.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 10.sp
                ),
                modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
            )
        }

        // Message body - NEW: combinedClickable added so long-press triggers deletion.
        // onClick is a no-op (required by combinedClickable) so normal taps still behave
        // exactly as before; only a long-press does anything new.
        Surface(
            color = bubbleColor,
            shape = shape,
            border = bubbleBorder,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .combinedClickable(
                    onClick = { /* no-op: tapping a bubble does nothing, same as before */ },
                    onLongClick = onLongPress
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                // Emergency broadcast label (ONLY for actual SOS messages)
                if (isSosAlert) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Emergency",
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "EMERGENCY BROADCAST",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Black,
                                color = MaterialTheme.colorScheme.tertiary,
                                letterSpacing = 1.sp
                            )
                        )
                    }
                } else if (!message.isBroadcast && message.recipientId.isNotEmpty()) {
                    // E2EE directed message label
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 6.dp)
                    ) {
                        Text(text = "🔒", fontSize = 11.sp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isMe) {
                                val targetName = message.recipientName.ifEmpty { message.recipientId.take(4) }.substringBefore(" (via")
                                "DIRECT E2EE TO: ${targetName.uppercase()}"
                            } else {
                                "DIRECT E2EE PRIVATE MESSAGE"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                color = if (isMe) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.primary,
                                letterSpacing = 0.5.sp
                            )
                        )
                    }
                }

                // Edge AI Triage Classification Badge
                val triage = remember(message.payload) { com.example.relaynet.ai.EmergencyTriageEngine.classifyEmergency(message.payload) }
                if (triage.category != "CHAT") {
                    Surface(
                        color = if (triage.urgencyLevel == "CRITICAL") MaterialTheme.colorScheme.error.copy(alpha = 0.2f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, if (triage.urgencyLevel == "CRITICAL") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        modifier = Modifier.padding(bottom = 6.dp)
                    ) {
                        Text(
                            text = "${triage.badgeIcon} ${triage.summary}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = 9.sp,
                                color = if (triage.urgencyLevel == "CRITICAL") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }

                // Message payload (Text or Walkie-Talkie Voice Player)
                if (message.payload.startsWith("🎤 VOICE")) {
                    VoiceMessagePlayer(
                        message = message,
                        textColor = textColor
                    )
                } else {
                    Text(
                        text = message.payload,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = textColor,
                            lineHeight = 20.sp
                        )
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Metadata block (Hop count, Delivery Status, Time)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.align(Alignment.End)
                ) {
                    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                    val timeString = remember(message.originTimestamp) {
                        timeFormat.format(Date(message.originTimestamp))
                    }

                    // Hop Count Indicator
                    Surface(
                        color = Color.Black.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        val hopText = if (isMe) {
                            "ORIGIN"
                        } else {
                            when (message.hopCount) {
                                0 -> "⚡ DIRECT LINK"
                                1 -> "🔄 1 RELAY HOP"
                                else -> "🌐 ${message.hopCount} MESH HOPS"
                            }
                        }
                        Text(
                            text = hopText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                color = textColor.copy(alpha = 0.85f)
                            ),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }

                    Text(
                        text = "•",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            color = textColor.copy(alpha = 0.4f)
                        )
                    )

                    // Delivery Status
                    val statusColor = when (message.deliveryStatus) {
                        "SENDING" -> MaterialTheme.colorScheme.secondary // Amber
                        "SENT" -> MaterialTheme.colorScheme.primary // Signal Green
                        "RELAYED" -> MaterialTheme.colorScheme.primary // Signal Green
                        else -> textColor.copy(alpha = 0.8f)
                    }
                    Text(
                        text = message.deliveryStatus,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            color = statusColor
                        )
                    )

                    Text(
                        text = "•",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            color = textColor.copy(alpha = 0.4f)
                        )
                    )

                    // Time
                    Text(
                        text = timeString,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            color = textColor.copy(alpha = 0.7f)
                        )
                    )
                }
            }
        }
    }
}

/**
 * Walkie-Talkie Push-to-Talk Voice Message Player Bubble
 */
@Composable
fun VoiceMessagePlayer(
    message: Message,
    textColor: Color
) {
    val context = LocalContext.current
    val parts = remember(message.payload) {
        if (message.payload.startsWith("🎤 VOICE:")) {
            message.payload.split(":", limit = 3)
        } else {
            message.payload.split("|", limit = 3)
        }
    }
    val durationSec = remember(parts) { parts.getOrNull(1)?.toIntOrNull() ?: 3 }
    val base64Audio = remember(parts) { if (parts.size > 2) parts[2] else "" }

    var isPlaying by remember { mutableStateOf(false) }

    LaunchedEffect(AudioHelper.currentlyPlayingId) {
        isPlaying = AudioHelper.currentlyPlayingId == message.messageId
    }

    DisposableEffect(Unit) {
        onDispose {
            if (AudioHelper.currentlyPlayingId == message.messageId) {
                AudioHelper.stopPlayback()
            }
        }
    }

    Surface(
        color = Color.Black.copy(alpha = 0.18f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            IconButton(
                onClick = {
                    if (isPlaying) {
                        AudioHelper.stopPlayback()
                        isPlaying = false
                    } else {
                        val started = AudioHelper.playAudio(context, base64Audio, message.messageId) {
                            isPlaying = false
                        }
                        isPlaying = started
                    }
                },
                modifier = Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            ) {
                Text(
                    text = if (isPlaying) "⏸" else "▶",
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "📻 WALKIE-TALKIE AUDIO",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Black,
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.primary,
                            letterSpacing = 0.5.sp
                        )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    if (isPlaying) {
                        Text(
                            text = "● PLAYING",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 8.sp,
                                color = Color(0xFF00E676)
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = AudioHelper.formatDuration(durationSec),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        color = textColor.copy(alpha = 0.85f),
                        fontSize = 11.sp
                    )
                )
            }
        }
    }
}


