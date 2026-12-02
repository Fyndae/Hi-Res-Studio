package com.hiresmic.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hiresmic.BuildConfig
import com.hiresmic.core.model.AppThemeMode
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.SampleRates
import com.hiresmic.data.TargetAppInfo
import com.hiresmic.ipc.VirtualMicServerState
import com.hiresmic.ui.ScopeUiState
import com.hiresmic.ui.SocketLoopbackState
import com.hiresmic.ui.theme.CompactPillButton
import com.hiresmic.ui.theme.LiquidActionRow
import com.hiresmic.ui.theme.LiquidBanner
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
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ExtraScreen(
    config: AudioCaptureConfig,
    vmicState: VirtualMicServerState,
    loopbackState: SocketLoopbackState,
    scopeState: ScopeUiState,
    isXposedActive: Boolean,
    hasOverlayPermission: Boolean,
    onFloatingPillChanged: (Boolean) -> Unit,
    onOverlayOpacityChanged: (Float) -> Unit,
    onOverlayCompactModeChanged: (Boolean) -> Unit,
    onResetOverlayPosition: () -> Unit,
    onRunLoopbackTest: () -> Unit,
    onThemeModeSelected: (AppThemeMode) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onOnlyMicAppsChanged: (Boolean) -> Unit,
    onShowSystemAppsChanged: (Boolean) -> Unit,
    onToggleTargetApp: (String, Boolean) -> Unit,
    onForceStopTargetApp: (String) -> Unit,
    onRefreshApps: () -> Unit
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    val context = LocalContext.current
    var subTab by rememberSaveable { mutableIntStateOf(0) }

    LiquidScreen(
        title = "System",
        subtitle = if (isXposedActive) "Module Active · Routing & Overlay" else "Routing & Overlay",
        trailingAction = {
            if (subTab == 0) {
                IconButton(onClick = onRefreshApps) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh apps",
                        tint = LiquidPalette.title(isDark).copy(alpha = 0.85f),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    ) {
        item(key = "extra_subtab") {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                LiquidSegmentedPill(
                    labels = listOf("Apps (${scopeState.enabledCount})", "Overlay"),
                    selectedIndex = subTab,
                    onSelect = { subTab = it }
                )
            }
        }

        if (subTab == 0) {
            item(key = "scope_status") {
                SettingsGroupCard {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isXposedActive) "Module Active" else "Module Inactive",
                                color = if (isXposedActive) LiquidPalette.green else LiquidPalette.amber,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when (scopeState.hasRoot) {
                                    true -> "Root Ready"
                                    false -> "Root Optional"
                                    null -> "Checking…"
                                },
                                color = if (scopeState.hasRoot == true) LiquidPalette.green else LiquidPalette.summary(isDark),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = "Select apps allowed to receive your Virtual Stream audio, enable them in LSPosed scope, then relaunch.",
                            color = LiquidPalette.summary(isDark),
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            item(key = "scope_search") {
                SettingsGroupCard {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(LiquidPalette.chipBg(isDark))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = LiquidPalette.summary(isDark),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (scopeState.searchQuery.isEmpty()) {
                                    Text(
                                        text = "Search apps or packages…",
                                        color = LiquidPalette.summary(isDark),
                                        fontSize = 14.sp
                                    )
                                }
                                BasicTextField(
                                    value = scopeState.searchQuery,
                                    onValueChange = onSearchQueryChanged,
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = LiquidPalette.title(isDark),
                                        fontSize = 14.sp
                                    ),
                                    cursorBrush = SolidColor(accent),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (scopeState.searchQuery.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear",
                                    tint = LiquidPalette.summary(isDark),
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable { onSearchQueryChanged("") }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CompactPillButton(
                                label = "Microphone Apps",
                                highlighted = scopeState.onlyMicApps,
                                modifier = Modifier.weight(1f),
                                onClick = { onOnlyMicAppsChanged(!scopeState.onlyMicApps) }
                            )
                            CompactPillButton(
                                label = "System Apps",
                                highlighted = scopeState.showSystemApps,
                                modifier = Modifier.weight(1f),
                                onClick = { onShowSystemAppsChanged(!scopeState.showSystemApps) }
                            )
                        }
                    }
                }
            }

            scopeState.statusMessage?.let { msg ->
                item(key = "scope_msg") {
                    LiquidBanner(
                        text = msg,
                        tint = if (scopeState.statusIsError) LiquidPalette.red else LiquidPalette.green
                    )
                }
            }

            if (scopeState.isLoading) {
                item(key = "scope_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Loading installed apps…",
                            color = LiquidPalette.summary(isDark),
                            fontSize = 14.sp
                        )
                    }
                }
            } else {
                val filtered = scopeState.filteredApps
                if (filtered.isEmpty()) {
                    item(key = "scope_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No matching apps found.",
                                color = LiquidPalette.summary(isDark),
                                fontSize = 14.sp
                            )
                        }
                    }
                } else {
                    items(filtered, key = { it.packageName }) { appInfo ->
                        TargetAppRowCard(
                            appInfo = appInfo,
                            hasRoot = scopeState.hasRoot == true,
                            onToggle = { enabled -> onToggleTargetApp(appInfo.packageName, enabled) },
                            onForceStop = { onForceStopTargetApp(appInfo.packageName) }
                        )
                    }
                }
            }
        } else {
            // 1. Floating Overlay Controls (Primary)
            item(key = "overlay_card") {
                SectionHeader("Floating Overlay")
                SettingsGroupCard {
                    LiquidToggleRow(
                        checked = config.floatingPillEnabled && hasOverlayPermission,
                        onCheckedChange = { enabled ->
                            if (enabled && !hasOverlayPermission) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                runCatching { context.startActivity(intent) }
                            } else {
                                onFloatingPillChanged(enabled)
                            }
                        },
                        title = "Floating Control Pill",
                        summary = "Quick mute, input gain, music deck & stream status over any app",
                        showDivider = false
                    )

                    LiquidSliderRow(
                        value = config.overlayOpacity,
                        onValueChange = onOverlayOpacityChanged,
                        valueRange = 0.45f..1.0f,
                        title = "Overlay Opacity",
                        valueText = "${(config.overlayOpacity * 100f).roundToInt()}%",
                        leftLabel = "45%",
                        centerLabel = "75%",
                        rightLabel = "100%"
                    )

                    LiquidToggleRow(
                        checked = config.overlayCompactMode,
                        onCheckedChange = onOverlayCompactModeChanged,
                        title = "Compact Pill Mode",
                        summary = "Keep the collapsed overlay minimal with status & mic mute only"
                    )

                    LiquidActionRow(
                        title = "Reset Overlay Position",
                        summary = "Snap the floating pill back to its default screen location",
                        trailing = "Reset",
                        trailingColor = accent,
                        onClick = {
                            onResetOverlayPosition()
                            Toast.makeText(context, "Overlay position reset", Toast.LENGTH_SHORT).show()
                        }
                    )

                    if (!hasOverlayPermission) {
                        RowDivider()
                        Box(modifier = Modifier.padding(16.dp)) {
                            CompactPillButton(
                                label = "Grant Display Over Other Apps",
                                highlighted = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    runCatching { context.startActivity(intent) }
                                }
                            )
                        }
                    }
                }
            }

            // 2. PCM Audio Pipeline
            item(key = "pipe_card") {
                SectionHeader("PCM Audio Pipeline")
                SettingsGroupCard {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "PCM Audio Pipeline",
                                    color = LiquidPalette.title(isDark),
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "Authenticated low-latency studio stream",
                                    color = LiquidPalette.summary(isDark),
                                    fontSize = 12.sp
                                )
                            }
                            val dotColor = when {
                                !vmicState.isListening -> LiquidPalette.summary(isDark)
                                !vmicState.passthroughEnabled -> LiquidPalette.amber
                                else -> LiquidPalette.green
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(dotColor.copy(alpha = 0.14f))
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        !vmicState.isListening -> "STANDBY"
                                        !vmicState.passthroughEnabled -> "PAUSED"
                                        else -> "ACTIVE"
                                    },
                                    color = dotColor,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            PipeStat("Apps", "${vmicState.connectedClients}")
                            PipeStat("Blocked", "${vmicState.rejectedClients}")
                            PipeStat("Frames", "${vmicState.packetsBroadcast}")
                            PipeStat(
                                "Format",
                                if (vmicState.activeSampleRate > 0) {
                                    "${SampleRates.formatLabel(vmicState.activeSampleRate)}/${vmicState.activeChannels}ch"
                                } else "—"
                            )
                        }

                        vmicState.lastError?.let { err ->
                            Text(text = err, color = LiquidPalette.red, fontSize = 12.sp)
                        }

                        CompactPillButton(
                            label = if (loopbackState.isRunning) {
                                "Checking Pipeline…"
                            } else {
                                "Check Pipeline Health"
                            },
                            highlighted = true,
                            enabled = !loopbackState.isRunning,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onRunLoopbackTest
                        )

                        loopbackState.summary?.let { summary ->
                            Text(
                                text = summary,
                                color = if (loopbackState.succeeded) LiquidPalette.green else LiquidPalette.amber,
                                fontSize = 12.sp,
                                lineHeight = 16.5.sp
                            )
                        }
                    }
                }
            }

            // 3. Appearance
            item(key = "appearance_card") {
                SectionHeader("Appearance")
                SettingsGroupCard {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Theme",
                            color = LiquidPalette.title(isDark),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Choose pure dark glass, light glass, or follow system appearance.",
                            color = LiquidPalette.summary(isDark),
                            fontSize = 12.sp
                        )
                        val modes = AppThemeMode.entries
                        LiquidSegmentedPill(
                            labels = modes.map { it.displayName },
                            selectedIndex = modes.indexOf(config.themeMode).coerceAtLeast(0),
                            onSelect = { idx -> onThemeModeSelected(modes[idx]) }
                        )
                    }
                }
            }

            // 4. Audio Engine Coverage
            item(key = "hook_info") {
                SectionHeader("Audio Engine Coverage")
                SettingsGroupCard {
                    LiquidInfoRow(
                        title = "Java AudioRecord",
                        value = "Active",
                        valueColor = if (isXposedActive) LiquidPalette.green else LiquidPalette.summary(isDark),
                        showDivider = false
                    )
                    LiquidInfoRow(
                        title = "Native AAudio",
                        value = "Supported",
                        valueColor = if (isXposedActive) LiquidPalette.green else LiquidPalette.summary(isDark)
                    )
                    LiquidInfoRow(
                        title = "Native OpenSL ES",
                        value = "Supported",
                        valueColor = if (isXposedActive) LiquidPalette.green else LiquidPalette.summary(isDark)
                    )
                }
            }

            // 5. About
            item(key = "about_card") {
                SectionHeader("About")
                SettingsGroupCard {
                    LiquidInfoRow(
                        title = "Hi-Res Studio",
                        value = "v${BuildConfig.VERSION_NAME}",
                        showDivider = false
                    )
                    LiquidInfoRow(
                        title = "Developer",
                        value = "Fyndae"
                    )
                    LiquidActionRow(
                        title = "Telegram",
                        trailing = "@fyndaee",
                        trailingColor = accent,
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/fyndaee"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (_: Throwable) {
                                Toast.makeText(context, "t.me/fyndaee", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TargetAppRowCard(
    appInfo: TargetAppInfo,
    hasRoot: Boolean,
    onToggle: (Boolean) -> Unit,
    onForceStop: () -> Unit
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)

    SettingsGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = appInfo.label,
                        color = LiquidPalette.title(isDark),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (appInfo.requestsMicPermission) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(accent.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "MIC",
                                color = accent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = appInfo.packageName,
                    color = LiquidPalette.summary(isDark),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (appInfo.enabled && hasRoot) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(LiquidPalette.amber.copy(alpha = 0.16f))
                        .clickable(onClick = onForceStop)
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Restart",
                        color = LiquidPalette.amber,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            LiquidGlassSwitch(
                checked = appInfo.enabled,
                onCheckedChange = onToggle,
                surfaceColor = LiquidPalette.cardBg(isDark),
                isDark = isDark,
                accentColor = accent
            )
        }
    }
}

@Composable
private fun PipeStat(label: String, value: String) {
    val isDark = LocalIsDark.current
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label.uppercase(Locale.US),
            color = LiquidPalette.summary(isDark),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = value,
            color = LiquidPalette.title(isDark),
            fontSize = 13.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold
        )
    }
}
