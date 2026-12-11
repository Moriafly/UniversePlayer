package com.moriafly.universeplayer.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.moriafly.universeplayer.data.entity.Album
import com.moriafly.universeplayer.data.entity.AlbumArtist
import com.moriafly.universeplayer.data.entity.AlbumRipLog
import com.moriafly.universeplayer.data.entity.AlbumTrack
import com.moriafly.universeplayer.data.entity.Artist
import com.moriafly.universeplayer.data.entity.AudioFile
import com.moriafly.universeplayer.data.entity.AudioFileAlias
import com.moriafly.universeplayer.data.entity.Genre
import com.moriafly.universeplayer.data.entity.ListeningSession
import com.moriafly.universeplayer.data.entity.ListeningSpan
import com.moriafly.universeplayer.data.entity.RecentAudio
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.entity.TrackArtist
import com.moriafly.universeplayer.data.entity.TrackGenre
import com.moriafly.universeplayer.data.entity.TrackRedirect
import com.moriafly.universeplayer.data.entity.TrackTag
import com.moriafly.universeplayer.data.entity.TrackUserState
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistEntry
import com.moriafly.universeplayer.data.entity.PlaylistSyncLink
import com.moriafly.universeplayer.data.library.MusicLibraryDao
import com.moriafly.universeplayer.data.library.ListeningHistoryDao
import com.moriafly.universeplayer.data.playback.RecentAudioDao

@Database(
    entities = [
        RecentAudio::class,
        AudioFile::class,
        AudioFileAlias::class,
        Track::class,
        Album::class,
        Artist::class,
        Genre::class,
        AlbumTrack::class,
        TrackArtist::class,
        AlbumArtist::class,
        AlbumRipLog::class,
        TrackGenre::class,
        TrackTag::class,
        TrackUserState::class,
        TrackRedirect::class,
        Playlist::class,
        PlaylistEntry::class,
        PlaylistSyncLink::class,
        ListeningSession::class,
        ListeningSpan::class,
    ],
    version = 8,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
    ],
    exportSchema = true,
)
internal abstract class PlayerDatabase : RoomDatabase() {
    abstract fun recentAudioDao(): RecentAudioDao
    abstract fun musicLibraryDao(): MusicLibraryDao
    abstract fun listeningHistoryDao(): ListeningHistoryDao

    companion object {
        @Volatile
        private var instance: PlayerDatabase? = null

        fun getInstance(context: Context): PlayerDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context = context.applicationContext,
                klass = PlayerDatabase::class.java,
                name = PlayerStorage.active(context).databaseName,
            ).build().also { instance = it }
        }
    }
}
