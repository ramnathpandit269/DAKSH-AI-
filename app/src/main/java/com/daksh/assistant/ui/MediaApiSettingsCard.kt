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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.data.MediaApiPrefs
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TealCyan
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack

@Composable
internal fun MediaApiSettingsPanel(
    accentColor: Color = TealCyan,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val imagenEnabled by MediaApiPrefs.imagenEnabledFlow.collectAsStateWithLifecycle()
    val imagenSavedKey by MediaApiPrefs.imagenKeyFlow.collectAsStateWithLifecycle()
    val imagenModel by MediaApiPrefs.imagenModelFlow.collectAsStateWithLifecycle()

    val veoEnabled by MediaApiPrefs.veoEnabledFlow.collectAsStateWithLifecycle()
    val veoSavedKey by MediaApiPrefs.veoKeyFlow.collectAsStateWithLifecycle()
    val veoModel by MediaApiPrefs.veoModelFlow.collectAsStateWithLifecycle()

    var imagenDraft by rememberSaveable { mutableStateOf("") }
    var veoDraft by rememberSaveable { mutableStateOf("") }
    var imagenDraftSeeded by rememberSaveable { mutableStateOf(false) }
    var veoDraftSeeded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        MediaApiPrefs.init(context)
    }

    LaunchedEffect(imagenSavedKey) {
        if (!imagenDraftSeeded) {
            imagenDraft = imagenSavedKey
            imagenDraftSeeded = true
        }
    }

    LaunchedEffect(veoSavedKey) {
        if (!veoDraftSeeded) {
            veoDraft = veoSavedKey
            veoDraftSeeded = true
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Quick link to Google AI Studio API Keys
        HudPanel(
            modifier = Modifier.fillMaxWidth(),
            borderColor = accentColor.copy(alpha = 0.35f),
            accentColor = accentColor,
        ) {
            Text(
                text = "Optional Photo & Video API Keys",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Bold,
                ),
                color = TextPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Configure optional API keys and model preferences for Imagen photo generation and Veo video generation. Leave a key blank if you want it to share your Gemini API key.",
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = TextMuted,
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = { openAiStudioApiKeyPage(context) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("media_api_get_key_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = "Open Google AI Studio API key page",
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
        }

        // Photo Generation (Imagen)
        MediaProviderConfigCard(
            title = "Photo Generation (Imagen)",
            subtitle = "Optional dedicated key & model for AI image creation.",
            icon = Icons.Rounded.Image,
            enabled = imagenEnabled,
            savedKey = imagenSavedKey,
            keyDraft = imagenDraft,
            selectedModel = imagenModel,
            models = MediaApiPrefs.IMAGEN_MODELS,
            accentColor = EmeraldPrimary,
            testTagPrefix = "media_imagen",
            onToggleEnabled = { enabled ->
                MediaApiPrefs.setImagenEnabled(context, enabled)
            },
            onKeyDraftChanged = { imagenDraft = it },
            onSaveKey = {
                focusManager.clearFocus()
                MediaApiPrefs.saveImagenKey(context, imagenDraft)
                Toast.makeText(
                    context,
                    if (imagenDraft.isBlank()) "Imagen key cleared (will share Gemini key)." else "Imagen API key saved securely.",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            onClearKey = {
                focusManager.clearFocus()
                imagenDraft = ""
                MediaApiPrefs.saveImagenKey(context, "")
                Toast.makeText(context, "Imagen API key cleared.", Toast.LENGTH_SHORT).show()
            },
            onSelectModel = { model ->
                MediaApiPrefs.setImagenModel(context, model)
            },
        )

        // Video Generation (Veo)
        MediaProviderConfigCard(
            title = "Video Generation (Veo)",
            subtitle = "Optional dedicated key & model for AI video creation.",
            icon = Icons.Rounded.Movie,
            enabled = veoEnabled,
            savedKey = veoSavedKey,
            keyDraft = veoDraft,
            selectedModel = veoModel,
            models = MediaApiPrefs.VEO_MODELS,
            accentColor = NeonMint,
            testTagPrefix = "media_veo",
            onToggleEnabled = { enabled ->
                MediaApiPrefs.setVeoEnabled(context, enabled)
            },
            onKeyDraftChanged = { veoDraft = it },
            onSaveKey = {
                focusManager.clearFocus()
                MediaApiPrefs.saveVeoKey(context, veoDraft)
                Toast.makeText(
                    context,
                    if (veoDraft.isBlank()) "Veo key cleared (will share Gemini key)." else "Veo API key saved securely.",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            onClearKey = {
                focusManager.clearFocus()
                veoDraft = ""
                MediaApiPrefs.saveVeoKey(context, "")
                Toast.makeText(context, "Veo API key cleared.", Toast.LENGTH_SHORT).show()
            },
            onSelectModel = { model ->
                MediaApiPrefs.setVeoModel(context, model)
            },
        )

        // Watermark Compliance Notice
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(PanelElevated.copy(alpha = 0.72f))
                .border(1.dp, SignalAmber.copy(alpha = 0.40f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("media_api_watermark_notice"),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = "Safety watermark notice",
                tint = SignalAmber,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            Text(
                text = "Official Google safety watermarks (such as SynthID) remain intact on generated media.",
                style = MaterialTheme.typography.bodySmall.copy(
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = TextSecondary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaProviderConfigCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    enabled: Boolean,
    savedKey: String,
    keyDraft: String,
    selectedModel: String,
    models: List<String>,
    accentColor: Color,
    testTagPrefix: String,
    onToggleEnabled: (Boolean) -> Unit,
    onKeyDraftChanged: (String) -> Unit,
    onSaveKey: () -> Unit,
    onClearKey: () -> Unit,
    onSelectModel: (String) -> Unit,
) {
    var keyVisible by rememberSaveable { mutableStateOf(false) }

    val badgeText = when {
        enabled && savedKey.isNotBlank() -> "KEY SAVED"
        enabled -> "SHARED KEY"
        else -> "OFF"
    }
    val badgeColor = when {
        enabled && savedKey.isNotBlank() -> SignalEmerald
        enabled -> SignalAmber
        else -> TextMuted
    }

    HudPanel(
        modifier = Modifier.fillMaxWidth(),
        borderColor = if (enabled) accentColor.copy(alpha = 0.45f) else EmeraldSubtleBorder,
        accentColor = accentColor,
    ) {
        // Header row with toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable { onToggleEnabled(!enabled) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accentColor.copy(alpha = 0.14f))
                    .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeColor.copy(alpha = 0.16f))
                            .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.5.sp,
                            ),
                            color = badgeColor,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(lineHeight = 15.sp),
                    color = TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("${testTagPrefix}_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accentColor,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Optional API Key field
        OutlinedTextField(
            value = keyDraft,
            onValueChange = onKeyDraftChanged,
            label = { Text("Dedicated API Key (Optional)") },
            placeholder = {
                Text(
                    text = "AIza…",
                    fontFamily = JetBrainsMonoFontFamily,
                    color = TextMuted,
                )
            },
            supportingText = {
                Text(
                    text = "Optional — leave blank to share your Gemini API key",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                IconButton(
                    onClick = { keyVisible = !keyVisible },
                    modifier = Modifier.testTag("${testTagPrefix}_toggle_key_visibility"),
                ) {
                    Icon(
                        imageVector = if (keyVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (keyVisible) "Hide API key" else "Show API key",
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
            visualTransformation = if (keyVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                color = TextPrimary,
            ),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = InputSurface,
                unfocusedContainerColor = InputSurface,
                focusedBorderColor = accentColor,
                unfocusedBorderColor = EmeraldSubtleBorder,
                focusedLabelColor = accentColor,
                unfocusedLabelColor = TextSecondary,
                cursorColor = accentColor,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_key_input"),
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onSaveKey,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = VoidBlack,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("${testTagPrefix}_save_key_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Save Key",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            OutlinedButton(
                onClick = onClearKey,
                enabled = savedKey.isNotBlank() || keyDraft.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, SignalDanger.copy(alpha = 0.45f)),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("${testTagPrefix}_clear_key_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Clear key",
                    tint = if (savedKey.isNotBlank() || keyDraft.isNotBlank()) SignalDanger else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Clear",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (savedKey.isNotBlank() || keyDraft.isNotBlank()) SignalDanger else TextMuted,
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Preferred Model",
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.Bold,
            ),
            color = TextSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            models.forEach { model ->
                val isSelected = model == selectedModel
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSelected) accentColor.copy(alpha = 0.18f) else PanelElevated)
                        .border(
                            width = 1.dp,
                            color = if (isSelected) accentColor.copy(alpha = 0.72f) else EmeraldSubtleBorder,
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable { onSelectModel(model) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("${testTagPrefix}_model_$model"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = model,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 11.sp,
                        ),
                        color = if (isSelected) accentColor else TextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
