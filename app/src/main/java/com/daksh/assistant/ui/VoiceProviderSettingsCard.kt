package com.daksh.assistant.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.daksh.assistant.voice.ElevenLabsPreviewPlayer
import com.daksh.assistant.voice.ElevenLabsSynthesisResult
import com.daksh.assistant.voice.ElevenLabsTtsClient
import com.daksh.assistant.voice.ElevenLabsVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private enum class VoiceGenderFilter {
    ALL,
    MALE,
    FEMALE,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceProviderSettingsPanel(
    accentColor: Color = EmeraldPrimary,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    val humanVoiceEnabled by ElevenLabsTtsClient.humanVoiceEnabledFlow.collectAsStateWithLifecycle()
    val feelingsModeEnabled by ElevenLabsTtsClient.feelingsModeEnabledFlow.collectAsStateWithLifecycle()
    val savedKey by ElevenLabsTtsClient.savedKeyFlow.collectAsStateWithLifecycle()
    val hasSavedKey by ElevenLabsTtsClient.hasSavedKeyFlow.collectAsStateWithLifecycle()
    val voices by ElevenLabsTtsClient.voicesFlow.collectAsStateWithLifecycle()
    val selectedVoiceId by ElevenLabsTtsClient.selectedVoiceIdFlow.collectAsStateWithLifecycle()
    val selectedVoiceName by ElevenLabsTtsClient.selectedVoiceNameFlow.collectAsStateWithLifecycle()

    val activePersona by PersonaRegistry.activePersonaFlow.collectAsStateWithLifecycle()
    val voiceMap by PersonaRegistry.voiceMapFlow.collectAsStateWithLifecycle()
    val activeGender = remember(activePersona, voiceMap) {
        voiceMap[activePersona.id] ?: activePersona.defaultVoice
    }
    val activeGenderLabel = if (activeGender == PersonaVoiceGender.FEMALE) "Female" else "Male"

    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var keySyncedOnce by rememberSaveable { mutableStateOf(false) }
    var isKeyVisible by rememberSaveable { mutableStateOf(false) }
    var isSavingKey by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var statusSuccess by remember { mutableStateOf<Boolean?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var genderFilter by rememberSaveable {
        mutableStateOf(
            if (activeGender == PersonaVoiceGender.FEMALE) VoiceGenderFilter.FEMALE else VoiceGenderFilter.MALE,
        )
    }

    var loadingPreviewVoiceId by remember { mutableStateOf<String?>(null) }
    var playingPreviewVoiceId by remember { mutableStateOf<String?>(null) }
    val previewPlayer = remember(context) { ElevenLabsPreviewPlayer(context) }

    val maleVoices = remember(voices) {
        voices.filter { it.gender == "male" }
    }
    val femaleVoices = remember(voices) {
        voices.filter { it.gender == "female" }
    }
    val displayedVoices = remember(voices, maleVoices, femaleVoices, genderFilter) {
        when (genderFilter) {
            VoiceGenderFilter.MALE -> maleVoices.ifEmpty { voices }
            VoiceGenderFilter.FEMALE -> femaleVoices.ifEmpty { voices }
            VoiceGenderFilter.ALL -> voices
        }
    }

    LaunchedEffect(Unit) {
        PersonaRegistry.init(context)
        ElevenLabsTtsClient.initPrefs(context)
        scope.launch(Dispatchers.IO) {
            ElevenLabsTtsClient.warmUpIo(context)
        }
    }

    LaunchedEffect(activeGender) {
        genderFilter = if (activeGender == PersonaVoiceGender.FEMALE) {
            VoiceGenderFilter.FEMALE
        } else {
            VoiceGenderFilter.MALE
        }
        if (voices.isNotEmpty()) {
            ElevenLabsTtsClient.onAvatarGenderChanged(context, activeGender)
        }
    }

    LaunchedEffect(voices) {
        if (voices.isNotEmpty()) {
            ElevenLabsTtsClient.onAvatarGenderChanged(context, activeGender)
        }
    }

    LaunchedEffect(savedKey) {
        if (!keySyncedOnce && savedKey.isNotBlank()) {
            apiKeyInput = savedKey
            keySyncedOnce = true
        }
    }

    DisposableEffect(previewPlayer) {
        onDispose {
            previewPlayer.release()
        }
    }

    HudPanel(
        modifier = Modifier.fillMaxWidth(),
        borderColor = accentColor.copy(alpha = 0.35f),
        accentColor = accentColor,
    ) {
        // Section Header + Active Mode Pill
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
                    imageVector = Icons.Rounded.RecordVoiceOver,
                    contentDescription = "Voice Provider",
                    tint = accentColor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Voice Provider",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val badgeText = when {
                humanVoiceEnabled && feelingsModeEnabled -> "FEELINGS v3"
                humanVoiceEnabled -> "ELEVENLABS"
                else -> "OFFLINE"
            }
            val badgeColor = when {
                humanVoiceEnabled && feelingsModeEnabled -> SignalAmber
                humanVoiceEnabled -> SignalEmerald
                else -> TextSecondary
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (humanVoiceEnabled) badgeColor.copy(alpha = 0.16f) else PanelElevated,
                    )
                    .border(
                        width = 1.dp,
                        color = if (humanVoiceEnabled) badgeColor.copy(alpha = 0.55f) else EmeraldSubtleBorder,
                        shape = RoundedCornerShape(8.dp),
                    )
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
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Both switches default to OFF to conserve credits. Offline Android / Sherpa-ONNX TTS stays active whenever ElevenLabs is OFF or unreachable.",
            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
            color = TextMuted,
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Master Toggle (Default = OFF)
        LinkedVoiceToggleRow(
            title = "Enable ElevenLabs Human Voice",
            subtitle = if (humanVoiceEnabled) {
                if (feelingsModeEnabled) {
                    "Active model: eleven_v3 (expressive delivery)"
                } else {
                    "Active model: eleven_flash_v2_5 (fast, low credit usage)"
                }
            } else {
                "OFF — Using free Offline Android / Sherpa-ONNX TTS"
            },
            badgeText = if (humanVoiceEnabled) "ON" else "OFF",
            checked = humanVoiceEnabled,
            enabled = true,
            accentColor = SignalEmerald,
            testTag = "voice_provider_human_voice_switch",
            onCheckedChange = { enabled ->
                if (!enabled) {
                    previewPlayer.stop(deleteFile = true)
                    playingPreviewVoiceId = null
                    loadingPreviewVoiceId = null
                }
                ElevenLabsTtsClient.setHumanVoiceEnabled(context, enabled)
            },
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Child Toggle (Default = OFF, disabled & greyed out when Master is OFF)
        LinkedVoiceToggleRow(
            title = "Feelings & Emotion Mode (Demo)",
            subtitle = "Uses expressive voice model (higher credit usage).",
            badgeText = if (feelingsModeEnabled) "v3" else "OFF",
            checked = feelingsModeEnabled,
            enabled = humanVoiceEnabled,
            accentColor = SignalAmber,
            leadingIcon = Icons.Rounded.AutoAwesome,
            testTag = "voice_provider_feelings_switch",
            onCheckedChange = { enabled ->
                ElevenLabsTtsClient.setFeelingsModeEnabled(context, enabled)
            },
        )

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = EmeraldSubtleBorder)
        Spacer(modifier = Modifier.height(12.dp))

        // ElevenLabs API Key Section (BYOK)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "ELEVENLABS API KEY",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = accentColor,
            )
            if (hasSavedKey) {
                Text(
                    text = "Saved",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = SignalEmerald,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = apiKeyInput,
            onValueChange = { apiKeyInput = it },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("elevenlabs_api_key_input"),
            singleLine = true,
            label = {
                Text(
                    text = "ElevenLabs API Key (sk_...)",
                    style = MaterialTheme.typography.labelMedium,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = "ElevenLabs API Key",
                    tint = accentColor,
                )
            },
            trailingIcon = {
                IconButton(
                    onClick = { isKeyVisible = !isKeyVisible },
                    modifier = Modifier.testTag("elevenlabs_key_visibility_toggle"),
                ) {
                    Icon(
                        imageVector = if (isKeyVisible) {
                            Icons.Outlined.VisibilityOff
                        } else {
                            Icons.Outlined.Visibility
                        },
                        contentDescription = if (isKeyVisible) "Hide API key" else "Show API key",
                        tint = TextSecondary,
                    )
                }
            },
            visualTransformation = if (isKeyVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accentColor,
                unfocusedBorderColor = EmeraldSubtleBorder,
                focusedContainerColor = InputSurface,
                unfocusedContainerColor = InputSurface,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                focusedLabelColor = accentColor,
                unfocusedLabelColor = TextMuted,
            ),
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText = clipboard?.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.coerceToText(context)
                        ?.toString()
                        ?.trim()
                        .orEmpty()
                    if (clipText.isNotEmpty()) {
                        apiKeyInput = clipText
                        Toast.makeText(context, "API key pasted.", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Clipboard is empty.", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("elevenlabs_paste_button"),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, EmeraldBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentPaste,
                    contentDescription = "Paste API Key",
                    modifier = Modifier.size(18.dp),
                    tint = accentColor,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Paste",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }

            Button(
                onClick = {
                    focusManager.clearFocus()
                    isSavingKey = true
                    scope.launch {
                        val savedOk = ElevenLabsTtsClient.saveApiKeyIo(context, apiKeyInput)
                        isSavingKey = false
                        if (savedOk) {
                            keySyncedOnce = true
                            val msg = if (apiKeyInput.isBlank()) {
                                "ElevenLabs API key cleared."
                            } else {
                                "ElevenLabs API key saved securely."
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Unable to save API key.", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                enabled = !isSavingKey,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("elevenlabs_save_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = VoidBlack,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (isSavingKey) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = VoidBlack,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Save,
                        contentDescription = "Save API Key",
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Save",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Short English Key Restriction Hint
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AmberWash.copy(alpha = 0.72f))
                .border(1.dp, SignalAmber.copy(alpha = 0.42f), RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "KEY PERMISSIONS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                ),
                color = SignalAmber,
            )
            Text(
                text = "When restricting your key, enable only: Text to Speech (Access) and Voices (Read).",
                style = MaterialTheme.typography.bodySmall.copy(
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = TextPrimary,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Direct Get ElevenLabs API Key + Verify & Load Voices buttons
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(ElevenLabsTtsClient.ELEVENLABS_KEYS_URL),
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(
                            context,
                            "No browser app available to open link.",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } catch (_: Exception) {
                        Toast.makeText(
                            context,
                            "Unable to open browser link.",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("elevenlabs_get_free_key_button"),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, NeonMint.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonMint),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.OpenInNew,
                    contentDescription = "Get ElevenLabs API Key",
                    modifier = Modifier.size(17.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Get ElevenLabs API Key",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Button(
                onClick = {
                    focusManager.clearFocus()
                    isVerifying = true
                    statusText = null
                    statusSuccess = null
                    scope.launch {
                        val res = ElevenLabsTtsClient.verifyAndLoadVoices(
                            context = context,
                            overrideApiKey = apiKeyInput,
                        )
                        isVerifying = false
                        statusSuccess = res.success
                        statusText = res.statusText
                        if (res.success) {
                            keySyncedOnce = true
                            genderFilter = if (activeGender == PersonaVoiceGender.FEMALE) {
                                VoiceGenderFilter.FEMALE
                            } else {
                                VoiceGenderFilter.MALE
                            }
                        }
                    }
                },
                enabled = !isVerifying,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("elevenlabs_verify_voices_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonMint,
                    contentColor = VoidBlack,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = VoidBlack,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Verify & Load Voices",
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isVerifying) "Verifying..." else "Verify & Load Voices",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!statusText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            val ok = statusSuccess == true
            val bannerAccent = if (ok) SignalEmerald else SignalDanger
            val bannerWash = if (ok) EmeraldGlowWash else DangerWash
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(bannerWash)
                    .border(1.dp, bannerAccent.copy(alpha = 0.50f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .testTag("elevenlabs_verify_status_banner"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = statusText,
                    tint = bannerAccent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = statusText.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = TextPrimary,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = EmeraldSubtleBorder)
        Spacer(modifier = Modifier.height(12.dp))

        // Male / Female Voice Matching & Preview Section
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Avatar Voice Match: ${activePersona.codeName} ($activeGenderLabel)",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Bold,
                ),
                color = TextPrimary,
            )
            Text(
                text = if (selectedVoiceName.isNotBlank()) {
                    "Selected Voice: $selectedVoiceName · Tap ▶ to preview or Select to save locally."
                } else {
                    "Verify your API key to load voices and auto-match ${activePersona.codeName}."
                },
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
            )
        }

        if (voices.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))

            // Manual Male / Female / All Filter Chips
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VoiceFilterChip(
                    label = "Male (${maleVoices.size})",
                    selected = genderFilter == VoiceGenderFilter.MALE,
                    accentColor = accentColor,
                    testTag = "elevenlabs_filter_male",
                    onClick = { genderFilter = VoiceGenderFilter.MALE },
                )
                VoiceFilterChip(
                    label = "Female (${femaleVoices.size})",
                    selected = genderFilter == VoiceGenderFilter.FEMALE,
                    accentColor = accentColor,
                    testTag = "elevenlabs_filter_female",
                    onClick = { genderFilter = VoiceGenderFilter.FEMALE },
                )
                VoiceFilterChip(
                    label = "All (${voices.size})",
                    selected = genderFilter == VoiceGenderFilter.ALL,
                    accentColor = accentColor,
                    testTag = "elevenlabs_filter_all_voices",
                    onClick = { genderFilter = VoiceGenderFilter.ALL },
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Compact Scrollable Voice List
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                displayedVoices.forEach { voice ->
                    ElevenLabsVoiceRow(
                        voice = voice,
                        isSelected = voice.voiceId == selectedVoiceId,
                        isLoadingPreview = loadingPreviewVoiceId == voice.voiceId,
                        isPlayingPreview = playingPreviewVoiceId == voice.voiceId,
                        accentColor = accentColor,
                        onSelectVoice = {
                            ElevenLabsTtsClient.selectVoiceManual(context, voice)
                            Toast.makeText(
                                context,
                                "Voice saved locally: ${voice.name}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        onTogglePreview = {
                            if (playingPreviewVoiceId == voice.voiceId) {
                                previewPlayer.stop(deleteFile = true)
                                playingPreviewVoiceId = null
                                return@ElevenLabsVoiceRow
                            }
                            if (loadingPreviewVoiceId != null) return@ElevenLabsVoiceRow
                            previewPlayer.stop(deleteFile = true)
                            playingPreviewVoiceId = null
                            loadingPreviewVoiceId = voice.voiceId
                            scope.launch {
                                val synth = ElevenLabsTtsClient.synthesizeToTempFile(
                                    context = context,
                                    text = ElevenLabsTtsClient.SAMPLE_PREVIEW_TEXT,
                                    voiceId = voice.voiceId,
                                    overrideApiKey = apiKeyInput,
                                    moodSourceText = ElevenLabsTtsClient.SAMPLE_PREVIEW_TEXT,
                                    isPreview = true,
                                )
                                loadingPreviewVoiceId = null
                                when (synth) {
                                    is ElevenLabsSynthesisResult.Success -> {
                                        previewPlayer.playFile(
                                            file = synth.audioFile,
                                            onStarted = {
                                                playingPreviewVoiceId = voice.voiceId
                                            },
                                            onEnded = {
                                                if (playingPreviewVoiceId == voice.voiceId) {
                                                    playingPreviewVoiceId = null
                                                }
                                            },
                                            onError = { errMsg ->
                                                if (playingPreviewVoiceId == voice.voiceId) {
                                                    playingPreviewVoiceId = null
                                                }
                                                Toast.makeText(
                                                    context,
                                                    "Preview failed: $errMsg",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            },
                                        )
                                    }
                                    is ElevenLabsSynthesisResult.Failure -> {
                                        val codeHint = synth.httpCode?.let { "HTTP $it: " }.orEmpty()
                                        Toast.makeText(
                                            context,
                                            "Preview error: $codeHint${synth.detail.take(65)}",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Voice ID saved locally. Live audio uses internet; offline fallback stays active.",
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 16.sp),
            color = TextMuted,
        )
    }
}

@Composable
private fun LinkedVoiceToggleRow(
    title: String,
    subtitle: String,
    badgeText: String,
    checked: Boolean,
    enabled: Boolean,
    accentColor: Color,
    leadingIcon: ImageVector? = null,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val borderColor = when {
        !enabled -> EmeraldSubtleBorder.copy(alpha = 0.5f)
        checked -> accentColor.copy(alpha = 0.65f)
        else -> EmeraldSubtleBorder
    }
    val bgColor = when {
        !enabled -> InputSurface.copy(alpha = 0.45f)
        checked -> accentColor.copy(alpha = 0.11f)
        else -> InputSurface.copy(alpha = 0.88f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .alpha(if (enabled) 1f else 0.52f)
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (leadingIcon != null) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = title,
                        tint = if (enabled && checked) accentColor else TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = if (enabled) TextPrimary else TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (enabled && checked) accentColor.copy(alpha = 0.18f) else PanelElevated)
                        .border(
                            width = 1.dp,
                            color = if (enabled && checked) accentColor.copy(alpha = 0.50f) else EmeraldSubtleBorder,
                            shape = RoundedCornerShape(6.dp),
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.5.sp,
                        ),
                        color = if (enabled && checked) accentColor else TextSecondary,
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 15.sp),
                color = if (enabled && checked) TextSecondary else TextMuted,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = VoidBlack,
                checkedTrackColor = accentColor,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = PanelElevated,
                uncheckedBorderColor = EmeraldSubtleBorder,
                disabledCheckedThumbColor = TextMuted,
                disabledCheckedTrackColor = PanelElevated,
                disabledUncheckedThumbColor = TextMuted,
                disabledUncheckedTrackColor = PanelElevated.copy(alpha = 0.5f),
            ),
        )
    }
}

@Composable
private fun VoiceFilterChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) accentColor.copy(alpha = 0.18f) else PanelElevated)
            .border(
                width = 1.dp,
                color = if (selected) accentColor.copy(alpha = 0.65f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 11.5.sp,
            ),
            color = if (selected) accentColor else TextSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun ElevenLabsVoiceRow(
    voice: ElevenLabsVoice,
    isSelected: Boolean,
    isLoadingPreview: Boolean,
    isPlayingPreview: Boolean,
    accentColor: Color,
    onSelectVoice: () -> Unit,
    onTogglePreview: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) accentColor.copy(alpha = 0.13f) else InputSurface.copy(alpha = 0.9f),
            )
            .border(
                width = 1.dp,
                color = if (isSelected) accentColor.copy(alpha = 0.72f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onSelectVoice)
            .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
            .testTag("elevenlabs_voice_row_${voice.voiceId}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.GraphicEq,
            contentDescription = if (isSelected) "Selected voice" else voice.name,
            tint = if (isSelected) SignalEmerald else TextMuted,
            modifier = Modifier.size(18.dp),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = voice.name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(accentColor.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = voice.genderLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = accentColor,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = voice.subtitleLabel,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Preview ▶ button with guaranteed >= 48dp IconButton touch target
        IconButton(
            onClick = onTogglePreview,
            modifier = Modifier.testTag("elevenlabs_voice_preview_${voice.voiceId}"),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(
                        if (isPlayingPreview) {
                            SignalAmber.copy(alpha = 0.22f)
                        } else {
                            accentColor.copy(alpha = 0.18f)
                        },
                    )
                    .border(
                        width = 1.dp,
                        color = if (isPlayingPreview) SignalAmber else accentColor.copy(alpha = 0.65f),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoadingPreview) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = accentColor,
                    )
                } else {
                    Icon(
                        imageVector = if (isPlayingPreview) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlayingPreview) {
                            "Stop ${voice.name} preview"
                        } else {
                            "Preview ${voice.name}"
                        },
                        tint = if (isPlayingPreview) SignalAmber else accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Explicit Select / Save action pill (>= 48dp interactive touch target)
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (isSelected) SignalEmerald.copy(alpha = 0.18f) else accentColor.copy(alpha = 0.16f),
                )
                .border(
                    width = 1.dp,
                    color = if (isSelected) SignalEmerald.copy(alpha = 0.65f) else accentColor.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(8.dp),
                )
                .clickable(onClick = onSelectVoice)
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .testTag("elevenlabs_voice_select_${voice.voiceId}"),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Saved",
                        tint = SignalEmerald,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = if (isSelected) "Saved" else "Select",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.5.sp,
                    ),
                    color = if (isSelected) SignalEmerald else accentColor,
                    maxLines = 1,
                )
            }
        }
    }
}
