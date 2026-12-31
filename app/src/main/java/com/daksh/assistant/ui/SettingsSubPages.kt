package com.daksh.assistant.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.SettingsApplications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.data.ApiKeyEntry
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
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
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SettingsSubPage {
    MENU,
    API_KEYS_MODEL,
    VOICE_PROVIDER,
    MEDIA_GENERATION_API,
    BUBBLE_AVATAR,
    TOOLS_PLUGINS,
    NOTIFICATION_AUTO_REPLY,
    CALL_BACK_TIMER,
    PERMISSIONS_ACCESSIBILITY,
}

@Composable
internal fun SettingsSubPageTopBar(
    title: String,
    subtitle: String,
    accentColor: Color = EmeraldPrimary,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.88f))
            .border(1.dp, accentColor.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.testTag("settings_subpage_back_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "वापस",
                tint = accentColor,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontSize = 11.sp,
                ),
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SettingsMenuCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeColor: Color,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(InputSurface.copy(alpha = 0.86f))
            .border(1.dp, accentColor.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(accentColor.copy(alpha = 0.14f))
                .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accentColor,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                ),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                ),
                color = TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor.copy(alpha = 0.16f))
                    .border(1.dp, badgeColor.copy(alpha = 0.42f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = badgeColor,
                    maxLines = 1,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun MultiGeminiKeyManagerPanel(
    accentColor: Color = EmeraldPrimary,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allKeys by ApiKeyManager.keysFlow.collectAsStateWithLifecycle()
    val activeKeyId by ApiKeyManager.activeKeyIdFlow.collectAsStateWithLifecycle()
    val geminiKeys = remember(allKeys) { allKeys.filter { it.provider == ApiProvider.GEMINI } }

    var showAddDialog by remember { mutableStateOf(false) }
    var testingIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Lazy initialization strictly off Main Thread (never triggers ANR)
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching { ApiKeyManager.init(context.applicationContext) }
        }
    }

    HudPanel(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "मल्टी-API की ऑटो-रोटेशन (${geminiKeys.size})",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                )
                Text(
                    text = "HTTP 429 या 403 आने पर 60s कूलडाउन लगाकर अगली सक्रिय की अपने-आप चलेगी।",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                    ),
                    color = TextMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = { showAddDialog = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = VoidBlack,
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("settings_add_gemini_key_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "नई की जोड़ें",
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "जोड़ें",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = { openAiStudioApiKeyPage(context) },
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.50f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("settings_get_gemini_api_key_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = "Open Google AI Studio API Keys",
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Get API Key (aistudio.google.com)",
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold,
                ),
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (geminiKeys.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelElevated.copy(alpha = 0.6f))
                    .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                Text(
                    text = "अभी कोई अतिरिक्त Gemini API की नहीं जुड़ी है। ऊपर \"जोड़ें\" दबाकर Key 1, Key 2, Key 3 सेव करें।",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    color = TextSecondary,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                geminiKeys.forEach { entry ->
                    val isActive = entry.id == activeKeyId
                    val isTesting = entry.id in testingIds
                    MultiKeyItemCard(
                        entry = entry,
                        isActive = isActive,
                        isTesting = isTesting,
                        accentColor = accentColor,
                        onSelectActive = {
                            scope.launch(Dispatchers.IO) {
                                ApiKeyManager.setActiveKey(entry.id)
                            }
                        },
                        onToggleEnabled = { enabled ->
                            scope.launch(Dispatchers.IO) {
                                ApiKeyManager.toggleKeyEnabled(entry.id, enabled)
                            }
                        },
                        onTest = {
                            testingIds = testingIds + entry.id
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    ApiKeyManager.testKey(entry.id)
                                }
                                testingIds = testingIds - entry.id
                                Toast.makeText(
                                    context,
                                    "${entry.label}: ${res.message}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onDelete = {
                            scope.launch(Dispatchers.IO) {
                                ApiKeyManager.deleteKey(entry.id)
                            }
                        },
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddGeminiKeyDialog(
            suggestedLabel = "Key ${geminiKeys.size + 1}",
            onDismiss = { showAddDialog = false },
            onSave = { label, rawKey ->
                showAddDialog = false
                scope.launch {
                    val created = withContext(Dispatchers.IO) {
                        ApiKeyManager.init(context.applicationContext)
                        ApiKeyManager.addKey(ApiProvider.GEMINI, label, rawKey)
                    }
                    Toast.makeText(
                        context,
                        if (created != null) "${created.label} सेव हो गई" else "सही API की डालें",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }
}

@Composable
private fun MultiKeyItemCard(
    entry: ApiKeyEntry,
    isActive: Boolean,
    isTesting: Boolean,
    accentColor: Color,
    onSelectActive: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val now = remember(entry.cooldownUntilMs, entry.lastStatus, entry.isEnabled, entry.lastTestedAtMs) {
        System.currentTimeMillis()
    }
    val remainingSec = ((entry.cooldownUntilMs - now) / 1000L).coerceAtLeast(0L)
    val isInvalidKey = entry.lastStatus.contains("INVALID", ignoreCase = true) ||
        entry.lastStatus.contains("HTTP 401", ignoreCase = true) ||
        entry.lastStatus.contains("HTTP 403", ignoreCase = true)
    val is429Limit = entry.lastStatus.contains("429", ignoreCase = true)
    val isOtherFailure = entry.lastStatus.contains("FAIL", ignoreCase = true) ||
        entry.lastStatus.contains("HTTP 40", ignoreCase = true)
    val isCooling = entry.isEnabled && entry.cooldownUntilMs > now && !isInvalidKey && !is429Limit && !isOtherFailure

    val (statusText, statusColor, statusBg) = when {
        !entry.isEnabled -> Triple("OFF", TextMuted, PanelElevated)
        isInvalidKey -> Triple("INVALID KEY", SignalDanger, DangerWash)
        is429Limit -> Triple("429 LIMIT", SignalAmber, AmberWash)
        isOtherFailure -> Triple(entry.lastStatus.ifBlank { "FAILED" }, SignalDanger, DangerWash)
        isCooling -> Triple("COOLDOWN ${remainingSec}s", SignalAmber, AmberWash)
        entry.lastStatus.startsWith("ACTIVE") || isActive -> Triple("ACTIVE ✅", SignalEmerald, EmeraldGlowWash)
        else -> Triple("READY", NeonMint, PanelElevated)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelElevated.copy(alpha = 0.72f))
            .border(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) accentColor.copy(alpha = 0.75f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onSelectActive)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = if (isActive) accentColor else TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.maskedKey,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                        ),
                        color = TextMuted,
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(statusBg)
                    .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = statusColor,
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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = accentColor,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = "टेस्ट",
                            tint = accentColor,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "टेस्ट",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = TextPrimary,
                    )
                }
                Switch(
                    checked = entry.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = VoidBlack,
                        checkedTrackColor = accentColor,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = InputSurface,
                    ),
                )
            }

            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "की हटाएं",
                    tint = SignalDanger.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
private fun AddGeminiKeyDialog(
    suggestedLabel: String,
    onDismiss: () -> Unit,
    onSave: (label: String, keyValue: String) -> Unit,
) {
    var label by remember { mutableStateOf(suggestedLabel) }
    var keyValue by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelElevated,
        title = {
            Text(
                text = "नई Gemini API की जोड़ें",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = EmeraldPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("लेबल (जैसे Key 1, Key 2)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldPrimary,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = keyValue,
                    onValueChange = { keyValue = it },
                    label = { Text("Gemini API Key (AIza...)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldPrimary,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(label.trim(), keyValue.trim()) },
                enabled = keyValue.trim().length >= 12,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldPrimary,
                    contentColor = VoidBlack,
                ),
            ) {
                Text("सेव करें")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("रद्द करें", color = TextSecondary)
            }
        },
    )
}

@Composable
internal fun PermissionsLiveStatusCard(
    hasOverlayPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    isAccessibilityEnabledInSettings: Boolean = false,
    hasNotificationPermission: Boolean,
    hasPhoneContactsPermission: Boolean,
    hasCameraPermission: Boolean,
) {
    val context = LocalContext.current
    val hasMicPermission = remember {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
    val items = listOf(
        Triple("Overlay (फ़्लोटिंग बबल)", hasOverlayPermission, null),
        Triple(
            "Accessibility (स्क्रीन कंट्रोल)",
            isAccessibilityEnabled,
            if (!isAccessibilityEnabled && isAccessibilityEnabledInSettings) "री-कनेक्ट करें (OFF → ON)" else null,
        ),
        Triple("Notifications (सूचनाएं)", hasNotificationPermission, null),
        Triple("Microphone (वॉइस)", hasMicPermission, null),
        Triple("Contacts / Phone (कॉलिंग)", hasPhoneContactsPermission, null),
        Triple("Camera (कैमरा विज़न)", hasCameraPermission, null),
    )

    HudPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "लाइव परमिशन स्थिति",
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = TextPrimary,
        )
        Spacer(modifier = Modifier.height(10.dp))
        items.forEachIndexed { idx, (label, granted, customDeniedLabel) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = if (granted) SignalEmerald else SignalAmber,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = if (granted) TextPrimary else TextSecondary,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (granted) EmeraldGlowWash else AmberWash)
                        .border(
                            1.dp,
                            (if (granted) SignalEmerald else SignalAmber).copy(alpha = 0.45f),
                            RoundedCornerShape(6.dp),
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (granted) "ON" else (customDeniedLabel ?: "OFF"),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                        ),
                        color = if (granted) SignalEmerald else SignalAmber,
                    )
                }
            }
            if (idx < items.lastIndex) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = EmeraldSubtleBorder.copy(alpha = 0.45f),
                )
            }
        }
    }
}

@Composable
internal fun AndroidSystemShortcutsCard() {
    val context = LocalContext.current
    HudPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Android सिस्टम सेटिंग्स शॉर्टकट",
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = TextPrimary,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = { openAppInfoSettings(context) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, EmeraldBorder),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("open_app_info_settings_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SettingsApplications,
                    contentDescription = "App Settings",
                    tint = EmeraldPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "ऐप सेटिंग्स",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                )
            }
            OutlinedButton(
                onClick = { openBatterySettings(context) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.5f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("open_battery_settings_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.BatteryChargingFull,
                    contentDescription = "Battery Settings",
                    tint = SignalAmber,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "बैटरी सेवर",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun openAppInfoSettings(context: Context) {
    try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "ऐप सेटिंग्स नहीं खुल सकीं।", Toast.LENGTH_SHORT).show()
    }
}

private fun openBatterySettings(context: Context) {
    try {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: Exception) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

internal fun openAiStudioApiKeyPage(context: Context) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ApiKeyManager.AI_STUDIO_API_KEY_URL))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(
            context,
            "Unable to open browser. Visit aistudio.google.com/app/apikey",
            Toast.LENGTH_SHORT,
        ).show()
    }
}
