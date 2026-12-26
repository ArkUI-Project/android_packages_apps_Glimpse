/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** SCRFD boxes and landmarks, followed by MobileFaceNet on the aligned faces. */
internal class AlbumFaces(directory: File) : AutoCloseable {
    private val detector = AlbumOnnx(directory.resolve(requiredFiles[0]))
    private val embedder = AlbumOnnx(directory.resolve(requiredFiles[1]))
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun embeddings(photo: Bitmap): List<FloatArray> {
        val inputScale = DETECTOR_SIZE.toFloat() / maxOf(photo.width, photo.height)
        val inputWidth = (photo.width * inputScale).roundToInt().coerceAtLeast(1)
        val inputHeight = (photo.height * inputScale).roundToInt().coerceAtLeast(1)
        val input = Bitmap.createBitmap(DETECTOR_SIZE, DETECTOR_SIZE, Bitmap.Config.ARGB_8888)
        val output = try {
            Canvas(input).drawBitmap(photo, null, Rect(0, 0, inputWidth, inputHeight), paint)
            val data = input.channels(DETECTOR_SIZE, DETECTOR_SIZE, DETECTOR_SIZE, MEAN, DETECTOR_STD, bgr = false)
            detector.floatOutputs(data, 1, 3, DETECTOR_SIZE.toLong(), DETECTOR_SIZE.toLong())
        } finally {
            input.recycle()
        }
        return detections(output, inputWidth, inputHeight).mapNotNull { face ->
            val points = FloatArray(face.points.size) { i ->
                if (i % 2 == 0) face.points[i] * photo.width / inputWidth
                else face.points[i] * photo.height / inputHeight
            }
            val matrix = alignment(points) ?: return@mapNotNull null
            val aligned = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
            try {
                Canvas(aligned).drawBitmap(photo, matrix, paint)
                val data = aligned.channels(112, 112, 112, MEAN, MEAN, bgr = false)
                val vector = embedder.floats(data, 1, 3, 112, 112).values
                val length = sqrt(vector.sumOf { (it * it).toDouble() }).toFloat()
                if (vector.size == 512 && length > 0f && length.isFinite())
                    FloatArray(vector.size) { vector[it] / length }
                else null
            } finally {
                aligned.recycle()
            }
        }
    }

    override fun close() {
        detector.close()
        embedder.close()
    }

    private data class Detection(val score: Float, val bounds: RectF, val points: FloatArray)

    private fun detections(output: List<AlbumTensor>, width: Int, height: Int): List<Detection> {
        require(output.size == 9)
        val candidates = ArrayList<Detection>()
        for ((level, stride) in intArrayOf(8, 16, 32).withIndex()) {
            val gridWidth = DETECTOR_SIZE / stride
            val scores = output[level].values
            val distances = output[level + 3].values
            val landmarks = output[level + 6].values
            require(scores.size == 2 * gridWidth * gridWidth && distances.size == 4 * scores.size &&
                landmarks.size == 10 * scores.size)
            for (index in scores.indices) {
                if (scores[index] < .60f) continue
                val cell = index / 2
                val x = (cell % gridWidth) * stride.toFloat()
                val y = (cell / gridWidth) * stride.toFloat()
                val at = index * 4
                val bounds = RectF(x - distances[at] * stride, y - distances[at + 1] * stride,
                    x + distances[at + 2] * stride, y + distances[at + 3] * stride)
                if (!bounds.intersect(0f, 0f, width.toFloat(), height.toFloat()) ||
                    bounds.width() < 28f || bounds.height() < 28f) continue
                val points = FloatArray(10) { j ->
                    (if (j % 2 == 0) x else y) + landmarks[index * 10 + j] * stride
                }
                candidates.add(Detection(scores[index], bounds, points))
            }
        }
        val kept = ArrayList<Detection>()
        for (candidate in candidates.sortedByDescending { it.score }) {
            if (kept.none { overlap(it.bounds, candidate.bounds) > .40f }) kept.add(candidate)
            if (kept.size == 12) break
        }
        return kept
    }

    private fun overlap(a: RectF, b: RectF): Float {
        val intersection = RectF(a)
        if (!intersection.intersect(b)) return 0f
        val area = intersection.width() * intersection.height()
        return area / (a.width() * a.height() + b.width() * b.height() - area)
    }

    private fun alignment(src: FloatArray): Matrix? {
        val cx = (0..4).sumOf { src[it * 2].toDouble() }.toFloat() / 5
        val cy = (0..4).sumOf { src[it * 2 + 1].toDouble() }.toFloat() / 5
        val dx = (0..4).sumOf { TEMPLATE[it * 2].toDouble() }.toFloat() / 5
        val dy = (0..4).sumOf { TEMPLATE[it * 2 + 1].toDouble() }.toFloat() / 5
        var denominator = 0f
        var real = 0f
        var imaginary = 0f
        for (i in 0..4) {
            val x = src[i * 2] - cx
            val y = src[i * 2 + 1] - cy
            val targetX = TEMPLATE[i * 2] - dx
            val targetY = TEMPLATE[i * 2 + 1] - dy
            denominator += x * x + y * y
            real += x * targetX + y * targetY
            imaginary += x * targetY - y * targetX
        }
        if (denominator <= 1f || !denominator.isFinite()) return null
        val a = real / denominator
        val b = imaginary / denominator
        return Matrix().apply {
            setValues(floatArrayOf(a, -b, dx - a * cx + b * cy,
                b, a, dy - b * cx - a * cy, 0f, 0f, 1f))
        }
    }

    companion object {
        val requiredFiles = listOf("det_500m.onnx", "w600k_mbf.onnx")
        private const val DETECTOR_SIZE = 640
        private val MEAN = FloatArray(3) { 127.5f / 255f }
        private val DETECTOR_STD = FloatArray(3) { 128f / 255f }
        private val TEMPLATE = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f,
            56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)
    }
}
