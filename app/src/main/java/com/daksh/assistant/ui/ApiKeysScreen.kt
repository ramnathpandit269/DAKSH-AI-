package com.daksh.assistant.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.data.ApiKeyEntry
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R
import kotlinx.coroutines.launch

@Composable
fun ApiKeysScreen(
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keys by ApiKeyManager.keysFlow.collectAsStateWithLifecycle()
    val activeKeyId by ApiKeyManager.activeKeyIdFlow.collectAsStateWithLifecycle()
    val accent = remember(activePersona.secondaryColorHex) {
        Color(activePersona.secondaryColorHex)
    }

    var showAddDialog by remember { mutableStateOf(false) }
    var testingKeyIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var revealedKeyIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val readyCount = remember(keys) { keys.count { it.isEnabled && !it.isCoolingDown } }
    val coolingCount = remember(keys) { keys.count { it.isEnabled && it.isCoolingDown } }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 620.dp)
                .padding(horizontal = 16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.api_keys_screen_title),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "AUTO-FAILOVER POOL · ${keys.size} KEYS",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            letterSpacing = 1.sp,
                            fontSize = 10.sp,
                        ),
                        color = accent.copy(alpha = 0.88f),
                    )
                }

                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(InputSurface.copy(alpha = 0.9f))
                        .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(12.dp))
                        .testTag("api_keys_open_settings"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = stringResource(R.string.nav_settings),
                        tint = accent,
                    )
                }
            }

            // Summary telemetry row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PoolMetricTile(
                    label = "TOTAL",
                    value = keys.size.toString(),
                    color = accent,
                    modifier = Modifier.weight(1f),
                )
                PoolMetricTile(
                    label = "READY",
                    value = readyCount.toString(),
                    color = SignalEmerald,
                    modifier = Modifier.weight(1f),
                )
                PoolMetricTile(
                    label = "COOLDOWN",
                    value = coolingCount.toString(),
                    color = if (coolingCount > 0) SignalAmber else TextMuted,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Prominent + Add API Key CTA
            Button(
                onClick = { showAddDialog = true },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldPrimary,
                    contentColor = VoidBlack,
                ),
                contentPadding = PaddingValues(vertical = 13.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_api_key_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "+ Add API Key (Gemini / Groq / Fireworks)",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (keys.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 24.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(EmeraldGlowWash)
                                .border(1.dp, EmeraldBorder, RoundedCornerShape(18.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Key,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Text(
                            text = "अभी कोई API Key नहीं जुड़ी है",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = TextPrimary,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "ऊपर \"+ Add API Key\" दबाकर 10+ Gemini, Groq या Fireworks AI Keys जोड़ें। 429 या टाइमआउट होने पर दक्ष अपने आप अगली Key पर स्विच कर देगा।",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                lineHeight = 19.sp,
                            ),
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("api_keys_list"),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(items = keys, key = { it.id }) { entry ->
                        ApiKeyCard(
                            entry = entry,
                            isActive = entry.id == activeKeyId,
                            isRevealed = entry.id in revealedKeyIds,
                            isTesting = entry.id in testingKeyIds,
                            accentColor = accent,
                            onSetActive = {
                                ApiKeyManager.setActiveKey(entry.id)
                                Toast.makeText(context, "${entry.label} active", Toast.LENGTH_SHORT).show()
                            },
                            onToggleReveal = {
                                revealedKeyIds = if (entry.id in revealedKeyIds) {
                                    revealedKeyIds - entry.id
                                } else {
                                    revealedKeyIds + entry.id
                                }
                            },
                            onToggleEnabled = { enabled ->
                                ApiKeyManager.toggleKeyEnabled(entry.id, enabled)
                            },
                            onTest = {
                                if (entry.id !in testingKeyIds) {
                                    testingKeyIds = testingKeyIds + entry.id
                                    scope.launch {
                                        val res = ApiKeyManager.testKey(entry.id)
                                        testingKeyIds = testingKeyIds - entry.id
                                        Toast.makeText(
                                            context,
                                            "${entry.label}: ${res.message}",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                            onDelete = {
                                ApiKeyManager.deleteKey(entry.id)
                                Toast.makeText(context, "${entry.label} removed", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddApiKeyDialog(
            accentColor = accent,
            onDismiss = { showAddDialog = false },
            onSave = { provider, label, keyValue ->
                val created = ApiKeyManager.addKey(provider, label, keyValue)
                if (created != null) {
                    Toast.makeText(context, "Added ${created.label}", Toast.LENGTH_SHORT).show()
                    showAddDialog = false
                } else {
                    Toast.makeText(context, "Please enter a valid API key", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

@Composable
private fun PoolMetricTile(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(PanelSolid.copy(alpha = 0.92f))
            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(12.dp))
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = color,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                letterSpacing = 0.8.sp,
            ),
            color = TextMuted,
        )
    }
}

@Composable
private fun ApiKeyCard(
    entry: ApiKeyEntry,
    isActive: Boolean,
    isRevealed: Boolean,
    isTesting: Boolean,
    accentColor: Color,
    onSetActive: () -> Unit,
    onToggleReveal: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val providerColor = when (entry.provider) {
        ApiProvider.GEMINI -> EmeraldPrimary
        ApiProvider.GROQ -> NeonMint
        ApiProvider.FIREWORKS -> SignalAmber
        ApiProvider.ELEVENLABS -> com.daksh.assistant.ui.theme.TealCyan
    }
    val statusColor = when {
        !entry.isEnabled -> TextMuted
        entry.isCoolingDown -> SignalAmber
        entry.lastStatus == "OK" -> SignalEmerald
        entry.lastStatus.startsWith("INVALID") || entry.lastStatus.startsWith("HTTP") -> SignalDanger
        else -> accentColor
    }
    val statusText = when {
        !entry.isEnabled -> "DISABLED"
        entry.isCoolingDown -> "COOLDOWN ${entry.cooldownRemainingSec}s"
        entry.lastLatencyMs > 0L && entry.lastStatus == "OK" -> "OK · ${entry.lastLatencyMs}ms"
        else -> entry.lastStatus
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PanelSolid.copy(alpha = 0.94f))
            .border(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) EmeraldPrimary else EmeraldSubtleBorder,
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onSetActive)
            .padding(14.dp)
            .testTag("api_key_card_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = entry.provider.shortBadge,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = VoidBlack,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(providerColor)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                )
                Text(
                    text = entry.label.ifBlank { entry.provider.displayName },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isActive) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Active key",
                        tint = EmeraldPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Switch(
                checked = entry.isEnabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = EmeraldPrimary,
                    uncheckedThumbColor = TextMuted,
                    uncheckedTrackColor = InputSurface,
                ),
            )
        }

        // Masked / revealed key + status pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(InputSurface)
                .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (isRevealed) entry.keyValue else entry.maskedKey,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.sp,
                ),
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onToggleReveal) {
                Icon(
                    imageVector = if (isRevealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (isRevealed) "Hide key" else "Show key",
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        when {
                            entry.isCoolingDown -> AmberWash
                            entry.lastStatus.startsWith("INVALID") -> DangerWash
                            else -> EmeraldGlowWash
                        },
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = statusColor,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, EmeraldBorder),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = EmeraldPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Test",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = EmeraldPrimary,
                        )
                    }
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Delete API key",
                        tint = SignalDanger.copy(alpha = 0.85f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddApiKeyDialog(
    accentColor: Color,
    onDismiss: () -> Unit,
    onSave: (ApiProvider, String, String) -> Unit,
) {
    var selectedProvider by remember { mutableStateOf(ApiProvider.GEMINI) }
    var labelInput by remember { mutableStateOf("") }
    var keyInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelElevated,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = "Add API Key",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ApiProvider.entries.forEach { provider ->
                        val selected = provider == selectedProvider
                        FilterChip(
                            selected = selected,
                            onClick = { selectedProvider = provider },
                            label = {
                                Text(
                                    text = provider.displayName,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = EmeraldPrimary,
                                selectedLabelColor = VoidBlack,
                                containerColor = InputSurface,
                                labelColor = TextSecondary,
                            ),
                        )
                    }
                }

                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    label = { Text("Label (optional)") },
                    placeholder = { Text("e.g. Personal #2") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accentColor,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text("${selectedProvider.shortBadge} API Key") },
                    placeholder = { Text(selectedProvider.keyHint) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accentColor,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_api_key_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(selectedProvider, labelInput, keyInput) },
                enabled = keyInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldPrimary,
                    contentColor = VoidBlack,
                ),
                modifier = Modifier.testTag("save_api_key_dialog_button"),
            ) {
                Text("Save Key", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        },
    )
}
