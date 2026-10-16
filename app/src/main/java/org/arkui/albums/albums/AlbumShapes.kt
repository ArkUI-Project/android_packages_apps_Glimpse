/*
 * Copyright (C) 2024 The Android Open Source Project
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Shape templates and repetition adapted from MaterialShapes.java in Material
 * Components 1.14.0-alpha10, revision 4b26950d6cb1de90b512d641c5357c498755dc03.
 * ArkUI: Kotlin port of the five shapes used here, using public Graphics Shapes
 * APIs instead of depending on Material's restricted MaterialShapes class.
 */

package org.arkui.albums.albums

import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import androidx.graphics.shapes.transformed
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

internal object AlbumShapes {
    private data class Vertex(val x: Float, val y: Float, val radius: Float = 0f)

    val COOKIE_4 = repeated(listOf(Vertex(1.237f, 1.236f, .258f), Vertex(.5f, .918f, .233f)), 4, false)
    val CLOVER_4 = repeated(listOf(Vertex(.5f, .074f), Vertex(.725f, -.099f, .476f)), 4, true)
    val FLOWER = repeated(listOf(Vertex(.370f, .187f), Vertex(.416f, .049f, .381f), Vertex(.479f, 0f, .095f)), 8, true)
    val HEART = repeated(listOf(Vertex(.5f, .268f, .016f), Vertex(.792f, -.066f, .958f),
        Vertex(1.064f, .276f, 1f), Vertex(.501f, .946f, .129f)), 1, true)
    val SUNNY = polygon((0 until 16).map { i ->
        val angle = i * PI / 8
        val radius = if (i % 2 == 0) 1f else .8f
        Vertex(.5f + radius * cos(angle).toFloat(), .5f + radius * sin(angle).toFloat(), .15f)
    })

    fun drawable(shape: RoundedPolygon): ShapeDrawable {
        val values = shape.calculateMaxBounds()
        val bounds = RectF(values[0], values[1], values[2], values[3])
        val scale = min(1f / bounds.width(), 1f / bounds.height())
        val matrix = Matrix().apply {
            setScale(scale, scale)
            preTranslate(-bounds.centerX(), -bounds.centerY())
            postTranslate(.5f, .5f)
        }
        return ShapeDrawable(PathShape(shape.transformed(matrix).toPath(), 1f, 1f))
    }

    private fun repeated(template: List<Vertex>, repeat: Int, mirror: Boolean): RoundedPolygon {
        val polar = template.map {
            Vertex(atan2(it.y - .5f, it.x - .5f), hypot(it.x - .5f, it.y - .5f), it.radius)
        }
        val copies = if (mirror) repeat * 2 else repeat
        val span = (2 * PI / copies).toFloat()
        val vertices = buildList {
            for (i in 0 until copies) {
                val reverse = mirror && i % 2 != 0
                for (j in polar.indices) {
                    val index = if (reverse) polar.lastIndex - j else j
                    if (index == 0 && reverse) continue
                    val point = polar[index]
                    val angle = span * i + if (reverse) span - point.x + 2 * polar[0].x else point.x
                    add(Vertex(.5f + point.y * cos(angle), .5f + point.y * sin(angle), point.radius))
                }
            }
        }
        return polygon(vertices)
    }

    private fun polygon(vertices: List<Vertex>): RoundedPolygon {
        val points = FloatArray(vertices.size * 2)
        vertices.forEachIndexed { index, point -> points[index * 2] = point.x; points[index * 2 + 1] = point.y }
        return RoundedPolygon(vertices = points, perVertexRounding = vertices.map { CornerRounding(it.radius) },
            centerX = .5f, centerY = .5f)
    }
}
