package com.hiresmic.audio

import android.Manifest
import android.app.Activity
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hiresmic.HiResMicApp
import com.hiresmic.MainActivity
import com.hiresmic.R
import com.hiresmic.core.model.CaptureOperationMode
import com.hiresmic.core.model.SampleRates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android 14/15 microphone + media projection foreground service keeping Hi-Res capture,
 * live headphone monitoring, lossless WAV recording, and YouTube karaoke capture alive
 * while the screen is off or other apps are in the foreground.
 */
class AudioEngineService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    private val app: HiResMicApp get() = application as HiResMicApp

    override fun onCreate() {
        super.onCreate()
        observeStatusForNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, ACTION_RESTART -> {
                val keepProj = app.audioEngine.youtubeCapturer.isCapturingActive
                val promoError = promoteForeground(includeMediaProjection = keepProj)
                if (promoError != null) {
                    app.audioEngine.reportExternalError(promoError)
                    releaseWakeLock()
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                val cfg = app.settingsRepository.config.value
                app.virtualMicServer.setPassthroughEnabled(cfg.virtualMicPassthroughEnabled)
                syncVirtualMicMuteState()
                app.virtualMicServer.startServer()
                app.audioEngine.start(cfg)
            }

            ACTION_START_YOUTUBE_CAPTURE -> {
                val promoError = promoteForeground(includeMediaProjection = true)
                if (promoError != null) {
                    app.audioEngine.youtubeCapturer.reportError(promoError)
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    app.audioEngine.youtubeCapturer.reportError("YouTube screen/audio capture permission was denied.")
                    if (app.audioEngine.state.value.isRunning) {
                        promoteForeground(includeMediaProjection = false)
                    } else {
                        releaseWakeLock()
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    return START_NOT_STICKY
                }
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val projection = runCatching { mpm.getMediaProjection(resultCode, resultData) }
                    .onFailure { app.audioEngine.youtubeCapturer.reportError("Could not start MediaProjection: ${it.message}") }
                    .getOrNull()
                    ?: return START_NOT_STICKY

                val started = app.audioEngine.youtubeCapturer.start(projection)
                if (started) {
                    if (!app.audioEngine.state.value.isRunning) {
                        val cfg = app.settingsRepository.update {
                            it.copy(operationMode = CaptureOperationMode.PASSTHROUGH_ONLY)
                        }
                        app.virtualMicServer.setPassthroughEnabled(cfg.virtualMicPassthroughEnabled)
                        app.virtualMicServer.setMuted(false)
                        app.virtualMicServer.startServer()
                        app.audioEngine.start(cfg)
                    } else {
                        app.virtualMicServer.setMuted(false)
                    }
                } else {
                    promoteForeground(includeMediaProjection = false)
                }
            }

            ACTION_STOP_YOUTUBE_CAPTURE -> {
                app.audioEngine.youtubeCapturer.stop()
                syncVirtualMicMuteState()
                if (app.audioEngine.state.value.isRunning) {
                    promoteForeground(includeMediaProjection = false)
                }
            }

            ACTION_TOGGLE_MUTE -> {
                val updated = app.settingsRepository.update { it.copy(muted = !it.muted) }
                app.audioEngine.setMuted(updated.muted)
                syncVirtualMicMuteState()
            }

            ACTION_STOP -> {
                app.audioEngine.youtubeCapturer.stop()
                app.audioEngine.stopBlocking()
                app.virtualMicServer.stopServer()
                releaseWakeLock()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        app.audioEngine.youtubeCapturer.stop()
        app.audioEngine.stopBlocking()
        app.virtualMicServer.stopServer()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun syncVirtualMicMuteState() {
        val micMuted = app.settingsRepository.config.value.muted &&
            app.audioEngine.musicMixer.currentMode == StreamSourceMode.MIC_ONLY &&
            !app.audioEngine.youtubeCapturer.isCapturingActive
        app.virtualMicServer.setMuted(micMuted)
    }

    /**
     * Promotes this service to a microphone (and optionally mediaProjection) foreground service on Android 14/15.
     * Returns null on success, or a user-facing error message if promotion failed.
     */
    private fun promoteForeground(includeMediaProjection: Boolean = false): String? {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            return "Microphone permission (RECORD_AUDIO) is required before starting capture."
        }

        val notification = buildNotification(
            engineState = app.audioEngine.state.value,
            muted = app.settingsRepository.config.value.muted,
            youtubeCapturing = includeMediaProjection || app.audioEngine.youtubeCapturer.isCapturingActive
        )
        val fgsTypes = if (includeMediaProjection) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                fgsTypes
            )
            null
        } catch (e: ForegroundServiceStartNotAllowedException) {
            "Android 14+ blocked starting the foreground service from the background. Open HiResMic to start capture."
        } catch (e: SecurityException) {
            "Foreground service permission denied by Android: ${e.message}"
        } catch (t: Throwable) {
            "Could not promote audio foreground service: ${t.message}"
        }
    }

    private fun observeStatusForNotification() {
        val notifManager = getSystemService(NotificationManager::class.java)
        var lastSummary = ""
        serviceScope.launch {
            combine(
                app.audioEngine.state,
                app.settingsRepository.config,
                app.audioEngine.youtubeCapturer.state
            ) { engineState, cfg, ytState ->
                Triple(engineState, cfg.muted, ytState.isCapturing)
            }.collectLatest { (engineState, muted, ytCapturing) ->
                if (!engineState.isRunning && !ytCapturing) return@collectLatest
                val fmt = engineState.activeFormat
                val summary = buildString {
                    append(if (ytCapturing) "YT" else if (engineState.isRecording) "REC" else "LIVE")
                    if (muted) append(" [MUTED]")
                    if (fmt != null) {
                        append(" • ")
                        append(SampleRates.formatLabel(fmt.captureSampleRate))
                        append(" • ")
                        append(fmt.bitDepth.shortLabel)
                        append(" ")
                        append(fmt.channelMode.displayName)
                        append(" • ")
                        append(fmt.source.displayName)
                    }
                }
                if (summary != lastSummary) {
                    lastSummary = summary
                    runCatching {
                        notifManager.notify(
                            NOTIFICATION_ID,
                            buildNotification(engineState, muted, ytCapturing)
                        )
                    }
                }
            }
        }
    }

    private fun buildNotification(
        engineState: AudioEngineState,
        muted: Boolean,
        youtubeCapturing: Boolean = false
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AudioEngineService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val muteIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, AudioEngineService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val fmt = engineState.activeFormat
        val title = when {
            youtubeCapturing -> "Hi-Res Studio · Media Capture Live"
            muted -> "Hi-Res Studio · Muted"
            engineState.isRecording -> "Hi-Res Studio · Recording"
            else -> "Hi-Res Studio · Virtual Stream"
        }

        val text = if (fmt != null) {
            "${SampleRates.formatLabel(fmt.captureSampleRate)} · ${fmt.bitDepth.shortLabel} ${fmt.channelMode.displayName} · ${fmt.source.displayName}"
        } else {
            "Starting studio audio engine…"
        }

        return NotificationCompat.Builder(this, HiResMicApp.CHANNEL_AUDIO_ENGINE)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(
                0,
                getString(if (muted) R.string.notif_unmute else R.string.notif_mute),
                muteIntent
            )
            .addAction(0, getString(R.string.notif_stop), stopIntent)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HiResMic::AudioEngine").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.hiresmic.action.START"
        private const val ACTION_RESTART = "com.hiresmic.action.RESTART"
        private const val ACTION_STOP = "com.hiresmic.action.STOP"
        private const val ACTION_TOGGLE_MUTE = "com.hiresmic.action.TOGGLE_MUTE"
        private const val ACTION_START_YOUTUBE_CAPTURE = "com.hiresmic.action.START_YOUTUBE_CAPTURE"
        private const val ACTION_STOP_YOUTUBE_CAPTURE = "com.hiresmic.action.STOP_YOUTUBE_CAPTURE"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"

        fun start(context: Context): Boolean {
            return launchForegroundAction(context, ACTION_START)
        }

        fun restart(context: Context): Boolean {
            return launchForegroundAction(context, ACTION_RESTART)
        }

        fun startYouTubeCapture(context: Context, resultCode: Int, data: Intent): Boolean {
            val intent = Intent(context, AudioEngineService::class.java).apply {
                action = ACTION_START_YOUTUBE_CAPTURE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            return launchForegroundIntent(context, intent)
        }

        fun stopYouTubeCapture(context: Context) {
            val intent = Intent(context, AudioEngineService::class.java).setAction(ACTION_STOP_YOUTUBE_CAPTURE)
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AudioEngineService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        private fun launchForegroundAction(context: Context, action: String): Boolean {
            return launchForegroundIntent(context, Intent(context, AudioEngineService::class.java).setAction(action))
        }

        private fun launchForegroundIntent(context: Context, intent: Intent): Boolean {
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: ForegroundServiceStartNotAllowedException) {
                (context.applicationContext as? HiResMicApp)?.audioEngine?.reportExternalError(
                    "Android 14+ blocked background microphone start. Open HiResMic to start capture."
                )
                false
            } catch (e: SecurityException) {
                (context.applicationContext as? HiResMicApp)?.audioEngine?.reportExternalError(
                    "Microphone foreground service permission denied: ${e.message}"
                )
                false
            } catch (t: Throwable) {
                (context.applicationContext as? HiResMicApp)?.audioEngine?.reportExternalError(
                    "Failed to launch audio service: ${t.message}"
                )
                false
            }
        }
    }
}
