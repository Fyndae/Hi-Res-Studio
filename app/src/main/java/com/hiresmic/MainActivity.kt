package com.hiresmic

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hiresmic.core.model.AppThemeMode
import com.hiresmic.ui.MainViewModel
import com.hiresmic.ui.screens.ExtraScreen
import com.hiresmic.ui.screens.FxEqScreen
import com.hiresmic.ui.screens.StudioScreen
import com.hiresmic.ui.screens.VirtualStreamScreen
import com.hiresmic.ui.theme.HiResIcons
import com.hiresmic.ui.theme.LiquidBottomTab
import com.hiresmic.ui.theme.LiquidBottomTabs
import com.hiresmic.ui.theme.LiquidPalette
import com.hiresmic.ui.theme.LocalIsDark
import com.hiresmic.ui.theme.LocalLiquidBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

private data class DockTab(val label: String, val icon: ImageVector)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContent {
            val config by viewModel.config.collectAsState()
            val sysDark = isSystemInDarkTheme()
            val isDark = when (config.themeMode) {
                AppThemeMode.LIGHT -> false
                AppThemeMode.AMOLED -> true
                AppThemeMode.SYSTEM -> sysDark
            }
            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                )
            }
            val colors = if (isDark) darkColorScheme() else lightColorScheme()
            MiuixTheme(colors = colors) {
                HiResMicRoot(viewModel = viewModel, isDark = isDark)
            }
        }
    }
}

@Composable
private fun HiResMicRoot(viewModel: MainViewModel, isDark: Boolean) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val config by viewModel.config.collectAsState()
    val engineState by viewModel.engineState.collectAsState()
    val vmicState by viewModel.virtualMicState.collectAsState()
    val musicState by viewModel.musicState.collectAsState()
    val youtubeState by viewModel.youtubeState.collectAsState()
    val loopbackState by viewModel.loopbackState.collectAsState()
    val scopeState by viewModel.scopeState.collectAsState()
    val recordings by viewModel.recordings.collectAsState()
    val recordingsError by viewModel.recordingsError.collectAsState()

    val tabs = remember {
        listOf(
            DockTab("Recorder", HiResIcons.Waveform),
            DockTab("Studio FX", HiResIcons.Equalizer),
            DockTab("Stream", HiResIcons.VirtualHub),
            DockTab("System", HiResIcons.ExtraGrid)
        )
    }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
    val backdrop = rememberLayerBackdrop()
    val accent = LiquidPalette.accent(isDark)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasOverlayPermission by remember {
        mutableStateOf(Settings.canDrawOverlays(context))
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        hasMicPermission = granted
        if (granted) {
            viewModel.syncFloatingPillState()
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.startYouTubeCapture(result.resultCode, data)
        } else {
            viewModel.onYouTubeCaptureCancelled()
        }
    }

    LaunchedEffect(Unit) {
        if (!hasMicPermission) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
        } else {
            viewModel.syncFloatingPillState()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                hasOverlayPermission = Settings.canDrawOverlays(context)
                viewModel.syncFloatingPillState()
                viewModel.refreshRecordings()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    CompositionLocalProvider(
        LocalIsDark provides isDark,
        LocalLiquidBackdrop provides backdrop
    ) {
        Scaffold(
            containerColor = LiquidPalette.screenBg(isDark)
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 0.dp, bottom = 0.dp)
            ) {
                val _unused = innerPadding

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(backdrop),
                    beyondViewportPageCount = 1,
                    userScrollEnabled = false
                ) { page ->
                    when (page) {
                        0 -> StudioScreen(
                            config = config,
                            engineState = engineState,
                            recordings = recordings,
                            recordingsError = recordingsError,
                            hasMicPermission = hasMicPermission,
                            onRequestMicPermission = {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.RECORD_AUDIO,
                                        Manifest.permission.POST_NOTIFICATIONS
                                    )
                                )
                            },
                            onToggleRecording = viewModel::toggleVoiceRecording,
                            onToggleMute = viewModel::toggleMute,
                            onPreGainChanged = viewModel::setPreGainDb,
                            onMonitorEnabledChanged = viewModel::setMonitorEnabled,
                            onMonitorVoiceEnabledChanged = viewModel::setMonitorVoiceEnabled,
                            onMonitorMusicEnabledChanged = viewModel::setMonitorMusicEnabled,
                            onMonitorListenerDelayEnabledChanged = viewModel::setMonitorListenerDelayEnabled,
                            onMonitorListenerDelayMsChanged = viewModel::setMonitorListenerDelayMs,
                            onMonitorVolumeChanged = viewModel::setMonitorVolume,
                            onMicSyncOffsetMsChanged = viewModel::setMicSyncOffsetMs,
                            onSoftLimiterChanged = viewModel::setSoftLimiterEnabled,
                            onRefreshRecordings = viewModel::refreshRecordings,
                            onDeleteRecording = viewModel::deleteRecording
                        )
                        1 -> FxEqScreen(
                            config = config,
                            engineState = engineState,
                            isUnprocessedSupported = viewModel.isUnprocessedSupported,
                            onNoiseModeChanged = viewModel::setNoiseMode,
                            onAiAttenuationLimitChanged = viewModel::setAiAttenuationLimitDb,
                            onAiPostFilterBetaChanged = viewModel::setAiPostFilterBeta,
                            onAiWetMixChanged = viewModel::setAiWetMix,
                            onNoiseSuppressionStrengthChanged = viewModel::setNoiseSuppressionStrength,
                            onNoiseGateThresholdChanged = viewModel::setNoiseGateThresholdDb,
                            onHighPassFilterChanged = viewModel::setHighPassFilterEnabled,
                            onNoiseSuppressMusicChanged = viewModel::setNoiseSuppressMusic,
                            onApplyVocalChainPreset = viewModel::applyVocalChainPreset,
                            onEqEnabledChanged = viewModel::setEqEnabled,
                            onEqBandChanged = viewModel::setEqBand,
                            onEqPresetSelected = viewModel::applyEqPreset,
                            onDeEsserEnabledChanged = viewModel::setDeEsserEnabled,
                            onDeEsserFreqChanged = viewModel::setDeEsserFreqHz,
                            onDeEsserThresholdChanged = viewModel::setDeEsserThresholdDb,
                            onDeEsserAmountChanged = viewModel::setDeEsserAmount,
                            onVoiceCompEnabledChanged = viewModel::setVoiceCompEnabled,
                            onCompThresholdChanged = viewModel::setCompThresholdDb,
                            onCompRatioChanged = viewModel::setCompRatio,
                            onCompAttackChanged = viewModel::setCompAttackMs,
                            onCompReleaseChanged = viewModel::setCompReleaseMs,
                            onCompMakeupChanged = viewModel::setCompMakeupDb,
                            onWarmthEnabledChanged = viewModel::setWarmthEnabled,
                            onWarmthDriveChanged = viewModel::setWarmthDrive,
                            onWarmthToneChanged = viewModel::setWarmthTone,
                            onWarmthMixChanged = viewModel::setWarmthMix,
                            onChorusEnabledChanged = viewModel::setChorusEnabled,
                            onChorusRateChanged = viewModel::setChorusRateHz,
                            onChorusDepthChanged = viewModel::setChorusDepth,
                            onChorusMixChanged = viewModel::setChorusMix,
                            onDelayEnabledChanged = viewModel::setDelayEnabled,
                            onDelayModeSelected = viewModel::setDelayMode,
                            onDelayPresetSelected = viewModel::applyDelayPreset,
                            onDelayTimeChanged = viewModel::setDelayTimeMs,
                            onDelayFeedbackChanged = viewModel::setDelayFeedback,
                            onDelayToneChanged = viewModel::setDelayToneHz,
                            onDelayMixChanged = viewModel::setDelayMix,
                            onReverbEnabledChanged = viewModel::setReverbEnabled,
                            onReverbPresetSelected = viewModel::applyReverbPreset,
                            onReverbPreDelayChanged = viewModel::setReverbPreDelayMs,
                            onReverbRoomSizeChanged = viewModel::setReverbRoomSize,
                            onReverbWetChanged = viewModel::setReverbWet,
                            onReverbDampingChanged = viewModel::setReverbDamping,
                            onStereoWidthChanged = viewModel::setStereoWidth,
                            onSoftLimiterChanged = viewModel::setSoftLimiterEnabled,
                            onLimiterCeilingChanged = viewModel::setLimiterCeilingDb,
                            onFreqFilterEnabledChanged = viewModel::setFreqFilterEnabled,
                            onFreqPresetSelected = viewModel::applyFreqPreset,
                            onFreqRangeChanged = viewModel::setFreqRange,
                            onAudioSourceSelected = viewModel::setAudioSource,
                            onSampleRateSelected = viewModel::setSampleRate,
                            onChannelModeSelected = viewModel::setChannelMode,
                            onBitDepthSelected = viewModel::setBitDepth
                        )
                        2 -> VirtualStreamScreen(
                            config = config,
                            engineState = engineState,
                            vmicState = vmicState,
                            musicState = musicState,
                            youtubeState = youtubeState,
                            hasMicPermission = hasMicPermission,
                            isXposedActive = viewModel.isXposedModuleActive,
                            onRequestMicPermission = {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.RECORD_AUDIO,
                                        Manifest.permission.POST_NOTIFICATIONS
                                    )
                                )
                            },
                            onToggleStream = viewModel::toggleVirtualStream,
                            onToggleMute = viewModel::toggleMute,
                            onPassthroughChanged = viewModel::setVirtualMicPassthroughEnabled,
                            onMonitorEnabledChanged = viewModel::setMonitorEnabled,
                            onMonitorVoiceEnabledChanged = viewModel::setMonitorVoiceEnabled,
                            onMonitorMusicEnabledChanged = viewModel::setMonitorMusicEnabled,
                            onMonitorListenerDelayEnabledChanged = viewModel::setMonitorListenerDelayEnabled,
                            onMonitorListenerDelayMsChanged = viewModel::setMonitorListenerDelayMs,
                            onMonitorVolumeChanged = viewModel::setMonitorVolume,
                            onMicSyncOffsetMsChanged = viewModel::setMicSyncOffsetMs,
                            onModeSelected = viewModel::setStreamSourceMode,
                            onNoiseSuppressMusicChanged = viewModel::setNoiseSuppressMusic,
                            onStartYouTubeCapture = {
                                val mpm = context.getSystemService(MediaProjectionManager::class.java)
                                mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                            },
                            onStopYouTubeCapture = viewModel::stopYouTubeCapture,
                            onYouTubeMixModeSelected = viewModel::setYouTubeMixMode,
                            onYouTubeVolumeChanged = viewModel::setYouTubeVolume,
                            onYouTubeAutoDuckChanged = viewModel::setYouTubeAutoDuck,
                            onAddTracks = viewModel::addMusicTracks,
                            onRemoveTrack = viewModel::removeMusicTrack,
                            onClearTracks = viewModel::clearMusicTracks,
                            onPlayTrack = viewModel::playMusicTrack,
                            onTogglePlayPause = viewModel::toggleMusicPlayPause,
                            onNextTrack = viewModel::nextMusicTrack,
                            onPrevTrack = viewModel::prevMusicTrack,
                            onSeekTo = viewModel::seekMusicTo,
                            onStopMusic = viewModel::stopMusic,
                            onCycleLoopMode = viewModel::cycleMusicLoopMode,
                            onShuffleChanged = viewModel::setMusicShuffle,
                            onAutoDuckChanged = viewModel::setMusicAutoDuck,
                            onPlaybackSpeedChanged = viewModel::setMusicPlaybackSpeed,
                            onMicVolumeChanged = viewModel::setMicMixVolume,
                            onMusicVolumeChanged = viewModel::setMusicMixVolume
                        )
                        else -> ExtraScreen(
                            config = config,
                            vmicState = vmicState,
                            loopbackState = loopbackState,
                            scopeState = scopeState,
                            isXposedActive = viewModel.isXposedModuleActive,
                            hasOverlayPermission = hasOverlayPermission,
                            onFloatingPillChanged = viewModel::setFloatingPillEnabled,
                            onOverlayOpacityChanged = viewModel::setOverlayOpacity,
                            onOverlayCompactModeChanged = viewModel::setOverlayCompactMode,
                            onResetOverlayPosition = viewModel::resetOverlayPosition,
                            onRunLoopbackTest = viewModel::runSocketLoopbackTest,
                            onThemeModeSelected = viewModel::setThemeMode,
                            onSearchQueryChanged = viewModel::setAppSearchQuery,
                            onOnlyMicAppsChanged = viewModel::setOnlyMicApps,
                            onShowSystemAppsChanged = viewModel::setShowSystemApps,
                            onToggleTargetApp = viewModel::toggleTargetApp,
                            onForceStopTargetApp = viewModel::forceStopTargetApp,
                            onRefreshApps = viewModel::loadTargetApps
                        )
                    }
                }

                LiquidBottomTabs(
                    selectedTabIndex = { pagerState.currentPage },
                    onTabSelected = { idx ->
                        scope.launch { pagerState.animateScrollToPage(idx) }
                    },
                    backdrop = backdrop,
                    tabsCount = tabs.size,
                    isDark = isDark,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp)
                        .padding(bottom = navBottom + 16.dp)
                ) {
                    tabs.forEachIndexed { idx, tab ->
                        val selected = pagerState.currentPage == idx
                        val tint = if (selected) accent else LiquidPalette.title(isDark).copy(alpha = 0.78f)
                        LiquidBottomTab(
                            onClick = { scope.launch { pagerState.animateScrollToPage(idx) } }
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier.size(21.dp)
                            )
                            Text(
                                text = tab.label,
                                color = tint,
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
