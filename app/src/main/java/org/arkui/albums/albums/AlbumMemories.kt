/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.albums

import android.content.Context
import org.arkui.albums.ai.AlbumScene
import org.arkui.albums.ai.aiVersion
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal enum class AlbumTimelineFilter {
    ALL, PHOTOS, VIDEOS, FAVORITES, PICKS, BLUR, DARK, BRIGHT, DUPLICATES;

    val usesQuality get() = this in setOf(BLUR, DARK, BRIGHT, DUPLICATES)
}

internal data class AlbumMemory(
    val id: String,
    val kind: Kind,
    val date: LocalDate,
    val items: List<AlbumMedia>,
    val cover: AlbumMedia,
    val scene: AlbumScene? = null,
    val person: String? = null,
) {
    enum class Kind { ON_THIS_DAY, RECENT, TRIP, SCENE, PERSON }
}

internal data class AlbumMemories(
    val recent: List<AlbumMemory>, val trips: List<AlbumMemory>, val scenes: List<AlbumMemory>,
) {
    companion object {
        fun from(media: List<AlbumMedia>, today: LocalDate, zone: ZoneId,
            tags: Map<String, Pair<String, List<AlbumScene>>> = emptyMap()): AlbumMemories {
            val dated = media.asSequence().filter { !it.video && it.timestamp > 0 && !it.trashed }
                .filterNot { it.isScreenshot() }
                .sortedByDescending { it.timestamp }
                .groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
            val anniversary = dated.entries.asSequence().filter { (day, _) ->
                day.year < today.year && day.month == today.month && day.dayOfMonth == today.dayOfMonth
            }.take(2).map { (day, items) ->
                memory("anniversary", AlbumMemory.Kind.ON_THIS_DAY, day, items)
            }.toList()
            val anniversaryDates = anniversary.mapTo(hashSetOf()) { it.date }
            val recent = dated.entries.asSequence().filter { it.key !in anniversaryDates }
                .take(6).map { (day, items) ->
                    memory("recent", AlbumMemory.Kind.RECENT, day, items)
                }.toList()
            val trips = mutableListOf<AlbumMemory>()
            val event = mutableListOf<Map.Entry<LocalDate, List<AlbumMedia>>>()
            fun finishEvent() {
                if (event.size >= 2) {
                    val items = event.flatMap { it.value }
                    if (items.size >= 6) {
                        trips += memory("trip", AlbumMemory.Kind.TRIP, event.last().key, items)
                    }
                }
                event.clear()
            }
            for (entry in dated.entries) {
                if (event.isNotEmpty() && (ChronoUnit.DAYS.between(entry.key, event.last().key) > 1 ||
                            ChronoUnit.DAYS.between(entry.key, event.first().key) > 6)) {
                    finishEvent()
                }
                event += entry
            }
            finishEvent()
            val sceneMemories = dated.entries.asSequence().flatMap { (day, items) ->
                items.mapNotNull { photo ->
                    tags[photo.uri.toString()]?.takeIf { it.first == photo.aiVersion }
                        ?.second?.firstOrNull()?.let { it to photo }
                }.groupBy({ it.first }, { it.second }).asSequence()
                    .filter { (scene, photos) ->
                        scene !in setOf(AlbumScene.DOCUMENT, AlbumScene.RECEIPT, AlbumScene.SCREEN) &&
                            photos.size >= 3
                    }.map { (scene, photos) ->
                        memory("scene:${scene.name}", AlbumMemory.Kind.SCENE, day, photos).copy(scene = scene)
                    }
            }.take(8).toList()
            return AlbumMemories((anniversary + recent).take(6), trips.take(8), sceneMemories)
        }

        fun withPerson(id: String, name: String, items: List<AlbumMedia>, zone: ZoneId): List<AlbumMemory> =
            items.asSequence().filter { it.timestamp > 0 && !it.isScreenshot() }
                .groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
                .mapNotNull { (day, photos) ->
                    if (photos.size < 2) null else memory("people:$id", AlbumMemory.Kind.PERSON, day, photos)
                        .copy(person = name)
                }

        fun picks(media: List<AlbumMedia>): List<AlbumMedia> {
            val recent = media.asSequence().filter { !it.video && !it.trashed && it.timestamp > 0 }
                .filterNot { it.isScreenshot() }.sortedByDescending { it.timestamp }.take(250).toList()
            val zone = ZoneId.systemDefault()
            // This initial selection uses favorites and date/album diversity.
            val ranked = recent.sortedByDescending { it.favorite }
            val diverse = ranked.distinctBy {
                it.albumKey to Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate()
            }
            return (diverse + ranked).distinctBy { it.uri }.take(48)
        }

        private fun memory(prefix: String, kind: AlbumMemory.Kind, date: LocalDate,
            items: List<AlbumMedia>): AlbumMemory {
            val selected = picks(items).take(12)
            return AlbumMemory("$prefix:$date", kind, date,
                selected.sortedByDescending { it.timestamp }, selected.first())
        }

        private fun AlbumMedia.isScreenshot() =
            path.contains("screenshots", ignoreCase = true) ||
                name.startsWith("screenshot", ignoreCase = true) ||
                path.contains("截图") || path.contains("截屏")
    }
}

internal fun AlbumScene.title(context: Context): String =
    if (context.resources.configuration.locales[0].language == "zh") chinese
    else english.replaceFirstChar { it.titlecase() }
