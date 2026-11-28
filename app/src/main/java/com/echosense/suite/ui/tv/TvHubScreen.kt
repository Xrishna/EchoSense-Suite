package com.echosense.suite.ui.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.echosense.suite.data.SavedTvDevice
import com.echosense.suite.data.TvControlMode
import com.echosense.suite.data.TvTransportType
import com.echosense.suite.tv.DiscoveredTvDevice
import com.echosense.suite.tv.TvHubSnapshot
import com.echosense.suite.tv.TvKeyCodes
import com.echosense.suite.tv.TvPairingState
import com.echosense.suite.ui.components.MetricTile
import com.echosense.suite.ui.components.TelemetryPill
import com.echosense.suite.ui.components.ZincCard
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.RoseAlert
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincMuted
import com.echosense.suite.ui.theme.ZincSurfaceElevated
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TvHubScreen(viewModel: TvHubViewModel) {
    val state by viewModel.snapshot.collectAsStateWithLifecycle()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincCanvas),
    ) {
        val isWideLandscape = maxWidth >= 900.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TvQuickStatusCard(state = state, viewModel = viewModel)

            if (isWideLandscape) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.05f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PairingPinCard(
                            pairingState = state.pairingState,
                            onSubmitPin = viewModel::submitPin,
                            onCancel = viewModel::cancelPairing,
                        )
                        LanDiscoveryCard(state = state, viewModel = viewModel)
                        ManualConnectCard(viewModel = viewModel)
                        SavedDevicesCard(state = state, viewModel = viewModel)
                    }

                    Column(
                        modifier = Modifier
                            .weight(1.25f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RemoteControlPadCard(state = state, viewModel = viewModel)
                        ContextModeReferenceCard(activeMode = state.prefs.controlMode)
                        CommandLogCard(state = state)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PairingPinCard(
                        pairingState = state.pairingState,
                        onSubmitPin = viewModel::submitPin,
                        onCancel = viewModel::cancelPairing,
                    )
                    RemoteControlPadCard(state = state, viewModel = viewModel)
                    LanDiscoveryCard(state = state, viewModel = viewModel)
                    ManualConnectCard(viewModel = viewModel)
                    SavedDevicesCard(state = state, viewModel = viewModel)
                    ContextModeReferenceCard(activeMode = state.prefs.controlMode)
                    CommandLogCard(state = state)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvQuickStatusCard(
    state: TvHubSnapshot,
    viewModel: TvHubViewModel,
) {
    val active = state.activeDevice
    val statusAccent = when {
        state.connected -> EmeraldAccent
        state.connecting || state.awaitingAdbAuthPrompt -> AmberAccent
        else -> ZincTextTertiary
    }

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Tabletop Gesture Hub · Android TV & Projectors",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ZincTextPrimary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TelemetryPill(
                        label = when {
                            state.connected -> "CONNECTED · ${active?.name ?: "TV"}"
                            state.awaitingAdbAuthPrompt -> "ACCEPT ADB PROMPT ON TV"
                            state.connecting -> "CONNECTING..."
                            else -> "DISCONNECTED"
                        },
                        accent = statusAccent,
                        active = state.connected || state.connecting,
                    )
                    TelemetryPill(
                        label = if (state.connected && state.latencyMs > 0L) "${state.latencyMs} ms RTT" else "-- ms",
                        accent = CyanAccent,
                        active = state.connected,
                    )
                    TelemetryPill(
                        label = if (state.prefs.controlMode == TvControlMode.BROWSE_MENU) {
                            "MODE: BROWSE / MENU"
                        } else {
                            "MODE: VIDEO PLAYBACK"
                        },
                        accent = AmberAccent,
                        active = true,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Tabletop Air Control",
                        style = MaterialTheme.typography.bodySmall,
                        color = ZincTextSecondary,
                    )
                    Text(
                        text = if (state.prefs.tabletopGesturesEnabled) "Routing to TV" else "Local Tablet",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.prefs.tabletopGesturesEnabled) EmeraldAccent else ZincTextTertiary,
                    )
                }
                Switch(
                    checked = state.prefs.tabletopGesturesEnabled,
                    onCheckedChange = viewModel::setTabletopGesturesEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ZincCanvas,
                        checkedTrackColor = EmeraldAccent,
                        uncheckedTrackColor = ZincMuted,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MetricTile(
                label = "Paired Device",
                value = active?.name ?: "None",
                subtitle = active?.let { "${it.host} · ${it.transport.name}" } ?: "Scan LAN or enter IP",
                accent = statusAccent,
                modifier = Modifier.weight(1.2f),
            )
            MetricTile(
                label = "Transport Latency",
                value = if (state.connected && state.latencyMs > 0L) "${state.latencyMs} ms" else "-- ms",
                subtitle = state.currentApp.ifBlank { "Idle" },
                accent = CyanAccent,
                modifier = Modifier.weight(0.9f),
            )
            Column(
                modifier = Modifier.weight(1.1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "ACTIVE CONTEXT MODE",
                    style = MaterialTheme.typography.labelMedium,
                    color = ZincTextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.prefs.controlMode == TvControlMode.BROWSE_MENU,
                        onClick = { viewModel.setControlMode(TvControlMode.BROWSE_MENU) },
                        label = { Text("Browse / Menu", style = MaterialTheme.typography.labelMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyanAccent.copy(alpha = 0.18f),
                            selectedLabelColor = CyanAccent,
                            containerColor = ZincSurfaceElevated,
                            labelColor = ZincTextSecondary,
                        ),
                    )
                    FilterChip(
                        selected = state.prefs.controlMode == TvControlMode.VIDEO_PLAYBACK,
                        onClick = { viewModel.setControlMode(TvControlMode.VIDEO_PLAYBACK) },
                        label = { Text("Video Playback", style = MaterialTheme.typography.labelMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AmberAccent.copy(alpha = 0.18f),
                            selectedLabelColor = AmberAccent,
                            containerColor = ZincSurfaceElevated,
                            labelColor = ZincTextSecondary,
                        ),
                    )
                }
            }
        }

        state.connectionError?.let { err ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = err, style = MaterialTheme.typography.bodySmall, color = RoseAlert)
        }
    }
}

@Composable
private fun PairingPinCard(
    pairingState: TvPairingState,
    onSubmitPin: (String) -> Unit,
    onCancel: () -> Unit,
) {
    if (pairingState is TvPairingState.Idle) return
    var pinInput by rememberSaveable { mutableStateOf("") }

    ZincCard(elevated = true, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Android TV Remote v2 Pairing",
            style = MaterialTheme.typography.titleLarge,
            color = AmberAccent,
        )
        Spacer(modifier = Modifier.height(6.dp))
        when (pairingState) {
            is TvPairingState.Connecting -> {
                Text(
                    text = "Connecting TLS pairing socket to ${pairingState.host}:6467...",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            is TvPairingState.AwaitingPin -> {
                Text(
                    text = "Enter the 6-character hex code displayed on ${pairingState.serverName}:",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (it.length <= 6) pinInput = it.uppercase() },
                        label = { Text("6-Char Hex PIN") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AmberAccent,
                            unfocusedBorderColor = ZincBorder,
                            focusedTextColor = ZincTextPrimary,
                            unfocusedTextColor = ZincTextPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { onSubmitPin(pinInput) },
                        enabled = pinInput.length == 6,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = ZincCanvas),
                    ) {
                        Text("Pair")
                    }
                    OutlinedButton(onClick = onCancel, border = BorderStroke(1.dp, ZincBorder)) {
                        Text("Cancel", color = ZincTextSecondary)
                    }
                }
            }
            is TvPairingState.SubmittingPin -> {
                Text("Verifying SHA-256 certificate secret...", style = MaterialTheme.typography.bodySmall, color = CyanAccent)
            }
            is TvPairingState.Paired -> {
                Text("Paired with ${pairingState.serverName}!", style = MaterialTheme.typography.bodySmall, color = EmeraldAccent)
            }
            is TvPairingState.Error -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(pairingState.message, style = MaterialTheme.typography.bodySmall, color = RoseAlert, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = onCancel, border = BorderStroke(1.dp, ZincBorder)) {
                        Text("Dismiss", color = ZincTextSecondary)
                    }
                }
            }
            TvPairingState.Idle -> Unit
        }
    }
}

@Composable
private fun LanDiscoveryCard(
    state: TvHubSnapshot,
    viewModel: TvHubViewModel,
) {
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "mDNS / NSD LAN Discovery",
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
                Text(
                    text = "_androidtvremote2._tcp & _adb._tcp",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            Button(
                onClick = { if (state.isScanning) viewModel.stopScan() else viewModel.startScan() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.isScanning) RoseAlert else CyanAccent,
                    contentColor = ZincCanvas,
                ),
            ) {
                Icon(
                    imageVector = if (state.isScanning) Icons.Rounded.Stop else Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (state.isScanning) "Stop Scan" else "Scan LAN")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        if (state.discoveredDevices.isEmpty()) {
            Text(
                text = if (state.isScanning) "Listening for TVs and Android projectors on Wi-Fi..." else "Tap Scan LAN to discover TVs automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.discoveredDevices.forEach { dev ->
                    DiscoveredDeviceRow(
                        device = dev,
                        onAction = {
                            if (dev.transport == TvTransportType.ATV_REMOTE_V2) {
                                viewModel.pairDiscoveredAtv(dev)
                            } else {
                                viewModel.connectDiscoveredAdb(dev)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveredDeviceRow(
    device: DiscoveredTvDevice,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(ZincSurfaceElevated)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (device.transport == TvTransportType.ATV_REMOTE_V2) Icons.Rounded.Tv else Icons.Rounded.Terminal,
                contentDescription = null,
                tint = if (device.transport == TvTransportType.ATV_REMOTE_V2) CyanAccent else AmberAccent,
                modifier = Modifier.size(18.dp),
            )
            Column {
                Text(device.name, style = MaterialTheme.typography.bodyMedium, color = ZincTextPrimary)
                Text(
                    "${device.host}:${device.port} · ${device.transport.name}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
        }
        Button(
            onClick = onAction,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = ZincCanvas),
        ) {
            Text(
                text = if (device.transport == TvTransportType.ATV_REMOTE_V2) "Pair PIN" else "ADB Connect",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ManualConnectCard(viewModel: TvHubViewModel) {
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("6467") }

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Direct IP / Wireless ADB Fallback",
            style = MaterialTheme.typography.titleLarge,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("TV / Projector IP") },
                placeholder = { Text("192.168.1.50") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CyanAccent,
                    unfocusedBorderColor = ZincBorder,
                    focusedTextColor = ZincTextPrimary,
                    unfocusedTextColor = ZincTextPrimary,
                ),
                modifier = Modifier.weight(1.4f),
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter(Char::isDigit).take(5) },
                label = { Text("Port") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CyanAccent,
                    unfocusedBorderColor = ZincBorder,
                    focusedTextColor = ZincTextPrimary,
                    unfocusedTextColor = ZincTextPrimary,
                ),
                modifier = Modifier.weight(0.7f),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { viewModel.startManualAtvPairing(host, port.toIntOrNull() ?: 6467) },
                enabled = host.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = ZincCanvas),
                modifier = Modifier.weight(1f),
            ) {
                Text("Pair ATV v2 (6467)")
            }
            OutlinedButton(
                onClick = {
                    val adbPort = port.toIntOrNull()?.takeIf { it != 6467 && it != 6466 } ?: 5555
                    viewModel.connectManualAdb(host, adbPort)
                },
                enabled = host.isNotBlank(),
                border = BorderStroke(1.dp, AmberAccent.copy(alpha = 0.6f)),
                modifier = Modifier.weight(1f),
            ) {
                Text("Wireless ADB (5555)", color = AmberAccent)
            }
        }
    }
}

@Composable
private fun SavedDevicesCard(state: TvHubSnapshot, viewModel: TvHubViewModel) {
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Saved TVs & Projectors",
            style = MaterialTheme.typography.titleLarge,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (state.prefs.savedDevices.isEmpty()) {
            Text(
                text = "No paired devices saved yet.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.prefs.savedDevices.forEach { dev ->
                    val isCurrent = state.activeDevice?.id == dev.id && state.connected
                    SavedDeviceRow(
                        device = dev,
                        isConnected = isCurrent,
                        onConnectToggle = {
                            if (isCurrent) viewModel.disconnect() else viewModel.connectSaved(dev)
                        },
                        onForget = { viewModel.forgetDevice(dev.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedDeviceRow(
    device: SavedTvDevice,
    isConnected: Boolean,
    onConnectToggle: () -> Unit,
    onForget: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(ZincSurfaceElevated)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(device.name, style = MaterialTheme.typography.bodyMedium, color = ZincTextPrimary)
            val port = if (device.transport == TvTransportType.ATV_REMOTE_V2) device.remotePort else device.adbPort
            Text(
                "${device.host}:$port · ${device.transport.name}",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextSecondary,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(
                onClick = onConnectToggle,
                border = BorderStroke(1.dp, if (isConnected) RoseAlert else EmeraldAccent),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = if (isConnected) Icons.Rounded.LinkOff else Icons.Rounded.CastConnected,
                    contentDescription = null,
                    tint = if (isConnected) RoseAlert else EmeraldAccent,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    if (isConnected) "Disconnect" else "Connect",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isConnected) RoseAlert else EmeraldAccent,
                )
            }
            IconButton(onClick = onForget, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Forget device",
                    tint = ZincTextTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun RemoteControlPadCard(state: TvHubSnapshot, viewModel: TvHubViewModel) {
    val enabled = state.connected

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Remote Pad & Key Injection",
                style = MaterialTheme.typography.titleLarge,
                color = ZincTextPrimary,
            )
            OutlinedButton(
                onClick = { viewModel.sendKey(TvKeyCodes.POWER, "POWER") },
                enabled = enabled,
                border = BorderStroke(1.dp, RoseAlert.copy(alpha = 0.5f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Power", style = MaterialTheme.typography.labelMedium, color = RoseAlert)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // D-Pad Cluster
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                RemoteKeyButton("UP", Icons.Rounded.KeyboardArrowUp, enabled) {
                    viewModel.sendKey(TvKeyCodes.DPAD_UP, "DPAD_UP")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RemoteKeyButton("LEFT", Icons.AutoMirrored.Rounded.KeyboardArrowLeft, enabled) {
                        viewModel.sendKey(TvKeyCodes.DPAD_LEFT, "DPAD_LEFT")
                    }
                    Button(
                        onClick = { viewModel.sendKey(TvKeyCodes.DPAD_CENTER, "DPAD_CENTER (OK)") },
                        enabled = enabled,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = ZincCanvas),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("OK", style = MaterialTheme.typography.titleMedium)
                    }
                    RemoteKeyButton("RIGHT", Icons.AutoMirrored.Rounded.KeyboardArrowRight, enabled) {
                        viewModel.sendKey(TvKeyCodes.DPAD_RIGHT, "DPAD_RIGHT")
                    }
                }
                RemoteKeyButton("DOWN", Icons.Rounded.KeyboardArrowDown, enabled) {
                    viewModel.sendKey(TvKeyCodes.DPAD_DOWN, "DPAD_DOWN")
                }
            }

            // Nav + Media + Volume Cluster
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    RemoteTextKeyButton("Back", Icons.AutoMirrored.Rounded.Undo, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.BACK, "BACK")
                    }
                    RemoteTextKeyButton("Home", Icons.Rounded.Home, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.HOME, "HOME")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    RemoteTextKeyButton("-10s", Icons.Rounded.FastRewind, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.MEDIA_REWIND, "-10s REWIND")
                    }
                    RemoteTextKeyButton("Play", Icons.Rounded.PlayArrow, enabled, Modifier.weight(1f), CyanAccent) {
                        viewModel.sendKey(TvKeyCodes.MEDIA_PLAY_PAUSE, "PLAY/PAUSE")
                    }
                    RemoteTextKeyButton("+10s", Icons.Rounded.FastForward, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.MEDIA_FAST_FORWARD, "+10s FORWARD")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    RemoteTextKeyButton("Vol -", Icons.AutoMirrored.Rounded.VolumeDown, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.VOLUME_DOWN, "VOL -")
                    }
                    RemoteTextKeyButton("Mute", Icons.AutoMirrored.Rounded.VolumeOff, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.VOLUME_MUTE, "MUTE")
                    }
                    RemoteTextKeyButton("Vol +", Icons.AutoMirrored.Rounded.VolumeUp, enabled, Modifier.weight(1f)) {
                        viewModel.sendKey(TvKeyCodes.VOLUME_UP, "VOL +")
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteKeyButton(
    desc: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, ZincBorder),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = desc, tint = if (enabled) ZincTextPrimary else ZincTextTertiary)
    }
}

@Composable
private fun RemoteTextKeyButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    accent: Color = ZincTextPrimary,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, ZincBorder),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = modifier,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) accent else ZincTextTertiary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (enabled) ZincTextPrimary else ZincTextTertiary)
    }
}

@Composable
private fun ContextModeReferenceCard(activeMode: TvControlMode) {
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Context-Aware Air Gesture Map (20–60 cm)",
            style = MaterialTheme.typography.titleLarge,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))

        val rows = if (activeMode == TvControlMode.BROWSE_MENU) {
            listOf(
                "Swipe Left / Right" to "DPAD_LEFT / DPAD_RIGHT",
                "Vertical Slide Up / Down" to "DPAD_UP / DPAD_DOWN",
                "Air Tap / Fist Clench" to "DPAD_CENTER (OK)",
                "Pull-Back" to "BACK",
                "Long Palm Hold (1.2 s)" to "HOME",
            )
        } else {
            listOf(
                "Quick Left / Right" to "-10s / +10s Seek",
                "Clutch + Horizontal Slide" to "Continuous Seek",
                "Vertical Slide Up / Down" to "TV Volume Up / Down",
                "Palm Push / Air Tap" to "Play / Pause",
                "Pull-Back / Long Hold" to "BACK / HOME",
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            rows.forEach { (gesture, action) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(ZincSurfaceElevated)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(gesture, style = MaterialTheme.typography.bodySmall, color = ZincTextPrimary)
                    Text(action, style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                }
            }
        }
    }
}

@Composable
private fun CommandLogCard(state: TvHubSnapshot) {
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Injected TV Command Log",
            style = MaterialTheme.typography.titleLarge,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        if (state.recentCommands.isEmpty()) {
            Text(
                text = "Pair or connect a TV/projector to view injected commands.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                state.recentCommands.take(6).forEach { cmd ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(ZincSurfaceElevated)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "${fmt.format(Date(cmd.timestampMs))} · ${cmd.keyLabel}",
                            style = MaterialTheme.typography.labelMedium,
                            color = EmeraldAccent,
                        )
                        Text(
                            "${cmd.transport.name} · ${cmd.mode.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ZincTextSecondary,
                        )
                    }
                }
            }
        }
    }
}
