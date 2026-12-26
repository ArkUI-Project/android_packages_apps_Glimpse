/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.albums

import android.content.Intent
import android.os.Bundle
import android.net.Uri
import org.arkui.albums.ext.isSameMediaItem
import org.arkui.albums.models.Media
import org.arkui.albums.models.MediaType
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/** Keeps the viewer in the same filtered, ordered collection without a large Binder payload. */
class AlbumReviewFilter private constructor(
    private val order: Map<String, Int>?,
    private val hiddenBuckets: Set<String>,
    private val query: String,
    private val sort: Int,
    private val type: Int,
    private val sessionRequired: Boolean,
    private val selectedUri: Uri?,
) {
    fun apply(media: List<Media>): List<Media> {
        if (order == null && sessionRequired) {
            return media.filter { it.uri.isSameMediaItem(selectedUri) }
        }
        val dates = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val filtered = media.filter { item ->
            val id = item.uri.lastPathSegment
            if (order != null) id in order else {
                item.albumUri.lastPathSegment !in hiddenBuckets &&
                    (type != 1 || item.mediaType == MediaType.IMAGE) &&
                    (type != 2 || item.mediaType == MediaType.VIDEO) &&
                    (query.isBlank() || item.displayName.orEmpty().contains(query, true) ||
                        item.albumName.orEmpty().contains(query, true) ||
                        dates.format(item.dateModified).contains(query))
            }
        }
        return when {
            order != null -> filtered.sortedBy { order[it.uri.lastPathSegment] }
            sort == 1 -> filtered.sortedBy { it.dateModified }
            sort == 2 -> filtered.sortedBy { it.displayName.orEmpty().lowercase() }
            sort == 3 -> filtered.sortedByDescending { it.sizeBytes }
            else -> filtered.sortedByDescending { it.dateModified }
        }
    }

    companion object {
        private const val KEY = "org.arkui.albums.albums.review"
        private val sessions = linkedMapOf<String, Map<String, Int>>()

        @Synchronized
        internal fun extras(media: List<AlbumMedia>, hidden: Set<String>, query: String, sort: Int,
            type: Int, sessionRequired: Boolean, selectedUri: Uri): Bundle {
            val token = UUID.randomUUID().toString()
            val order = HashMap<String, Int>(media.size)
            media.forEachIndexed { index, item -> order[requireNotNull(item.uri.lastPathSegment)] = index }
            sessions[token] = order
            while (sessions.size > 3) sessions.remove(sessions.keys.first())
            return Bundle().apply {
                putString(KEY, token)
                putStringArrayList("$KEY.hidden", ArrayList(hidden))
                putString("$KEY.query", query)
                putInt("$KEY.sort", sort)
                putInt("$KEY.type", type)
                putBoolean("$KEY.sessionRequired", sessionRequired)
                putString("$KEY.selectedUri", selectedUri.toString())
            }
        }

        @Synchronized
        internal fun fromIntent(intent: Intent): AlbumReviewFilter? {
            val token = intent.getStringExtra(KEY) ?: return null
            return AlbumReviewFilter(sessions[token],
                intent.getStringArrayListExtra("$KEY.hidden").orEmpty().toSet(),
                intent.getStringExtra("$KEY.query").orEmpty(),
                intent.getIntExtra("$KEY.sort", 0), intent.getIntExtra("$KEY.type", 0),
                intent.getBooleanExtra("$KEY.sessionRequired", false),
                intent.getStringExtra("$KEY.selectedUri")?.let(Uri::parse))
        }

        @Synchronized
        internal fun release(intent: Intent) { intent.getStringExtra(KEY)?.let { sessions.remove(it) } }
    }
}
