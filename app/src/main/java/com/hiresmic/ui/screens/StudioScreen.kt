package com.hiresmic.ui.screens

import android.content.Intent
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hiresmic.audio.AudioEngineState
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.ChannelMode
import com.hiresmic.core.model.SampleRates
import com.hiresmic.data.RecordingItem
import com.hiresmic.ui.components.LevelMeterCard
import com.hiresmic.ui.theme.CompactPillButton
import com.hiresmic.ui.theme.HiResIcons
import com.hiresmic.ui.theme.LiquidBanner
import com.hiresmic.ui.theme.LiquidPalette
import com.hiresmic.ui.theme.LiquidScreen
import com.hiresmic.ui.theme.LiquidSliderRow
import com.hiresmic.ui.theme.LiquidToggleRow
import com.hiresmic.ui.theme.LocalIsDark
import com.hiresmic.ui.theme.SectionHeader
import com.hiresmic.ui.theme.SettingsGroupCard
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun StudioScreen(
    config: AudioCaptureConfig,
    engineState: AudioEngineState,
    recordings: List<RecordingItem>,
    recordingsError: String?,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onToggleRecording: () -> Unit,
    onToggleMute: () -> Unit,
    onPreGainChanged: (Float) -> Unit,
    onMonitorEnabledChanged: (Boolean) -> Unit,
    onMonitorVoiceEnabledChanged: (Boolean) -> Unit,
    onMonitorMusicEnabledChanged: (Boolean) -> Unit,
    onMonitorListenerDelayEnabledChanged: (Boolean) -> Unit,
    onMonitorListenerDelayMsChanged: (Int) -> Unit,
    onMonitorVolumeChanged: (Float) -> Unit,
    onMicSyncOffsetMsChanged: (Int) -> Unit,
    onSoftLimiterChanged: (Boolean) -> Unit,
    onRefreshRecordings: () -> Unit,
    onDeleteRecording: (RecordingItem) -> Unit
) {
    val context = LocalContext.current
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    val isStereo = (engineState.activeFormat?.channelMode ?: config.channelMode) == ChannelMode.STEREO

    LiquidScreen(
        title = "Voice Recorder",
        subtitle = "Hi-Res Voice Recording · Lossless WAV",
        trailingAction = {
            IconButton(onClick = onRefreshRecordings) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh recordings",
                    tint = LiquidPalette.title(isDark).copy(alpha = 0.85f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    ) {
        if (!hasMicPermission) {
            item(key = "mic_perm") {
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
                                text = "Grant RECORD_AUDIO to capture lossless studio WAV recordings.",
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

        // Voice Recording Hero + Primary Transport
        item(key = "rec_hero") {
            RecordingHeroCard(
                config = config,
                engineState = engineState,
                hasMicPermission = hasMicPermission,
                onRequestMicPermission = onRequestMicPermission,
                onToggleRecording = onToggleRecording,
                onToggleMute = onToggleMute
            )
        }

        if (engineState.isRunning && engineState.isSilencedBySystem) {
            item(key = "warn_silenced") {
                LiquidBanner(
                    text = "Android silenced HiResMic because another unhooked app took mic priority.",
                    tint = LiquidPalette.amber
                )
            }
        }
        if (config.monitorEnabled && !engineState.hasWiredOrUsbOutput) {
            item(key = "warn_feedback") {
                LiquidBanner(
                    text = "No wired headphones or USB-C DAC detected (${engineState.connectedOutputLabel}). Connect headphones before enabling monitor to avoid feedback.",
                    tint = LiquidPalette.amber
                )
            }
        }
        engineState.activeFormat?.fallbackNotice?.let { notice ->
            item(key = "warn_fallback") {
                LiquidBanner(text = "Hardware fallback active: $notice", tint = LiquidPalette.amber)
            }
        }
        engineState.errorMessage?.let { err ->
            item(key = "err_banner") {
                LiquidBanner(text = err, tint = LiquidPalette.red)
            }
        }

        // Real-time dBFS Level Meter
        item(key = "meter") {
            LevelMeterCard(
                meters = engineState.meters,
                isStereo = isStereo,
                isRunning = engineState.isRunning
            )
        }

        // Input & Monitoring Controls
        item(key = "rec_controls") {
            SectionHeader("Input & Monitoring")
            SettingsGroupCard {
                LiquidSliderRow(
                    value = config.preGainDb,
                    onValueChange = { raw -> onPreGainChanged((raw * 2f).roundToInt() / 2f) },
                    valueRange = AudioCaptureConfig.MIN_GAIN_DB..AudioCaptureConfig.MAX_GAIN_DB,
                    title = "Input Gain",
                    summary = "Studio preamp gain before capture & monitor",
                    valueText = String.format(Locale.US, "%+.1f dB", config.preGainDb),
                    resetLabel = if (config.preGainDb != 0f) "0 dB" else null,
                    onReset = { onPreGainChanged(0f) },
                    leftLabel = "-12 dB",
                    centerLabel = "0 dB",
                    rightLabel = "+30 dB",
                    showDivider = false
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
                        summary = "Hear backing tracks in headphones"
                    )

                    LiquidToggleRow(
                        checked = config.monitorListenerDelayEnabled,
                        onCheckedChange = onMonitorListenerDelayEnabledChanged,
                        title = "Audience Delay Preview",
                        summary = if (config.monitorListenerDelayEnabled) {
                            "Simulating listener timing (${engineState.effectiveMonitorDelayMs} ms) — recording stays zero-delay"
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
                }

                LiquidSliderRow(
                    value = config.monitorVolume,
                    onValueChange = onMonitorVolumeChanged,
                    valueRange = 0f..1f,
                    title = "Monitor Level",
                    valueText = "${(config.monitorVolume * 100).roundToInt()}%",
                    enabled = config.monitorEnabled
                )

                LiquidSliderRow(
                    value = config.micSyncOffsetMs.toFloat(),
                    onValueChange = { onMicSyncOffsetMsChanged((it / 5f).roundToInt() * 5) },
                    valueRange = AudioCaptureConfig.MIN_SYNC_OFFSET_MS.toFloat()..AudioCaptureConfig.MAX_SYNC_OFFSET_MS.toFloat(),
                    title = "Vocal Sync Offset",
                    summary = "Aligns vocal timing against backing audio",
                    valueText = String.format(Locale.US, "%+d ms", config.micSyncOffsetMs),
                    resetLabel = if (config.micSyncOffsetMs != 0) "0 ms" else null,
                    onReset = { onMicSyncOffsetMsChanged(0) },
                    leftLabel = "-150 ms",
                    centerLabel = "0 ms",
                    rightLabel = "+150 ms"
                )

                LiquidToggleRow(
                    checked = config.softLimiterEnabled,
                    onCheckedChange = onSoftLimiterChanged,
                    title = "Peak Limiter (-1 dBFS)",
                    summary = "Prevents digital clipping at high input gain"
                )
            }
        }

        // Recordings Section
        item(key = "saved_header") {
            SectionHeader("Recordings (${recordings.size})")
        }

        if (!recordingsError.isNullOrBlank()) {
            item(key = "rec_err") {
                LiquidBanner(text = recordingsError, tint = LiquidPalette.red)
            }
        }

        if (recordings.isEmpty()) {
            item(key = "rec_empty") {
                SettingsGroupCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "No Recordings Yet",
                            color = LiquidPalette.title(isDark),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Tap Start Recording to capture lossless WAV audio in Music/HiResMic.",
                            color = LiquidPalette.summary(isDark),
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        } else {
            items(recordings, key = { it.id }) { item ->
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayName,
                                color = LiquidPalette.title(isDark),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "${formatDuration(item.durationMs)} · ${formatBytes(item.sizeBytes)} · ${formatDate(item.dateAddedSec)}",
                                color = LiquidPalette.summary(isDark),
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        ActionIconPill(
                            onClick = {
                                val playIntent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(item.uri, "audio/wav")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(playIntent) }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play WAV",
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        ActionIconPill(
                            onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "audio/wav"
                                    putExtra(Intent.EXTRA_STREAM, item.uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, "Share WAV"))
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "Share WAV",
                                tint = LiquidPalette.title(isDark),
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        ActionIconPill(onClick = { onDeleteRecording(item) }) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Delete WAV",
                                tint = LiquidPalette.red,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingHeroCard(
    config: AudioCaptureConfig,
    engineState: AudioEngineState,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onToggleRecording: () -> Unit,
    onToggleMute: () -> Unit
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    val dotColor = when {
        config.muted && engineState.isRecording -> LiquidPalette.amber
        engineState.isRecording -> LiquidPalette.red
        engineState.isRunning -> LiquidPalette.green
        else -> LiquidPalette.summary(isDark)
    }
    val statusLabel = when {
        config.muted && engineState.isRecording -> "MUTED"
        engineState.isRecording -> "RECORDING"
        engineState.isRunning -> "MONITORING"
        else -> "READY"
    }

    val active = engineState.activeFormat
    val rate = active?.captureSampleRate ?: config.sampleRate
    val depth = active?.bitDepth ?: config.bitDepth
    val ch = active?.channelMode ?: config.channelMode
    val src = active?.source ?: config.audioSource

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
                            .background(dotColor)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusLabel,
                        color = dotColor,
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "${SampleRates.formatLabel(rate)} · ${depth.shortLabel} ${ch.displayName}",
                    color = LiquidPalette.title(isDark),
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Input: ${src.displayName} · Music/HiResMic",
                    color = LiquidPalette.summary(isDark),
                    fontSize = 12.5.sp
                )
                if (engineState.isRecording) {
                    val sec = engineState.recordingDurationMs / 1000L
                    val mm = sec / 60L
                    val ss = sec % 60L
                    val mb = engineState.recordedBytes / (1024.0 * 1024.0)
                    Text(
                        text = String.format(Locale.US, "%02d:%02d · %.1f MB", mm, ss, mb),
                        color = LiquidPalette.red,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val primaryBg = if (engineState.isRecording) LiquidPalette.red else accent
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(primaryBg)
                        .clickable {
                            if (!hasMicPermission) onRequestMicPermission() else onToggleRecording()
                        }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (engineState.isRecording) HiResIcons.StopSquare else HiResIcons.RecordDot,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (engineState.isRecording) "Stop & Save" else "Start Recording",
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
                        contentDescription = "Mute toggle",
                        tint = if (config.muted) LiquidPalette.red else accent,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionIconPill(
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val isDark = LocalIsDark.current
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(LiquidPalette.chipBg(isDark))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000L
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", m, s)
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

private fun formatDate(epochSec: Long): String {
    val fmt = SimpleDateFormat("MMM dd, HH:mm", Locale.US)
    return fmt.format(Date(epochSec * 1000L))
}
