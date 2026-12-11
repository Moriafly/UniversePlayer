package com.moriafly.universeplayer.player

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.io.Closeable

internal enum class ExternalAudioTransport {
    USB,
    BLUETOOTH,
    ;

    companion object {
        fun fromDeviceType(type: Int): ExternalAudioTransport? = when (type) {
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET -> USB

            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID -> BLUETOOTH

            else -> null
        }
    }
}

internal data class ExternalAudioOutput(val transport: ExternalAudioTransport, val identity: String)

internal class ExternalAudioConnections(initial: Set<ExternalAudioOutput>) {
    private var connected = initial

    fun update(current: Set<ExternalAudioOutput>): Set<ExternalAudioTransport> {
        val added = (current - connected).mapTo(mutableSetOf(), ExternalAudioOutput::transport)
        connected = current
        return added
    }
}

internal class ExternalAudioOutputObserver(
    private val audioManager: AudioManager,
    private val onConnect: (Set<ExternalAudioTransport>) -> Unit,
) : AudioDeviceCallback(), Closeable {
    private val connections = ExternalAudioConnections(readOutputs())
    private var closed = false

    init {
        audioManager.registerAudioDeviceCallback(this, Handler(Looper.getMainLooper()))
    }

    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()

    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()

    private fun refresh() {
        if (closed) return
        val connected = connections.update(readOutputs())
        if (connected.isNotEmpty()) onConnect(connected)
    }

    private fun readOutputs(): Set<ExternalAudioOutput> = buildSet {
        for (device in audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            val transport = ExternalAudioTransport.fromDeviceType(device.type) ?: continue
            val identity = device.address.takeIf(String::isNotBlank) ?: device.id.toString()
            add(ExternalAudioOutput(transport = transport, identity = identity))
        }
    }

    override fun close() {
        closed = true
        audioManager.unregisterAudioDeviceCallback(this)
    }
}
