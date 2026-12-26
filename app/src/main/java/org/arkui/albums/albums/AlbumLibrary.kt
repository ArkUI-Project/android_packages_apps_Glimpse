/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.albums

import android.app.Application
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

internal data class AlbumMedia(
    val uri: Uri,
    val volume: String,
    val name: String,
    val mimeType: String,
    val path: String,
    val bucketId: Long,
    val bucketName: String,
    val timestamp: Long,
    val size: Long,
    val duration: Long,
    val favorite: Boolean,
    val trashed: Boolean,
    val expires: Long,
    val modified: Long = 0,
) {
    val video get() = mimeType.startsWith("video/")
    val albumKey = "$volume:$path"
}

internal data class DeviceAlbum(
    val key: String,
    val name: String,
    val volume: String,
    val path: String,
    val media: List<AlbumMedia>,
    val pinned: Boolean,
    val hidden: Boolean,
    val cover: AlbumMedia?,
)

internal data class LibrarySnapshot(
    val media: List<AlbumMedia> = emptyList(),
    val loading: Boolean = true,
    val failed: Boolean = false,
)

internal enum class AlbumOperation { IDLE, RUNNING, SUCCESS, ERROR }

/** MediaStore is authoritative: trash and favorites remain visible to other gallery apps. */
class AlbumLibrary(application: Application, private val savedState: SavedStateHandle) :
    AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val preferences = application.getSharedPreferences("albums", 0)
    private val mutableSnapshot = MutableStateFlow(LibrarySnapshot())
    internal val snapshot = mutableSnapshot.asStateFlow()
    private val mutableOperation = MutableStateFlow(AlbumOperation.IDLE)
    internal val operation = mutableOperation.asStateFlow()
    private var refreshJob: Job? = null
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    internal var tab: Int
        get() = savedState["tab"] ?: 0
        set(value) { savedState["tab"] = value }
    internal var collection: String?
        get() = savedState["collection"]
        set(value) { savedState["collection"] = value }
    internal var search: String
        get() = savedState["search"] ?: ""
        set(value) { savedState["search"] = value }
    internal var sort: Int
        get() = preferences.getInt("sort", 0)
        set(value) { preferences.edit().putInt("sort", value).apply() }
    internal var columns: Int
        get() = preferences.getInt("columns", 4).coerceIn(2, 6)
        set(value) { preferences.edit().putInt("columns", value.coerceIn(2, 6)).apply() }
    internal var groupByDate: Boolean
        get() = preferences.getBoolean("group_by_date", true)
        set(value) { preferences.edit().putBoolean("group_by_date", value).apply() }
    internal var timelineFilter: AlbumTimelineFilter
        get() = AlbumTimelineFilter.entries.getOrElse(savedState.get<Int>("timeline_filter") ?: 0) {
            AlbumTimelineFilter.ALL
        }
        set(value) { savedState["timeline_filter"] = value.ordinal }
    internal var memoryId: String?
        get() = savedState["memory_id"]
        set(value) { savedState["memory_id"] = value }
    internal var personId: String?
        get() = savedState["person_id"]
        set(value) { savedState["person_id"] = value }
    internal val selection = mutableSetOf<Uri>()

    init {
        resolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, observer)
    }

    internal fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            delay(120)
            try {
                val items = withContext(Dispatchers.IO) { queryMedia() }
                if (selection.isNotEmpty()) selection.retainAll(items.mapTo(hashSetOf()) { it.uri })
                mutableSnapshot.value = LibrarySnapshot(items, loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("AlbumLibrary", "Unable to read media", e)
                // Never leave previously granted media on screen after permission is revoked.
                mutableSnapshot.value = LibrarySnapshot(loading = false, failed = true)
            }
        }
    }

    internal fun runOperation(action: suspend () -> Unit) {
        if (mutableOperation.value == AlbumOperation.RUNNING) return
        mutableOperation.value = AlbumOperation.RUNNING
        viewModelScope.launch {
            try {
                action()
                selection.clear()
                mutableOperation.value = AlbumOperation.SUCCESS
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.e("AlbumLibrary", "Media operation failed", error)
                mutableOperation.value = AlbumOperation.ERROR
            } finally {
                refresh()
            }
        }
    }

    internal fun consumeOperation() { mutableOperation.value = AlbumOperation.IDLE }

    internal suspend fun currentMedia() = withContext(Dispatchers.IO) { queryMedia() }

    private suspend fun queryMedia(): List<AlbumMedia> {
        val columns = arrayOf(
            "_id", "volume_name", "_display_name", "mime_type", "relative_path", "bucket_id",
            "bucket_display_name", "datetaken", "date_modified", "_size", "duration",
            "is_favorite", "is_trashed", "date_expires",
        )
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "media_type IN (1, 3)")
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "date_modified DESC, _id DESC")
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
        }
        return buildList {
            val cursor = resolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), columns, args, null
            ) ?: throw IOException("MediaStore returned no cursor")
            cursor.use {
                while (it.moveToNext()) {
                    coroutineContext.ensureActive()
                    val mime = it.getString(3) ?: continue
                    val volume = it.getString(1) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                    val base = if (mime.startsWith("video/")) {
                        MediaStore.Video.Media.getContentUri(volume)
                    } else {
                        MediaStore.Images.Media.getContentUri(volume)
                    }
                    add(AlbumMedia(
                        uri = ContentUris.withAppendedId(base, it.getLong(0)),
                        volume = volume,
                        name = it.getString(2).orEmpty(),
                        mimeType = mime,
                        path = it.getString(4).orEmpty(),
                        bucketId = it.getLong(5),
                        bucketName = it.getString(6).orEmpty(),
                        timestamp = it.getLong(7).takeIf { time -> time > 0 }
                            ?: (it.getLong(8) * 1000),
                        size = it.getLong(9),
                        duration = it.getLong(10),
                        favorite = it.getInt(11) != 0,
                        trashed = it.getInt(12) != 0,
                        expires = it.getLong(13) * 1000,
                        modified = it.getLong(8) * 1000,
                    ))
                }
            }
        }
    }

    internal fun albums(items: List<AlbumMedia>): List<DeviceAlbum> {
        val pinned = preferences.getStringSet("pinned", emptySet()).orEmpty()
        val hidden = preferences.getStringSet("hidden", emptySet()).orEmpty()
        val groups = items.asSequence().filterNot { it.trashed }.groupBy { it.albumKey }
        val result = groups.mapTo(ArrayList<DeviceAlbum>(groups.size)) { (key, media) ->
            val first = media.first()
            val coverUri = preferences.getString("cover:$key", null)
            DeviceAlbum(key, first.bucketName.ifBlank { first.path.trimEnd('/') }, first.volume,
                first.path, media, key in pinned, key in hidden,
                coverUri?.let { uri -> media.find { it.uri.toString() == uri } } ?: first)
        }
        preferences.getStringSet("created", emptySet()).orEmpty().forEach { path ->
            val key = "${MediaStore.VOLUME_EXTERNAL_PRIMARY}:$path"
            if (key !in groups) {
                result.add(DeviceAlbum(key, path.trimEnd('/').substringAfterLast('/'),
                    MediaStore.VOLUME_EXTERNAL_PRIMARY, path, emptyList(), key in pinned,
                    key in hidden, null))
            }
        }
        val comparator = when (val order = sort) {
            2 -> compareBy<DeviceAlbum> { it.name.lowercase() }
            3 -> compareByDescending<DeviceAlbum> { it.media.size }
            else -> {
                // MediaStore returns modification order, not capture order. Scan each
                // album once instead of walking all its photos on every comparison.
                val times = groups.mapValues { (_, media) ->
                    if (order == 1) media.minOf { it.timestamp } else media.maxOf { it.timestamp }
                }
                if (order == 1) compareBy<DeviceAlbum> { times[it.key] ?: 0L }
                else compareByDescending<DeviceAlbum> { times[it.key] ?: Long.MAX_VALUE }
            }
        }
        result.sortWith(compareByDescending<DeviceAlbum> { it.pinned }.then(comparator))
        return result
    }

    internal fun hiddenBucketIds(items: List<AlbumMedia>): Set<String> {
        val hidden = preferences.getStringSet("hidden", emptySet()).orEmpty()
        if (hidden.isEmpty()) return emptySet()
        return items.asSequence().filter { !it.trashed && it.albumKey in hidden }
            .mapTo(hashSetOf()) { it.bucketId.toString() }
    }

    internal fun visibleMedia(items: List<AlbumMedia>, searchQuery: String = search,
        collectionKey: String? = collection): List<AlbumMedia> {
        val hidden = preferences.getStringSet("hidden", emptySet()).orEmpty()
        val query = searchQuery.trim()
        val dateFormat = if (query.isNotEmpty() && query.all { it in '0'..'9' || it == '-' }) {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
        } else null
        val result = items.filterTo(ArrayList<AlbumMedia>()) { media ->
            val inCollection = when (collectionKey) {
                TRASH -> media.trashed
                FAVORITES -> !media.trashed && media.favorite && media.albumKey !in hidden
                VIDEOS -> !media.trashed && media.video && media.albumKey !in hidden
                else -> !media.trashed && (collectionKey?.let { it == media.albumKey }
                    ?: (media.albumKey !in hidden))
            }
            inCollection && (query.isEmpty() || media.name.contains(query, true)
                || media.bucketName.contains(query, true) ||
                dateFormat?.format(java.util.Date(media.timestamp))?.contains(query) == true)
        }
        when (sort) {
            1 -> result.sortWith(compareBy<AlbumMedia> { it.timestamp }.thenBy { it.uri.toString() })
            2 -> result.sortBy { it.name.lowercase() }
            3 -> result.sortByDescending { it.size }
            else -> result.sortWith(compareByDescending<AlbumMedia> { it.timestamp }
                .thenBy { it.uri.toString() })
        }
        return result
    }

    internal fun toggleAlbumFlag(flag: String, key: String) {
        require(flag == "pinned" || flag == "hidden")
        val values = preferences.getStringSet(flag, emptySet()).orEmpty().toMutableSet()
        if (!values.add(key)) values.remove(key)
        preferences.edit().putStringSet(flag, values).apply()
        if (flag == "hidden") refresh()
    }

    internal fun setCover(key: String, uri: Uri) {
        preferences.edit().putString("cover:$key", uri.toString()).apply()
    }

    internal fun removeEmptyAlbum(album: DeviceAlbum) {
        if (album.media.isNotEmpty()) return
        val paths = preferences.getStringSet("created", emptySet()).orEmpty().toMutableSet()
        paths.remove(album.path)
        preferences.edit().putStringSet("created", paths)
            .putStringSet("pinned", preferences.getStringSet("pinned", emptySet()).orEmpty() - album.key)
            .putStringSet("hidden", preferences.getStringSet("hidden", emptySet()).orEmpty() - album.key)
            .remove("cover:${album.key}").apply()
    }

    internal fun createAlbum(name: String): Boolean {
        if (!validName(name)) return false
        val paths = preferences.getStringSet("created", emptySet()).orEmpty().toMutableSet()
        val path = "Pictures/$name/"
        if (albums(snapshot.value.media).any { it.path.equals(path, true) }) return false
        paths.add(path)
        preferences.edit().putStringSet("created", paths).apply()
        return true
    }

    internal suspend fun copy(items: List<AlbumMedia>, album: DeviceAlbum) =
        withContext(Dispatchers.IO) {
            var completed = 0
            for (media in items) {
                coroutineContext.ensureActive()
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, media.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, media.mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, album.path)
                    put(MediaStore.MediaColumns.DATE_TAKEN, media.timestamp)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val base = if (media.video) MediaStore.Video.Media.getContentUri(album.volume)
                    else MediaStore.Images.Media.getContentUri(album.volume)
                val uri = resolver.insert(base, values) ?: throw IOException("Cannot create media")
                try {
                    val input = resolver.openInputStream(media.uri) ?: throw IOException("Cannot read media")
                    input.use { source ->
                        val output = resolver.openOutputStream(uri) ?: throw IOException("Cannot write media")
                        output.use { source.copyTo(it) }
                    }
                    check(resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null) == 1)
                    completed++
                } catch (error: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw error
                }
            }
            completed
        }

    internal suspend fun move(items: List<AlbumMedia>, album: DeviceAlbum) =
        withContext(Dispatchers.IO) {
            require(items.all { it.volume == album.volume })
            var completed = 0
            for (media in items) {
                coroutineContext.ensureActive()
                if (media.path == album.path) continue
                val updated = resolver.update(media.uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, album.path)
                }, null, null)
                if (updated != 1) throw IOException("Cannot move media")
                completed++
            }
            completed
        }

    internal suspend fun rename(media: AlbumMedia, name: String) = withContext(Dispatchers.IO) {
        require(validName(name))
        check(resolver.update(media.uri, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        }, null, null) == 1)
    }

    override fun onCleared() {
        resolver.unregisterContentObserver(observer)
        super.onCleared()
    }

    companion object {
        internal const val FAVORITES = "@favorites"
        internal const val VIDEOS = "@videos"
        internal const val TRASH = "@trash"
        internal fun validName(name: String) = name.isNotBlank() && name != "." && name != ".."
            && name.length <= 100 && name.none { it in "/\\:\u0000" || it.isISOControl() }
    }
}
