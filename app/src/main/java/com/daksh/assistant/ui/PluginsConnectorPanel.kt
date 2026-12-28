package com.daksh.assistant.ui

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.notifications.NotificationPrefs
import com.daksh.assistant.notifications.NotificationRadarService
import com.daksh.assistant.plugins.PluginConnectorState
import com.daksh.assistant.plugins.PluginManager
import com.daksh.assistant.plugins.PluginStatus
import com.daksh.assistant.scheduler.ScheduledActionManager
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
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
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.ToolsConfig
import kotlinx.coroutines.launch

@Composable
fun PluginsConnectorPanel(
    searchQuery: String,
    accentColor: Color,
    toolsConfig: ToolsConfig = ToolsConfig(),
    onToggleTool: (DakshTool, Boolean) -> Unit = { _, _ -> },
    onOpenApiKeys: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val plugins by PluginManager.pluginsFlow.collectAsStateWithLifecycle()
    var testingIds by remember { mutableStateOf(setOf<String>()) }
    var isRefreshing by remember { mutableStateOf(false) }
    var showAddPluginDialog by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(Unit) {
        isRefreshing = true
        PluginManager.refreshAll(context)
        isRefreshing = false
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    isRefreshing = true
                    PluginManager.refreshAll(context)
                    isRefreshing = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filtered = remember(plugins, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            plugins
        } else {
            plugins.filter {
                it.name.lowercase().contains(q) ||
                    it.category.lowercase().contains(q) ||
                    it.description.lowercase().contains(q)
            }
        }
    }

    val (connectedCount, totalCount) = remember(plugins) { PluginManager.connectedCount(plugins) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(InputSurface.copy(alpha = 0.85f))
            .border(1.dp, accentColor.copy(alpha = 0.34f), RoundedCornerShape(16.dp))
            .padding(14.dp)
            .testTag("plugins_connector_panel"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "लाइव प्लगइन कनेक्टर्स",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(EmeraldGlowWash)
                        .border(1.dp, SignalEmerald.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "Connected: $connectedCount / Total: $totalCount",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.5.sp,
                        ),
                        color = NeonMint,
                    )
                }
            }
            IconButton(
                onClick = {
                    scope.launch {
                        isRefreshing = true
                        PluginManager.refreshAll(context)
                        isRefreshing = false
                        Toast.makeText(context, "सभी प्लगइन री-चेक हो गए", Toast.LENGTH_SHORT).show()
                    }
                },
                enabled = !isRefreshing,
                modifier = Modifier.testTag("plugins_refresh_button"),
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = accentColor,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "री-चेक करें",
                        tint = accentColor,
                    )
                }
            }
        }

        Button(
            onClick = { showAddPluginDialog = true },
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = accentColor,
                contentColor = VoidBlack,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("add_custom_plugin_button"),
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "+ Custom REST / Webhook Plugin जोड़ें",
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }

        HorizontalDivider(color = EmeraldSubtleBorder)

        if (filtered.isEmpty()) {
            Text(
                text = "कोई प्लगइन नहीं मिला — दूसरा नाम या कैटेगरी खोजें।",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            filtered.forEach { plugin ->
                val isBusy = plugin.id in testingIds
                PluginConnectorCard(
                    plugin = plugin,
                    isBusy = isBusy,
                    accentColor = accentColor,
                    onPrimaryAction = {
                        when {
                            plugin.isCustom && plugin.customPluginId != null -> {
                                scope.launch {
                                    testingIds = testingIds + plugin.id
                                    val (ok, detail) = PluginManager.verifyCustomPlugin(
                                        context,
                                        plugin.customPluginId,
                                    )
                                    testingIds = testingIds - plugin.id
                                    Toast.makeText(
                                        context,
                                        "${plugin.name}: ${if (ok) "Connected ✅" else "Failed"} ($detail)",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                            plugin.id == PluginManager.ID_USAGE_STATS && plugin.status == PluginStatus.PERMISSION_NEEDED -> {
                                DeviceStatsReader.openUsageAccessSettings(context)
                            }
                            plugin.id == PluginManager.ID_ACCESSIBILITY && plugin.status == PluginStatus.PERMISSION_NEEDED -> {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        },
                                    )
                                }
                            }
                            plugin.id == PluginManager.ID_NOTIFICATION_RADAR && plugin.status == PluginStatus.PERMISSION_NEEDED -> {
                                NotificationRadarService.openNotificationAccessSettings(context)
                            }
                            plugin.id == PluginManager.ID_EXACT_ALARMS && plugin.status == PluginStatus.PERMISSION_NEEDED -> {
                                ScheduledActionManager.openExactAlarmSettings(context)
                            }
                            plugin.id == PluginManager.ID_GOOGLE_SEARCH && plugin.status == PluginStatus.KEY_NEEDED -> {
                                onOpenApiKeys()
                            }
                            else -> {
                                scope.launch {
                                    testingIds = testingIds + plugin.id
                                    val list = PluginManager.refreshAll(context)
                                    testingIds = testingIds - plugin.id
                                    val updated = list.firstOrNull { it.id == plugin.id }
                                    if (updated != null) {
                                        Toast.makeText(
                                            context,
                                            "${updated.name}: ${updated.status.badgeHi} (${updated.detail})",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            }
                        }
                    },
                    onDisconnect = if (plugin.isCustom && plugin.customPluginId != null && plugin.status == PluginStatus.CONNECTED) {
                        {
                            scope.launch {
                                PluginManager.disconnectCustomPlugin(context, plugin.customPluginId, remove = false)
                                Toast.makeText(context, "${plugin.name} डिस्कनेक्ट हो गया", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else null,
                    onDeleteCustom = if (plugin.isCustom && plugin.customPluginId != null) {
                        {
                            scope.launch {
                                PluginManager.disconnectCustomPlugin(context, plugin.customPluginId, remove = true)
                                Toast.makeText(context, "${plugin.name} हटाया गया", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else null,
                )
            }
        }

        // Single unified quick app-tool permissions section (no duplicate bottom card)
        val filteredAppTools = remember(searchQuery) {
            val q = searchQuery.trim().lowercase()
            DakshTool.entries.filter { tool ->
                tool != DakshTool.GMAIL_TOOLS && (
                    q.isEmpty() ||
                        tool.labelHi.lowercase().contains(q) ||
                        tool.captionHi.lowercase().contains(q)
                )
            }
        }
        if (filteredAppTools.isNotEmpty()) {
            HorizontalDivider(color = EmeraldSubtleBorder, modifier = Modifier.padding(top = 4.dp))
            Text(
                text = "ऐप एक्शन टूल्स (ऑटोमेशन स्विच)",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = TextSecondary,
            )
            filteredAppTools.forEach { tool ->
                val enabled = toolsConfig.isEnabled(tool)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PanelElevated.copy(alpha = 0.5f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = tool.labelHi,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = if (enabled) TextPrimary else TextSecondary,
                        )
                        Text(
                            text = tool.captionHi,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                            ),
                            color = TextMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { onToggleTool(tool, it) },
                        modifier = Modifier.testTag(tool.testTag),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = VoidBlack,
                            checkedTrackColor = accentColor,
                            uncheckedThumbColor = TextSecondary,
                            uncheckedTrackColor = PanelElevated,
                            uncheckedBorderColor = EmeraldSubtleBorder,
                        ),
                    )
                }
                if (tool == DakshTool.WHATSAPP_TOOLS) {
                    WhatsAppAutoReplySettingsCard(accentColor = accentColor)
                }
            }
            val q = searchQuery.trim().lowercase()
            val showAutoReplyForQuery = q.isNotEmpty() &&
                DakshTool.WHATSAPP_TOOLS !in filteredAppTools &&
                (q.contains("auto") || q.contains("reply") || q.contains("ऑटो") || q.contains("रिप्लाई") || q.contains("whatsapp"))
            if (showAutoReplyForQuery) {
                WhatsAppAutoReplySettingsCard(accentColor = accentColor)
            }
        }
    }

    if (showAddPluginDialog) {
        AddCustomWebhookDialog(
            onDismiss = { showAddPluginDialog = false },
            onSaveAndTest = { name, url, header, key ->
                showAddPluginDialog = false
                scope.launch {
                    isRefreshing = true
                    val (ok, detail) = PluginManager.addAndTestCustomPlugin(
                        context = context,
                        name = name,
                        baseUrl = url,
                        headerName = header,
                        apiKeyValue = key,
                    )
                    isRefreshing = false
                    Toast.makeText(
                        context,
                        if (ok) "$name Connected ✅ ($detail)" else "$name पिंग विफल: $detail",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            },
        )
    }
}

@Composable
private fun PluginConnectorCard(
    plugin: PluginConnectorState,
    isBusy: Boolean,
    accentColor: Color,
    onPrimaryAction: () -> Unit,
    onDisconnect: (() -> Unit)?,
    onDeleteCustom: (() -> Unit)?,
) {
    val icon: ImageVector = when (plugin.id) {
        PluginManager.ID_USAGE_STATS -> Icons.Rounded.DataUsage
        PluginManager.ID_DEVICE_VITALS -> Icons.Rounded.BatteryChargingFull
        PluginManager.ID_GOOGLE_SEARCH -> Icons.Rounded.Search
        PluginManager.ID_ALARM_TIMER -> Icons.Rounded.Alarm
        PluginManager.ID_ACCESSIBILITY -> Icons.Rounded.TouchApp
        PluginManager.ID_LOCAL_MEMORY -> Icons.Rounded.Storage
        PluginManager.ID_VOICE_TTS -> Icons.Rounded.RecordVoiceOver
        PluginManager.ID_NOTIFICATION_RADAR -> Icons.Rounded.NotificationsActive
        PluginManager.ID_EXACT_ALARMS -> Icons.Rounded.Schedule
        PluginManager.ID_GMAIL_INTENT -> Icons.Rounded.Email
        else -> Icons.Rounded.Hub
    }

    val (badgeColor, badgeBg) = when (plugin.status) {
        PluginStatus.CONNECTED -> SignalEmerald to EmeraldGlowWash
        PluginStatus.QUOTA_ROTATING -> SignalAmber to AmberWash
        PluginStatus.APP_INTENT_ONLY -> SignalAmber to AmberWash
        PluginStatus.PERMISSION_NEEDED -> SignalAmber to AmberWash
        PluginStatus.KEY_NEEDED -> SignalAmber to AmberWash
        PluginStatus.DISCONNECTED -> SignalDanger to DangerWash
    }

    val badgeLabel = when (plugin.id) {
        PluginManager.ID_GOOGLE_SEARCH -> when (plugin.status) {
            PluginStatus.CONNECTED -> "Key Ready"
            PluginStatus.QUOTA_ROTATING -> "Quota Hit (429) — Rotating"
            else -> plugin.status.badgeHi
        }
        else -> plugin.status.badgeHi
    }

    val actionLabel = when {
        plugin.status == PluginStatus.PERMISSION_NEEDED -> "Connect"
        plugin.status == PluginStatus.KEY_NEEDED -> "Add Key"
        plugin.status == PluginStatus.APP_INTENT_ONLY -> "OAuth Info"
        plugin.status == PluginStatus.QUOTA_ROTATING -> "Re-check"
        plugin.status == PluginStatus.CONNECTED -> "Verify Test"
        else -> "Connect / Test"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelElevated.copy(alpha = 0.78f))
            .border(1.dp, badgeColor.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = plugin.name,
                tint = if (plugin.status == PluginStatus.CONNECTED) accentColor else badgeColor,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = plugin.name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = plugin.category,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                    ),
                    color = TextMuted,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeBg)
                    .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = badgeColor,
                )
            }
        }

        Text(
            text = plugin.description,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Text(
            text = plugin.detail,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.5.sp,
            ),
            color = badgeColor.copy(alpha = 0.9f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPrimaryAction,
                enabled = !isBusy,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.5f)),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = accentColor,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                )
            }

            if (onDisconnect != null) {
                TextButton(
                    onClick = onDisconnect,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Disconnect",
                        style = MaterialTheme.typography.labelSmall,
                        color = SignalAmber,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (onDeleteCustom != null) {
                IconButton(onClick = onDeleteCustom) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "हटाएं",
                        tint = SignalDanger.copy(alpha = 0.85f),
                    )
                }
            }
        }
    }
}

@Composable
private fun AddCustomWebhookDialog(
    onDismiss: () -> Unit,
    onSaveAndTest: (name: String, baseUrl: String, headerName: String, apiKey: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var headerName by remember { mutableStateOf("Authorization") }
    var apiKey by remember { mutableStateOf("") }
    val urlOk = PluginManager.isValidHttpUrl(baseUrl)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelElevated,
        title = {
            Text(
                text = "Custom REST / Webhook Plugin",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = NeonMint,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("प्लगइन नाम") },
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
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL (https://...)") },
                    singleLine = true,
                    isError = baseUrl.isNotBlank() && !urlOk,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldPrimary,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = headerName,
                    onValueChange = { headerName = it },
                    label = { Text("API Key Header (उदा. Authorization)") },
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
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key (वैकल्पिक, एन्क्रिप्टेड सेव)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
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
                onClick = { onSaveAndTest(name, baseUrl, headerName, apiKey) },
                enabled = name.trim().isNotEmpty() && urlOk,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldPrimary,
                    contentColor = VoidBlack,
                ),
            ) {
                Text("Ping & Connect")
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
fun WhatsAppAutoReplySettingsCard(
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val autoReplyEnabled by NotificationPrefs.autoReplyEnabledFlow.collectAsStateWithLifecycle()
    val savedReplyText by NotificationPrefs.autoReplyTextFlow.collectAsStateWithLifecycle()
    var draftText by remember { mutableStateOf(savedReplyText) }

    LaunchedEffect(Unit) {
        NotificationPrefs.isWhatsAppAutoReplyEnabled(context)
        draftText = NotificationPrefs.getWhatsAppAutoReplyText(context)
    }

    LaunchedEffect(savedReplyText) {
        if (draftText != savedReplyText) {
            draftText = savedReplyText
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelElevated.copy(alpha = 0.65f))
            .border(
                width = 1.dp,
                color = if (autoReplyEnabled) accentColor.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("whatsapp_auto_reply_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "जवाब न मिलने पर ऑटो-रिप्लाई",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (autoReplyEnabled) TextPrimary else TextSecondary,
                )
                Text(
                    text = "1:1 WhatsApp पर 4 सेकंड में जवाब न देने पर बिना स्क्रीन खोले रिप्लाई (ग्रुप/प्रोमो ब्लॉक, 20 मिनट कूलडाउन)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                    ),
                    color = TextMuted,
                )
            }
            Switch(
                checked = autoReplyEnabled,
                onCheckedChange = { enabled ->
                    NotificationPrefs.setWhatsAppAutoReplyEnabled(context, enabled)
                },
                modifier = Modifier
                    .semantics { contentDescription = "जवाब न मिलने पर ऑटो-रिप्लाई टॉगल" }
                    .testTag("whatsapp_auto_reply_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accentColor,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        OutlinedTextField(
            value = draftText,
            onValueChange = { draftText = it },
            label = {
                Text(
                    text = "ऑटो-रिप्लाई संदेश",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                )
            },
            minLines = 2,
            maxLines = 4,
            shape = RoundedCornerShape(10.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accentColor,
                unfocusedBorderColor = EmeraldSubtleBorder,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                cursorColor = accentColor,
                focusedContainerColor = VoidBlack.copy(alpha = 0.45f),
                unfocusedContainerColor = VoidBlack.copy(alpha = 0.3f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("whatsapp_auto_reply_text_input"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    val toSave = draftText.trim().ifBlank { NotificationPrefs.DEFAULT_WHATSAPP_AUTO_REPLY_TEXT }
                    NotificationPrefs.setWhatsAppAutoReplyText(context, toSave)
                    draftText = toSave
                    Toast.makeText(context, "ऑटो-रिप्लाई संदेश सेव हो गया ✅", Toast.LENGTH_SHORT).show()
                },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = VoidBlack,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("save_whatsapp_auto_reply_button"),
            ) {
                Text(
                    text = "सेव करें",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            TextButton(
                onClick = {
                    NotificationPrefs.setWhatsAppAutoReplyText(
                        context,
                        NotificationPrefs.DEFAULT_WHATSAPP_AUTO_REPLY_TEXT,
                    )
                    draftText = NotificationPrefs.DEFAULT_WHATSAPP_AUTO_REPLY_TEXT
                    Toast.makeText(context, "डिफ़ॉल्ट संदेश रीसेट हुआ", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("reset_whatsapp_auto_reply_button"),
            ) {
                Text(
                    text = "डिफ़ॉल्ट",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    color = TextSecondary,
                )
            }
        }
    }
}
