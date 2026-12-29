package com.daksh.assistant.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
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

    val activePersona by PersonaRegistry.activePersonaFlow.collectAsStateWithLifecycle()
    val voiceMap by PersonaRegistry.voiceMapFlow.collectAsStateWithLifecycle()
    val activeGender = remember(activePersona, voiceMap) {
        voiceMap[activePersona.id] ?: activePersona.defaultVoice
    }
    val activeGenderHi = if (activeGender == PersonaVoiceGender.FEMALE) "महिला" else "पुरुष"

    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var keySyncedOnce by rememberSaveable { mutableStateOf(false) }
    var isKeyVisible by rememberSaveable { mutableStateOf(false) }
    var isSavingKey by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var statusSuccess by remember { mutableStateOf<Boolean?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var showAllVoicesOverride by rememberSaveable { mutableStateOf(false) }

    var loadingPreviewVoiceId by remember { mutableStateOf<String?>(null) }
    var playingPreviewVoiceId by remember { mutableStateOf<String?>(null) }
    val previewPlayer = remember(context) { ElevenLabsPreviewPlayer(context) }

    val matchedGenderVoices = remember(voices, activeGender) {
        ElevenLabsTtsClient.filterVoicesForGender(voices, activeGender)
    }
    val displayedVoices = remember(voices, matchedGenderVoices, showAllVoicesOverride) {
        if (showAllVoicesOverride) voices else matchedGenderVoices
    }

    LaunchedEffect(Unit) {
        PersonaRegistry.init(context)
        ElevenLabsTtsClient.initPrefs(context)
        scope.launch(Dispatchers.IO) {
            ElevenLabsTtsClient.warmUpIo(context)
        }
    }

    LaunchedEffect(activeGender, voices) {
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
                    contentDescription = "वॉइस इंजन",
                    tint = accentColor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "वॉइस इंजन (Voice Provider)",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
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
                else -> "OFFLINE 0₹"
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
            text = "क्रेडिट-सेविंग मोड: दोनों स्विच डिफ़ॉल्ट रूप से OFF हैं। OFF रहने पर दक्ष 100% मुफ़्त Offline Phone / Sherpa-ONNX TTS का उपयोग करता है।",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 18.sp,
            ),
            color = TextMuted,
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Switch 1: इंसानी आवाज़ (ElevenLabs) - Default OFF
        LinkedVoiceToggleRow(
            title = "इंसानी आवाज़ (ElevenLabs)",
            subtitle = if (humanVoiceEnabled) {
                if (feelingsModeEnabled) {
                    "सक्रिय · मॉडल: eleven_v3 (अवतार व इमोशन मोड)"
                } else {
                    "सक्रिय · मॉडल: eleven_flash_v2_5 (सबसे तेज़, क्रेडिट-सेवर)"
                }
            } else {
                "OFF — अभी मुफ़्त Offline Android / Sherpa-ONNX TTS चल रहा है (0 क्रेडिट)"
            },
            badgeText = if (humanVoiceEnabled) "ON" else "OFF",
            checked = humanVoiceEnabled,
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

        // Switch 2: फीलिंग्स / इमोशन मोड (Demo) - Default OFF (linked with Switch 1)
        LinkedVoiceToggleRow(
            title = "फीलिंग्स / इमोशन मोड (Demo)",
            subtitle = "डेमो के लिए ON करें — 2x क्रेडिट उपयोग होता है।",
            badgeText = if (feelingsModeEnabled) "v3 · 2x" else "OFF",
            checked = feelingsModeEnabled,
            accentColor = SignalAmber,
            leadingIcon = Icons.Rounded.AutoAwesome,
            testTag = "voice_provider_feelings_switch",
            onCheckedChange = { enabled ->
                ElevenLabsTtsClient.setFeelingsModeEnabled(context, enabled)
            },
        )

        AnimatedVisibility(
            visible = humanVoiceEnabled,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HorizontalDivider(color = EmeraldSubtleBorder)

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
                            text = "Saved 🔒",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = SignalEmerald,
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("elevenlabs_api_key_input"),
                    singleLine = true,
                    label = {
                        Text(
                            text = "sk_... ElevenLabs API Key डालें",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                            ),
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
                                contentDescription = if (isKeyVisible) "API Key छुपाएं" else "API Key दिखाएं",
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
                                Toast.makeText(context, "Key पेस्ट हो गई।", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "क्लिपबोर्ड खाली है।", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("elevenlabs_paste_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, EmeraldBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentPaste,
                            contentDescription = "Paste",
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
                                        "ElevenLabs Key हटा दी गई।"
                                    } else {
                                        "ElevenLabs Key सुरक्षित सेव हो गई।"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Key सेव नहीं हो सकी।", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = !isSavingKey,
                        modifier = Modifier
                            .weight(1f)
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
                                contentDescription = "Save",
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

                // Inline 3-step guide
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
                        text = "3-STEP SAFE KEY GUIDE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                        ),
                        color = SignalAmber,
                    )
                    Text(
                        text = "Restrict Key चालू करें → सिर्फ Text to Speech: Access और Voices: Read ON रखें → बाकी सब बंद रखें।",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = TextPrimary,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                    "कोई ब्राउज़र ऐप नहीं मिला।",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("elevenlabs_get_free_key_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NeonMint.copy(alpha = 0.55f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonMint),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInNew,
                            contentDescription = "Get Free Key",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Get Free Key",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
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
                                    showAllVoicesOverride = false
                                }
                            }
                        },
                        enabled = !isVerifying,
                        modifier = Modifier
                            .weight(1.25f)
                            .testTag("elevenlabs_verify_voices_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NeonMint,
                            contentColor = VoidBlack,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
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
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Verify & Load Voices",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (!statusText.isNullOrBlank()) {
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
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = TextPrimary,
                        )
                    }
                }

                if (voices.isNotEmpty()) {
                    HorizontalDivider(color = EmeraldSubtleBorder)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "अवतार मैच: ${activePersona.hindiName} ($activeGenderHi)",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = NotoSansDevanagariFontFamily,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = TextPrimary,
                            )
                            Text(
                                text = "सैंपल: \"नमस्ते, मैं दक्ष हूँ।\" · टैप करके मैनुअल बदलें",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = NotoSansDevanagariFontFamily,
                                ),
                                color = TextMuted,
                            )
                        }

                        if (matchedGenderVoices.size < voices.size) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                VoiceFilterChip(
                                    label = "$activeGenderHi (${matchedGenderVoices.size})",
                                    selected = !showAllVoicesOverride,
                                    accentColor = accentColor,
                                    testTag = "elevenlabs_filter_matched_gender",
                                    onClick = { showAllVoicesOverride = false },
                                )
                                VoiceFilterChip(
                                    label = "सभी (${voices.size})",
                                    selected = showAllVoicesOverride,
                                    accentColor = accentColor,
                                    testTag = "elevenlabs_filter_all_voices",
                                    onClick = { showAllVoicesOverride = true },
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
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
                                            text = ElevenLabsTtsClient.SAMPLE_PREVIEW_TEXT_HI,
                                            voiceId = voice.voiceId,
                                            overrideApiKey = apiKeyInput,
                                            moodSourceText = ElevenLabsTtsClient.SAMPLE_PREVIEW_TEXT_HI,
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
                                                            "सैंपल प्ले नहीं हो सका: $errMsg",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    },
                                                )
                                            }
                                            is ElevenLabsSynthesisResult.Failure -> {
                                                val codeHint = synth.httpCode?.let { "HTTP $it: " }.orEmpty()
                                                Toast.makeText(
                                                    context,
                                                    "सैंपल त्रुटि: $codeHint${synth.detail.take(65)}",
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
            }
        }
    }
}

@Composable
private fun LinkedVoiceToggleRow(
    title: String,
    subtitle: String,
    badgeText: String,
    checked: Boolean,
    accentColor: Color,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val borderColor = if (checked) accentColor.copy(alpha = 0.65f) else EmeraldSubtleBorder
    val bgColor = if (checked) accentColor.copy(alpha = 0.11f) else InputSurface.copy(alpha = 0.88f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable { onCheckedChange(!checked) }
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
                        tint = if (checked) accentColor else TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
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
                        .background(if (checked) accentColor.copy(alpha = 0.18f) else PanelElevated)
                        .border(
                            width = 1.dp,
                            color = if (checked) accentColor.copy(alpha = 0.50f) else EmeraldSubtleBorder,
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
                        color = if (checked) accentColor else TextSecondary,
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    lineHeight = 15.sp,
                ),
                color = if (checked) TextSecondary else TextMuted,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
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
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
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
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
            .testTag("elevenlabs_voice_row_${voice.voiceId}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.GraphicEq,
            contentDescription = if (isSelected) "चयनित आवाज़" else voice.name,
            tint = if (isSelected) SignalEmerald else TextMuted,
            modifier = Modifier.size(20.dp),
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
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Standard 48dp IconButton touch target with compact 32dp visual circle inside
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
                            "${voice.name} सैंपल रोकें"
                        } else {
                            "${voice.name} हिंदी सैंपल सुनें"
                        },
                        tint = if (isPlayingPreview) SignalAmber else accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
