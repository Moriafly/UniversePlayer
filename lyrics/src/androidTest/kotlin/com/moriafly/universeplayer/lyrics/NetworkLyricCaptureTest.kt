package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkLyricCaptureTest {
    @Test fun parsesActualCaptureRecordsAndKeepsHttpRequestSecretsOut() {
        val message = response("[00:01.25]Rain in the harbor")
        val start = frame(1000, message.copyOfRange(0, 29))
        val rest = frame(1029, message.copyOfRange(29, message.size))
        val request = frame(200, "GET / HTTP/1.1\r\nCookie: secret\r\n\r\n".encodeToByteArray(), true)
        // Deliberately out of sequence and with one exact retransmission.
        val frames = arrayOf(rest, request, start, start)
        for (type in listOf("pcap", "pcapng")) {
            val capture = if (type == "pcap") pcap(frames) else pcapng(frames)
            val line = parseLyrics(requireNotNull(readCapturedHttpLyrics(capture, type))).single()
            assertEquals(1250L, line.timeMillis)
            assertEquals("Rain in the harbor", line.text)
        }
    }

    @Test fun handlesFramedChunkedAndGzipWithoutGuessingLostBytes() {
        val body = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write("[00:03.40]A distant light".encodeToByteArray()) }
        }.toByteArray()
        val header = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\nContent-Encoding: gzip\r\n\r\n"
        val payload = header.encodeToByteArray() + "${body.size.toString(16)}\r\n".encodeToByteArray() +
            body + "\r\n0\r\n\r\n".encodeToByteArray()
        assertEquals("[00:03.40]A distant light", readCapturedHttpLyrics(pcap(arrayOf(frame(800, payload))), "pcap"))
        assertNull(readCapturedHttpLyrics(pcap(arrayOf(frame(800, payload.copyOfRange(0, 40)),
            frame(842, payload.copyOfRange(42, payload.size)))), "pcap"))
    }

    @Test fun rejectsUnrelatedPlainTextTlsTruncationAndAmbiguity() {
        assertNull(readCapturedHttpLyrics(pcap(arrayOf(frame(0, response("account details")))), "pcap"))
        assertNull(readCapturedHttpLyrics(pcap(arrayOf(frame(0, byteArrayOf(0x17, 3, 3, 0, 6, 14)))), "pcap"))
        val first = response("[00:00.00]One")
        val second = response("[00:00.00]Different")
        assertNull(readCapturedHttpLyrics(pcap(arrayOf(frame(0, first + second))), "pcap"))
        assertNull(readCapturedHttpLyrics(pcap(arrayOf(frame(0, first))).dropLast(1).toByteArray(), "pcap"))
    }

    private fun response(text: String): ByteArray {
        val body = text.encodeToByteArray()
        return "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\n\r\n".encodeToByteArray() + body
    }

    private fun frame(seq: Int, payload: ByteArray, request: Boolean = false): ByteArray {
        val packet = ByteBuffer.allocate(14 + 40 + payload.size)
        packet.position(12); packet.putShort(0x0800)
        packet.put(0x45).put(0).putShort((40 + payload.size).toShort()).putInt(0)
        packet.put(64).put(6).putShort(0)
        packet.putInt(if (request) 0xc0000208.toInt() else 0xc0000201.toInt())
        packet.putInt(if (request) 0xc0000201.toInt() else 0xc0000208.toInt())
        packet.putShort((if (request) 12345 else 80).toShort()).putShort((if (request) 80 else 12345).toShort())
        packet.putInt(seq).putInt(0).put(0x50).put(0x18).putShort(8192).putInt(0).put(payload)
        return packet.array()
    }

    private fun le(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4)
        .order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach(::putInt) }.array()

    private fun pcap(frames: Array<ByteArray>): ByteArray =
        frames.fold(le(0xa1b2c3d4.toInt(), 0x00040002, 0, 0, 65_535, 1)) { data, frame ->
            data + le(0, 0, frame.size, frame.size) + frame
        }

    private fun pcapng(frames: Array<ByteArray>): ByteArray {
        fun block(type: Int, body: ByteArray): ByteArray =
            le(type, body.size + 12) + body + le(body.size + 12)
        val section = block(0x0a0d0d0a, le(0x1a2b3c4d, 1, -1, -1))
        val interfaceDef = block(1, le(1, 65_535))
        return frames.fold(section + interfaceDef) { data, frame ->
            data + block(6, le(0, 0, 0, frame.size, frame.size) + frame + ByteArray((4 - frame.size % 4) % 4))
        }
    }
}
