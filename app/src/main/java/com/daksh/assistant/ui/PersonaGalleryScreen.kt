package com.daksh.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SpaceGroteskFontFamily
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R

@Composable
fun PersonaGalleryScreen(
    activePersona: PersonaConfig,
    personaVoices: Map<String, PersonaVoiceGender>,
    cinematicOrbDance: Boolean = true,
    onSelectPersona: (String) -> Unit,
    onSetPersonaVoice: (String, PersonaVoiceGender) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeAccent = Color(activePersona.primaryColorHex)

    HudBackground(
        modifier = modifier,
        showGrid = true,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .widthIn(max = 680.dp),
            ) {
            // Top bar with accessible 48dp+ back button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("persona_gallery_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.back_button_desc),
                        tint = activeAccent,
                        modifier = Modifier.size(24.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.persona_gallery_title),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 21.sp,
                        ),
                        color = activeAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("persona_gallery_title"),
                    )
                    Text(
                        text = stringResource(R.string.persona_gallery_subtitle),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                        ),
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                HudMetaBadge(
                    text = activePersona.hindiName,
                    accentColor = activeAccent,
                    textColor = activeAccent,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .testTag("persona_gallery_active_badge"),
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("persona_gallery_grid"),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = PersonaRegistry.presets,
                    key = { it.id },
                ) { persona ->
                    val isSelected = persona.id == activePersona.id
                    val voiceGender = personaVoices[persona.id] ?: persona.defaultVoice
                    PersonaOrbCard(
                        persona = persona,
                        isSelected = isSelected,
                        cinematicOrbDance = cinematicOrbDance,
                        voiceGender = voiceGender,
                        onSelectPersona = { onSelectPersona(persona.id) },
                        onSelectVoice = { gender -> onSetPersonaVoice(persona.id, gender) },
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun PersonaOrbCard(
    persona: PersonaConfig,
    isSelected: Boolean,
    cinematicOrbDance: Boolean,
    voiceGender: PersonaVoiceGender,
    onSelectPersona: () -> Unit,
    onSelectVoice: (PersonaVoiceGender) -> Unit,
) {
    val primaryColor = Color(persona.primaryColorHex)
    val secondaryColor = Color(persona.secondaryColorHex)
    val accentColor = Color(persona.accentColorHex)
    val cardShape = RoundedCornerShape(18.dp)

    val borderBrush = if (isSelected) {
        Brush.linearGradient(listOf(primaryColor, secondaryColor, accentColor))
    } else {
        Brush.linearGradient(
            listOf(
                primaryColor.copy(alpha = 0.28f),
                secondaryColor.copy(alpha = 0.16f),
            ),
        )
    }

    val containerBrush = if (isSelected) {
        Brush.verticalGradient(
            listOf(
                primaryColor.copy(alpha = 0.16f),
                PanelSolid.copy(alpha = 0.94f),
                PanelElevated.copy(alpha = 0.92f),
            ),
        )
    } else {
        Brush.verticalGradient(
            listOf(
                PanelSolid.copy(alpha = 0.88f),
                InputSurface.copy(alpha = 0.94f),
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(containerBrush)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                brush = borderBrush,
                shape = cardShape,
            )
            .clickable(onClick = onSelectPersona)
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .testTag("persona_card_${persona.id}"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Top row: Style Badge + Active Checkmark or Triad Dots
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = persona.styleBadge.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    letterSpacing = 0.6.sp,
                ),
                color = primaryColor,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(primaryColor.copy(alpha = 0.15f))
                    .border(1.dp, primaryColor.copy(alpha = 0.40f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .testTag("persona_badge_${persona.id}"),
            )

            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.persona_selected_desc),
                    tint = primaryColor,
                    modifier = Modifier
                        .size(20.dp)
                        .testTag("persona_active_check_${persona.id}"),
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ColorDot(primaryColor)
                    ColorDot(secondaryColor)
                    ColorDot(accentColor)
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Live animated 3D Persona Orb
        Daksh3DOrb(
            mode = if (isSelected) OrbMode.LIVE else OrbMode.IDLE,
            amplitude = if (isSelected) 0.28f else 0.08f,
            persona = persona,
            cinematicDanceEnabled = cinematicOrbDance,
            lowBatteryMode = false,
            modifier = Modifier
                .size(106.dp)
                .testTag("persona_orb_${persona.id}"),
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Hindi Name + English Code Name
        Text(
            text = persona.hindiName,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
            ),
            color = if (isSelected) primaryColor else TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )

        Text(
            text = "${persona.codeName} · ${persona.styleSubtitle}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 10.5.sp,
                letterSpacing = 0.8.sp,
            ),
            color = secondaryColor.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Simple 2-way "पुरुष / महिला" voice switch (48dp touch target height, NO sliders)
        PersonaVoiceSwitch(
            personaId = persona.id,
            selectedGender = voiceGender,
            accentColor = primaryColor,
            onSelectGender = onSelectVoice,
        )
    }
}

@Composable
private fun ColorDot(color: Color) {
    Box(
        modifier = Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
private fun PersonaVoiceSwitch(
    personaId: String,
    selectedGender: PersonaVoiceGender,
    accentColor: Color,
    onSelectGender: (PersonaVoiceGender) -> Unit,
) {
    val pillShape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(pillShape)
            .background(InputSurface.copy(alpha = 0.9f))
            .border(1.dp, accentColor.copy(alpha = 0.30f), pillShape)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        VoiceSegmentButton(
            label = stringResource(R.string.persona_voice_male),
            selected = selectedGender == PersonaVoiceGender.MALE,
            accentColor = accentColor,
            onClick = { onSelectGender(PersonaVoiceGender.MALE) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag("persona_voice_male_$personaId"),
        )
        VoiceSegmentButton(
            label = stringResource(R.string.persona_voice_female),
            selected = selectedGender == PersonaVoiceGender.FEMALE,
            accentColor = accentColor,
            onClick = { onSelectGender(PersonaVoiceGender.FEMALE) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag("persona_voice_female_$personaId"),
        )
    }
}

@Composable
private fun VoiceSegmentButton(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accentColor else Color.Transparent)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                fontSize = 12.sp,
            ),
            color = if (selected) VoidBlack else TextMuted,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
