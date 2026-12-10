package com.moriafly.universeplayer.data.library

import com.moriafly.universeplayer.data.entity.Album
import com.moriafly.universeplayer.data.entity.Artist
import com.moriafly.universeplayer.data.entity.AudioFile
import com.moriafly.universeplayer.data.entity.Genre
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.metadata.AlbumTags
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import com.moriafly.universeplayer.data.metadata.ArtistDetails
import com.moriafly.universeplayer.data.metadata.AudioFileDetails
import com.moriafly.universeplayer.data.metadata.AudioFormat
import com.moriafly.universeplayer.data.metadata.GenreDetails
import com.moriafly.universeplayer.data.metadata.ReplayGain
import com.moriafly.universeplayer.data.metadata.TrackTags
import java.util.UUID

/**
 * @property identityKey 带来源命名空间的稳定艺术家标识
 * @property name 艺术家的标准显示名
 * @property creditedName 当前曲目或发行版使用的署名
 */
internal data class ArtistCredit(
    val identityKey: String,
    val name: String,
    val creditedName: String,
    val role: ArtistCreditRole,
    val instrument: String,
    val joinPhrase: String,
    val details: ArtistDetails,
) {
    init {
        require(identityKey.isNotBlank())
        require(name.isNotBlank())
        require(creditedName.isNotBlank())
    }

    fun toArtist(id: UUID): Artist = Artist(
        id = id,
        identityKey = identityKey,
        name = name,
        sortName = details.sortName,
        nativeName = details.nativeName,
        artistType = details.artistType,
        disambiguation = details.disambiguation,
        biography = details.biography,
        countryCode = details.countryCode,
        area = details.area,
        beginDate = details.beginDate,
        endDate = details.endDate,
        beginArea = details.beginArea,
        endArea = details.endArea,
        officialWebsite = details.officialWebsite,
        artworkUri = details.artworkUri,
        musicBrainzArtistId = details.musicBrainzArtistId,
        discogsArtistId = details.discogsArtistId,
        wikidataId = details.wikidataId,
    )
}

/**
 * @property identityKey 带来源命名空间的发行版标识
 * @property releaseYear 发行年份，0 表示未知
 * @property artists 该发行版的完整有序署名
 */
internal data class AlbumMetadata(
    val identityKey: String,
    val title: String,
    val releaseYear: Int,
    val artists: List<ArtistCredit>,
    val tags: AlbumTags,
    val replayGain: ReplayGain,
) {
    init {
        require(identityKey.isNotBlank())
        require(title.isNotBlank())
        require(releaseYear >= 0)
    }

    fun toAlbum(id: UUID): Album = Album(
        id = id,
        identityKey = identityKey,
        title = title,
        releaseYear = releaseYear,
        sortTitle = tags.sortTitle,
        subtitle = tags.subtitle,
        edition = tags.edition,
        releaseDate = tags.releaseDate,
        originalReleaseDate = tags.originalReleaseDate,
        releaseCountryCode = tags.releaseCountryCode,
        releaseType = tags.releaseType,
        releaseStatus = tags.releaseStatus,
        label = tags.label,
        catalogNumber = tags.catalogNumber,
        barcode = tags.barcode,
        mediumFormat = tags.mediumFormat,
        packaging = tags.packaging,
        discTotal = tags.discTotal,
        trackTotal = tags.trackTotal,
        compilation = tags.compilation,
        copyright = tags.copyright,
        phonogramCopyright = tags.phonogramCopyright,
        description = tags.description,
        artworkUri = tags.artworkUri,
        musicBrainzReleaseId = tags.musicBrainzReleaseId,
        musicBrainzReleaseGroupId = tags.musicBrainzReleaseGroupId,
        discogsReleaseId = tags.discogsReleaseId,
        hasReplayGain = replayGain.hasGain,
        replayGainDb = replayGain.gainDb,
        hasReplayGainPeak = replayGain.hasPeak,
        replayGainPeak = replayGain.peak,
        hasR128Gain = replayGain.hasR128Gain,
        r128GainQ8 = replayGain.r128GainQ8,
    )
}

internal data class TrackAlbumPlacement(
    val album: AlbumMetadata,
    val discNumber: Int,
    val trackNumber: Int,
    val printedTrackNumber: String,
    val discTitle: String,
) {
    init {
        require(discNumber >= 0)
        require(trackNumber >= 0)
    }
}

internal data class GenreMetadata(
    val name: String,
    val details: GenreDetails,
) {
    fun toGenre(
        id: UUID,
        normalizedName: String,
        displayName: String,
    ): Genre = Genre(
        id = id,
        normalizedName = normalizedName,
        name = displayName,
        displaySortName = details.displaySortName,
        description = details.description,
        musicBrainzGenreId = details.musicBrainzGenreId,
        wikidataId = details.wikidataId,
    )
}

internal data class TrackTagValue(
    val namespace: String,
    val name: String,
    val value: String,
) {
    init {
        require(namespace.isNotBlank())
        require(name.isNotBlank())
    }
}

/**
 * @property audioUri 来源适配器提供的稳定 URI
 * @property sourceStreamIndex 按文件中音频流的顺序计数，0 为第一条音频流
 * @property startPositionMillis 曲目在文件内的起始位置，单位为毫秒
 * @property durationMillis 曲目的时长，单位为毫秒，0 表示未知
 * @property albumPlacement 该曲目在发行版中的位置，缺少关联时为空
 */
internal data class TrackMetadata(
    val audioUri: String,
    val title: String,
    val sourceStreamIndex: Int,
    val startPositionMillis: Long,
    val durationMillis: Long,
    val fileDetails: AudioFileDetails,
    val audioFormat: AudioFormat,
    val tags: TrackTags,
    val replayGain: ReplayGain,
    val albumPlacement: TrackAlbumPlacement?,
    val artists: List<ArtistCredit>,
    val genres: List<GenreMetadata>,
    val rawTags: List<TrackTagValue>,
) {
    init {
        require(audioUri.isNotBlank())
        require(title.isNotBlank())
        require(sourceStreamIndex >= 0)
        require(startPositionMillis >= 0)
        require(durationMillis >= 0)
    }

    fun toAudioFile(id: UUID): AudioFile = AudioFile(
        id = id,
        uri = audioUri,
        displayName = fileDetails.displayName,
        relativePath = fileDetails.relativePath,
        sourceAuthority = fileDetails.sourceAuthority,
        volumeName = fileDetails.volumeName,
        documentId = fileDetails.documentId,
        mimeType = fileDetails.mimeType,
        containerFormat = fileDetails.containerFormat,
        tagFormat = fileDetails.tagFormat,
        tagEncoding = fileDetails.tagEncoding,
        sizeBytes = fileDetails.sizeBytes,
        createdAtEpochMillis = fileDetails.createdAtEpochMillis,
        modifiedAtEpochMillis = fileDetails.modifiedAtEpochMillis,
        scannedAtEpochMillis = fileDetails.scannedAtEpochMillis,
        contentSha256 = fileDetails.contentSha256,
        eTag = fileDetails.eTag,
    )

    fun toTrack(
        id: UUID,
        audioFileId: UUID,
        addedAtEpochMillis: Long,
    ): Track = Track(
        id = id,
        audioFileId = audioFileId,
        title = title,
        sourceStreamIndex = sourceStreamIndex,
        startPositionMillis = startPositionMillis,
        durationMillis = durationMillis,
        addedAtEpochMillis = addedAtEpochMillis,
        codecName = audioFormat.codecName,
        codecProfile = audioFormat.codecProfile,
        sampleFormat = audioFormat.sampleFormat,
        compression = audioFormat.compression,
        sampleRateHz = audioFormat.sampleRateHz,
        channelCount = audioFormat.channelCount,
        channelLayout = audioFormat.channelLayout,
        bitsPerSample = audioFormat.bitsPerSample,
        bitRateBps = audioFormat.bitRateBps,
        totalSamples = audioFormat.totalSamples,
        encoder = audioFormat.encoder,
        sortTitle = tags.sortTitle,
        subtitle = tags.subtitle,
        versionName = tags.versionName,
        workTitle = tags.workTitle,
        movementTitle = tags.movementTitle,
        movementNumber = tags.movementNumber,
        movementCount = tags.movementCount,
        grouping = tags.grouping,
        mood = tags.mood,
        languageCode = tags.languageCode,
        recordingDate = tags.recordingDate,
        originalReleaseDate = tags.originalReleaseDate,
        explicitContent = tags.explicitContent,
        lyrics = tags.lyrics,
        synchronizedLyrics = tags.synchronizedLyrics,
        comment = tags.comment,
        description = tags.description,
        tempoBpm = tags.tempoBpm,
        musicalKey = tags.musicalKey,
        isrc = tags.isrc,
        musicBrainzTrackId = tags.musicBrainzTrackId,
        musicBrainzRecordingId = tags.musicBrainzRecordingId,
        musicBrainzWorkId = tags.musicBrainzWorkId,
        acoustId = tags.acoustId,
        chromaprint = tags.chromaprint,
        copyright = tags.copyright,
        artworkUri = tags.artworkUri,
        hasReplayGain = replayGain.hasGain,
        replayGainDb = replayGain.gainDb,
        hasReplayGainPeak = replayGain.hasPeak,
        replayGainPeak = replayGain.peak,
        hasR128Gain = replayGain.hasR128Gain,
        r128GainQ8 = replayGain.r128GainQ8,
    )
}
