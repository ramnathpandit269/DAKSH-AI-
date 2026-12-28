package com.daksh.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.ToolsConfig
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R

@Composable
fun ConnectorsScreen(
    toolsConfig: ToolsConfig,
    isAccessibilityEnabled: Boolean,
    hasOverlayPermission: Boolean,
    hasPhoneContactsPermission: Boolean,
    hasCameraPermission: Boolean,
    isNotificationListenerEnabled: Boolean,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    onToggleTool: (DakshTool, Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestPhoneContactsPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = remember(activePersona.secondaryColorHex) {
        Color(activePersona.secondaryColorHex)
    }
    val connectedCount = remember(
        toolsConfig,
        isAccessibilityEnabled,
        hasOverlayPermission,
        hasPhoneContactsPermission,
        hasCameraPermission,
        isNotificationListenerEnabled,
    ) {
        listOf(
            isAccessibilityEnabled,
            toolsConfig.youtubeControl,
            toolsConfig.whatsappTools,
            toolsConfig.gmailTools,
            toolsConfig.webBrowser,
        ).count { it }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 620.dp)
                .testTag("connectors_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.connectors_screen_title),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "CLIENTS & CONNECTORS · $connectedCount/5 CORE ON",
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
                            .testTag("connectors_open_settings"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.nav_settings),
                            tint = accent,
                        )
                    }
                }
            }

            item(key = "section_core") {
                SectionLabel(text = "CORE SERVICES & CLIENTS")
            }

            item(key = "conn_accessibility") {
                ConnectorPermissionCard(
                    icon = Icons.Rounded.AccessibilityNew,
                    title = "Accessibility Service",
                    subtitle = "स्क्रीन ट्री रीडर, ऑटो क्लिक/टाइप और Anti-Loop एजेंट इंजन",
                    isActive = isAccessibilityEnabled,
                    buttonLabel = if (isAccessibilityEnabled) "सेटिंग्स खोलें" else "चालू करें",
                    accentColor = accent,
                    testTag = "connector_accessibility_btn",
                    onClick = onOpenAccessibilitySettings,
                )
            }

            item(key = "conn_youtube") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.PlayCircle,
                    title = "YouTube",
                    subtitle = "गाने, वीडियो और मूवी सर्च व प्ले कंट्रोल",
                    enabled = toolsConfig.youtubeControl,
                    accentColor = accent,
                    testTag = "connector_switch_youtube",
                    onToggle = { onToggleTool(DakshTool.YOUTUBE_CONTROL, it) },
                )
            }

            item(key = "conn_whatsapp") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.Chat,
                    title = "WhatsApp",
                    subtitle = "मैसेज भेजना, पढ़ना व ऑडियो/वीडियो कॉल कनेक्टर",
                    enabled = toolsConfig.whatsappTools,
                    accentColor = accent,
                    testTag = "connector_switch_whatsapp",
                    onToggle = { onToggleTool(DakshTool.WHATSAPP_TOOLS, it) },
                )
            }

            item(key = "conn_gmail") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.Email,
                    title = "Gmail",
                    subtitle = "ईमेल पढ़ना, ड्राफ्ट करना और इनबॉक्स ऑटोमेशन",
                    enabled = toolsConfig.gmailTools,
                    accentColor = accent,
                    testTag = "connector_switch_gmail",
                    onToggle = { onToggleTool(DakshTool.GMAIL_TOOLS, it) },
                )
            }

            item(key = "conn_browser") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.Language,
                    title = "Web Browser",
                    subtitle = "वेबसाइट खोलना, वेब सर्च और ब्राउज़र ऑटोमेशन",
                    enabled = toolsConfig.webBrowser,
                    accentColor = accent,
                    testTag = "connector_switch_browser",
                    onToggle = { onToggleTool(DakshTool.WEB_BROWSER, it) },
                )
            }

            item(key = "section_tools") {
                Spacer(modifier = Modifier.height(4.dp))
                SectionLabel(text = "EXTENDED TOOLS & PERMISSIONS")
            }

            item(key = "conn_search") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.Search,
                    title = "Google Live Search",
                    subtitle = "ताज़ा मौसम, न्यूज़, स्कोर व रेट्स सीधे चैट में",
                    enabled = toolsConfig.googleLiveSearch,
                    accentColor = accent,
                    testTag = "connector_switch_search",
                    onToggle = { onToggleTool(DakshTool.GOOGLE_LIVE_SEARCH, it) },
                )
            }

            item(key = "conn_overlay") {
                ConnectorPermissionCard(
                    icon = Icons.Rounded.Layers,
                    title = "Floating Bubble Overlay",
                    subtitle = "किसी भी ऐप के ऊपर दक्ष का फ़्लोटिंग बबल दिखाने की अनुमति",
                    isActive = hasOverlayPermission,
                    buttonLabel = if (hasOverlayPermission) "ON" else "अनुमति दें",
                    accentColor = accent,
                    testTag = "connector_overlay_btn",
                    onClick = onRequestOverlayPermission,
                )
            }

            item(key = "conn_notifications") {
                ConnectorPermissionCard(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "Notification Listener",
                    subtitle = "आने वाले पर्सनल मैसेज बोलकर सुनाने के लिए अनुमति",
                    isActive = isNotificationListenerEnabled,
                    buttonLabel = if (isNotificationListenerEnabled) "ON" else "अनुमति दें",
                    accentColor = accent,
                    testTag = "connector_notif_btn",
                    onClick = onOpenNotificationListenerSettings,
                )
            }

            item(key = "conn_phone") {
                ConnectorPermissionCard(
                    icon = Icons.Rounded.Call,
                    title = "Phone & Contacts",
                    subtitle = "डायलर व कॉन्टैक्ट नाम से कॉल लगाने की अनुमति",
                    isActive = hasPhoneContactsPermission,
                    buttonLabel = if (hasPhoneContactsPermission) "ON" else "अनुमति दें",
                    accentColor = accent,
                    testTag = "connector_phone_btn",
                    onClick = onRequestPhoneContactsPermission,
                )
            }

            item(key = "conn_camera") {
                ConnectorPermissionCard(
                    icon = Icons.Rounded.CameraAlt,
                    title = "Camera & Selfie",
                    subtitle = "विज़न व सेल्फ़ी/फ़ोटो कैप्चर अनुमति",
                    isActive = hasCameraPermission,
                    buttonLabel = if (hasCameraPermission) "ON" else "अनुमति दें",
                    accentColor = accent,
                    testTag = "connector_camera_btn",
                    onClick = onRequestCameraPermission,
                )
            }

            item(key = "conn_alarms") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.Alarm,
                    title = "Alarms, Timers & Calendar",
                    subtitle = "अलार्म, टाइमर और रिमाइंडर सेट करना",
                    enabled = toolsConfig.alarmsTimersCalendar,
                    accentColor = accent,
                    testTag = "connector_switch_alarms",
                    onToggle = { onToggleTool(DakshTool.ALARMS_TIMERS_CALENDAR, it) },
                )
            }

            item(key = "conn_apps") {
                ConnectorToggleCard(
                    icon = Icons.Rounded.Apps,
                    title = "Universal Apps & Play Store",
                    subtitle = "कोई भी ऐप खोलना और Play Store सर्च ऑटोमेशन",
                    enabled = toolsConfig.universalAppsPlayStore,
                    accentColor = accent,
                    testTag = "connector_switch_apps",
                    onToggle = { onToggleTool(DakshTool.UNIVERSAL_APPS_PLAY_STORE, it) },
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
            fontSize = 10.5.sp,
        ),
        color = TextMuted,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
    )
}

@Composable
private fun ConnectorToggleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    accentColor: Color,
    testTag: String,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PanelSolid.copy(alpha = 0.92f))
            .border(
                width = 1.dp,
                color = if (enabled) EmeraldBorder else EmeraldSubtleBorder,
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (enabled) EmeraldGlowWash else PanelElevated)
                .border(1.dp, if (enabled) EmeraldBorder else EmeraldSubtleBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = if (enabled) accentColor else TextMuted,
                modifier = Modifier.size(22.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusPill(isOn = enabled)
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    lineHeight = 16.sp,
                ),
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(
                checkedThumbColor = VoidBlack,
                checkedTrackColor = EmeraldPrimary,
                uncheckedThumbColor = TextMuted,
                uncheckedTrackColor = InputSurface,
                uncheckedBorderColor = EmeraldSubtleBorder,
            ),
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
private fun ConnectorPermissionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isActive: Boolean,
    buttonLabel: String,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PanelSolid.copy(alpha = 0.92f))
            .border(
                width = 1.dp,
                color = if (isActive) EmeraldBorder else SignalAmber.copy(alpha = 0.4f),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (isActive) EmeraldGlowWash else AmberWash)
                .border(
                    1.dp,
                    if (isActive) EmeraldBorder else SignalAmber.copy(alpha = 0.45f),
                    RoundedCornerShape(12.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = if (isActive) accentColor else SignalAmber,
                modifier = Modifier.size(22.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                StatusPill(isOn = isActive)
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    lineHeight = 16.sp,
                ),
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        OutlinedButton(
            onClick = onClick,
            shape = RoundedCornerShape(10.dp),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (isActive) EmeraldBorder else SignalAmber.copy(alpha = 0.6f),
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (isActive) EmeraldGlowWash else AmberWash,
                contentColor = if (isActive) SignalEmerald else SignalAmber,
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.testTag(testTag),
        ) {
            Text(
                text = buttonLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StatusPill(isOn: Boolean) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (isOn) EmeraldGlowWash else AmberWash)
            .border(
                1.dp,
                if (isOn) EmeraldBorder else SignalAmber.copy(alpha = 0.45f),
                RoundedCornerShape(999.dp),
            )
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (isOn) SignalEmerald else SignalAmber),
        )
        Text(
            text = if (isOn) "ON" else "OFF",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = if (isOn) SignalEmerald else SignalAmber,
        )
    }
}
