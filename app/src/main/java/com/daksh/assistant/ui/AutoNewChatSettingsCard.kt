package com.daksh.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextSecondary

private val AUTO_NEW_CHAT_OPTIONS = listOf(
    0 to "Always",
    1 to "1 min",
    5 to "5 min",
    15 to "15 min",
    30 to "30 min",
    60 to "1 hr",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutoNewChatSettingsCard(
    accentColor: Color = EmeraldPrimary,
) {
    val context = LocalContext.current
    val enabled by UserPrefs.autoNewChatEnabledFlow.collectAsStateWithLifecycle()
    val timeoutMin by UserPrefs.autoNewChatTimeoutMinFlow.collectAsStateWithLifecycle()

    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("auto_new_chat_settings_card"),
        borderColor = accentColor.copy(alpha = 0.28f),
        accentColor = accentColor,
    ) {
        AppPolicySwitchRow(
            icon = Icons.Rounded.Chat,
            title = "Auto-start new chat after idle",
            subtitle = if (enabled) {
                "स्क्रीन बंद/बैकग्राउंड से लौटने पर नई चैट खुलेगी (पुरानी चैट हिस्ट्री में सुरक्षित रहेगी)"
            } else {
                "OFF — वापस आने पर वही पुरानी चैट खुली रहेगी"
            },
            checked = enabled,
            accentColor = accentColor,
            testTag = "switch_auto_new_chat_idle",
            onCheckedChange = { UserPrefs.setAutoNewChatEnabled(context, it) },
        )

        if (enabled) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Idle timeout:",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AUTO_NEW_CHAT_OPTIONS.forEach { (mins, label) ->
                    val selected = timeoutMin == mins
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
                            .clickable { UserPrefs.setAutoNewChatTimeoutMin(context, mins) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("auto_new_chat_timeout_$mins"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = if (selected) accentColor else TextSecondary,
                        )
                    }
                }
            }
        }
    }
}
