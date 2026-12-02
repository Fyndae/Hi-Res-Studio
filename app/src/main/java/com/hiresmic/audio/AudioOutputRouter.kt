package com.hiresmic.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

data class MonitorOutputInfo(
    val device: AudioDeviceInfo?,
    val label: String,
    val isWiredOrUsb: Boolean
)

/**
 * Resolves and monitors connected headphone / USB-C DAC audio output devices
 * so live monitoring automatically prefers wired headphones or USB DACs.
 */
class AudioOutputRouter(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var callback: AudioDeviceCallback? = null

    fun resolveBestOutput(): MonitorOutputInfo {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val priorityTypes = intArrayOf(
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        )

        for (type in priorityTypes) {
            val match = outputs.firstOrNull { it.type == type }
            if (match != null) {
                return MonitorOutputInfo(
                    device = match,
                    label = formatDeviceLabel(match),
                    isWiredOrUsb = true
                )
            }
        }

        val bt = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        if (bt != null) {
            return MonitorOutputInfo(
                device = bt,
                label = "${formatDeviceLabel(bt)} (BT latency)",
                isWiredOrUsb = false
            )
        }

        val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        return MonitorOutputInfo(
            device = speaker,
            label = "Phone Speaker (feedback risk)",
            isWiredOrUsb = false
        )
    }

    fun registerListener(onChanged: (MonitorOutputInfo) -> Unit) {
        unregisterListener()
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                onChanged(resolveBestOutput())
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                onChanged(resolveBestOutput())
            }
        }
        callback = cb
        audioManager.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
        onChanged(resolveBestOutput())
    }

    fun unregisterListener() {
        callback?.let {
            runCatching { audioManager.unregisterAudioDeviceCallback(it) }
        }
        callback = null
    }

    private fun formatDeviceLabel(info: AudioDeviceInfo): String {
        val product = info.productName?.toString()?.trim().orEmpty()
        val typeLabel = when (info.type) {
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C Headset"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-C DAC"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "LE Audio"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
            else -> "Audio Output"
        }
        return if (product.isNotEmpty() && !product.equals(typeLabel, ignoreCase = true)) {
            "$typeLabel · $product"
        } else {
            typeLabel
        }
    }
}
