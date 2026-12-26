/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import android.graphics.Bitmap
import android.graphics.Rect
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class AlbumTextLine(
    val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float,
) {
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
    val area get() = (right - left) * (bottom - top)
}

internal class AlbumOcr(directory: File) {
    private val detector = AlbumOnnx(directory.resolve("ch_PP-OCRv4_det_infer.onnx"))
    private val recognizer = AlbumOnnx(directory.resolve("ch_PP-OCRv4_rec_infer.onnx"))
    private val alphabet = directory.resolve("ppocr_keys_v1.txt").readLines()

    fun read(image: Bitmap): List<AlbumTextLine> {
        val scale = minOf(1f, 960f / maxOf(image.width, image.height))
        val width = ((image.width * scale / 32).roundToInt().coerceAtLeast(1)) * 32
        val height = ((image.height * scale / 32).roundToInt().coerceAtLeast(1)) * 32
        val data = image.channels(width, height, width, IMAGE_MEAN, IMAGE_DEVIATION)
        val output = detector.floats(data, 1, 3, height.toLong(), width.toLong())
        val mapWidth = output.dimensions.last().toInt()
        val mapHeight = output.dimensions[output.dimensions.lastIndex - 1].toInt()
        return textRegions(output.values, mapWidth, mapHeight).mapNotNull { box ->
            val left = (box.left * image.width.toFloat() / mapWidth).toInt()
            val top = (box.top * image.height.toFloat() / mapHeight).toInt()
            val right = ceil(box.right * image.width.toFloat() / mapWidth).toInt().coerceAtMost(image.width)
            val bottom = ceil(box.bottom * image.height.toFloat() / mapHeight).toInt().coerceAtMost(image.height)
            if (right <= left || bottom <= top) return@mapNotNull null
            val crop = Bitmap.createBitmap(image, left, top, right - left, bottom - top)
            val text = try { recognize(crop) } finally { if (crop !== image) crop.recycle() }
            if (text.isBlank()) return@mapNotNull null
            AlbumTextLine(text, left.toFloat() / image.width, top.toFloat() / image.height,
                right.toFloat() / image.width, bottom.toFloat() / image.height)
        }
    }

    private fun recognize(image: Bitmap): String {
        val contentWidth = (image.width * 48f / image.height).roundToInt().coerceIn(1, 960)
        val tensorWidth = maxOf(320, contentWidth)
        val data = image.channels(contentWidth, 48, tensorWidth, HALF, HALF)
        val result = recognizer.floats(data, 1, 3, 48, tensorWidth.toLong())
        val classes = result.dimensions.last().toInt()
        if (classes !in (alphabet.size + 1)..(alphabet.size + 2)) return ""
        return buildString {
            var previous = 0
            for (start in result.values.indices step classes) {
                var best = 0
                for (label in 1 until classes) {
                    if (result.values[start + label] > result.values[start + best]) best = label
                }
                if (best != previous && best > 0) {
                    append(alphabet.getOrElse(best - 1) { " " })
                }
                previous = best
            }
        }.trim()
    }

    private fun textRegions(scores: FloatArray, width: Int, height: Int): List<Rect> {
        require(scores.size == width * height)
        val visited = BooleanArray(scores.size)
        val queue = IntArray(scores.size)
        val boxes = ArrayList<Rect>()
        for (origin in scores.indices) {
            if (visited[origin] || scores[origin] < .30f) continue
            var head = 0
            var tail = 1
            queue[0] = origin
            visited[origin] = true
            val bounds = Rect(origin % width, origin / width, origin % width + 1, origin / width + 1)
            var total = 0f
            fun enqueue(index: Int) {
                if (!visited[index] && scores[index] >= .30f) {
                    visited[index] = true
                    queue[tail++] = index
                }
            }
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                bounds.union(x, y, x + 1, y + 1)
                total += scores[index]
                if (x > 0) enqueue(index - 1)
                if (x + 1 < width) enqueue(index + 1)
                if (y > 0) enqueue(index - width)
                if (y + 1 < height) enqueue(index + width)
            }
            if (tail < 8 || bounds.width() < 4 || bounds.height() < 4 || total / tail < .52f) continue
            val pad = (minOf(bounds.width(), bounds.height()) * .75f).roundToInt().coerceAtLeast(2)
            bounds.inset(-pad, -pad)
            if (bounds.intersect(0, 0, width, height)) boxes.add(bounds)
        }
        return boxes.sortedByDescending { it.width() * it.height() }.take(80)
            .sortedWith(compareBy({ it.top / 8 }, { it.left }))
    }

    companion object {
        val requiredFiles = listOf("ch_PP-OCRv4_det_infer.onnx", "ch_PP-OCRv4_rec_infer.onnx", "ppocr_keys_v1.txt")
        private val IMAGE_MEAN = floatArrayOf(.485f, .456f, .406f)
        private val IMAGE_DEVIATION = floatArrayOf(.229f, .224f, .225f)
        private val HALF = floatArrayOf(.5f, .5f, .5f)
    }
}

internal fun Bitmap.channels(width: Int, height: Int, stride: Int, mean: FloatArray,
    deviation: FloatArray, bgr: Boolean = true): FloatArray {
    val resized = Bitmap.createScaledBitmap(this, width, height, true)
    try {
        val pixels = IntArray(width * height)
        resized.getPixels(pixels, 0, width, 0, 0, width, height)
        val plane = stride * height
        val data = FloatArray(plane * 3)
        val shifts = if (bgr) intArrayOf(0, 8, 16) else intArrayOf(16, 8, 0)
        for (channel in shifts.indices) {
            val shift = shifts[channel]
            val offset = channel * plane
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val intensity = (pixels[y * width + x] shr shift and 255) / 255f
                    data[offset + y * stride + x] = (intensity - mean[channel]) / deviation[channel]
                }
            }
        }
        return data
    } finally {
        if (resized !== this) resized.recycle()
    }
}
