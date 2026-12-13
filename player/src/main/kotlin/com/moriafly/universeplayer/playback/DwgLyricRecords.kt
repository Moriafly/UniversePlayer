package com.moriafly.universeplayer.playback

import java.io.File

/** Optional native component; absence must not affect normal player startup or audio decoding. */
fun readDwgLyricRecords(file: File): ByteArray? = try {
    DwgLyricNative.read(file.absolutePath.encodeToByteArray())
} catch (_: LinkageError) {
    null
}

private object DwgLyricNative {
    init { System.loadLibrary("universe_dwg") }
    external fun read(image: ByteArray): ByteArray?
}
