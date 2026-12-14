/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.localmusic

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Music files stored on the phone itself, read through MediaStore.
 *
 * Device songs use the `local_` id prefix that the player already treats as offline-only, so they never
 * touch YouTube resolution, radio, SponsorBlock or remote history, and they play from their content URI.
 */
object DeviceMusic {
    const val COLLECTION_TYPE = "device"
    const val ID_PREFIX = "local_device_"
    private const val TAG = "DeviceMusic"
    private const val PROFILE_ID = "device-media-store"
    private val ALBUM_ART_URI: Uri = Uri.parse("content://media/external/audio/albumart")

    private val scanLock = Mutex()
    private val mutableSongs = MutableStateFlow<List<SongItem>?>(null)

    /** Last scan result, or null before the first scan. */
    val songs: StateFlow<List<SongItem>?> = mutableSongs.asStateFlow()

    val permission: String
        get() =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun isDeviceSong(id: String): Boolean = id.startsWith(ID_PREFIX)

    private fun mediaId(songId: String): Long? = songId.removePrefix(ID_PREFIX).toLongOrNull()

    private fun audioUri(mediaId: Long): Uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)

    /** Returns cached songs, scanning once if nothing has been scanned yet. */
    suspend fun load(context: Context): List<SongItem> = songs.value ?: scan(context)

    suspend fun scan(context: Context): List<SongItem> =
        scanLock.withLock {
            withContext(Dispatchers.IO) {
                val result =
                    if (hasPermission(context)) {
                        runCatching { query(context.applicationContext) }
                            .onFailure { Timber.tag(TAG).w(it, "Device music scan failed") }
                            .getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                mutableSongs.value = result
                result
            }
        }

    private fun query(context: Context): List<SongItem> {
        val projection =
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.TRACK,
                MediaStore.Audio.Media.DATE_ADDED,
            )
        val songs = mutableListOf<SongItem>()
        val cursor =
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
            ) ?: return songs
        try {
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val displayNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val yearColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val trackColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val title =
                    cursor.getString(titleColumn)?.takeIf { it.isNotBlank() }
                        ?: cursor.getString(displayNameColumn)?.substringBeforeLast('.')
                if (title.isNullOrBlank()) continue
                val artist = cursor.getString(artistColumn)?.knownTag()
                val album = cursor.getString(albumColumn)?.knownTag()
                val albumId = if (cursor.isNull(albumIdColumn)) null else cursor.getLong(albumIdColumn)
                val durationMs = if (cursor.isNull(durationColumn)) 0L else cursor.getLong(durationColumn)
                val track = if (cursor.isNull(trackColumn)) 0 else cursor.getInt(trackColumn)
                songs +=
                    SongItem(
                        id = "$ID_PREFIX$id",
                        title = title,
                        thumbnail = albumId?.let { ContentUris.withAppendedId(ALBUM_ART_URI, it).toString() },
                        artists =
                            artist
                                ?.split(ARTIST_SEPARATORS)
                                ?.map { ArtistTiny(id = null, name = it.trim()) }
                                ?.filter { it.name.isNotEmpty() }
                                .orEmpty(),
                        album = album?.let { AlbumTiny(id = null, name = it) },
                        duration = (durationMs / 1000L).takeIf { it > 0L },
                        isLocal = true,
                        year = if (cursor.isNull(yearColumn)) null else cursor.getInt(yearColumn).takeIf { it > 0 },
                        // MediaStore packs disc number into the thousands place.
                        trackNumber = (track % 1000).takeIf { it > 0 },
                        libraryAddedAt = if (cursor.isNull(dateAddedColumn)) null else cursor.getLong(dateAddedColumn) * 1000L,
                    )
            }
        } finally {
            cursor.close()
        }
        return songs
    }

    /** Playback straight from the file on the phone; works with no network at all. */
    fun playbackResource(
        context: Context,
        song: SongItem,
    ): PlaybackResource? {
        if (!isDeviceSong(song.id)) return null
        val mediaId = mediaId(song.id) ?: return null
        val uri = audioUri(mediaId)
        var size: Long? = null
        var mimeType: String? = null
        runCatching {
            context.contentResolver
                .query(
                    uri,
                    arrayOf(MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.MIME_TYPE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return null
                    size = cursor.getLong(0).takeIf { it > 0L }
                    mimeType = cursor.getString(1)
                } ?: return null
        }.onFailure {
            Timber.tag(TAG).w(it, "Device song %s is not readable", song.id)
            return null
        }
        return PlaybackResource(
            videoId = song.id,
            url = uri.toString(),
            headers = emptyMap(),
            loudnessDb = null,
            expiresAt = null,
            contentLengthBytes = size,
            mimeType = mimeType,
            durationSeconds = song.duration,
            clientName = "local",
            profileId = PROFILE_ID,
            requireBoundedRange = false,
            allowPlaybackTrackingFallback = false,
        )
    }

    // Only split on separators taggers use for multiple artists; keeps names like "AC/DC" whole.
    private val ARTIST_SEPARATORS = Regex("\\s*;\\s*|\\s+/\\s+")

    private fun String.knownTag(): String? = takeIf { it.isNotBlank() && it != MediaStore.UNKNOWN_STRING }
}
