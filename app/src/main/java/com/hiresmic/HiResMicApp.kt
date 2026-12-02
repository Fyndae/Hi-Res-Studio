package com.hiresmic

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.hiresmic.audio.AudioEngine
import com.hiresmic.data.RecordingsRepository
import com.hiresmic.data.ScopeRepository
import com.hiresmic.data.SettingsRepository
import com.hiresmic.ipc.VirtualMicSocketServer

class HiResMicApp : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var recordingsRepository: RecordingsRepository
        private set

    lateinit var scopeRepository: ScopeRepository
        private set

    lateinit var virtualMicServer: VirtualMicSocketServer
        private set

    lateinit var audioEngine: AudioEngine
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        settingsRepository = SettingsRepository(this)
        recordingsRepository = RecordingsRepository(this)
        scopeRepository = ScopeRepository(this)

        val initialConfig = settingsRepository.config.value
        virtualMicServer = VirtualMicSocketServer(
            allowedUidsProvider = { scopeRepository.getAllowedUids() },
            onSessionTokenGenerated = { tokenHex -> scopeRepository.saveSessionToken(tokenHex) }
        ).apply {
            setPassthroughEnabled(initialConfig.virtualMicPassthroughEnabled)
            setMuted(initialConfig.muted)
        }

        audioEngine = AudioEngine(this).apply {
            setPcmFrameTap(virtualMicServer)
        }
    }

    private fun createNotificationChannels() {
        val channel = NotificationChannel(
            CHANNEL_AUDIO_ENGINE,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_AUDIO_ENGINE = "hires_mic_audio_engine"
    }
}
