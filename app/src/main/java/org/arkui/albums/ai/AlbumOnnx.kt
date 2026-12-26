/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal data class AlbumTensor(val dimensions: LongArray, val values: FloatArray)

internal class AlbumOnnx(model: File) : AutoCloseable {
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        environment.createSession(model.path, options)
    }

    fun floats(data: FloatArray, vararg shape: Long): AlbumTensor {
        return floatOutputs(data, *shape).single()
    }

    fun floatOutputs(data: FloatArray, vararg shape: Long): List<AlbumTensor> {
        val name = session.inputNames.single()
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape).use { input ->
            session.run(mapOf(name to input)).use { result ->
                List(result.size()) { index -> read(result[index] as OnnxTensor) }
            }
        }
    }

    fun tokens(ids: LongArray): FloatArray {
        val name = session.inputNames.single()
        return OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use {
            run(mapOf(name to it)).values
        }
    }

    private fun run(inputs: Map<String, OnnxTensor>): AlbumTensor =
        session.run(inputs).use { result -> read(result[0] as OnnxTensor) }

    private fun read(tensor: OnnxTensor): AlbumTensor {
        val buffer = tensor.floatBuffer
        return AlbumTensor(tensor.info.shape, FloatArray(buffer.remaining()).also(buffer::get))
    }

    override fun close() = session.close()

    companion object {
        private val environment by lazy { OrtEnvironment.getEnvironment() }
    }
}
