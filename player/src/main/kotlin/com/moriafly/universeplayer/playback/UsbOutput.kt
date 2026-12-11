package com.moriafly.universeplayer.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

private const val AUDIO_CONTROL = 1
private const val AUDIO_STREAMING = 2
private const val GET_CONFIGURATION = 8

internal class UsbOutput private constructor(
    private val handle: Long,
    private val connection: UsbDeviceConnection,
    private val claimed: List<UsbInterface>,
    private val bytesPerSecond: Long,
    override val format: PlaybackFormat,
) : AudioOutput {
    private var bytesWritten = 0L
    private val pcmReading = LongArray(2)
    val pcmVerified: Boolean get() = pcmReading[1] != 0L
    override val positionMillis: Long
        get() = when (val output = format) {
            is PlaybackFormat.UsbPcm -> pcmReading[0] * 1_000 / output.sampleRateHz
            else -> bytesWritten * 1_000 / bytesPerSecond
        }

    fun readPcmStatus() {
        NativePlayer.usbPcmStatus(handle, pcmReading)
    }

    override fun setPlaying(playing: Boolean) {
        NativePlayer.setUsbPlaying(handle, playing)
    }

    override fun write(buffer: ByteBuffer): Int {
        val written = NativePlayer.writeUsb(
            handle = handle,
            buffer = buffer,
            offset = buffer.position(),
            size = buffer.remaining(),
        )
        buffer.position(buffer.position() + written)
        bytesWritten += written
        return written
    }

    override fun drain(): Boolean = NativePlayer.drainUsb(handle)

    override suspend fun close() {
        try {
            NativePlayer.closeUsb(handle)
        } finally {
            releaseConnection(connection, claimed)
        }
    }

    companion object {
        suspend fun open(
            manager: UsbManager,
            device: UsbDevice,
            source: DecodedFormat,
            dsdOutput: DsdOutput,
        ): UsbOutput {
            val integer = source as? DecodedFormat.IntegerPcm
            val dsd = source as? DecodedFormat.Dsd
            check(integer != null || dsd != null && dsdOutput != DsdOutput.D2P)
            val sourceRate = integer?.sampleRateHz ?: checkNotNull(dsd).dsdBitRate
            val channels = integer?.channels ?: checkNotNull(dsd).channels
            val bytesPerSecond = if (integer != null) sourceRate.toLong() * integer.frameBytes
            else sourceRate.toLong() * channels / Byte.SIZE_BITS
            val connection = manager.openDevice(device) ?: throw IOException("Unable to open USB DAC")
            val claimed = mutableListOf<UsbInterface>()
            try {
                val identity = intArrayOf(device.vendorId, device.productId)
                val product = device.productName.orEmpty()
                val manufacturer = device.manufacturerName.orEmpty()
                val configurationId = connection.activeConfigurationId()
                val configuration = device.configurations().firstOrNull { it.id == configurationId }
                    ?: throw IOException("Active USB configuration is unavailable")
                val interfaces = configuration.interfaces().groupBy { it.id }
                val required = interfaces.values.filter { alternates ->
                    alternates.any { it.audioControl || it.audioPlayback }
                }.map { alternates -> alternates.minBy { it.alternateSetting } }
                    .sortedBy { !it.audioControl }
                for (usbInterface in required) {
                    if (!connection.claimInterface(usbInterface, true)) {
                        throw IOException("Unable to claim USB audio interface ${usbInterface.id}")
                    }
                    claimed.add(usbInterface)
                }
                val preflight = NativePlayer.usbPreflight(
                    fd = connection.fileDescriptor,
                    identity = identity,
                    product = product,
                    manufacturer = manufacturer,
                    device = device.deviceName,
                    claimed = claimed.map { it.id }.toIntArray(),
                )
                if (preflight.first() != configurationId) {
                    throw IOException("USB configuration changed during setup")
                }
                val unavailable = mutableListOf<Int>()
                for (id in preflight.drop(1)) {
                    if (claimed.any { it.id == id }) continue
                    val usbInterface = interfaces[id]?.minBy { it.alternateSetting }
                    if (usbInterface != null && connection.claimInterface(usbInterface, true)) {
                        claimed.add(usbInterface)
                    } else {
                        unavailable.add(id)
                    }
                }
                val nativeFormat = IntArray(4)
                val handle = NativePlayer.openUsb(
                    fd = connection.fileDescriptor,
                    identity = identity,
                    product = product,
                    manufacturer = manufacturer,
                    device = device.deviceName,
                    configuration = configurationId,
                    claimed = claimed.map { it.id }.toIntArray(),
                    unavailable = unavailable.toIntArray(),
                    sourceRate = sourceRate,
                    channels = channels,
                    dop = dsd != null && dsdOutput == DsdOutput.DOP,
                    integerBits = integer?.packedBits ?: 0,
                    format = nativeFormat,
                )
                val (carrierSampleRateHz, dsdBitRate, outputChannels, wireBits) = nativeFormat
                val format = when {
                    integer != null -> PlaybackFormat.UsbPcm(
                        sampleRateHz = carrierSampleRateHz,
                        channels = outputChannels,
                        sourceBits = integer.sourceBits,
                        wireBits = wireBits,
                    )
                    carrierSampleRateHz != 0 -> PlaybackFormat.Dop(
                        carrierSampleRateHz = carrierSampleRateHz,
                        channels = outputChannels,
                    )
                    else -> PlaybackFormat.NativeDsd(
                        dsdBitRate = dsdBitRate,
                        channels = outputChannels,
                    )
                }
                return UsbOutput(
                    handle = handle,
                    connection = connection,
                    claimed = claimed,
                    bytesPerSecond = bytesPerSecond,
                    format = format,
                )
            } catch (error: Exception) {
                try {
                    withContext(NonCancellable) {
                        releaseConnection(connection, claimed)
                    }
                } catch (closeError: Exception) {
                    error.addSuppressed(closeError)
                }
                throw error
            }
        }
    }
}

internal fun UsbManager.playbackDevices(): List<UsbDevice> =
    deviceList.values.filter { device ->
        device.configurations().any { configuration ->
            configuration.interfaces().any { it.audioPlayback }
        }
    }

internal suspend fun UsbManager.requestPlaybackPermission(context: Context, device: UsbDevice): Boolean {
    if (hasPermission(device)) return true
    val action = "${context.packageName}.USB_PERMISSION.${UUID.randomUUID()}"
    val result = CompletableDeferred<Boolean>()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == action) result.complete(hasPermission(device))
        }
    }
    val pending = PendingIntent.getBroadcast(
        context,
        0,
        Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
    )
    try {
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        try {
            requestPermission(device, pending)
            return result.await()
        } finally {
            context.unregisterReceiver(receiver)
        }
    } finally {
        pending.cancel()
    }
}

private fun UsbDeviceConnection.activeConfigurationId(): Int {
    val value = ByteArray(1)
    val read = controlTransfer(
        UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_STANDARD,
        GET_CONFIGURATION,
        0,
        0,
        value,
        value.size,
        1_000,
    )
    if (read != value.size) throw IOException("Unable to read the active USB configuration")
    return value[0].toUByte().toInt()
}

private suspend fun releaseConnection(connection: UsbDeviceConnection, claimed: List<UsbInterface>) {
    try {
        if (claimed.isNotEmpty()) {
            // libusb must retire its transfers before Android gives the interfaces back.
            while (!NativePlayer.usbRetired(connection.fileDescriptor)) delay(20)
        }
        claimed.asReversed().forEach(connection::releaseInterface)
    } finally {
        connection.close()
    }
}

private fun UsbDevice.configurations(): List<UsbConfiguration> =
    List(configurationCount, ::getConfiguration)

private fun UsbConfiguration.interfaces(): List<UsbInterface> =
    List(interfaceCount, ::getInterface)

private val UsbInterface.audioControl: Boolean
    get() = interfaceClass == UsbConstants.USB_CLASS_AUDIO && interfaceSubclass == AUDIO_CONTROL

private val UsbInterface.audioPlayback: Boolean
    get() = interfaceClass == UsbConstants.USB_CLASS_AUDIO && interfaceSubclass == AUDIO_STREAMING &&
        (0 until endpointCount).any { index ->
            val endpoint = getEndpoint(index)
            endpoint.direction == UsbConstants.USB_DIR_OUT && endpoint.type == UsbConstants.USB_ENDPOINT_XFER_ISOC
        }
