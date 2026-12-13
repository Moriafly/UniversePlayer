package com.moriafly.universeplayer.playback

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.StandardOpenOption

private const val maxWimLyricBytes = 1_048_576

/**
 * Read only one checked lyric stream from a regular local WIM/ESD image.
 * Caller uses IO context and holds the source descriptor open when passing /proc/self/fd/N.
 * [scratchDirectory] must be an app-private cache directory.
 */
fun readWimLyricCandidate(file: File, scratchDirectory: File): Pair<String, ByteArray>? {
    var staged: File? = null
    return try {
        val target = Files.createTempDirectory(scratchDirectory.toPath(), "wim-lyrics-").toFile()
        staged = target
        val basename = WimLyricNative.extract(file.absolutePath, target.absolutePath) ?: return null
        if (basename.isEmpty() || basename == "." || basename == ".." ||
            basename.any { it < ' ' || it == '\u007f' || it in "/\\:" }) return null
        val member = File(target, basename).toPath()
        if (!Files.isRegularFile(member, LinkOption.NOFOLLOW_LINKS)) return null
        val options: Set<OpenOption> = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        val bytes = Files.newByteChannel(member, options).use { channel ->
            val size = channel.size()
            if (size !in 1..maxWimLyricBytes.toLong()) return null
            val output = ByteArray(size.toInt())
            val buffer = java.nio.ByteBuffer.wrap(output)
            while (buffer.hasRemaining()) if (channel.read(buffer) <= 0) return null
            if (channel.size() != size) return null
            output
        }
        basename to bytes
    } catch (_: IOException) {
        null
    } catch (_: LinkageError) {
        null
    } finally {
        // Avoid java.io.File.deleteRecursively(), which can follow symlink directories.
        staged?.let { work ->
            runCatching {
                Files.walk(work.toPath()).use { entries ->
                    entries.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            }
        }
    }
}

private object WimLyricNative {
    init {
        System.loadLibrary("universe_player_core")
    }

    external fun extract(image: String, scratch: String): String?
}
