/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import android.graphics.Bitmap
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

internal enum class AlbumScene(val english: String, val chinese: String, val aliases: String = "") {
    BEACH("beach and ocean", "海边", "沙滩 海滩 海景 sea seaside coast"),
    CAT("cat", "猫", "猫咪 小猫 kitten"),
    DOG("dog", "狗", "小狗 宠物 puppy"),
    NIGHT("city at night", "夜景", "夜晚 夜色 night"),
    MOUNTAIN("mountains", "山景", "山 登山 mountain"),
    FOREST("green forest", "森林", "树林 公园 trees park"),
    SNOW("snowy landscape", "雪景", "下雪 雪 snow"),
    SUNSET("sunset", "日落", "夕阳 晚霞"),
    FLOWERS("flowers", "鲜花", "花 花朵 flower"),
    FOOD("food on a table", "美食", "吃饭 食物 菜 meal dinner"),
    GROUP("group of people posing together", "合照", "多人 集体照 群像 group"),
    PORTRAIT("portrait of a person", "人像", "自拍 人物 selfie"),
    CITY("city street and buildings", "城市", "街景 建筑 street"),
    SKY("blue sky and clouds", "天空", "蓝天 云朵 clouds"),
    VEHICLE("cars and vehicles", "车辆", "汽车 车 car"),
    DOCUMENT("a paper document with printed text", "文档", "文件 文字 纸张 document"),
    RECEIPT("a receipt from a store", "票据", "小票 发票 收据 receipt invoice"),
    SCREEN("screenshot of a mobile phone", "截图", "截屏 screenshot"),
    ;

    fun matches(query: String): Boolean {
        val word = query.trim().lowercase(Locale.ROOT)
        return word == chinese || word == english || word == name.lowercase(Locale.ROOT) ||
            word in aliases.split(' ')
    }
}

internal class AlbumScenes(directory: File) {
    private val vision = AlbumOnnx(directory.resolve("vision_model_android_int8.onnx"))
    private val labels = run {
        val tokenizer = SceneTokenizer(directory.resolve("tokenizer.json"),
            JSONObject(directory.resolve("tokenizer_config.json").readText()).getInt("model_max_length"))
        AlbumOnnx(directory.resolve("text_model_android_int8.onnx")).use { encoder ->
            AlbumScene.entries.map { scene ->
                val tokens = tokenizer.encode("a photo of ${scene.english}")
                scene to encoder.tokens(tokens).unit()
            }
        }
    }

    fun classify(image: Bitmap): List<AlbumScene> {
        val side = minOf(image.width, image.height)
        val crop = Bitmap.createBitmap(image, (image.width - side) / 2, (image.height - side) / 2, side, side)
        val embedding = try {
            vision.floats(crop.channels(256, 256, 256, ZERO, ONE, bgr = false), 1, 3, 256, 256)
                .values.unit()
        } finally {
            if (crop !== image) crop.recycle()
        }
        val ranked = labels.map { (scene, feature) ->
            require(feature.size == embedding.size)
            var score = 0f
            for (i in feature.indices) score += embedding[i] * feature[i]
            scene to score
        }.sortedByDescending { it.second }
        val best = ranked.first().second
        val background = ranked.map { it.second }.average().toFloat()
        if (best < .10f || best - background < .02f) return emptyList()
        return ranked.take(2).filter { (_, score) ->
            score >= .10f && best - score <= .015f
        }.map { it.first }
    }

    private fun FloatArray.unit(): FloatArray {
        val norm = sqrt(sumOf { (it * it).toDouble() }).toFloat()
        return if (norm > 0f) FloatArray(size) { this[it] / norm } else this
    }

    companion object {
        val requiredFiles = listOf("vision_model_android_int8.onnx", "text_model_android_int8.onnx",
            "tokenizer.json", "tokenizer_config.json", "preprocessor_config.json", "config.json")
        private val ZERO = floatArrayOf(0f, 0f, 0f)
        private val ONE = floatArrayOf(1f, 1f, 1f)
    }
}

private class SceneTokenizer(file: File, private val length: Int) {
    private val model = JSONObject(file.readText()).getJSONObject("model")
    private val vocab = model.getJSONObject("vocab")
    private val merges = model.getJSONArray("merges").let { list ->
        (0 until list.length()).associateBy { list.getString(it) }
    }
    private val wordPattern = Regex("'s|'t|'re|'ve|'m|'ll|'d|[\\p{L}]+|[\\p{N}]|[^\\s\\p{L}\\p{N}]+")
    private val byteSymbols = CharArray(256).apply {
        val preserved = (33..126) + (161..172) + (174..255)
        var extra = 0
        for (i in indices) this[i] = if (i in preserved) i.toChar() else (256 + extra++).toChar()
    }

    fun encode(phrase: String): LongArray {
        val normalized = Normalizer.normalize(phrase, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        val body = wordPattern.findAll(normalized).flatMap { split(it.value).asSequence() }
            .take(length - 2).toList()
        return LongArray(length).also { result ->
            result[0] = vocab.getLong("<|startoftext|>")
            body.forEachIndexed { i, token -> result[i + 1] = vocab.optLong(token, 49407) }
            result[body.size + 1] = vocab.getLong("<|endoftext|>")
        }
    }

    private fun split(word: String): List<String> {
        val parts = word.toByteArray(Charsets.UTF_8).map { byteSymbols[it.toInt() and 255].toString() }
            .toMutableList()
        parts[parts.lastIndex] += "</w>"
        while (parts.size > 1) {
            val position = (0 until parts.lastIndex).minBy { i ->
                merges["${parts[i]} ${parts[i + 1]}"] ?: Int.MAX_VALUE
            }
            val first = parts[position]
            val second = parts[position + 1]
            if ("${first} ${second}" !in merges) break
            var index = 0
            while (index < parts.lastIndex) {
                if (parts[index] == first && parts[index + 1] == second) {
                    parts[index] += parts.removeAt(index + 1)
                }
                index++
            }
        }
        return parts
    }
}
