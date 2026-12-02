package com.hiresmic.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hiresmic.audio.AudioEngineState
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.AudioSourcePreset
import com.hiresmic.core.model.BitDepth
import com.hiresmic.core.model.ChannelMode
import com.hiresmic.core.model.DelayMode
import com.hiresmic.core.model.DelayPreset
import com.hiresmic.core.model.EqPreset
import com.hiresmic.core.model.FreqRangePreset
import com.hiresmic.core.model.NoiseSuppressionMode
import com.hiresmic.core.model.ReverbPreset
import com.hiresmic.core.model.SampleRates
import com.hiresmic.core.model.VocalChainPreset
import com.hiresmic.ui.components.LevelMeterCard
import com.hiresmic.ui.theme.CompactPillButton
import com.hiresmic.ui.theme.HiResIcons
import com.hiresmic.ui.theme.LiquidBanner
import com.hiresmic.ui.theme.LiquidGlassSlider
import com.hiresmic.ui.theme.LiquidGlassSwitch
import com.hiresmic.ui.theme.LiquidInfoRow
import com.hiresmic.ui.theme.LiquidPalette
import com.hiresmic.ui.theme.LiquidScreen
import com.hiresmic.ui.theme.LiquidSegmentedPill
import com.hiresmic.ui.theme.LiquidSliderRow
import com.hiresmic.ui.theme.LiquidToggleRow
import com.hiresmic.ui.theme.LocalIsDark
import com.hiresmic.ui.theme.RowDivider
import com.hiresmic.ui.theme.SectionHeader
import com.hiresmic.ui.theme.SettingsGroupCard
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FxEqScreen(
    config: AudioCaptureConfig,
    engineState: AudioEngineState,
    isUnprocessedSupported: Boolean,
    onNoiseModeChanged: (NoiseSuppressionMode) -> Unit,
    onAiAttenuationLimitChanged: (Float) -> Unit,
    onAiPostFilterBetaChanged: (Float) -> Unit,
    onAiWetMixChanged: (Float) -> Unit,
    onNoiseSuppressionStrengthChanged: (Float) -> Unit,
    onNoiseGateThresholdChanged: (Float) -> Unit,
    onHighPassFilterChanged: (Boolean) -> Unit,
    onNoiseSuppressMusicChanged: (Boolean) -> Unit,
    onApplyVocalChainPreset: (VocalChainPreset) -> Unit,
    onEqEnabledChanged: (Boolean) -> Unit,
    onEqBandChanged: (Int, Float) -> Unit,
    onEqPresetSelected: (EqPreset) -> Unit,
    onDeEsserEnabledChanged: (Boolean) -> Unit,
    onDeEsserFreqChanged: (Float) -> Unit,
    onDeEsserThresholdChanged: (Float) -> Unit,
    onDeEsserAmountChanged: (Float) -> Unit,
    onVoiceCompEnabledChanged: (Boolean) -> Unit,
    onCompThresholdChanged: (Float) -> Unit,
    onCompRatioChanged: (Float) -> Unit,
    onCompAttackChanged: (Float) -> Unit,
    onCompReleaseChanged: (Float) -> Unit,
    onCompMakeupChanged: (Float) -> Unit,
    onWarmthEnabledChanged: (Boolean) -> Unit,
    onWarmthDriveChanged: (Float) -> Unit,
    onWarmthToneChanged: (Float) -> Unit,
    onWarmthMixChanged: (Float) -> Unit,
    onChorusEnabledChanged: (Boolean) -> Unit,
    onChorusRateChanged: (Float) -> Unit,
    onChorusDepthChanged: (Float) -> Unit,
    onChorusMixChanged: (Float) -> Unit,
    onDelayEnabledChanged: (Boolean) -> Unit,
    onDelayModeSelected: (DelayMode) -> Unit,
    onDelayPresetSelected: (DelayPreset) -> Unit,
    onDelayTimeChanged: (Float) -> Unit,
    onDelayFeedbackChanged: (Float) -> Unit,
    onDelayToneChanged: (Float) -> Unit,
    onDelayMixChanged: (Float) -> Unit,
    onReverbEnabledChanged: (Boolean) -> Unit,
    onReverbPresetSelected: (ReverbPreset) -> Unit,
    onReverbPreDelayChanged: (Float) -> Unit,
    onReverbRoomSizeChanged: (Float) -> Unit,
    onReverbWetChanged: (Float) -> Unit,
    onReverbDampingChanged: (Float) -> Unit,
    onStereoWidthChanged: (Float) -> Unit,
    onSoftLimiterChanged: (Boolean) -> Unit,
    onLimiterCeilingChanged: (Float) -> Unit,
    onFreqFilterEnabledChanged: (Boolean) -> Unit,
    onFreqPresetSelected: (FreqRangePreset) -> Unit,
    onFreqRangeChanged: (Int, Int) -> Unit,
    onAudioSourceSelected: (AudioSourcePreset) -> Unit,
    onSampleRateSelected: (Int) -> Unit,
    onChannelModeSelected: (ChannelMode) -> Unit,
    onBitDepthSelected: (BitDepth) -> Unit
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    val isStereo = (engineState.activeFormat?.channelMode ?: config.channelMode) == ChannelMode.STEREO
    val isSingingMode = config.noiseMode == NoiseSuppressionMode.SINGING_VOCAL
    val isAiMode = config.noiseMode == NoiseSuppressionMode.DEEPFILTER_AI
    val isGateMode = config.noiseMode == NoiseSuppressionMode.MANUAL_GATE

    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var expandedPlugin by rememberSaveable { mutableIntStateOf(0) } // 0=EQ, 1=DeEss, 2=Comp, 3=Warmth, 4=Chorus, 5=Delay, 6=Reverb, 7=Width/Lim

    LiquidScreen(
        title = "EQ Studio",
        subtitle = "Noise Control · Studio FX · Audio Format"
    ) {
        item(key = "fx_subtabs") {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                LiquidSegmentedPill(
                    labels = listOf("Noise", "Studio FX", "Filter", "Format"),
                    selectedIndex = subTab,
                    onSelect = { subTab = it }
                )
            }
        }

        when (subTab) {
            0 -> {
                item(key = "fx_meter") {
                    LevelMeterCard(
                        meters = engineState.meters,
                        isStereo = isStereo,
                        isRunning = engineState.isRunning
                    )
                }

                item(key = "fx_noise") {
                    SectionHeader("Noise Reduction")
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = when (config.noiseMode) {
                                    NoiseSuppressionMode.OFF ->
                                        "Bypassed · Unprocessed microphone path (0 ms)"
                                    NoiseSuppressionMode.SINGING_VOCAL ->
                                        "Vocal Safe · Zero-latency adaptive expander that gently softens room hiss between phrases while keeping vibrato and sustained notes natural."
                                    NoiseSuppressionMode.DEEPFILTER_AI ->
                                        "Neural Denoise · High-precision voice isolation with dry/wet blend. Use 50–65% blend to preserve natural vocal tone."
                                    NoiseSuppressionMode.MANUAL_GATE ->
                                        "Noise Gate · Zero-latency downward gate tuned for speech and noisy rooms."
                                },
                                color = LiquidPalette.summary(isDark),
                                fontSize = 12.5.sp,
                                lineHeight = 16.5.sp
                            )

                            val modes = NoiseSuppressionMode.entries
                            LiquidSegmentedPill(
                                labels = modes.map { it.shortLabel },
                                selectedIndex = modes.indexOf(config.noiseMode).coerceAtLeast(0),
                                onSelect = { idx -> onNoiseModeChanged(modes[idx]) }
                            )

                            if (isSingingMode) {
                                val redDb = engineState.meters.gateReductionDb
                                val smoothing = redDb < -0.4f
                                val badgeColor = if (smoothing) accent else LiquidPalette.green
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Vocal Expander",
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 12.5.sp
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(badgeColor.copy(alpha = 0.16f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (engineState.isRunning && smoothing) {
                                                String.format(Locale.US, "SMOOTHING (%.1f dB)", redDb)
                                            } else {
                                                "VOCAL SAFE · 0 ms"
                                            },
                                            color = badgeColor,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            if (isAiMode) {
                                val badgeColor = when {
                                    !engineState.deepFilterAvailable -> LiquidPalette.red
                                    engineState.isRunning -> LiquidPalette.green
                                    else -> accent
                                }
                                val badgeText = when {
                                    !engineState.deepFilterAvailable -> "ENGINE UNAVAILABLE"
                                    engineState.isRunning -> String.format(
                                        Locale.US,
                                        "ACTIVE · SNR %+.1f dB",
                                        engineState.meters.aiSnrDb
                                    )
                                    else -> "READY · ~10 ms"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Neural Denoiser",
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 12.5.sp
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(badgeColor.copy(alpha = 0.16f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = badgeText,
                                            color = badgeColor,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CompactPillButton(
                                        label = "Vocal",
                                        highlighted = config.aiWetMix in 0.45f..0.65f && config.aiAttenuationLimitDb <= 15f,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            onAiAttenuationLimitChanged(12f)
                                            onAiPostFilterBetaChanged(0.0f)
                                            onAiWetMixChanged(0.55f)
                                        }
                                    )
                                    CompactPillButton(
                                        label = "Natural",
                                        highlighted = config.aiWetMix >= 0.90f && config.aiAttenuationLimitDb in 12f..18f,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            onAiAttenuationLimitChanged(15f)
                                            onAiPostFilterBetaChanged(0.0f)
                                            onAiWetMixChanged(1.0f)
                                        }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CompactPillButton(
                                        label = "Studio",
                                        highlighted = config.aiWetMix >= 0.90f && config.aiAttenuationLimitDb in 30f..40f,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            onAiAttenuationLimitChanged(35f)
                                            onAiPostFilterBetaChanged(0.015f)
                                            onAiWetMixChanged(1.0f)
                                        }
                                    )
                                    CompactPillButton(
                                        label = "Maximum",
                                        highlighted = config.aiWetMix >= 0.90f && config.aiAttenuationLimitDb >= 95f,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            onAiAttenuationLimitChanged(100f)
                                            onAiPostFilterBetaChanged(0.025f)
                                            onAiWetMixChanged(1.0f)
                                        }
                                    )
                                }
                            }

                            if (isGateMode && engineState.isRunning) {
                                val redDb = engineState.meters.gateReductionDb
                                val suppressing = redDb < -0.5f
                                val badgeColor = if (suppressing) LiquidPalette.amber else LiquidPalette.green
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Gate State",
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 12.5.sp
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(badgeColor.copy(alpha = 0.16f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (suppressing) {
                                                String.format(Locale.US, "SUPPRESSING (%.1f dB)", redDb)
                                            } else {
                                                "OPEN (VOICE)"
                                            },
                                            color = badgeColor,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        if (isAiMode) {
                            LiquidSliderRow(
                                value = config.aiWetMix,
                                onValueChange = onAiWetMixChanged,
                                valueRange = 0f..1f,
                                title = "Dry / Wet Blend",
                                summary = "Blend dry vocal warmth with noise reduction (50–65% keeps singing harmonics natural)",
                                valueText = "${(config.aiWetMix * 100f).roundToInt()}%",
                                leftLabel = "Dry (0%)",
                                centerLabel = "55% Vocal",
                                rightLabel = "100%"
                            )

                            LiquidSliderRow(
                                value = config.aiAttenuationLimitDb,
                                onValueChange = { raw -> onAiAttenuationLimitChanged(raw.roundToInt().toFloat()) },
                                valueRange = AudioCaptureConfig.MIN_AI_ATTEN_DB..AudioCaptureConfig.MAX_AI_ATTEN_DB,
                                title = "Attenuation Limit",
                                valueText = if (config.aiAttenuationLimitDb >= 99.5f) {
                                    "Max (100 dB)"
                                } else {
                                    String.format(Locale.US, "%.0f dB", config.aiAttenuationLimitDb)
                                },
                                leftLabel = "6 dB",
                                centerLabel = "35 dB",
                                rightLabel = "100 dB"
                            )

                            val pfPercent = ((config.aiPostFilterBeta / AudioCaptureConfig.MAX_AI_PF_BETA) * 100f)
                                .roundToInt().coerceIn(0, 100)
                            LiquidSliderRow(
                                value = config.aiPostFilterBeta,
                                onValueChange = onAiPostFilterBetaChanged,
                                valueRange = 0f..AudioCaptureConfig.MAX_AI_PF_BETA,
                                title = "Residual Polish",
                                summary = "Softens lingering background hiss (0% recommended for vocals)",
                                valueText = "$pfPercent%"
                            )
                        }

                        if (isSingingMode || isGateMode) {
                            LiquidSliderRow(
                                value = config.noiseGateThresholdDb,
                                onValueChange = { raw -> onNoiseGateThresholdChanged(raw.roundToInt().toFloat()) },
                                valueRange = AudioCaptureConfig.MIN_GATE_DB..AudioCaptureConfig.MAX_GATE_DB,
                                title = if (isSingingMode) "Expander Threshold" else "Gate Threshold",
                                summary = if (isSingingMode) {
                                    "Opens instantly on voice; smoothly softens noise during pauses"
                                } else null,
                                valueText = String.format(Locale.US, "%.0f dBFS", config.noiseGateThresholdDb),
                                leftLabel = "-70 dB",
                                centerLabel = "-45 dB",
                                rightLabel = "-15 dB"
                            )

                            val maxDb = if (isSingingMode) 24 else 36
                            LiquidSliderRow(
                                value = config.noiseSuppressionStrength,
                                onValueChange = onNoiseSuppressionStrengthChanged,
                                valueRange = 0f..1f,
                                title = if (isSingingMode) "Pause Reduction Depth" else "Suppression Depth",
                                valueText = "${(config.noiseSuppressionStrength * 100).roundToInt()}% (-${(config.noiseSuppressionStrength * maxDb).roundToInt()} dB)"
                            )
                        }

                        LiquidToggleRow(
                            checked = config.highPassFilterEnabled,
                            onCheckedChange = onHighPassFilterChanged,
                            title = "Low-Cut Filter (80 Hz)",
                            summary = "Removes AC hum, wind rumble & handling vibration"
                        )

                        LiquidToggleRow(
                            checked = config.noiseSuppressMusic,
                            onCheckedChange = onNoiseSuppressMusicChanged,
                            title = "Process Music Library",
                            summary = "Keep off to preserve full-fidelity backing audio"
                        )
                    }
                }
            }

            1 -> {
                // Studio FX Rack
                item(key = "fx_vocal_chains") {
                    SectionHeader("Studio Presets")
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Signature Vocal Chains",
                                    color = LiquidPalette.title(isDark),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${config.activeFxCount} ACTIVE",
                                    color = accent,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                VocalChainPreset.entries.forEach { preset ->
                                    val isSelected = config.activeVocalPreset == preset.name
                                    CompactPillButton(
                                        label = preset.displayName,
                                        highlighted = isSelected,
                                        accentOverride = if (preset == VocalChainPreset.BYPASS_ALL) LiquidPalette.red else accent,
                                        onClick = { onApplyVocalChainPreset(preset) }
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "fx_rack_chain_bar") {
                    SectionHeader("Effect Chain")
                    SettingsGroupCard {
                        val slotItems = listOf(
                            Triple(0, "EQ", config.eqEnabled),
                            Triple(1, "De-Esser", config.deEsserEnabled),
                            Triple(2, "Compressor", config.voiceCompEnabled),
                            Triple(3, "Warmth", config.warmthEnabled),
                            Triple(4, "Doubler", config.chorusEnabled),
                            Triple(5, "Delay", config.delayEnabled),
                            Triple(6, "Reverb", config.reverbEnabled),
                            Triple(7, "Limiter", config.softLimiterEnabled || abs(config.stereoWidth - 1f) > 0.02f)
                        )
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            slotItems.forEach { (idx, name, active) ->
                                val focused = expandedPlugin == idx
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (focused) accent else LiquidPalette.chipBg(isDark))
                                        .clickable { expandedPlugin = idx }
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    active -> LiquidPalette.green
                                                    focused -> Color.White.copy(alpha = 0.45f)
                                                    else -> LiquidPalette.summary(isDark).copy(alpha = 0.4f)
                                                }
                                            )
                                    )
                                    Text(
                                        text = name,
                                        color = if (focused) Color.White else LiquidPalette.title(isDark),
                                        fontSize = 12.sp,
                                        fontWeight = if (focused || active) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                // Plugin 1: Parametric EQ
                item(key = "plugin_eq") {
                    FxPluginCard(
                        title = "Parametric EQ",
                        summary = if (config.eqEnabled) "7-Band · 60 Hz – 12 kHz" else "Off",
                        enabled = config.eqEnabled,
                        expanded = expandedPlugin == 0,
                        onToggleEnabled = onEqEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 0) -1 else 0 }
                    ) {
                        val bands = config.eqBandsDb
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            EqPreset.entries.forEach { preset ->
                                val matches = bands.indices.all { i -> abs(bands[i] - preset.bandsDb[i]) < 0.05f }
                                CompactPillButton(
                                    label = preset.displayName,
                                    highlighted = matches && (preset != EqPreset.FLAT || config.eqEnabled),
                                    onClick = { onEqPresetSelected(preset) }
                                )
                            }
                        }
                        AudioCaptureConfig.EQ_LABELS.forEachIndexed { idx, freq ->
                            val bandVal = bands[idx]
                            LiquidSliderRow(
                                value = bandVal,
                                onValueChange = { raw -> onEqBandChanged(idx, (raw * 2f).roundToInt() / 2f) },
                                valueRange = AudioCaptureConfig.MIN_EQ_DB..AudioCaptureConfig.MAX_EQ_DB,
                                title = "$freq · ${AudioCaptureConfig.EQ_ROLES[idx]}",
                                valueText = String.format(Locale.US, "%+.1f dB", bandVal),
                                enabled = config.eqEnabled,
                                resetLabel = if (bandVal != 0f) "0" else null,
                                onReset = { onEqBandChanged(idx, 0f) }
                            )
                        }
                    }
                }

                // Plugin 2: De-Esser
                item(key = "plugin_deesser") {
                    FxPluginCard(
                        title = "De-Esser",
                        summary = if (config.deEsserEnabled) {
                            "${config.deEsserFreqHz.roundToInt()} Hz · ${(config.deEsserAmount * 100).roundToInt()}%"
                        } else "Smooths harsh vocal sibilance",
                        enabled = config.deEsserEnabled,
                        expanded = expandedPlugin == 1,
                        onToggleEnabled = onDeEsserEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 1) -1 else 1 }
                    ) {
                        LiquidSliderRow(
                            value = config.deEsserFreqHz,
                            onValueChange = { raw -> onDeEsserFreqChanged((raw / 100f).roundToInt() * 100f) },
                            valueRange = 4000f..10000f,
                            title = "Sibilance Center Frequency",
                            valueText = "${config.deEsserFreqHz.roundToInt()} Hz",
                            enabled = config.deEsserEnabled,
                            showDivider = false
                        )
                        LiquidSliderRow(
                            value = config.deEsserThresholdDb,
                            onValueChange = { raw -> onDeEsserThresholdChanged(raw.roundToInt().toFloat()) },
                            valueRange = -45f..-5f,
                            title = "Detection Threshold",
                            valueText = "${config.deEsserThresholdDb.roundToInt()} dBFS",
                            enabled = config.deEsserEnabled
                        )
                        LiquidSliderRow(
                            value = config.deEsserAmount,
                            onValueChange = onDeEsserAmountChanged,
                            valueRange = 0f..1f,
                            title = "HF Reduction Amount",
                            valueText = "${(config.deEsserAmount * 100).roundToInt()}%",
                            enabled = config.deEsserEnabled
                        )
                    }
                }

                // Plugin 3: Pro Studio Compressor
                item(key = "plugin_comp") {
                    val grDb = engineState.meters.compGrDb
                    val compSummary = when {
                        !config.voiceCompEnabled -> "Evens out quiet & loud singing dynamics"
                        engineState.isRunning && grDb < -0.3f ->
                            String.format(Locale.US, "GR %.1f dB · %.1f:1 @ %.0f dB", grDb, config.compRatio, config.compThresholdDb)
                        else -> String.format(Locale.US, "%.1f:1 @ %.0f dB (+%.1f dB)", config.compRatio, config.compThresholdDb, config.compMakeupDb)
                    }
                    FxPluginCard(
                        title = "Compressor",
                        summary = compSummary,
                        enabled = config.voiceCompEnabled,
                        expanded = expandedPlugin == 2,
                        onToggleEnabled = onVoiceCompEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 2) -1 else 2 }
                    ) {
                        LiquidSliderRow(
                            value = config.compThresholdDb,
                            onValueChange = { raw -> onCompThresholdChanged(raw.roundToInt().toFloat()) },
                            valueRange = -40f..0f,
                            title = "Threshold",
                            valueText = "${config.compThresholdDb.roundToInt()} dBFS",
                            enabled = config.voiceCompEnabled,
                            showDivider = false
                        )
                        LiquidSliderRow(
                            value = config.compRatio,
                            onValueChange = { raw -> onCompRatioChanged((raw * 2f).roundToInt() / 2f) },
                            valueRange = 1.5f..12f,
                            title = "Ratio",
                            valueText = String.format(Locale.US, "%.1f : 1", config.compRatio),
                            enabled = config.voiceCompEnabled
                        )
                        LiquidSliderRow(
                            value = config.compAttackMs,
                            onValueChange = { raw -> onCompAttackChanged(raw.roundToInt().toFloat()) },
                            valueRange = 1f..50f,
                            title = "Attack Time",
                            valueText = "${config.compAttackMs.roundToInt()} ms",
                            enabled = config.voiceCompEnabled
                        )
                        LiquidSliderRow(
                            value = config.compReleaseMs,
                            onValueChange = { raw -> onCompReleaseChanged((raw / 5f).roundToInt() * 5f) },
                            valueRange = 25f..400f,
                            title = "Release Time",
                            valueText = "${config.compReleaseMs.roundToInt()} ms",
                            enabled = config.voiceCompEnabled
                        )
                        LiquidSliderRow(
                            value = config.compMakeupDb,
                            onValueChange = { raw -> onCompMakeupChanged((raw * 2f).roundToInt() / 2f) },
                            valueRange = 0f..15f,
                            title = "Makeup Gain",
                            valueText = String.format(Locale.US, "+%.1f dB", config.compMakeupDb),
                            enabled = config.voiceCompEnabled
                        )
                    }
                }

                // Plugin 4: Analog Warmth
                item(key = "plugin_warmth") {
                    FxPluginCard(
                        title = "Analog Warmth",
                        summary = if (config.warmthEnabled) {
                            "Drive ${(config.warmthDrive * 100).roundToInt()}% · Mix ${(config.warmthMix * 100).roundToInt()}%"
                        } else "Rich harmonic saturation & vocal sheen",
                        enabled = config.warmthEnabled,
                        expanded = expandedPlugin == 3,
                        onToggleEnabled = onWarmthEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 3) -1 else 3 }
                    ) {
                        LiquidSliderRow(
                            value = config.warmthDrive,
                            onValueChange = onWarmthDriveChanged,
                            valueRange = 0f..1f,
                            title = "Tube Saturation Drive",
                            valueText = "${(config.warmthDrive * 100).roundToInt()}%",
                            enabled = config.warmthEnabled,
                            showDivider = false
                        )
                        LiquidSliderRow(
                            value = config.warmthTone,
                            onValueChange = onWarmthToneChanged,
                            valueRange = 0f..1f,
                            title = "Harmonic Tone Tilt",
                            valueText = if (config.warmthTone < 0.4f) "Warm" else if (config.warmthTone > 0.65f) "Bright" else "Balanced",
                            enabled = config.warmthEnabled,
                            leftLabel = "Warm",
                            centerLabel = "Balanced",
                            rightLabel = "Exciter"
                        )
                        LiquidSliderRow(
                            value = config.warmthMix,
                            onValueChange = onWarmthMixChanged,
                            valueRange = 0f..1f,
                            title = "Warmth Mix",
                            valueText = "${(config.warmthMix * 100).roundToInt()}%",
                            enabled = config.warmthEnabled
                        )
                    }
                }

                // Plugin 5: Vocal Doubler
                item(key = "plugin_chorus") {
                    FxPluginCard(
                        title = "Vocal Doubler",
                        summary = if (config.chorusEnabled) {
                            String.format(Locale.US, "%.2f Hz · Mix %d%%", config.chorusRateHz, (config.chorusMix * 100).roundToInt())
                        } else "Lush stereo vocal thickening & chorus",
                        enabled = config.chorusEnabled,
                        expanded = expandedPlugin == 4,
                        onToggleEnabled = onChorusEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 4) -1 else 4 }
                    ) {
                        LiquidSliderRow(
                            value = config.chorusRateHz,
                            onValueChange = onChorusRateChanged,
                            valueRange = 0.1f..4.0f,
                            title = "Modulation Rate",
                            valueText = String.format(Locale.US, "%.2f Hz", config.chorusRateHz),
                            enabled = config.chorusEnabled,
                            showDivider = false
                        )
                        LiquidSliderRow(
                            value = config.chorusDepth,
                            onValueChange = onChorusDepthChanged,
                            valueRange = 0f..1f,
                            title = "Stereo Detune Depth",
                            valueText = "${(config.chorusDepth * 100).roundToInt()}%",
                            enabled = config.chorusEnabled
                        )
                        LiquidSliderRow(
                            value = config.chorusMix,
                            onValueChange = onChorusMixChanged,
                            valueRange = 0f..0.75f,
                            title = "Doubler Wet Mix",
                            valueText = "${(config.chorusMix * 100).roundToInt()}%",
                            enabled = config.chorusEnabled
                        )
                    }
                }

                // Plugin 6: Stereo Delay
                item(key = "plugin_delay") {
                    FxPluginCard(
                        title = "Stereo Delay",
                        summary = if (config.delayEnabled) {
                            "${config.delayMode.displayName} · ${config.delayTimeMs.roundToInt()} ms · FB ${(config.delayFeedback * 100).roundToInt()}%"
                        } else "Stereo, Ping-Pong & Slapback echoes",
                        enabled = config.delayEnabled,
                        expanded = expandedPlugin == 5,
                        onToggleEnabled = onDelayEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 5) -1 else 5 }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val dModes = DelayMode.entries
                            LiquidSegmentedPill(
                                labels = dModes.map { it.displayName },
                                selectedIndex = dModes.indexOf(config.delayMode).coerceAtLeast(0),
                                onSelect = { idx -> onDelayModeSelected(dModes[idx]) }
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                DelayPreset.entries.forEach { preset ->
                                    val active = config.delayEnabled &&
                                        config.delayMode == preset.mode &&
                                        abs(config.delayTimeMs - preset.timeMs) < 8f
                                    CompactPillButton(
                                        label = preset.displayName,
                                        highlighted = active,
                                        onClick = { onDelayPresetSelected(preset) }
                                    )
                                }
                            }
                        }
                        LiquidSliderRow(
                            value = config.delayTimeMs,
                            onValueChange = { raw -> onDelayTimeChanged((raw / 5f).roundToInt() * 5f) },
                            valueRange = 20f..1000f,
                            title = "Delay Time",
                            valueText = "${config.delayTimeMs.roundToInt()} ms",
                            enabled = config.delayEnabled
                        )
                        LiquidSliderRow(
                            value = config.delayFeedback,
                            onValueChange = onDelayFeedbackChanged,
                            valueRange = 0f..0.80f,
                            title = "Feedback Repeats",
                            valueText = "${(config.delayFeedback * 100).roundToInt()}%",
                            enabled = config.delayEnabled
                        )
                        LiquidSliderRow(
                            value = config.delayToneHz,
                            onValueChange = { raw -> onDelayToneChanged((raw / 100f).roundToInt() * 100f) },
                            valueRange = 1000f..12000f,
                            title = "Echo Warmth Filter (LPF)",
                            valueText = "${config.delayToneHz.roundToInt()} Hz",
                            enabled = config.delayEnabled
                        )
                        LiquidSliderRow(
                            value = config.delayMix,
                            onValueChange = onDelayMixChanged,
                            valueRange = 0f..0.75f,
                            title = "Echo Wet Level",
                            valueText = "${(config.delayMix * 100).roundToInt()}%",
                            enabled = config.delayEnabled
                        )
                    }
                }

                // Plugin 7: Studio Reverb
                item(key = "plugin_reverb") {
                    FxPluginCard(
                        title = "Studio Reverb",
                        summary = if (config.reverbEnabled) {
                            "Pre ${config.reverbPreDelayMs.roundToInt()} ms · Size ${(config.reverbRoomSize * 100).roundToInt()}% · Wet ${(config.reverbWet * 100).roundToInt()}%"
                        } else "Pre-delayed vocal room, plate & hall",
                        enabled = config.reverbEnabled,
                        expanded = expandedPlugin == 6,
                        onToggleEnabled = onReverbEnabledChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 6) -1 else 6 }
                    ) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ReverbPreset.entries.forEach { preset ->
                                val active = config.reverbEnabled &&
                                    abs(config.reverbRoomSize - preset.roomSize) < 0.03f &&
                                    abs(config.reverbWet - preset.wet) < 0.03f
                                CompactPillButton(
                                    label = preset.displayName,
                                    highlighted = active,
                                    onClick = { onReverbPresetSelected(preset) }
                                )
                            }
                        }
                        LiquidSliderRow(
                            value = config.reverbPreDelayMs,
                            onValueChange = { raw -> onReverbPreDelayChanged(raw.roundToInt().toFloat()) },
                            valueRange = 0f..120f,
                            title = "Pre-Delay",
                            summary = "Separates your lead voice cleanly before reverb blooms",
                            valueText = "${config.reverbPreDelayMs.roundToInt()} ms",
                            enabled = config.reverbEnabled
                        )
                        LiquidSliderRow(
                            value = config.reverbRoomSize,
                            onValueChange = onReverbRoomSizeChanged,
                            valueRange = 0.05f..1f,
                            title = "Room Size",
                            valueText = "${(config.reverbRoomSize * 100).roundToInt()}%",
                            enabled = config.reverbEnabled
                        )
                        LiquidSliderRow(
                            value = config.reverbWet,
                            onValueChange = onReverbWetChanged,
                            valueRange = 0f..0.75f,
                            title = "Wet Mix",
                            valueText = "${(config.reverbWet * 100).roundToInt()}%",
                            enabled = config.reverbEnabled
                        )
                        LiquidSliderRow(
                            value = config.reverbDamping,
                            onValueChange = onReverbDampingChanged,
                            valueRange = 0f..1f,
                            title = "HF Damping",
                            valueText = "${(config.reverbDamping * 100).roundToInt()}%",
                            enabled = config.reverbEnabled
                        )
                    }
                }

                // Plugin 8: Master Limiter & Stereo Width
                item(key = "plugin_master") {
                    FxPluginCard(
                        title = "Master Limiter",
                        summary = "Width ${(config.stereoWidth * 100).roundToInt()}% · Ceiling ${String.format(Locale.US, "%.1f dBFS", config.limiterCeilingDb)}",
                        enabled = config.softLimiterEnabled,
                        expanded = expandedPlugin == 7,
                        onToggleEnabled = onSoftLimiterChanged,
                        onToggleExpand = { expandedPlugin = if (expandedPlugin == 7) -1 else 7 }
                    ) {
                        LiquidSliderRow(
                            value = config.stereoWidth,
                            onValueChange = onStereoWidthChanged,
                            valueRange = 0f..2f,
                            title = "Stereo Width (Mid/Side)",
                            summary = "100% natural, >100% wide chorus/reverb spread, 0% mono",
                            valueText = "${(config.stereoWidth * 100).roundToInt()}%",
                            resetLabel = if (abs(config.stereoWidth - 1f) > 0.02f) "100%" else null,
                            onReset = { onStereoWidthChanged(1.0f) },
                            showDivider = false
                        )
                        LiquidSliderRow(
                            value = config.limiterCeilingDb,
                            onValueChange = { raw -> onLimiterCeilingChanged((raw * 2f).roundToInt() / 2f) },
                            valueRange = AudioCaptureConfig.MIN_LIMITER_CEILING_DB..AudioCaptureConfig.MAX_LIMITER_CEILING_DB,
                            title = "Master Limiter Ceiling",
                            valueText = String.format(Locale.US, "%.1f dBFS", config.limiterCeilingDb),
                            enabled = config.softLimiterEnabled,
                            leftLabel = "-6.0 dB",
                            centerLabel = "-2.0 dB",
                            rightLabel = "-0.5 dB"
                        )
                    }
                }
            }

            2 -> {
                item(key = "fx_freq_range") {
                    FrequencyRangeSection(
                        config = config,
                        onFreqFilterEnabledChanged = onFreqFilterEnabledChanged,
                        onFreqPresetSelected = onFreqPresetSelected,
                        onFreqRangeChanged = onFreqRangeChanged
                    )
                }
            }

            else -> {
                if (engineState.isRunning) {
                    item(key = "fmt_running_note") {
                        LiquidBanner(
                            text = "Engine is active — changing capture format restarts AudioRecord seamlessly.",
                            tint = accent
                        )
                    }
                }

                item(key = "fmt_source") {
                    SectionHeader("Microphone Input")
                    SettingsGroupCard {
                        AudioSourcePreset.entries.forEachIndexed { idx, preset ->
                            if (idx > 0) RowDivider()
                            val selected = config.audioSource == preset
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onAudioSourceSelected(preset) }
                                    .padding(horizontal = 18.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .border(
                                            width = if (selected) 6.dp else 1.5.dp,
                                            color = if (selected) accent else LiquidPalette.summary(isDark),
                                            shape = CircleShape
                                        )
                                        .background(if (selected) Color.White else Color.Transparent)
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (preset == AudioSourcePreset.CAMCORDER) {
                                            "${preset.displayName} (Recommended)"
                                        } else {
                                            preset.displayName
                                        },
                                        color = LiquidPalette.title(isDark),
                                        fontSize = 15.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = when {
                                            preset == AudioSourcePreset.UNPROCESSED && !isUnprocessedSupported ->
                                                "${preset.subtitle} · auto-fallback if unavailable"
                                            else -> preset.subtitle
                                        },
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "fmt_rate") {
                    SectionHeader("Sample Rate")
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Default 192 kHz. Automatically falls back to the highest hardware-supported rate if rejected.",
                                color = LiquidPalette.summary(isDark),
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SampleRates.ALL.forEach { rate ->
                                    CompactPillButton(
                                        label = SampleRates.formatLabel(rate),
                                        highlighted = config.sampleRate == rate,
                                        onClick = { onSampleRateSelected(rate) }
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "fmt_channels_depth") {
                    val bytesPerSec = config.sampleRate.toLong() *
                        config.channelMode.channelCount *
                        config.bitDepth.bytesPerSample
                    val mbPerMinute = (bytesPerSec * 60.0) / (1024.0 * 1024.0)
                    val kbps = (bytesPerSec * 8L) / 1000L

                    SectionHeader("Channels & Bit Depth")
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Channel Configuration",
                                color = LiquidPalette.title(isDark),
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            val chModes = ChannelMode.entries
                            LiquidSegmentedPill(
                                labels = chModes.map { if (it == ChannelMode.STEREO) "Stereo (2 ch)" else "Mono (1 ch)" },
                                selectedIndex = chModes.indexOf(config.channelMode).coerceAtLeast(0),
                                onSelect = { onChannelModeSelected(chModes[it]) }
                            )

                            RowDivider()

                            Text(
                                text = "Bit Depth / PCM Format",
                                color = LiquidPalette.title(isDark),
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            val depths = BitDepth.entries
                            LiquidSegmentedPill(
                                labels = depths.map { it.displayName },
                                selectedIndex = depths.indexOf(config.bitDepth).coerceAtLeast(0),
                                onSelect = { onBitDepthSelected(depths[it]) }
                            )
                        }

                        LiquidInfoRow(
                            title = "Uncompressed Bitrate",
                            value = String.format(Locale.US, "%,d kbps", kbps),
                            valueColor = accent
                        )
                        LiquidInfoRow(
                            title = "WAV Storage Rate",
                            value = String.format(Locale.US, "~%.1f MB/min", mbPerMinute)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FxPluginCard(
    title: String,
    summary: String,
    enabled: Boolean,
    expanded: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleExpand: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    SettingsGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(if (enabled) LiquidPalette.green else LiquidPalette.summary(isDark).copy(alpha = 0.35f))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = if (enabled) LiquidPalette.title(isDark) else LiquidPalette.title(isDark).copy(alpha = 0.78f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summary,
                    color = if (enabled) accent else LiquidPalette.summary(isDark),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                text = if (expanded) "Hide" else "Edit",
                color = accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            LiquidGlassSwitch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                surfaceColor = LiquidPalette.cardBg(isDark),
                isDark = isDark,
                accentColor = accent
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                RowDivider()
                content()
            }
        }
    }
}

@Composable
private fun FrequencyRangeSection(
    config: AudioCaptureConfig,
    onFreqFilterEnabledChanged: (Boolean) -> Unit,
    onFreqPresetSelected: (FreqRangePreset) -> Unit,
    onFreqRangeChanged: (Int, Int) -> Unit
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    val activePreset = FreqRangePreset.matchingPreset(
        enabled = config.freqFilterEnabled,
        lowHz = config.freqLowHz,
        highHz = config.freqHighHz
    )

    var presetExpanded by remember { mutableStateOf(false) }
    var lowText by remember { mutableStateOf(config.freqLowHz.toString()) }
    var highText by remember { mutableStateOf(config.freqHighHz.toString()) }

    LaunchedEffect(config.freqLowHz, config.freqHighHz) {
        lowText = config.freqLowHz.toString()
        highText = config.freqHighHz.toString()
    }

    SectionHeader("Frequency Filter")
    SettingsGroupCard {
        LiquidToggleRow(
            checked = config.freqFilterEnabled,
            onCheckedChange = onFreqFilterEnabledChanged,
            title = "Enable Frequency Filter",
            summary = "Shapes voice bandwidth cleanly using a precision Butterworth filter.",
            showDivider = false
        )

        RowDivider()
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { presetExpanded = !presetExpanded }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Preset",
                    color = LiquidPalette.title(isDark),
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = activePreset.displayName,
                        color = accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Icon(
                        imageVector = HiResIcons.UnfoldChevrons,
                        contentDescription = "Choose preset",
                        tint = LiquidPalette.summary(isDark),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            AnimatedVisibility(visible = presetExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(LiquidPalette.chipBg(isDark))
                        .border(0.75.dp, LiquidPalette.divider(isDark), RoundedCornerShape(16.dp))
                ) {
                    FreqRangePreset.entries.forEachIndexed { idx, preset ->
                        if (idx > 0) RowDivider()
                        val selected = preset == activePreset
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onFreqPresetSelected(preset)
                                    presetExpanded = false
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = preset.displayName,
                                color = if (selected) accent else LiquidPalette.title(isDark),
                                fontSize = 14.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                            if (selected) {
                                Icon(
                                    imageVector = HiResIcons.Check,
                                    contentDescription = "Selected",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        RowDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (config.freqFilterEnabled) 1f else 0.5f)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FreqNumericFieldRow(
                label = "Low Cutoff",
                text = lowText,
                onTextChange = { raw -> lowText = raw.filter { it.isDigit() }.take(5) },
                enabled = config.freqFilterEnabled
            )
            LiquidGlassSlider(
                value = config.freqLowHz.toFloat(),
                onValueChange = { raw ->
                    val clampedLow = raw.roundToInt().coerceIn(
                        AudioCaptureConfig.MIN_FREQ_LOW_HZ,
                        minOf(AudioCaptureConfig.MAX_FREQ_LOW_HZ, config.freqHighHz - 100)
                    )
                    lowText = clampedLow.toString()
                    onFreqRangeChanged(clampedLow, config.freqHighHz)
                },
                onValueChangeFinished = {},
                valueRange = AudioCaptureConfig.MIN_FREQ_LOW_HZ.toFloat()..AudioCaptureConfig.MAX_FREQ_LOW_HZ.toFloat(),
                surfaceColor = LiquidPalette.cardBg(isDark),
                isDark = isDark,
                accentColor = accent,
                enabled = config.freqFilterEnabled
            )

            Spacer(modifier = Modifier.height(2.dp))

            FreqNumericFieldRow(
                label = "High Cutoff",
                text = highText,
                onTextChange = { raw -> highText = raw.filter { it.isDigit() }.take(5) },
                enabled = config.freqFilterEnabled
            )
            LiquidGlassSlider(
                value = config.freqHighHz.toFloat(),
                onValueChange = { raw ->
                    val clampedHigh = raw.roundToInt().coerceIn(
                        maxOf(AudioCaptureConfig.MIN_FREQ_HIGH_HZ, config.freqLowHz + 100),
                        AudioCaptureConfig.MAX_FREQ_HIGH_HZ
                    )
                    highText = clampedHigh.toString()
                    onFreqRangeChanged(config.freqLowHz, clampedHigh)
                },
                onValueChangeFinished = {},
                valueRange = AudioCaptureConfig.MIN_FREQ_HIGH_HZ.toFloat()..AudioCaptureConfig.MAX_FREQ_HIGH_HZ.toFloat(),
                surfaceColor = LiquidPalette.cardBg(isDark),
                isDark = isDark,
                accentColor = accent,
                enabled = config.freqFilterEnabled
            )

            CompactPillButton(
                label = "Apply Frequency Range",
                highlighted = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val parsedLow = lowText.toIntOrNull() ?: config.freqLowHz
                    val parsedHigh = highText.toIntOrNull() ?: config.freqHighHz
                    val safeLow = parsedLow.coerceIn(
                        AudioCaptureConfig.MIN_FREQ_LOW_HZ,
                        AudioCaptureConfig.MAX_FREQ_LOW_HZ
                    )
                    val safeHigh = parsedHigh.coerceIn(
                        maxOf(AudioCaptureConfig.MIN_FREQ_HIGH_HZ, safeLow + 100),
                        AudioCaptureConfig.MAX_FREQ_HIGH_HZ
                    )
                    lowText = safeLow.toString()
                    highText = safeHigh.toString()
                    onFreqRangeChanged(safeLow, safeHigh)
                }
            )
        }
    }
}

@Composable
private fun FreqNumericFieldRow(
    label: String,
    text: String,
    onTextChange: (String) -> Unit,
    enabled: Boolean
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            color = LiquidPalette.title(isDark),
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(LiquidPalette.chipBg(isDark))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(modifier = Modifier.weight(1f)) {
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    enabled = enabled,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(
                        color = LiquidPalette.title(isDark),
                        fontSize = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    ),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text(
                text = "Hz",
                color = LiquidPalette.summary(isDark),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
