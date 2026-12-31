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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Female
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Male
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.data.ApiKeyEntry
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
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
import com.daksh.assistant.ui.theme.TealCyan
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.daksh.assistant.voice.ElevenLabsSynthesisResult
import com.daksh.assistant.voice.ElevenLabsVoiceClient
import com.daksh.assistant.voice.ElevenLabsVoiceFetchResult
import com.daksh.assistant.voice.FillerVoiceEngine
import com.daksh.assistant.voice.GeminiSynthesisResult
import com.daksh.assistant.voice.GeminiTtsClient
import com.daksh.assistant.voice.GeminiVoicePreviewPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class VoiceGenderFilter {
    MALE,
    FEMALE,
    ALL,
}

private enum class VoiceCatalogProvider {
    ELEVENLABS,
    GEMINI,
}

private data class DisplayVoiceItem(
    val id: String,
    val displayName: String,
    val gender: PersonaVoiceGender,
    val styleNote: String,
    val provider: VoiceCatalogProvider,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceProviderSettingsPanel(
    accentColor: Color = TealCyan,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val elevenEnabled by ElevenLabsVoiceClient.enabledFlow.collectAsStateWithLifecycle()
    val elevenMaleVoiceId by ElevenLabsVoiceClient.maleVoiceIdFlow.collectAsStateWithLifecycle()
    val elevenFemaleVoiceId by ElevenLabsVoiceClient.femaleVoiceIdFlow.collectAsStateWithLifecycle()
    val elevenLiveVoices by ElevenLabsVoiceClient.voicesFlow.collectAsStateWithLifecycle()
    val hasFetchedLiveElevenVoices by ElevenLabsVoiceClient.hasFetchedLiveVoicesFlow.collectAsStateWithLifecycle()

    val geminiEnabled by GeminiTtsClient.nativeVoiceEnabledFlow.collectAsStateWithLifecycle()
    val expressiveModeEnabled by GeminiTtsClient.expressiveModeEnabledFlow.collectAsStateWithLifecycle()
    val geminiMaleVoice by GeminiTtsClient.maleVoiceNameFlow.collectAsStateWithLifecycle()
    val geminiFemaleVoice by GeminiTtsClient.femaleVoiceNameFlow.collectAsStateWithLifecycle()
    val lastSpokenEngine by FillerVoiceEngine.lastSpokenEngineFlow.collectAsStateWithLifecycle()
    val lastSpokenEngineReason by FillerVoiceEngine.lastSpokenEngineReasonFlow.collectAsStateWithLifecycle()

    val allManagedKeys by ApiKeyManager.keysFlow.collectAsStateWithLifecycle()
    val elevenKeys = remember(allManagedKeys) {
        allManagedKeys.filter { it.provider == ApiProvider.ELEVENLABS }
    }
    val geminiKeys = remember(allManagedKeys) {
        allManagedKeys.filter { it.provider == ApiProvider.GEMINI }
    }
    val hasElevenReady = remember(elevenEnabled, elevenKeys) {
        elevenEnabled && elevenKeys.any { it.isEnabled && it.keyValue.isNotBlank() }
    }
    val hasGeminiReady = remember(geminiEnabled, geminiKeys) {
        geminiEnabled && (geminiKeys.any { it.isEnabled && it.keyValue.isNotBlank() } ||
            GeminiTtsClient.hasAnyGeminiKey(context))
    }

    val activePersona by PersonaRegistry.activePersonaFlow.collectAsStateWithLifecycle()
    val voiceMap by PersonaRegistry.voiceMapFlow.collectAsStateWithLifecycle()
    val activeGender = remember(activePersona, voiceMap) {
        voiceMap[activePersona.id] ?: activePersona.defaultVoice
    }
    val activeGenderLabel = if (activeGender == PersonaVoiceGender.FEMALE) "FEMALE" else "MALE"

    var catalogProvider by rememberSaveable {
        mutableStateOf(
            if (elevenEnabled) VoiceCatalogProvider.ELEVENLABS else VoiceCatalogProvider.GEMINI,
        )
    }
    var genderFilter by rememberSaveable { mutableStateOf(VoiceGenderFilter.MALE) }
    var addDialogProvider by remember { mutableStateOf<ApiProvider?>(null) }
    var testingKeyIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var previewStatusSuccess by remember { mutableStateOf<Boolean?>(null) }
    var previewStatusText by remember { mutableStateOf<String?>(null) }
    var loadingPreviewKey by remember { mutableStateOf<String?>(null) }
    var playingPreviewKey by remember { mutableStateOf<String?>(null) }
    val previewPlayer = remember(context) { GeminiVoicePreviewPlayer(context) }

    var isFetchingElevenVoices by remember { mutableStateOf(false) }
    var elevenFetchStatus by remember { mutableStateOf<String?>(null) }
    var elevenFetchOk by remember { mutableStateOf<Boolean?>(null) }

    val catalogItems = remember(catalogProvider, genderFilter, elevenLiveVoices) {
        val source = when (catalogProvider) {
            VoiceCatalogProvider.ELEVENLABS -> elevenLiveVoices.map {
                DisplayVoiceItem(it.voiceId, it.displayName, it.gender, it.styleNote, VoiceCatalogProvider.ELEVENLABS)
            }
            VoiceCatalogProvider.GEMINI -> GeminiTtsClient.AVAILABLE_VOICES.map {
                DisplayVoiceItem(it.voiceName, it.displayName, it.gender, it.styleNote, VoiceCatalogProvider.GEMINI)
            }
        }
        when (genderFilter) {
            VoiceGenderFilter.MALE -> source.filter { it.gender == PersonaVoiceGender.MALE }
            VoiceGenderFilter.FEMALE -> source.filter { it.gender == PersonaVoiceGender.FEMALE }
            VoiceGenderFilter.ALL -> source
        }
    }

    LaunchedEffect(Unit) {
        PersonaRegistry.init(context)
        ElevenLabsVoiceClient.initPrefs(context)
        GeminiTtsClient.initPrefs(context)
        scope.launch(Dispatchers.IO) {
            runCatching { ApiKeyManager.init(context.applicationContext) }
            runCatching { ElevenLabsVoiceClient.warmUpIo(context) }
            runCatching { GeminiTtsClient.warmUpIo(context) }
        }
    }

    // Auto-fetch ALL account voices once when an active ElevenLabs key is enabled
    LaunchedEffect(hasElevenReady, hasFetchedLiveElevenVoices) {
        if (hasElevenReady && !hasFetchedLiveElevenVoices && !isFetchingElevenVoices) {
            isFetchingElevenVoices = true
            when (val res = ElevenLabsVoiceClient.fetchAccountVoices(context)) {
                is ElevenLabsVoiceFetchResult.Success -> {
                    elevenFetchOk = true
                    elevenFetchStatus = "Loaded ${res.voices.size} voices from your ElevenLabs account."
                }
                is ElevenLabsVoiceFetchResult.Failure -> {
                    elevenFetchOk = false
                    elevenFetchStatus = res.detail
                }
            }
            isFetchingElevenVoices = false
        }
    }

    DisposableEffect(previewPlayer) {
        onDispose {
            previewPlayer.release()
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Strict Fallback Order + Live Floating Bubble Sync Card
        HudPanel(
            modifier = Modifier.fillMaxWidth(),
            borderColor = accentColor.copy(alpha = 0.40f),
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
                        contentDescription = "Voice Provider",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Voice Fallback Chain",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                }
                val activeTier = when {
                    hasElevenReady -> "ELEVENLABS" to SignalEmerald
                    hasGeminiReady -> "GEMINI TTS" to TealCyan
                    else -> "ANDROID TTS" to SignalAmber
                }
                StatusPillBadge(label = activeTier.first, color = activeTier.second)
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Visual 1 -> 2 -> 3 chain strip
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FallbackTierChip(
                    step = "1. ElevenLabs",
                    active = hasElevenReady,
                    enabled = elevenEnabled,
                    accentColor = SignalEmerald,
                )
                Text("→", color = TextMuted, modifier = Modifier.align(Alignment.CenterVertically))
                FallbackTierChip(
                    step = "2. Gemini Voice",
                    active = !hasElevenReady && hasGeminiReady,
                    enabled = geminiEnabled,
                    accentColor = TealCyan,
                )
                Text("→", color = TextMuted, modifier = Modifier.align(Alignment.CenterVertically))
                FallbackTierChip(
                    step = "3. Android TTS (hi-IN)",
                    active = !hasElevenReady && !hasGeminiReady,
                    enabled = true,
                    accentColor = SignalAmber,
                )
            }

            if (lastSpokenEngine != FillerVoiceEngine.ActiveVoiceEngine.IDLE) {
                Spacer(modifier = Modifier.height(8.dp))
                val engColor = when (lastSpokenEngine) {
                    FillerVoiceEngine.ActiveVoiceEngine.ELEVENLABS -> SignalEmerald
                    FillerVoiceEngine.ActiveVoiceEngine.GEMINI_LIVE,
                    FillerVoiceEngine.ActiveVoiceEngine.GEMINI_TTS -> TealCyan
                    FillerVoiceEngine.ActiveVoiceEngine.ANDROID_FALLBACK -> SignalAmber
                    FillerVoiceEngine.ActiveVoiceEngine.IDLE -> TextMuted
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(engColor.copy(alpha = 0.12f))
                        .border(1.dp, engColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("settings_active_voice_engine_indicator"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = engColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = buildString {
                            append("Last spoke via: ${lastSpokenEngine.label}")
                            if (lastSpokenEngineReason.isNotBlank()) {
                                append(" (")
                                append(lastSpokenEngineReason.take(64))
                                append(")")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                        ),
                        color = engColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = EmeraldSubtleBorder)
            Spacer(modifier = Modifier.height(10.dp))

            // Floating Bubble Persona Sync Banner
            val syncedElevenName = ElevenLabsVoiceClient.getVoiceDisplayName(
                if (activeGender == PersonaVoiceGender.FEMALE) elevenFemaleVoiceId else elevenMaleVoiceId,
            )
            val syncedGeminiName = if (activeGender == PersonaVoiceGender.FEMALE) geminiFemaleVoice else geminiMaleVoice

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelElevated.copy(alpha = 0.78f))
                    .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("voice_persona_sync_banner"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Sync,
                    contentDescription = "Floating bubble persona sync",
                    tint = accentColor,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Floating Bubble Sync: ${activePersona.codeName} ($activeGenderLabel)",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Active $activeGenderLabel voices → ElevenLabs: $syncedElevenName · Gemini: $syncedGeminiName · Android hi-IN",
                        style = MaterialTheme.typography.labelSmall.copy(lineHeight = 15.sp),
                        color = TextSecondary,
                    )
                }
            }
        }

        // 2. ElevenLabs Section (Toggle + Sequential Multi-Key Pool)
        HudPanel(
            modifier = Modifier.fillMaxWidth(),
            borderColor = if (elevenEnabled) SignalEmerald.copy(alpha = 0.45f) else EmeraldSubtleBorder,
            accentColor = SignalEmerald,
        ) {
            VoiceToggleRow(
                title = "ElevenLabs Voice",
                subtitle = if (elevenEnabled) {
                    if (elevenKeys.any { it.isEnabled }) {
                        "ON · Cycles Key 1 → Key 2 → Key 3 on 429/quota (${ElevenLabsVoiceClient.MODEL_FLASH})"
                    } else {
                        "ON · Add an ElevenLabs API key below (falling back to Gemini / Offline TTS)"
                    }
                } else {
                    "OFF · Skipped directly to Gemini Voice"
                },
                badgeText = if (elevenEnabled) "ON" else "OFF",
                checked = elevenEnabled,
                enabled = true,
                accentColor = SignalEmerald,
                testTag = "voice_provider_elevenlabs_switch",
                onCheckedChange = { enabled ->
                    if (!enabled) {
                        previewPlayer.stop(deleteFile = true)
                        playingPreviewKey = null
                        loadingPreviewKey = null
                    }
                    ElevenLabsVoiceClient.setEnabled(context, enabled)
                },
            )

            Spacer(modifier = Modifier.height(12.dp))

            VoiceKeyPoolSection(
                title = "ElevenLabs API Keys (${elevenKeys.size})",
                helperText = "Sequential rotation: Key 1 → Key 2 → Key 3 → Key 1 on quota or timeout.",
                emptyText = "No ElevenLabs keys saved yet. Tap Add Key to store Key 1, Key 2, Key 3 securely.",
                keys = elevenKeys,
                testingIds = testingKeyIds,
                accentColor = SignalEmerald,
                addButtonTestTag = "voice_add_elevenlabs_key_button",
                onAddClick = { addDialogProvider = ApiProvider.ELEVENLABS },
                onToggleKey = { id, isOn ->
                    scope.launch(Dispatchers.IO) { ApiKeyManager.toggleKeyEnabled(id, isOn) }
                },
                onTestKey = { entry ->
                    testingKeyIds = testingKeyIds + entry.id
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { ApiKeyManager.testKey(entry.id) }
                        testingKeyIds = testingKeyIds - entry.id
                        Toast.makeText(context, "${entry.label}: ${res.message}", Toast.LENGTH_SHORT).show()
                    }
                },
                onDeleteKey = { id ->
                    scope.launch(Dispatchers.IO) { ApiKeyManager.deleteKey(id) }
                },
            )
        }

        // 3. Gemini Native Voice Section (Toggle + Expressive + AI Studio Link + Shared Key Pool)
        HudPanel(
            modifier = Modifier.fillMaxWidth(),
            borderColor = if (geminiEnabled) TealCyan.copy(alpha = 0.45f) else EmeraldSubtleBorder,
            accentColor = TealCyan,
        ) {
            VoiceToggleRow(
                title = "Gemini Native Voice",
                subtitle = if (geminiEnabled) {
                    "ON · ${GeminiTtsClient.TTS_MODEL} → ${GeminiTtsClient.TTS_MODEL_LITE} (hi-IN fallback)"
                } else {
                    "OFF · Falls back directly to Android TTS (hi-IN)"
                },
                badgeText = if (geminiEnabled) "ON" else "OFF",
                checked = geminiEnabled,
                enabled = true,
                accentColor = TealCyan,
                testTag = "voice_provider_gemini_switch",
                onCheckedChange = { enabled ->
                    if (!enabled) {
                        previewPlayer.stop(deleteFile = true)
                        playingPreviewKey = null
                        loadingPreviewKey = null
                    }
                    GeminiTtsClient.setNativeVoiceEnabled(context, enabled)
                },
            )

            Spacer(modifier = Modifier.height(8.dp))

            VoiceToggleRow(
                title = "Expressive Emotion Tone",
                subtitle = "Adapts warmth, firmness, and pacing to your active avatar and mood.",
                badgeText = if (expressiveModeEnabled) "ON" else "OFF",
                checked = expressiveModeEnabled,
                enabled = geminiEnabled,
                accentColor = SignalAmber,
                leadingIcon = Icons.Rounded.AutoAwesome,
                testTag = "voice_provider_expressive_switch",
                onCheckedChange = { GeminiTtsClient.setExpressiveModeEnabled(context, it) },
            )

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedButton(
                onClick = { openAiStudioApiKeyPage(context) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, TealCyan.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("voice_get_gemini_api_key_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = "Open Google AI Studio API Keys",
                    tint = TealCyan,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Get API Key (aistudio.google.com)",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = TealCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            VoiceKeyPoolSection(
                title = "Gemini Voice / LLM API Keys (${geminiKeys.size})",
                helperText = "Shared pool with Brain LLM. Rotates Key 1 → Key 2 → Key 3 → Key 1 automatically.",
                emptyText = "No Gemini keys saved yet. Tap Add Key or get a key from Google AI Studio above.",
                keys = geminiKeys,
                testingIds = testingKeyIds,
                accentColor = TealCyan,
                addButtonTestTag = "voice_add_gemini_key_button",
                onAddClick = { addDialogProvider = ApiProvider.GEMINI },
                onToggleKey = { id, isOn ->
                    scope.launch(Dispatchers.IO) { ApiKeyManager.toggleKeyEnabled(id, isOn) }
                },
                onTestKey = { entry ->
                    testingKeyIds = testingKeyIds + entry.id
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { ApiKeyManager.testKey(entry.id) }
                        testingKeyIds = testingKeyIds - entry.id
                        Toast.makeText(context, "${entry.label}: ${res.message}", Toast.LENGTH_SHORT).show()
                    }
                },
                onDeleteKey = { id ->
                    scope.launch(Dispatchers.IO) { ApiKeyManager.deleteKey(id) }
                },
            )
        }

        // 4. Dual Male & Female Bookmarked Voices + Preview Picker
        HudPanel(
            modifier = Modifier.fillMaxWidth(),
            borderColor = accentColor.copy(alpha = 0.35f),
            accentColor = accentColor,
        ) {
            Text(
                text = "Dual Male & Female Voice Bookmarks",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Save both a Male and a Female voice independently. Male personas automatically use your saved Male voice; Female personas use your saved Female voice.",
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                color = TextMuted,
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Side-by-side Male & Female Saved Summary Cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SavedGenderBookmarkCard(
                    label = "MALE SLOT",
                    icon = Icons.Rounded.Male,
                    elevenVoiceName = ElevenLabsVoiceClient.getVoiceDisplayName(elevenMaleVoiceId),
                    geminiVoiceName = geminiMaleVoice,
                    isActivePersonaGender = activeGender == PersonaVoiceGender.MALE,
                    accentColor = TealCyan,
                    modifier = Modifier.weight(1f),
                    testTag = "voice_bookmark_male_card",
                )
                SavedGenderBookmarkCard(
                    label = "FEMALE SLOT",
                    icon = Icons.Rounded.Female,
                    elevenVoiceName = ElevenLabsVoiceClient.getVoiceDisplayName(elevenFemaleVoiceId),
                    geminiVoiceName = geminiFemaleVoice,
                    isActivePersonaGender = activeGender == PersonaVoiceGender.FEMALE,
                    accentColor = NeonMint,
                    modifier = Modifier.weight(1f),
                    testTag = "voice_bookmark_female_card",
                )
            }

            if (!previewStatusText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                val ok = previewStatusSuccess == true
                val bannerColor = if (ok) SignalEmerald else SignalDanger
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (ok) EmeraldGlowWash else DangerWash)
                        .border(1.dp, bannerColor.copy(alpha = 0.50f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                        .testTag("voice_preview_status_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = previewStatusText,
                        tint = bannerColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = previewStatusText.orEmpty(),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = EmeraldSubtleBorder)
            Spacer(modifier = Modifier.height(12.dp))

            // Provider tabs (ElevenLabs / Gemini)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VoiceSelectorChip(
                    label = "ElevenLabs Voices",
                    selected = catalogProvider == VoiceCatalogProvider.ELEVENLABS,
                    accentColor = SignalEmerald,
                    testTag = "voice_tab_elevenlabs",
                    modifier = Modifier.weight(1f),
                    onClick = { catalogProvider = VoiceCatalogProvider.ELEVENLABS },
                )
                VoiceSelectorChip(
                    label = "Gemini Voices",
                    selected = catalogProvider == VoiceCatalogProvider.GEMINI,
                    accentColor = TealCyan,
                    testTag = "voice_tab_gemini",
                    modifier = Modifier.weight(1f),
                    onClick = { catalogProvider = VoiceCatalogProvider.GEMINI },
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Gender Filter Chips
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VoiceSelectorChip(
                    label = "Male",
                    selected = genderFilter == VoiceGenderFilter.MALE,
                    accentColor = accentColor,
                    testTag = "voice_filter_male",
                    onClick = { genderFilter = VoiceGenderFilter.MALE },
                )
                VoiceSelectorChip(
                    label = "Female",
                    selected = genderFilter == VoiceGenderFilter.FEMALE,
                    accentColor = accentColor,
                    testTag = "voice_filter_female",
                    onClick = { genderFilter = VoiceGenderFilter.FEMALE },
                )
                VoiceSelectorChip(
                    label = "All",
                    selected = genderFilter == VoiceGenderFilter.ALL,
                    accentColor = accentColor,
                    testTag = "voice_filter_all",
                    onClick = { genderFilter = VoiceGenderFilter.ALL },
                )
            }

            if (catalogProvider == VoiceCatalogProvider.ELEVENLABS) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (hasFetchedLiveElevenVoices) {
                            "${elevenLiveVoices.size} account voices loaded"
                        } else {
                            "${elevenLiveVoices.size} preset voices (tap Fetch for all)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            if (isFetchingElevenVoices) return@OutlinedButton
                            isFetchingElevenVoices = true
                            elevenFetchStatus = null
                            elevenFetchOk = null
                            scope.launch {
                                when (val res = ElevenLabsVoiceClient.fetchAccountVoices(context)) {
                                    is ElevenLabsVoiceFetchResult.Success -> {
                                        elevenFetchOk = true
                                        elevenFetchStatus = "Loaded ${res.voices.size} voices from ElevenLabs."
                                        Toast.makeText(context, "Loaded ${res.voices.size} voices!", Toast.LENGTH_SHORT).show()
                                    }
                                    is ElevenLabsVoiceFetchResult.Failure -> {
                                        elevenFetchOk = false
                                        elevenFetchStatus = res.detail
                                        Toast.makeText(context, res.detail, Toast.LENGTH_SHORT).show()
                                    }
                                }
                                isFetchingElevenVoices = false
                            }
                        },
                        enabled = !isFetchingElevenVoices,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("elevenlabs_fetch_voices_button"),
                    ) {
                        if (isFetchingElevenVoices) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = SignalEmerald,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Fetching...", style = MaterialTheme.typography.labelSmall, color = SignalEmerald)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = "Fetch all ElevenLabs voices",
                                tint = SignalEmerald,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Fetch All Voices", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = SignalEmerald)
                        }
                    }
                }
                if (!elevenFetchStatus.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = elevenFetchStatus.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (elevenFetchOk == true) SignalEmerald else SignalDanger,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                catalogItems.forEach { item ->
                    val itemKey = "${item.provider.name}:${item.id}"
                    val isBookmarked = when (item.provider) {
                        VoiceCatalogProvider.ELEVENLABS ->
                            if (item.gender == PersonaVoiceGender.FEMALE) item.id == elevenFemaleVoiceId else item.id == elevenMaleVoiceId
                        VoiceCatalogProvider.GEMINI ->
                            if (item.gender == PersonaVoiceGender.FEMALE) item.id == geminiFemaleVoice else item.id == geminiMaleVoice
                    }
                    val genderTag = if (item.gender == PersonaVoiceGender.FEMALE) "Female" else "Male"

                    VoiceCatalogRow(
                        item = item,
                        isSaved = isBookmarked,
                        isLoadingPreview = loadingPreviewKey == itemKey,
                        isPlayingPreview = playingPreviewKey == itemKey,
                        accentColor = if (item.provider == VoiceCatalogProvider.ELEVENLABS) SignalEmerald else TealCyan,
                        onSave = {
                            when (item.provider) {
                                VoiceCatalogProvider.ELEVENLABS -> {
                                    ElevenLabsVoiceClient.saveVoiceForGender(context, item.gender, item.id)
                                }
                                VoiceCatalogProvider.GEMINI -> {
                                    val opt = GeminiTtsClient.AVAILABLE_VOICES.firstOrNull { it.voiceName == item.id }
                                    if (opt != null) GeminiTtsClient.selectVoiceManual(context, opt)
                                }
                            }
                            Toast.makeText(
                                context,
                                "$genderTag ${if (item.provider == VoiceCatalogProvider.ELEVENLABS) "ElevenLabs" else "Gemini"} voice saved: ${item.displayName}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        onTogglePreview = {
                            if (playingPreviewKey == itemKey) {
                                previewPlayer.stop(deleteFile = true)
                                playingPreviewKey = null
                                return@VoiceCatalogRow
                            }
                            if (loadingPreviewKey != null) return@VoiceCatalogRow
                            previewPlayer.stop(deleteFile = true)
                            playingPreviewKey = null
                            previewStatusText = null
                            previewStatusSuccess = null
                            loadingPreviewKey = itemKey

                            scope.launch {
                                when (item.provider) {
                                    VoiceCatalogProvider.ELEVENLABS -> {
                                        val res = ElevenLabsVoiceClient.synthesizeToAudioFile(
                                            context = context,
                                            text = ElevenLabsVoiceClient.SAMPLE_PREVIEW_TEXT,
                                            genderOverride = item.gender,
                                            voiceIdOverride = item.id,
                                            isPreview = true,
                                        )
                                        loadingPreviewKey = null
                                        when (res) {
                                            is ElevenLabsSynthesisResult.Success -> {
                                                previewStatusSuccess = true
                                                previewStatusText = "Playing ${item.displayName} via ElevenLabs."
                                                previewPlayer.playFile(
                                                    file = res.audioFile,
                                                    onStarted = { playingPreviewKey = itemKey },
                                                    onEnded = { if (playingPreviewKey == itemKey) playingPreviewKey = null },
                                                    onError = { err ->
                                                        if (playingPreviewKey == itemKey) playingPreviewKey = null
                                                        previewStatusSuccess = false
                                                        previewStatusText = "Preview failed: $err"
                                                    },
                                                )
                                            }
                                            is ElevenLabsSynthesisResult.Failure -> {
                                                val codeHint = res.httpCode?.let { "HTTP $it: " }.orEmpty()
                                                previewStatusSuccess = false
                                                previewStatusText = "ElevenLabs preview unavailable: $codeHint${res.detail.take(80)}"
                                            }
                                        }
                                    }
                                    VoiceCatalogProvider.GEMINI -> {
                                        val res = GeminiTtsClient.synthesizeToAudioFile(
                                            context = context,
                                            text = GeminiTtsClient.SAMPLE_PREVIEW_TEXT,
                                            moodSourceText = GeminiTtsClient.SAMPLE_PREVIEW_TEXT,
                                            voiceNameOverride = item.id,
                                            isPreview = true,
                                        )
                                        loadingPreviewKey = null
                                        when (res) {
                                            is GeminiSynthesisResult.Success -> {
                                                previewStatusSuccess = true
                                                previewStatusText = "Playing ${item.displayName} via Gemini Voice."
                                                previewPlayer.playFile(
                                                    file = res.audioFile,
                                                    onStarted = { playingPreviewKey = itemKey },
                                                    onEnded = { if (playingPreviewKey == itemKey) playingPreviewKey = null },
                                                    onError = { err ->
                                                        if (playingPreviewKey == itemKey) playingPreviewKey = null
                                                        previewStatusSuccess = false
                                                        previewStatusText = "Preview failed: $err"
                                                    },
                                                )
                                            }
                                            is GeminiSynthesisResult.Failure -> {
                                                val codeHint = res.httpCode?.let { "HTTP $it: " }.orEmpty()
                                                previewStatusSuccess = false
                                                previewStatusText = "Gemini preview unavailable: $codeHint${res.detail.take(80)}"
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    val dialogProvider = addDialogProvider
    if (dialogProvider != null) {
        val currentCount = if (dialogProvider == ApiProvider.ELEVENLABS) elevenKeys.size else geminiKeys.size
        AddVoiceApiKeyDialog(
            provider = dialogProvider,
            suggestedLabel = "Key ${currentCount + 1}",
            onDismiss = { addDialogProvider = null },
            onSave = { label, rawKey ->
                addDialogProvider = null
                scope.launch {
                    val created = withContext(Dispatchers.IO) {
                        ApiKeyManager.init(context.applicationContext)
                        ApiKeyManager.addKey(dialogProvider, label, rawKey)
                    }
                    Toast.makeText(
                        context,
                        if (created != null) "${dialogProvider.displayName} ${created.label} saved" else "Enter a valid API key",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }
}

@Composable
private fun StatusPillBadge(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.50f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
            ),
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun FallbackTierChip(
    step: String,
    active: Boolean,
    enabled: Boolean,
    accentColor: Color,
) {
    val color = when {
        active -> accentColor
        enabled -> TextSecondary
        else -> TextMuted
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) accentColor.copy(alpha = 0.18f) else PanelElevated)
            .border(
                width = 1.dp,
                color = if (active) accentColor.copy(alpha = 0.70f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Text(
            text = step,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                fontSize = 10.sp,
            ),
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun SavedGenderBookmarkCard(
    label: String,
    icon: ImageVector,
    elevenVoiceName: String,
    geminiVoiceName: String,
    isActivePersonaGender: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
    testTag: String,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (isActivePersonaGender) accentColor.copy(alpha = 0.12f) else PanelElevated.copy(alpha = 0.72f))
            .border(
                width = if (isActivePersonaGender) 1.5.dp else 1.dp,
                color = if (isActivePersonaGender) accentColor.copy(alpha = 0.72f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(12.dp),
            )
            .padding(10.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isActivePersonaGender) accentColor else TextSecondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                ),
                color = if (isActivePersonaGender) accentColor else TextSecondary,
                maxLines = 1,
            )
        }
        Text(
            text = "11L: $elevenVoiceName",
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Gemini: $geminiVoiceName",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isActivePersonaGender) {
            Text(
                text = "ACTIVE BUBBLE",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = SignalEmerald,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun VoiceKeyPoolSection(
    title: String,
    helperText: String,
    emptyText: String,
    keys: List<ApiKeyEntry>,
    testingIds: Set<String>,
    accentColor: Color,
    addButtonTestTag: String,
    onAddClick: () -> Unit,
    onToggleKey: (String, Boolean) -> Unit,
    onTestKey: (ApiKeyEntry) -> Unit,
    onDeleteKey: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary,
            )
            Text(
                text = helperText,
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp),
                color = TextMuted,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Button(
            onClick = onAddClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = accentColor,
                contentColor = VoidBlack,
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(addButtonTestTag),
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = "Add API key",
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Add Key",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    if (keys.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(PanelElevated.copy(alpha = 0.55f))
                .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
                .padding(12.dp),
        ) {
            Text(
                text = emptyText,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            keys.forEach { entry ->
                VoiceKeyItemRow(
                    entry = entry,
                    isTesting = entry.id in testingIds,
                    accentColor = accentColor,
                    onToggleEnabled = { onToggleKey(entry.id, it) },
                    onTest = { onTestKey(entry) },
                    onDelete = { onDeleteKey(entry.id) },
                )
            }
        }
    }
}

@Composable
private fun VoiceKeyItemRow(
    entry: ApiKeyEntry,
    isTesting: Boolean,
    accentColor: Color,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val now = remember(entry.cooldownUntilMs, entry.lastStatus, entry.isEnabled, entry.lastTestedAtMs) {
        System.currentTimeMillis()
    }
    val remainingSec = ((entry.cooldownUntilMs - now) / 1000L).coerceAtLeast(0L)
    val isInvalid = entry.lastStatus.contains("INVALID", ignoreCase = true) ||
        entry.lastStatus.contains("401") ||
        entry.lastStatus.contains("403")
    val is429 = entry.lastStatus.contains("429")
    val isCooling = entry.isEnabled && entry.cooldownUntilMs > now && !isInvalid && !is429

    val (statusText, statusColor, statusBg) = when {
        !entry.isEnabled -> Triple("OFF", TextMuted, PanelElevated)
        isInvalid -> Triple("INVALID KEY", SignalDanger, DangerWash)
        is429 -> Triple("429 LIMIT", SignalAmber, AmberWash)
        isCooling -> Triple("COOLDOWN ${remainingSec}s", SignalAmber, AmberWash)
        entry.lastStatus.startsWith("ACTIVE") -> Triple("ACTIVE ✅", SignalEmerald, EmeraldGlowWash)
        else -> Triple("READY", NeonMint, PanelElevated)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(PanelElevated.copy(alpha = 0.72f))
            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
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
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.maskedKey,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                        ),
                        color = TextMuted,
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(statusBg)
                    .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.5.sp,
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
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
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
                            contentDescription = "Test ${entry.label}",
                            tint = accentColor,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Test",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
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
                    contentDescription = "Delete ${entry.label}",
                    tint = SignalDanger.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
private fun AddVoiceApiKeyDialog(
    provider: ApiProvider,
    suggestedLabel: String,
    onDismiss: () -> Unit,
    onSave: (label: String, keyValue: String) -> Unit,
) {
    var label by remember { mutableStateOf(suggestedLabel) }
    var keyValue by remember { mutableStateOf("") }
    val accent = if (provider == ApiProvider.ELEVENLABS) SignalEmerald else TealCyan

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelElevated,
        title = {
            Text(
                text = "Add ${provider.displayName} Key",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = accent,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (e.g. Key 1, Key 2)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = EmeraldSubtleBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = keyValue,
                    onValueChange = { keyValue = it },
                    label = { Text("${provider.displayName} API Key (${provider.keyHint})") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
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
                enabled = keyValue.trim().length >= 10,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = VoidBlack,
                ),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        },
    )
}

@Composable
private fun VoiceToggleRow(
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
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (enabled) TextPrimary else TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                StatusPillBadge(
                    label = badgeText,
                    color = if (enabled && checked) accentColor else TextSecondary,
                )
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
private fun VoiceSelectorChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) accentColor.copy(alpha = 0.18f) else PanelElevated)
            .border(
                width = 1.dp,
                color = if (selected) accentColor.copy(alpha = 0.65f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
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
private fun VoiceCatalogRow(
    item: DisplayVoiceItem,
    isSaved: Boolean,
    isLoadingPreview: Boolean,
    isPlayingPreview: Boolean,
    accentColor: Color,
    onSave: () -> Unit,
    onTogglePreview: () -> Unit,
) {
    val genderLabel = if (item.gender == PersonaVoiceGender.FEMALE) "Female" else "Male"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSaved) accentColor.copy(alpha = 0.13f) else InputSurface.copy(alpha = 0.9f))
            .border(
                width = 1.dp,
                color = if (isSaved) accentColor.copy(alpha = 0.72f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onSave)
            .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
            .testTag("voice_row_${item.provider.name}_${item.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (isSaved) Icons.Rounded.CheckCircle else Icons.Rounded.GraphicEq,
            contentDescription = if (isSaved) "Saved $genderLabel voice" else item.displayName,
            tint = if (isSaved) SignalEmerald else TextMuted,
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
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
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
                        text = genderLabel,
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
                text = item.styleNote,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            onClick = onTogglePreview,
            modifier = Modifier.testTag("voice_preview_${item.provider.name}_${item.id}"),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (isPlayingPreview) SignalAmber.copy(alpha = 0.22f) else accentColor.copy(alpha = 0.18f))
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
                        contentDescription = if (isPlayingPreview) "Stop preview" else "Preview ${item.displayName}",
                        tint = if (isPlayingPreview) SignalAmber else accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(8.dp))
                .background(if (isSaved) SignalEmerald.copy(alpha = 0.18f) else accentColor.copy(alpha = 0.16f))
                .border(
                    width = 1.dp,
                    color = if (isSaved) SignalEmerald.copy(alpha = 0.65f) else accentColor.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(8.dp),
                )
                .clickable(onClick = onSave)
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .testTag("voice_save_${item.provider.name}_${item.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isSaved) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Saved",
                        tint = SignalEmerald,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = if (isSaved) "Saved" else "Save",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.5.sp,
                    ),
                    color = if (isSaved) SignalEmerald else accentColor,
                    maxLines = 1,
                )
            }
        }
    }
}
