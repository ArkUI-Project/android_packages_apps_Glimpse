/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.arkui.albums.albums.AlbumMedia
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sqrt

internal data class AlbumPerson(val id: String, val name: String?, val items: List<AlbumMedia>)

internal class AlbumPeople(private val db: SQLiteDatabase) {
    fun groups(photos: List<AlbumMedia>, model: String): List<AlbumPerson> {
        val visible = photos.associateBy { it.uri.toString() }
        val members = linkedMapOf<String, MutableList<AlbumMedia>>()
        val names = HashMap<String, String>()
        db.rawQuery("""SELECT DISTINCT faces.person, faces.uri, faces.version, names.name
            FROM faces JOIN image_ai AS photo ON photo.uri = faces.uri AND photo.version = faces.version
            LEFT JOIN person_names AS names ON names.person = faces.person
            WHERE photo.model = ?""", arrayOf(model)).use {
            while (it.moveToNext()) {
                val photo = visible[it.getString(1)] ?: continue
                if (photo.aiVersion != it.getString(2)) continue
                val person = it.getString(0)
                members.getOrPut(person) { mutableListOf() }.add(photo)
                if (!it.isNull(3)) names[person] = it.getString(3)
            }
        }
        return members.mapNotNull { (id, items) ->
            if (items.size >= 2 || id in names) {
                AlbumPerson(id, names[id], items.sortedByDescending { it.timestamp })
            } else null
        }.sortedWith(compareByDescending<AlbumPerson> { it.items.size }.thenBy { it.id })
    }

    fun rename(id: String, label: String) {
        if (label.isBlank()) {
            db.delete("person_names", "person = ?", arrayOf(id))
            return
        }
        db.insertWithOnConflict("person_names", null, ContentValues().apply {
            put("person", id)
            put("name", label)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun prototypes(valid: Map<String, String>): Prototypes {
        val result = Prototypes()
        db.rawQuery("SELECT person, uri, version, vector FROM faces ORDER BY rowid", null).use {
            while (it.moveToNext()) {
                if (valid[it.getString(1)] != it.getString(2)) continue
                result.add(it.getString(0), it.getBlob(3).asVector())
            }
        }
        return result
    }

    fun replace(uri: String, version: String, embeddings: List<FloatArray>, prototypes: Prototypes) {
        db.delete("faces", "uri = ?", arrayOf(uri))
        val assigned = HashSet<String>()
        for ((ordinal, embedding) in embeddings.withIndex()) {
            val person = prototypes.match(embedding, assigned) ?: UUID.randomUUID().toString()
            assigned.add(person)
            db.insertOrThrow("faces", null, ContentValues().apply {
                put("uri", uri)
                put("version", version)
                put("ordinal", ordinal)
                put("person", person)
                put("vector", ByteBuffer.allocate(embedding.size * Float.SIZE_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN).apply { embedding.forEach { putFloat(it) } }.array())
            })
            prototypes.add(person, embedding)
        }
    }

    internal class Prototypes {
        private val people = LinkedHashMap<String, Centroid>()

        fun add(id: String, embedding: FloatArray) {
            val centroid = people.getOrPut(id) { Centroid(FloatArray(embedding.size)) }
            centroid.add(embedding)
        }

        fun match(embedding: FloatArray, excluded: Set<String>): String? {
            var best = -1f
            var second = -1f
            var match: String? = null
            for ((id, prototype) in people) {
                if (id in excluded) continue
                val score = prototype.cosine(embedding)
                if (score > best) {
                    second = best
                    best = score
                    match = id
                } else if (score > second) second = score
            }
            // Leave borderline or ambiguous faces in independent groups.
            return match.takeIf { best >= .52f && best - second >= .055f }
        }
    }

    private class Centroid(private val sum: FloatArray) {
        private var length = 0f

        fun add(vector: FloatArray) {
            if (sum.size != vector.size) return
            for (i in sum.indices) sum[i] += vector[i]
            length = sqrt(sum.sumOf { (it * it).toDouble() }).toFloat()
        }

        fun cosine(vector: FloatArray): Float {
            if (sum.size != vector.size || length <= 0f) return -1f
            var dot = 0f
            for (i in sum.indices) dot += vector[i] * sum[i]
            return dot / length
        }
    }

    private fun ByteArray.asVector(): FloatArray {
        val data = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(data.remaining()).also(data::get)
    }
}
