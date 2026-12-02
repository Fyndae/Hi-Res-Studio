package com.hiresmic.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hiresmic.audio.AudioEngineState
import com.hiresmic.audio.MusicLoopMode
import com.hiresmic.audio.MusicStreamState
import com.hiresmic.audio.StreamSourceMode
import com.hiresmic.audio.YouTubeCaptureState
import com.hiresmic.audio.YouTubeMixMode
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.ChannelMode
import com.hiresmic.core.model.SampleRates
import com.hiresmic.ipc.VirtualMicServerState
import com.hiresmic.ui.components.LevelMeterCard
import com.hiresmic.ui.theme.CompactPillButton
import com.hiresmic.ui.theme.HiResIcons
import com.hiresmic.ui.theme.LiquidBanner
import com.hiresmic.ui.theme.LiquidGlassSlider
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
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import java.util.Locale
import kotlin.math.roundToInt

private val SPEED_STEPS = listOf(0.75f, 1.0f, 1.25f, 1.5f)

@Composable
fun VirtualStreamScreen(
    config: AudioCaptureConfig,
    engineState: AudioEngineState,
    vmicState: VirtualMicServerState,
    musicState: MusicStreamState,
    youtubeState: YouTubeCaptureState,
    hasMicPermission: Boolean,
    isXposedActive: Boolean,
    onRequestMicPermission: () -> Unit,
    onToggleStream: () -> Unit,
    onToggleMute: () -> Unit,
    onPassthroughChanged: (Boolean) -> Unit,
    onMonitorEnabledChanged: (Boolean) -> Unit,
    onMonitorVoiceEnabledChanged: (Boolean) -> Unit,
    onMonitorMusicEnabledChanged: (Boolean) -> Unit,
    onMonitorListenerDelayEnabledChanged: (Boolean) -> Unit,
    onMonitorListenerDelayMsChanged: (Int) -> Unit,
    onMonitorVolumeChanged: (Float) -> Unit,
    onMicSyncOffsetMsChanged: (Int) -> Unit,
    onModeSelected: (StreamSourceMode) -> Unit,
    onNoiseSuppressMusicChanged: (Boolean) -> Unit,
    onStartYouTubeCapture: () -> Unit,
    onStopYouTubeCapture: () -> Unit,
    onYouTubeMixModeSelected: (YouTubeMixMode) -> Unit,
    onYouTubeVolumeChanged: (Float) -> Unit,
    onYouTubeAutoDuckChanged: (Boolean) -> Unit,
    onAddTracks: (List<Uri>) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onClearTracks: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPrevTrack: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onStopMusic: () -> Unit,
    onCycleLoopMode: () -> Unit,
    onShuffleChanged: (Boolean) -> Unit,
    onAutoDuckChanged: (Boolean) -> Unit,
    onPlaybackSpeedChanged: (Float) -> Unit,
    onMicVolumeChanged: (Float) -> Unit,
    onMusicVolumeChanged: (Float) -> Unit
) {
    val context = LocalContext.current
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    val isStereo = (engineState.activeFormat?.channelMode ?: config.channelMode) == ChannelMode.STEREO

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAddTracks(uris)
        }
    }

    LiquidScreen(
        title = "Virtual Stream",
        subtitle = if (isXposedActive) "Active · Virtual Stream" else "Virtual Stream"
    ) {
        if (!hasMicPermission) {
            item(key = "vmic_perm") {
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Microphone Permission Required",
                                color = LiquidPalette.red,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Grant RECORD_AUDIO to broadcast live Mic or Music to apps.",
                                color = LiquidPalette.summary(isDark),
                                fontSize = 12.5.sp
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        CompactPillButton(
                            label = "Grant",
                            highlighted = true,
                            accentOverride = LiquidPalette.red,
                            onClick = onRequestMicPermission
                        )
                    }
                }
            }
        }

        // 1. Live Broadcast & Virtual Mic Hero Card
        item(key = "broadcast_hero") {
            val statusColor = when {
                !engineState.isRunning -> LiquidPalette.summary(isDark)
                !config.virtualMicPassthroughEnabled -> LiquidPalette.amber
                youtubeState.isCapturing -> LiquidPalette.green
                config.muted && musicState.mode == StreamSourceMode.MIC_ONLY -> LiquidPalette.amber
                else -> LiquidPalette.green
            }
            val statusLabel = when {
                !engineState.isRunning -> "OFFLINE"
                !config.virtualMicPassthroughEnabled -> "PAUSED"
                youtubeState.isCapturing -> if (youtubeState.mixMode == YouTubeMixMode.YOUTUBE_ONLY) "LIVE · MEDIA" else "LIVE · MIX"
                config.muted && musicState.mode == StreamSourceMode.MIC_ONLY -> "MUTED"
                musicState.mode == StreamSourceMode.MIC_ONLY -> "LIVE · MIC"
                musicState.mode == StreamSourceMode.MUSIC_ONLY -> if (musicState.isPlaying) "LIVE · MUSIC" else "READY"
                else -> if (musicState.isPlaying) "LIVE · MIX" else "LIVE · MIC"
            }

            val rate = engineState.activeFormat?.captureSampleRate ?: config.sampleRate
            val depth = engineState.activeFormat?.bitDepth ?: config.bitDepth

            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = statusLabel,
                                color = statusColor,
                                fontSize = 12.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (vmicState.connectedClients > 0) LiquidPalette.green.copy(alpha = 0.16f)
                                        else LiquidPalette.chipBg(isDark)
                                    )
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "${vmicState.connectedClients} connected",
                                    color = if (vmicState.connectedClients > 0) LiquidPalette.green else LiquidPalette.summary(isDark),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                text = "${SampleRates.formatLabel(rate)} · ${depth.shortLabel}",
                                color = LiquidPalette.title(isDark),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    LiquidSegmentedPill(
                        labels = StreamSourceMode.entries.map { it.label },
                        selectedIndex = StreamSourceMode.entries.indexOf(musicState.mode).coerceAtLeast(0),
                        onSelect = { idx -> onModeSelected(StreamSourceMode.entries[idx]) }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val primaryBg = if (engineState.isRunning) LiquidPalette.red else accent
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(primaryBg)
                                .clickable {
                                    if (!hasMicPermission) onRequestMicPermission() else onToggleStream()
                                }
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = if (engineState.isRunning) HiResIcons.StopSquare else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (engineState.isRunning) "Stop Stream" else "Start Stream",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (config.muted) LiquidPalette.red.copy(alpha = 0.22f)
                                    else LiquidPalette.chipBg(isDark)
                                )
                                .clickable(onClick = onToggleMute),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (config.muted) HiResIcons.MicOff else HiResIcons.VirtualHub,
                                contentDescription = "Mute Mic",
                                tint = if (config.muted) LiquidPalette.red else accent,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }

                LiquidToggleRow(
                    checked = config.virtualMicPassthroughEnabled,
                    onCheckedChange = onPassthroughChanged,
                    title = "Audio Routing",
                    summary = "Route live audio stream to enabled apps"
                )

                LiquidToggleRow(
                    checked = config.monitorEnabled,
                    onCheckedChange = onMonitorEnabledChanged,
                    title = "Headphone Monitor",
                    summary = engineState.connectedOutputLabel,
                    summaryColor = if (engineState.hasWiredOrUsbOutput) LiquidPalette.green else LiquidPalette.amber
                )

                if (config.monitorEnabled) {
                    LiquidToggleRow(
                        checked = config.monitorVoiceEnabled,
                        onCheckedChange = onMonitorVoiceEnabledChanged,
                        title = "Voice Return",
                        summary = "Hear your live processed voice in headphones"
                    )

                    LiquidToggleRow(
                        checked = config.monitorMusicEnabled,
                        onCheckedChange = onMonitorMusicEnabledChanged,
                        title = "Music Return",
                        summary = "Hear backing music in headphones (turn off if media already plays on device)"
                    )

                    LiquidToggleRow(
                        checked = config.monitorListenerDelayEnabled,
                        onCheckedChange = onMonitorListenerDelayEnabledChanged,
                        title = "Audience Delay Preview",
                        summary = if (config.monitorListenerDelayEnabled) {
                            "Simulating audience timing (${engineState.effectiveMonitorDelayMs} ms) — live stream stays zero-delay"
                        } else {
                            "Preview how listeners hear your voice & music timing"
                        },
                        summaryColor = if (config.monitorListenerDelayEnabled) accent else LiquidPalette.summary(isDark)
                    )

                    if (config.monitorListenerDelayEnabled) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val autoMs = engineState.estimatedPipelineLatencyMs.coerceIn(10, AudioCaptureConfig.MAX_LISTENER_DELAY_MS)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CompactPillButton(
                                    label = "Auto ${autoMs} ms",
                                    highlighted = kotlin.math.abs(config.monitorListenerDelayMs - autoMs) <= 4,
                                    onClick = { onMonitorListenerDelayMsChanged(autoMs) },
                                    modifier = Modifier.weight(1f)
                                )
                                CompactPillButton(
                                    label = "Call 80 ms",
                                    highlighted = config.monitorListenerDelayMs == 80,
                                    onClick = { onMonitorListenerDelayMsChanged(80) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CompactPillButton(
                                    label = "Voice Chat 140 ms",
                                    highlighted = config.monitorListenerDelayMs == 140,
                                    onClick = { onMonitorListenerDelayMsChanged(140) },
                                    modifier = Modifier.weight(1f)
                                )
                                CompactPillButton(
                                    label = "Live Stream 250 ms",
                                    highlighted = config.monitorListenerDelayMs == 250,
                                    onClick = { onMonitorListenerDelayMsChanged(250) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        LiquidSliderRow(
                            value = config.monitorListenerDelayMs.toFloat(),
                            onValueChange = { onMonitorListenerDelayMsChanged((it / 5f).roundToInt() * 5) },
                            valueRange = 0f..AudioCaptureConfig.MAX_LISTENER_DELAY_MS.toFloat(),
                            title = "Simulated Delay",
                            summary = "Monitor only · Pipeline ~${engineState.estimatedPipelineLatencyMs} ms",
                            valueText = "${config.monitorListenerDelayMs} ms",
                            resetLabel = if (config.monitorListenerDelayMs != 80) "80 ms" else null,
                            onReset = { onMonitorListenerDelayMsChanged(80) },
                            leftLabel = "0 ms",
                            centerLabel = "250 ms",
                            rightLabel = "500 ms",
                            showDivider = false
                        )
                    }

                    LiquidSliderRow(
                        value = config.monitorVolume,
                        onValueChange = onMonitorVolumeChanged,
                        valueRange = 0f..1f,
                        title = "Monitor Level",
                        valueText = "${(config.monitorVolume * 100).roundToInt()}%"
                    )
                }
            }
        }

        if (engineState.isRunning && engineState.isSilencedBySystem) {
            item(key = "vmic_silenced") {
                LiquidBanner(
                    text = "Another app took microphone priority. Enable that app in System → Apps and restart it.",
                    tint = LiquidPalette.amber
                )
            }
        }

        // 2. Live Level Meter
        item(key = "vmic_meter") {
            LevelMeterCard(
                meters = engineState.meters,
                isStereo = isStereo,
                isRunning = engineState.isRunning
            )
        }

        // 2.2 Latency Sync Alignment (2x2 clean pill grid — zero ellipsis clipping)
        item(key = "sync_card") {
            SectionHeader("Latency Sync")
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Aligns vocal timing with backing music or media playback. Positive values delay music; negative values delay mic.",
                        color = LiquidPalette.summary(isDark),
                        fontSize = 12.sp,
                        lineHeight = 16.5.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactPillButton(
                            label = "Default (0 ms)",
                            highlighted = config.micSyncOffsetMs == 0,
                            onClick = { onMicSyncOffsetMsChanged(0) },
                            modifier = Modifier.weight(1f)
                        )
                        CompactPillButton(
                            label = "USB (+25 ms)",
                            highlighted = config.micSyncOffsetMs == 25,
                            onClick = { onMicSyncOffsetMsChanged(25) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactPillButton(
                            label = "Wired (+40 ms)",
                            highlighted = config.micSyncOffsetMs == 40,
                            onClick = { onMicSyncOffsetMsChanged(40) },
                            modifier = Modifier.weight(1f)
                        )
                        CompactPillButton(
                            label = "Bluetooth (+120 ms)",
                            highlighted = config.micSyncOffsetMs == 120,
                            onClick = { onMicSyncOffsetMsChanged(120) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                LiquidSliderRow(
                    value = config.micSyncOffsetMs.toFloat(),
                    onValueChange = { onMicSyncOffsetMsChanged((it / 5f).roundToInt() * 5) },
                    valueRange = AudioCaptureConfig.MIN_SYNC_OFFSET_MS.toFloat()..AudioCaptureConfig.MAX_SYNC_OFFSET_MS.toFloat(),
                    title = "Sync Offset",
                    summary = "Pipeline buffer ~${engineState.estimatedPipelineLatencyMs} ms",
                    valueText = String.format(Locale.US, "%+d ms", config.micSyncOffsetMs),
                    resetLabel = if (config.micSyncOffsetMs != 0) "0 ms" else null,
                    onReset = { onMicSyncOffsetMsChanged(0) },
                    leftLabel = "-150 ms",
                    centerLabel = "0 ms",
                    rightLabel = "+150 ms",
                    showDivider = false
                )
            }
        }

        // 2.5 Live Media Capture (YouTube / Karaoke / System Audio)
        item(key = "youtube_karaoke_card") {
            SectionHeader("Live Media Capture")
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 15.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val ytStatusColor = when {
                        !youtubeState.isCapturing -> LiquidPalette.summary(isDark)
                        youtubeState.isReceivingAudio -> LiquidPalette.green
                        else -> LiquidPalette.amber
                    }
                    val ytStatusLabel = when {
                        !youtubeState.isCapturing -> "READY"
                        youtubeState.isReceivingAudio -> "ACTIVE"
                        else -> "LISTENING"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "System Audio Capture",
                            color = LiquidPalette.title(isDark),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(ytStatusColor.copy(alpha = 0.16f))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = ytStatusLabel,
                                color = ytStatusColor,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Text(
                        text = "Stream YouTube, karaoke, or any media playback alongside your voice. Media audio stays completely unprocessed while your mic stays clean.",
                        color = LiquidPalette.summary(isDark),
                        fontSize = 12.sp,
                        lineHeight = 16.5.sp
                    )

                    LiquidSegmentedPill(
                        labels = YouTubeMixMode.entries.map { it.label },
                        selectedIndex = YouTubeMixMode.entries.indexOf(youtubeState.mixMode).coerceAtLeast(0),
                        onSelect = { idx -> onYouTubeMixModeSelected(YouTubeMixMode.entries[idx]) }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactPillButton(
                            label = if (youtubeState.isCapturing) "Stop Capture" else "Start Capture",
                            highlighted = true,
                            accentOverride = if (youtubeState.isCapturing) LiquidPalette.red else accent,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (!hasMicPermission) {
                                    onRequestMicPermission()
                                } else if (youtubeState.isCapturing) {
                                    onStopYouTubeCapture()
                                } else {
                                    onStartYouTubeCapture()
                                }
                            }
                        )
                        CompactPillButton(
                            label = "YouTube",
                            onClick = {
                                val ytIntent = context.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com"))
                                runCatching { context.startActivity(ytIntent) }
                            }
                        )
                    }

                    youtubeState.errorMessage?.let { err ->
                        Text(text = err, color = LiquidPalette.red, fontSize = 12.sp)
                    }
                }

                LiquidSliderRow(
                    value = youtubeState.youtubeVolume,
                    onValueChange = onYouTubeVolumeChanged,
                    valueRange = 0f..2f,
                    title = "Media Level",
                    valueText = "${(youtubeState.youtubeVolume * 100).roundToInt()}%",
                    resetLabel = if (youtubeState.youtubeVolume != 0.85f) "85%" else null,
                    onReset = { onYouTubeVolumeChanged(0.85f) },
                    leftLabel = "0%",
                    centerLabel = "100%",
                    rightLabel = "200%"
                )

                LiquidToggleRow(
                    checked = youtubeState.autoDuckEnabled,
                    onCheckedChange = onYouTubeAutoDuckChanged,
                    title = "Auto-Duck on Voice",
                    summary = if (youtubeState.isDuckingNow) {
                        "Lowering media level while your voice is active"
                    } else {
                        "Smoothly lowers backing media while you sing or speak"
                    }
                )
            }
        }

        // 3. Music Deck
        item(key = "music_deck") {
            SectionHeader("Music Deck")
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val curTrack = musicState.currentTrack
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (curTrack != null) accent.copy(alpha = 0.16f)
                                    else LiquidPalette.chipBg(isDark)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (musicState.isPlaying) HiResIcons.Waveform else HiResIcons.MusicNote,
                                contentDescription = null,
                                tint = if (curTrack != null) accent else LiquidPalette.summary(isDark),
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = curTrack?.title ?: "No Track Loaded",
                                color = LiquidPalette.title(isDark),
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (curTrack != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(accent.copy(alpha = 0.15f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = curTrack.formatTag,
                                            color = accent,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Text(
                                        text = "${formatTrackTime(musicState.positionMs)} / ${formatTrackTime(musicState.durationMs)}",
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                } else {
                                    Text(
                                        text = "Add tracks in Music Library below",
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }

                        if (musicState.isDuckingNow) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(LiquidPalette.amber.copy(alpha = 0.18f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "DUCKING",
                                    color = LiquidPalette.amber,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Sleek Glass Seek Bar
                    val dur = musicState.durationMs.coerceAtLeast(1L).toFloat()
                    var isDraggingSeek by remember { mutableStateOf(false) }
                    var dragSeekPos by remember { mutableFloatStateOf(0f) }
                    val pos = if (isDraggingSeek) {
                        dragSeekPos
                    } else if (musicState.durationMs > 0L) {
                        musicState.positionMs.coerceIn(0L, musicState.durationMs).toFloat()
                    } else {
                        0f
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (musicState.durationMs > 0L) 1f else 0.45f)
                    ) {
                        LiquidGlassSlider(
                            value = pos,
                            onValueChange = {
                                if (musicState.durationMs > 0L) {
                                    isDraggingSeek = true
                                    dragSeekPos = it
                                }
                            },
                            onValueChangeFinished = {
                                if (isDraggingSeek && musicState.durationMs > 0L) {
                                    onSeekTo(dragSeekPos.toLong())
                                }
                                isDraggingSeek = false
                            },
                            valueRange = 0f..dur,
                            surfaceColor = LiquidPalette.cardBg(isDark),
                            isDark = isDark,
                            accentColor = accent,
                            enabled = musicState.durationMs > 0L
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatTrackTime(musicState.positionMs),
                                color = LiquidPalette.summary(isDark),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = formatTrackTime(musicState.durationMs),
                                color = LiquidPalette.summary(isDark),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    // Crisp Media Transport Row
                    val hasTracks = musicState.tracks.isNotEmpty()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { onShuffleChanged(!musicState.shuffle) }) {
                            Icon(
                                imageVector = HiResIcons.ShuffleIcon,
                                contentDescription = "Shuffle",
                                tint = if (musicState.shuffle) accent else LiquidPalette.summary(isDark),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = onPrevTrack, enabled = hasTracks) {
                            Icon(
                                imageVector = HiResIcons.SkipPrev,
                                contentDescription = "Previous",
                                tint = if (hasTracks) LiquidPalette.title(isDark) else LiquidPalette.summary(isDark).copy(alpha = 0.4f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(if (hasTracks) accent else LiquidPalette.chipBg(isDark))
                                .clickable(enabled = hasTracks) { onTogglePlayPause() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (musicState.isPlaying) HiResIcons.PauseBars else Icons.Rounded.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = if (hasTracks) Color.White else LiquidPalette.summary(isDark),
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        IconButton(
                            onClick = onStopMusic,
                            enabled = musicState.isPlaying || musicState.positionMs > 0L
                        ) {
                            Icon(
                                imageVector = HiResIcons.StopSquare,
                                contentDescription = "Stop",
                                tint = if (musicState.isPlaying || musicState.positionMs > 0L) LiquidPalette.title(isDark) else LiquidPalette.summary(isDark).copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(onClick = onNextTrack, enabled = hasTracks) {
                            Icon(
                                imageVector = HiResIcons.SkipNext,
                                contentDescription = "Next",
                                tint = if (hasTracks) LiquidPalette.title(isDark) else LiquidPalette.summary(isDark).copy(alpha = 0.4f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Box(contentAlignment = Alignment.TopEnd) {
                            IconButton(onClick = onCycleLoopMode) {
                                Icon(
                                    imageVector = HiResIcons.RepeatIcon,
                                    contentDescription = musicState.loopMode.label,
                                    tint = if (musicState.loopMode != MusicLoopMode.OFF) accent else LiquidPalette.summary(isDark),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            if (musicState.loopMode == MusicLoopMode.ONE) {
                                Text(
                                    text = "1",
                                    color = accent,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = 6.dp, end = 6.dp)
                                )
                            }
                        }
                    }

                    musicState.errorMessage?.let { err ->
                        Text(text = err, color = LiquidPalette.red, fontSize = 12.sp)
                    }
                }
            }
        }

        // 4. Mix Balance & Playback
        item(key = "stream_mixer") {
            SectionHeader("Mix Balance")
            SettingsGroupCard {
                LiquidSliderRow(
                    value = musicState.micVolume,
                    onValueChange = onMicVolumeChanged,
                    valueRange = 0f..2f,
                    title = "Voice Level",
                    valueText = "${(musicState.micVolume * 100).roundToInt()}%",
                    resetLabel = if (musicState.micVolume != 1.0f) "100%" else null,
                    onReset = { onMicVolumeChanged(1.0f) },
                    leftLabel = "0%",
                    centerLabel = "100%",
                    rightLabel = "200%",
                    showDivider = false
                )

                LiquidSliderRow(
                    value = musicState.musicVolume,
                    onValueChange = onMusicVolumeChanged,
                    valueRange = 0f..2f,
                    title = "Music Level",
                    valueText = "${(musicState.musicVolume * 100).roundToInt()}%",
                    resetLabel = if (musicState.musicVolume != 0.85f) "85%" else null,
                    onReset = { onMusicVolumeChanged(0.85f) },
                    leftLabel = "0%",
                    centerLabel = "100%",
                    rightLabel = "200%"
                )

                LiquidToggleRow(
                    checked = musicState.autoDuckEnabled,
                    onCheckedChange = onAutoDuckChanged,
                    title = "Auto-Duck on Voice",
                    summary = "Smoothly lowers music while you speak or sing"
                )

                LiquidToggleRow(
                    checked = config.noiseSuppressMusic,
                    onCheckedChange = onNoiseSuppressMusicChanged,
                    title = "Process Music Library",
                    summary = "Keep off to preserve full studio fidelity on backing tracks"
                )

                RowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Playback Speed",
                            color = LiquidPalette.title(isDark),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = String.format(Locale.US, "%.2g×", musicState.playbackSpeed),
                            color = accent,
                            fontSize = 13.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SPEED_STEPS.forEach { spd ->
                            val selected = kotlin.math.abs(musicState.playbackSpeed - spd) < 0.05f
                            CompactPillButton(
                                label = String.format(Locale.US, "%.2g×", spd),
                                highlighted = selected,
                                modifier = Modifier.weight(1f),
                                onClick = { onPlaybackSpeedChanged(spd) }
                            )
                        }
                    }
                }
            }
        }

        // 5. Persistent Music Library
        item(key = "queue_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 16.dp, top = 18.dp, bottom = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Music Library (${musicState.tracks.size})",
                    color = LiquidPalette.section(isDark),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (musicState.tracks.isNotEmpty()) {
                        CompactPillButton(
                            label = "Clear",
                            onClick = onClearTracks
                        )
                    }
                    CompactPillButton(
                        label = "+ Add Tracks",
                        highlighted = true,
                        onClick = { pickerLauncher.launch(arrayOf("audio/*")) }
                    )
                }
            }
        }

        item(key = "queue_card") {
            SettingsGroupCard {
                if (musicState.tracks.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(LiquidPalette.chipBg(isDark)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = HiResIcons.MusicNote,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Text(
                            text = "Music Library is Empty",
                            color = LiquidPalette.title(isDark),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Import MP3, WAV, FLAC, M4A, or OGG tracks. Your library is saved automatically across sessions.",
                            color = LiquidPalette.summary(isDark),
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                    }
                } else {
                    musicState.tracks.forEachIndexed { index, track ->
                        if (index > 0) RowDivider()
                        val isCurrent = index == musicState.currentIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPlayTrack(index) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isCurrent) accent.copy(alpha = 0.16f)
                                        else LiquidPalette.chipBg(isDark)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isCurrent && musicState.isPlaying) {
                                    Icon(
                                        imageVector = HiResIcons.Waveform,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Text(
                                        text = String.format(Locale.US, "%02d", index + 1),
                                        color = if (isCurrent) accent else LiquidPalette.summary(isDark),
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    color = if (isCurrent) accent else LiquidPalette.title(isDark),
                                    fontSize = 14.5.sp,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = if (track.durationMs > 0L) {
                                        "${track.formatTag} · ${formatTrackTime(track.durationMs)}"
                                    } else {
                                        track.formatTag
                                    },
                                    color = LiquidPalette.summary(isDark),
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }

                            IconButton(onClick = { onRemoveTrack(index) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove track",
                                    tint = LiquidPalette.summary(isDark),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTrackTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}
