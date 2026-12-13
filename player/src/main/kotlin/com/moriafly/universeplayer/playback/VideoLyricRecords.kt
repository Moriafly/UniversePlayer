package com.moriafly.universeplayer.playback

import java.io.File

/** Reads one embedded text-caption stream from a local, seekable video within import limits. */
fun readVideoLyricRecords(file: File): ByteArray? = try {
    VideoLyricNative.read(file.absolutePath)
} catch (_: java.io.IOException) {
    null
} catch (_: LinkageError) {
    null
}

private object VideoLyricNative {
    init { System.loadLibrary("universe_player_core") }
    external fun read(path: String): ByteArray?
}
