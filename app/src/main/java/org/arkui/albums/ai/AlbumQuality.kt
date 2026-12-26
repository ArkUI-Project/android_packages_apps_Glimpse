/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import android.graphics.Bitmap
import org.arkui.albums.albums.AlbumMedia
import kotlin.math.abs

internal data class AlbumQuality(val flags: Int, val hash: Long?, val tone: Int, val aspect: Float) {
    companion object {
        const val BLUR = 1
        const val DARK = 2
        const val BRIGHT = 4

        fun inspect(image: Bitmap): AlbumQuality {
            val thumb = Bitmap.createScaledBitmap(image, 96, 96, true)
            val pixels = IntArray(96 * 96)
            try {
                thumb.getPixels(pixels, 0, 96, 0, 0, 96, 96)
            } finally {
                if (thumb !== image) thumb.recycle()
            }
            val gray = IntArray(pixels.size) { i ->
                val pixel = pixels[i]
                ((pixel shr 16 and 255) * 77 + (pixel shr 8 and 255) * 150 + (pixel and 255) * 29) shr 8
            }
            val mean = gray.average()
            val darkFraction = gray.count { it < 22 }.toDouble() / gray.size
            val brightFraction = gray.count { it > 242 }.toDouble() / gray.size
            var laplacianSum = 0.0
            var squaredSum = 0.0
            for (y in 1 until 95) for (x in 1 until 95) {
                val i = y * 96 + x
                val value = 4 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - 96] - gray[i + 96]
                laplacianSum += value
                squaredSum += value * value
            }
            val laplacianMean = laplacianSum / (94 * 94)
            val variance = squaredSum / (94 * 94) - laplacianMean * laplacianMean
            var flags = 0
            if (variance < 38.0) flags = flags or BLUR
            if (mean < 42 && darkFraction > .47) flags = flags or DARK
            if (mean > 218 && brightFraction > .52) flags = flags or BRIGHT

            // Use a smoothed 9×8 thumbnail for a difference hash.
            var hash = 0L
            for (y in 0 until 8) for (x in 0 until 8) {
                fun average(column: Int): Int {
                    var sum = 0
                    for (row in y * 12 until (y + 1) * 12) {
                        for (i in column * 10 until (column + 1) * 10) sum += gray[row * 96 + i]
                    }
                    return sum
                }
                if (average(x) > average(x + 1)) hash = hash or (1L shl (y * 8 + x))
            }
            val bits = java.lang.Long.bitCount(hash)
            return AlbumQuality(flags, hash.takeIf { bits in 8..56 }, mean.toInt(),
                image.width.toFloat() / image.height)
        }

        fun duplicates(media: List<AlbumMedia>, records: Map<String, AlbumQuality>): Set<String> {
            val buckets = HashMap<Int, ArrayDeque<Pair<String, AlbumQuality>>>()
            val result = HashSet<String>()
            for (photo in media) {
                val id = photo.uri.toString()
                val item = records[id] ?: continue
                val hash = item.hash ?: continue
                fun bucket(part: Int): Int = (part shl 11) or ((hash ushr (part * 11)).toInt() and 2047)
                val compared = HashSet<String>()
                // At distance ≤5, at least one of the six segments is an exact match.
                for (part in 0 until 6) {
                    val entries = buckets.getOrPut(bucket(part)) { ArrayDeque() }
                    for ((previous, candidate) in entries) {
                        if (!compared.add(previous) || abs(candidate.tone - item.tone) > 15 ||
                            abs(candidate.aspect / item.aspect - 1f) > .06f) continue
                        val candidateHash = candidate.hash ?: continue
                        if (java.lang.Long.bitCount(candidateHash xor hash) <= 5) {
                            result.add(previous)
                            result.add(id)
                        }
                    }
                    if (entries.size >= 128) entries.removeFirst()
                    entries.addLast(id to item)
                }
            }
            return result
        }
    }
}
