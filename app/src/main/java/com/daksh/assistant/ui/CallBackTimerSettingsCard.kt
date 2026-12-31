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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.calltimer.CallBackTimerEntry
import com.daksh.assistant.calltimer.CallBackTimerManager
import com.daksh.assistant.calltimer.CallTimerActionMode
import com.daksh.assistant.calltimer.CallTimerPrefs
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallBackTimerSettingsPanel(
    accentColor: Color = EmeraldPrimary,
) {
    val context = LocalContext.current
    val smartDetection by CallTimerPrefs.smartDetectionFlow.collectAsStateWithLifecycle()
    val allowAiPromise by CallTimerPrefs.allowAiPromiseFlow.collectAsStateWithLifecycle()
    val defaultDelayMin by CallTimerPrefs.defaultDelayMinFlow.collectAsStateWithLifecycle()
    val actionMode by CallTimerPrefs.actionModeFlow.collectAsStateWithLifecycle()
    val immediateCallAlert by CallTimerPrefs.immediateCallAlertFlow.collectAsStateWithLifecycle()
    val pendingTimers by CallTimerPrefs.pendingTimersFlow.collectAsStateWithLifecycle()

    var showCustomDelayDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        CallTimerPrefs.refreshAll(context)
    }

    // 1. Core Toggles Card
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("call_timer_settings_core_card"),
        borderColor = accentColor.copy(alpha = 0.35f),
        accentColor = accentColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Call,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "Call-Back & Timer Settings",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = TextPrimary,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = EmeraldSubtleBorder)
        Spacer(modifier = Modifier.height(4.dp))

        AppPolicySwitchRow(
            icon = Icons.Rounded.AutoAwesome,
            title = "Enable Smart Call-Back Detection",
            subtitle = "\"2 मिनट बाद कॉल करता हूँ\", \"5 मिनट बाद\", \"थोड़ी देर में\", या \"कॉल लगाओ\" जैसे संदेश पहचानकर अलार्म लगाए",
            checked = smartDetection,
            accentColor = accentColor,
            testTag = "switch_smart_call_back_detection",
            onCheckedChange = { CallTimerPrefs.setSmartDetectionEnabled(context, it) },
        )

        AppPolicySwitchRow(
            icon = Icons.Rounded.Shield,
            title = "Allow AI to Promise Call-Back",
            subtitle = if (allowAiPromise) {
                "ON — ऑटो-रिप्लाई में कॉल करने का वादा किया जा सकता है"
            } else {
                "OFF (सुरक्षित) — AI अपने-आप झूठा कॉल-बैक वादा नहीं करेगा"
            },
            checked = allowAiPromise,
            accentColor = SignalAmber,
            testTag = "switch_allow_ai_call_back_promise",
            onCheckedChange = { CallTimerPrefs.setAllowAiPromiseEnabled(context, it) },
        )

        AppPolicySwitchRow(
            icon = Icons.Rounded.NotificationsActive,
            title = "Immediate Alert When Contact Asks for Call",
            subtitle = "कोई \"कॉल लगाओ / call me\" लिखे तो तुरंत चाइम व 'Call Now' अलर्ट बजे (AI SIM कॉल नहीं करेगा)",
            checked = immediateCallAlert,
            accentColor = SignalEmerald,
            testTag = "switch_immediate_call_alert",
            onCheckedChange = { CallTimerPrefs.setImmediateCallAlertEnabled(context, it) },
        )
    }

    // 2. Default Delay Selector Card
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("call_timer_delay_card"),
        borderColor = accentColor.copy(alpha = 0.28f),
        accentColor = accentColor,
    ) {
        Text(
            text = "Default Delay for \"थोड़ी देर में\" (Later)",
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = TextPrimary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "मौजूदा डिफ़ॉल्ट: ${formatDelayLabel(defaultDelayMin)}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
            ),
            color = accentColor,
        )
        Spacer(modifier = Modifier.height(10.dp))

        val isCustomSelected = defaultDelayMin !in CallTimerPrefs.DELAY_PRESETS_MIN
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CallTimerPrefs.DELAY_PRESETS_MIN.forEach { min ->
                val selected = defaultDelayMin == min
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) accentColor.copy(alpha = 0.22f) else PanelElevated)
                        .border(
                            1.dp,
                            if (selected) accentColor else EmeraldSubtleBorder,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable { CallTimerPrefs.setDefaultDelayMinutes(context, min) }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .testTag("call_timer_delay_chip_$min"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = formatDelayLabel(min),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        ),
                        color = if (selected) accentColor else TextSecondary,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isCustomSelected) SignalAmber.copy(alpha = 0.2f) else PanelElevated)
                    .border(
                        1.dp,
                        if (isCustomSelected) SignalAmber else EmeraldSubtleBorder,
                        RoundedCornerShape(10.dp),
                    )
                    .clickable { showCustomDelayDialog = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("call_timer_delay_chip_custom"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isCustomSelected) "Custom (${defaultDelayMin}m)" else "Custom",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = if (isCustomSelected) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = if (isCustomSelected) SignalAmber else TextSecondary,
                )
            }
        }
    }

    // 3. Timer Action Mode Radio Choice
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("call_timer_action_mode_card"),
        borderColor = accentColor.copy(alpha = 0.28f),
        accentColor = accentColor,
    ) {
        Text(
            text = "Timer Action Mode",
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = TextPrimary,
        )
        Spacer(modifier = Modifier.height(6.dp))

        CallTimerActionMode.entries.forEach { mode ->
            val selected = actionMode == mode
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) accentColor.copy(alpha = 0.12f) else PanelElevated.copy(alpha = 0.6f))
                    .border(
                        1.dp,
                        if (selected) accentColor.copy(alpha = 0.6f) else EmeraldSubtleBorder,
                        RoundedCornerShape(12.dp),
                    )
                    .clickable { CallTimerPrefs.setActionMode(context, mode) }
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .testTag("call_timer_mode_${mode.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = selected,
                    onClick = { CallTimerPrefs.setActionMode(context, mode) },
                    colors = RadioButtonDefaults.colors(
                        selectedColor = accentColor,
                        unselectedColor = TextMuted,
                    ),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mode.labelHi,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = TextPrimary,
                    )
                    Text(
                        text = mode.descriptionHi,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        color = TextMuted,
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // 4. Active / Pending Call-Back Timers List
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("call_timer_pending_list_card"),
        borderColor = accentColor.copy(alpha = 0.28f),
        accentColor = accentColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Alarm,
                    contentDescription = null,
                    tint = SignalAmber,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Active Call-Back Timers (${pendingTimers.size})",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (pendingTimers.isEmpty()) {
            Text(
                text = "अभी कोई सक्रिय कॉल-बैक टाइमर नहीं है।",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pendingTimers.forEach { entry ->
                    PendingCallTimerRow(
                        entry = entry,
                        onCancel = {
                            CallBackTimerManager.cancelTimer(context, entry.id)
                            Toast.makeText(context, "टाइमर रद्द कर दिया गया", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }

    if (showCustomDelayDialog) {
        var input by remember { mutableStateOf(defaultDelayMin.toString()) }
        AlertDialog(
            onDismissRequest = { showCustomDelayDialog = false },
            containerColor = PanelElevated,
            title = {
                Text(
                    text = "Custom Delay (minutes)",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = accentColor,
                )
            },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { ch -> input = ch.filter { it.isDigit() }.take(4) },
                    label = { Text("मिनट (1–1440)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accentColor,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedContainerColor = InputSurface,
                        unfocusedContainerColor = InputSurface,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val mins = input.toIntOrNull()?.coerceIn(1, 1440) ?: 5
                        CallTimerPrefs.setDefaultDelayMinutes(context, mins)
                        showCustomDelayDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = VoidBlack,
                    ),
                ) {
                    Text("सेव करें")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomDelayDialog = false }) {
                    Text("रद्द करें", color = TextSecondary)
                }
            },
        )
    }
}

@Composable
private fun PendingCallTimerRow(
    entry: CallBackTimerEntry,
    onCancel: () -> Unit,
) {
    val timeFormat = remember { SimpleDateFormat("hh:mm a, dd MMM", Locale.getDefault()) }
    val timeLabel = remember(entry.triggerAtMs) { timeFormat.format(Date(entry.triggerAtMs)) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelElevated.copy(alpha = 0.72f))
            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(12.dp))
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.contactName,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$timeLabel • ${entry.actionMode.labelHi}",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                ),
                color = SignalAmber,
            )
        }
        IconButton(
            onClick = onCancel,
            modifier = Modifier.testTag("cancel_call_timer_${entry.id}"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "टाइमर रद्द करें",
                tint = SignalDanger,
            )
        }
    }
}

private fun formatDelayLabel(minutes: Int): String = when {
    minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60} hour"
    else -> "$minutes min"
}
