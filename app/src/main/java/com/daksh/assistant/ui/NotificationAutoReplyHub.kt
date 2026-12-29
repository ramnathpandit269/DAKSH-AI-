package com.daksh.assistant.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.notifications.AppNotificationPolicy
import com.daksh.assistant.notifications.MessagingApp
import com.daksh.assistant.notifications.NotificationPrefs
import com.daksh.assistant.ui.theme.AmberWash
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
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack

@Composable
internal fun NotificationAutoReplyHubPanel(
    isNotificationListenerEnabled: Boolean,
    onOpenNotificationListenerSettings: () -> Unit,
    accentColor: Color = EmeraldPrimary,
) {
    val context = LocalContext.current
    val policies by NotificationPrefs.appPoliciesFlow.collectAsStateWithLifecycle()
    val savedReplyText by NotificationPrefs.autoReplyTextFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        NotificationPrefs.refreshAllAppPolicies(context)
        NotificationPrefs.getWhatsAppAutoReplyText(context)
    }

    var draftReplyText by remember(savedReplyText) { mutableStateOf(savedReplyText) }
    val defaultSmsPackage = remember(context) { MessagingApp.resolveDefaultSmsPackage(context) }

    // 1. Notification Access Permission Card
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("notification_hub_permission_card"),
        borderColor = if (isNotificationListenerEnabled) EmeraldBorder else SignalAmber.copy(alpha = 0.55f),
        accentColor = if (isNotificationListenerEnabled) SignalEmerald else SignalAmber,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isNotificationListenerEnabled) EmeraldGlowWash else AmberWash,
                    )
                    .border(
                        1.dp,
                        if (isNotificationListenerEnabled) EmeraldBorder else SignalAmber.copy(alpha = 0.45f),
                        RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isNotificationListenerEnabled) {
                        Icons.Rounded.NotificationsActive
                    } else {
                        Icons.Rounded.NotificationsNone
                    },
                    contentDescription = "Notification Access",
                    tint = if (isNotificationListenerEnabled) SignalEmerald else SignalAmber,
                    modifier = Modifier.size(22.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Notification Access (लाइव रीडर)",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                )
                Text(
                    text = if (isNotificationListenerEnabled) {
                        "सर्विस सक्रिय है — कोई भी स्विच बदलते ही तुरंत लागू होगा।"
                    } else {
                        "नोटिफिकेशन पढ़ने और रिप्लाई करने के लिए Notification Access चालू करें।"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    ),
                    color = TextMuted,
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isNotificationListenerEnabled) EmeraldGlowWash else AmberWash)
                    .border(
                        1.dp,
                        if (isNotificationListenerEnabled) SignalEmerald.copy(alpha = 0.5f) else SignalAmber.copy(alpha = 0.5f),
                        RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (isNotificationListenerEnabled) "ON ✅" else "OFF",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.5.sp,
                    ),
                    color = if (isNotificationListenerEnabled) SignalEmerald else SignalAmber,
                )
            }
        }

        if (!isNotificationListenerEnabled) {
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onOpenNotificationListenerSettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("notification_hub_grant_access_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SignalAmber,
                    contentColor = VoidBlack,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Notification Access चालू करें",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }

    // 2. Per-App Notification & Auto-Reply Controls
    MessagingApp.entries.forEach { app ->
        val policy = policies[app] ?: AppNotificationPolicy(
            readAloud = app.defaultReadAloud,
            askByVoice = false,
            autoReply = false,
        )
        val packageHint = if (app == MessagingApp.SMS_DEFAULT) {
            if (defaultSmsPackage.isNotBlank()) defaultSmsPackage else "default-sms"
        } else {
            app.packageName
        }

        AppPolicyCard(
            app = app,
            packageHint = packageHint,
            policy = policy,
            accentColor = accentColor,
            onToggleReadAloud = { enabled ->
                NotificationPrefs.setAppReadAloudEnabled(context, app, enabled)
            },
            onToggleAskByVoice = { enabled ->
                NotificationPrefs.setAppAskByVoiceEnabled(context, app, enabled)
            },
            onToggleAutoReply = { enabled ->
                NotificationPrefs.setAppAutoReplyEnabled(context, app, enabled)
            },
        )
    }

    // 3. Editable Short Auto-Reply Message & Safety Guardrails
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("notification_hub_reply_template_card"),
        borderColor = accentColor.copy(alpha = 0.35f),
        accentColor = accentColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = SignalEmerald,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "ऑटो-रिप्लाई संदेश व सुरक्षा नियम",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = TextPrimary,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "• WhatsApp व Telegram के ग्रुप/चैनल और OTP/प्रमोशनल अलर्ट सख्ती से ब्लॉक रहते हैं।\n" +
                "• ऑटो-रिप्लाई ऑन होने पर 4 सेकंड चुप्पी के बाद ही जवाब जाएगा (प्रति कॉन्टैक्ट 20 मिनट कूलडाउन)।",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
        )

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = draftReplyText,
            onValueChange = { draftReplyText = it },
            label = {
                Text(
                    text = "ऑटो-रिप्लाई टेक्स्ट (सभी ऐप्स के लिए)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                )
            },
            minLines = 2,
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                color = TextPrimary,
                lineHeight = 18.sp,
            ),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = InputSurface,
                unfocusedContainerColor = InputSurface,
                focusedBorderColor = accentColor,
                unfocusedBorderColor = EmeraldSubtleBorder,
                focusedLabelColor = NeonMint,
                unfocusedLabelColor = TextSecondary,
                cursorColor = accentColor,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("notification_hub_reply_text_input"),
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = {
                    draftReplyText = NotificationPrefs.DEFAULT_WHATSAPP_AUTO_REPLY_TEXT
                    NotificationPrefs.setWhatsAppAutoReplyText(
                        context,
                        NotificationPrefs.DEFAULT_WHATSAPP_AUTO_REPLY_TEXT,
                    )
                    Toast.makeText(context, "डिफ़ॉल्ट ऑटो-रिप्लाई रीसेट हो गया ✅", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("notification_hub_reset_reply_button"),
            ) {
                Text(
                    text = "डिफ़ॉल्ट",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    color = TextSecondary,
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            OutlinedButton(
                onClick = {
                    NotificationPrefs.setWhatsAppAutoReplyText(context, draftReplyText)
                    Toast.makeText(context, "ऑटो-रिप्लाई संदेश सेव हो गया ✅", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("notification_hub_save_reply_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = accentColor.copy(alpha = 0.14f),
                    contentColor = TextPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "सेव करें",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}

@Composable
private fun AppPolicyCard(
    app: MessagingApp,
    packageHint: String,
    policy: AppNotificationPolicy,
    accentColor: Color,
    onToggleReadAloud: (Boolean) -> Unit,
    onToggleAskByVoice: (Boolean) -> Unit,
    onToggleAutoReply: (Boolean) -> Unit,
) {
    val icon: ImageVector = when (app) {
        MessagingApp.SMS_DEFAULT -> Icons.Rounded.Sms
        else -> Icons.Rounded.Chat
    }
    val cardBorder = if (policy.anyEnabled) accentColor.copy(alpha = 0.42f) else EmeraldSubtleBorder

    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("app_policy_card_${app.id}"),
        borderColor = cardBorder,
        accentColor = if (policy.anyEnabled) accentColor else TextMuted,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (policy.anyEnabled) accentColor.copy(alpha = 0.16f) else PanelElevated,
                    )
                    .border(
                        1.dp,
                        if (policy.anyEnabled) accentColor.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                        RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = app.displayName,
                    tint = if (policy.anyEnabled) accentColor else TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = app.displayName,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${app.subtitleHi} • $packageHint",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 10.5.sp,
                    ),
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val activeBadgeText = if (policy.anyEnabled) "ACTIVE" else "OFF"
            val activeBadgeColor = if (policy.anyEnabled) SignalEmerald else TextMuted
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(activeBadgeColor.copy(alpha = 0.14f))
                    .border(1.dp, activeBadgeColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = activeBadgeText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = activeBadgeColor,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = EmeraldSubtleBorder)
        Spacer(modifier = Modifier.height(6.dp))

        AppPolicySwitchRow(
            icon = Icons.Rounded.VolumeUp,
            title = "पढ़कर सुनाओ",
            subtitle = "मैसेज आने पर सेंडर का नाम और संदेश बोलकर सुनाए",
            checked = policy.readAloud,
            accentColor = SignalEmerald,
            testTag = "switch_${app.id}_read_aloud",
            onCheckedChange = onToggleReadAloud,
        )

        AppPolicySwitchRow(
            icon = Icons.Rounded.Reply,
            title = "पूछकर रिप्लाई",
            subtitle = "\"क्या जवाब दूँ?\" पूछे और आपकी आवाज़ सीधे रिप्लाई करे",
            checked = policy.askByVoice,
            accentColor = accentColor,
            testTag = "switch_${app.id}_ask_voice",
            onCheckedChange = onToggleAskByVoice,
        )

        AppPolicySwitchRow(
            icon = Icons.Rounded.AutoAwesome,
            title = "ऑटो-रिप्लाई",
            subtitle = "4 सेकंड चुप्पी पर अपने-आप छोटा संदेश भेजे (20 मिनट कूलडाउन)",
            checked = policy.autoReply,
            accentColor = SignalAmber,
            testTag = "switch_${app.id}_auto_reply",
            onCheckedChange = onToggleAutoReply,
        )
    }
}

@Composable
private fun AppPolicySwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Color,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) accentColor else TextMuted,
            modifier = Modifier.size(18.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (checked) TextPrimary else TextSecondary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                ),
                color = TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = VoidBlack,
                checkedTrackColor = accentColor,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = PanelElevated,
                uncheckedBorderColor = EmeraldSubtleBorder,
            ),
        )
    }
}
