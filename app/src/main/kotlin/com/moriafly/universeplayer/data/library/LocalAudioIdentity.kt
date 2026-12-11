package com.moriafly.universeplayer.data.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.nio.ByteBuffer
import java.security.MessageDigest

internal const val UnavailableAudioPrefix = "universe-library:"

internal class LocalAudioIdentity(private val context: Context) {
    private val resolver = context.contentResolver

    fun aliasesFor(uri: Uri): List<String> = buildList {
        if (DocumentsContract.isDocumentUri(context, uri)) {
            add(uri.toString())
            val authority = checkNotNull(uri.authority)
            val documentId = DocumentsContract.getDocumentId(uri)
            add(DocumentsContract.buildDocumentUri(authority, documentId).toString())
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.let { mediaUri ->
                canonicalMediaAlias(mediaUri)?.let(::add)
            }
        } else if (uri.authority == MediaStore.AUTHORITY) {
            add(canonicalMediaAlias(uri) ?: uri.toString())
        } else {
            add(uri.toString())
        }
    }.distinct()

    fun canRead(uri: Uri): Boolean =
        runCatching { resolver.openFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)

    /** A portable signature over the byte length and three regions of a seekable audio file. */
    fun reconnectSignature(uri: Uri): String? = runCatching {
        resolver.openAssetFileDescriptor(uri, "r")?.use { document ->
            val length = document.length
            if (length <= 0L) return@use null
            val blockSize = minOf(length, 16_384L).toInt()
            val end = length - blockSize
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(length).array())
            document.createInputStream().use reading@ { input ->
                val channel = input.channel
                val block = ByteBuffer.allocate(blockSize)
                for (offset in listOf(0L, end / 2, end).distinct()) {
                    block.clear()
                    channel.position(document.startOffset + offset)
                    while (block.hasRemaining()) {
                        if (channel.read(block) <= 0) return@reading null
                    }
                    digest.update(block.array())
                }
                digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            }
        }
    }.getOrNull()

    private fun canonicalMediaAlias(uri: Uri): String? {
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        val pathVolume = runCatching { MediaStore.getVolumeName(uri) }.getOrNull() ?: return null
        val volume = (if (pathVolume == MediaStore.VOLUME_EXTERNAL) {
            runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.VOLUME_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        } else pathVolume) ?: return null
        val version = runCatching { MediaStore.getVersion(context, volume) }.getOrNull() ?: return null
        return ContentUris.withAppendedId(MediaStore.Files.getContentUri(volume), id)
            .buildUpon().appendQueryParameter("catalog", version).build().toString()
    }
}
