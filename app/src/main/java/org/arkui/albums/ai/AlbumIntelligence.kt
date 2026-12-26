/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.arkui.albums.albums.AlbumMedia
import org.json.JSONArray
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/** The database and all inference inputs stay in the gallery's private process and storage. */
internal class AlbumIntelligence private constructor(private val context: Context) {
    private val db = Index(context)
    private val inference = Mutex()
    private val indexLock = Mutex()
    private val published = MutableStateFlow(0)
    val revisions = published.asStateFlow()
    private val scanning = MutableStateFlow(false)
    val indexing = scanning.asStateFlow()
    private val privateModels = context.noBackupFilesDir.resolve("album-ai-models")
    private val productModels = File("/product/etc/arkui/albums/models")
    private val ocrDirectory = findModels(AlbumOcr.requiredFiles, privateModels, productModels)
    private val sceneDirectory = findModels(AlbumScenes.requiredFiles, privateModels.resolve("research"))
    private val importedPeopleModels = privateModels.resolve("research/people-imported")
    private val peopleDisabled = privateModels.resolve("people-disabled")
    private val faceDirectory get() = if (peopleDisabled.isFile) null else findModels(AlbumFaces.requiredFiles,
        importedPeopleModels, privateModels.resolve("research/people"))
    private val ocr by lazy { loadModel("text") { ocrDirectory?.let(::AlbumOcr) } }
    private val scenes by lazy { loadModel("scene") { sceneDirectory?.let(::AlbumScenes) } }
    private var loadedFaceDirectory: File? = null
    private var loadedFaces: AlbumFaces? = null
    val canGroupPeople get() = faceDirectory != null

    val canReadText get() = ocrDirectory != null
    private val modelRevision get() = "2:${ocrDirectory != null}:${sceneDirectory != null}:$canGroupPeople"

    suspend fun importPeopleModels(uri: Uri) = withContext(Dispatchers.IO) {
        indexLock.withLock {
            val input = checkNotNull(context.contentResolver.openInputStream(uri))
            input.use { AlbumPeopleModels.install(it, importedPeopleModels) }
            if (peopleDisabled.exists()) check(peopleDisabled.delete())
            published.update { it + 1 }
        }
    }

    suspend fun clearPeople() = withContext(Dispatchers.IO) {
        indexLock.withLock {
            inference.withLock {
                val previousRevision = modelRevision
                check(privateModels.isDirectory || privateModels.mkdirs())
                if (!peopleDisabled.exists()) check(peopleDisabled.createNewFile())
                loadedFaces?.close()
                loadedFaces = null
                loadedFaceDirectory = null
                val writable = db.writableDatabase
                writable.beginTransaction()
                try {
                    writable.delete("faces", null, null)
                    writable.delete("person_names", null, null)
                    writable.update("image_ai", ContentValues().apply { put("model", modelRevision) },
                        "model = ?", arrayOf(previousRevision))
                    writable.setTransactionSuccessful()
                } finally {
                    writable.endTransaction()
                }
                if (importedPeopleModels.exists()) check(importedPeopleModels.deleteRecursively())
            }
            published.update { it + 1 }
        }
    }

    suspend fun update(visible: List<AlbumMedia>) = withContext(Dispatchers.IO) {
        indexLock.withLock { index(visible) }
    }

    private suspend fun index(visible: List<AlbumMedia>) {
        val photos = visible.filterNot { it.video }
        val versions = HashMap<String, Pair<String, String>>()
        db.readableDatabase.rawQuery("SELECT uri, version, model FROM image_ai", null).use {
            while (it.moveToNext()) versions[it.getString(0)] = it.getString(1) to it.getString(2)
        }
        val current = photos.mapTo(hashSetOf()) { it.uri.toString() }
        val removed = versions.keys - current
        val writable = db.writableDatabase
        val people = AlbumPeople(writable)
        writable.beginTransaction()
        try {
            for (uri in removed) {
                writable.delete("faces", "uri = ?", arrayOf(uri))
                writable.delete("image_ai", "uri = ?", arrayOf(uri))
            }
            writable.setTransactionSuccessful()
        } finally {
            writable.endTransaction()
        }
        if (removed.isNotEmpty()) published.update { it + 1 }
        val unindexed = photos.filter { versions[it.uri.toString()] != (it.aiVersion to modelRevision) }
        if (unindexed.isEmpty()) return
        val prototypes = if (canGroupPeople) people.prototypes(photos.associate {
            it.uri.toString() to it.aiVersion
        }) else AlbumPeople.Prototypes()
        scanning.value = true
        var pending = 0
        try {
            for (photo in unindexed) {
                currentCoroutineContext().ensureActive()
                val uri = photo.uri.toString()
                val version = photo.aiVersion
                try {
                    val result = analyze(photo.uri, withScenes = true) ?: continue
                    currentCoroutineContext().ensureActive()
                    writable.beginTransaction()
                    try {
                        writable.insertWithOnConflict("image_ai", null, ContentValues().apply {
                            put("uri", uri)
                            put("version", version)
                            put("model", modelRevision)
                            put("text", normalized(result.lines.joinToString("\n") { it.text }))
                            put("lines", encode(result.lines))
                            put("scenes", result.scenes.joinToString(",") { it.name })
                            result.quality?.let { quality ->
                                put("quality", quality.flags)
                                quality.hash?.let { put("perceptual_hash", it) }
                                put("tone", quality.tone)
                                put("aspect", quality.aspect)
                            }
                        }, SQLiteDatabase.CONFLICT_REPLACE)
                        people.replace(uri, version, result.faces, prototypes)
                        writable.setTransactionSuccessful()
                    } finally {
                        writable.endTransaction()
                    }
                    pending++
                    if (pending >= 6) {
                        published.update { it + 1 }
                        pending = 0
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: LinkageError) {
                    Log.w(TAG, "Model runtime unavailable", error)
                    break
                } catch (error: Exception) {
                    Log.w(TAG, "Gallery analysis skipped", error)
                }
            }
        } finally {
            scanning.value = false
            if (pending > 0) published.update { it + 1 }
        }
    }

    fun people(visible: List<AlbumMedia>): List<AlbumPerson> =
        if (canGroupPeople) AlbumPeople(db.readableDatabase).groups(visible, modelRevision) else emptyList()

    suspend fun renamePerson(id: String, name: String) = withContext(Dispatchers.IO) {
        AlbumPeople(db.writableDatabase).rename(id, name)
        published.update { it + 1 }
    }

    fun quality(visible: List<AlbumMedia>): Map<String, AlbumQuality> {
        val versions = visible.associate { it.uri.toString() to it.aiVersion }
        return buildMap {
            db.readableDatabase.rawQuery("""SELECT uri, version, quality, perceptual_hash, tone, aspect
                FROM image_ai WHERE model = ? AND aspect IS NOT NULL""", arrayOf(modelRevision)).use {
                while (it.moveToNext()) {
                    val uri = it.getString(0)
                    if (versions[uri] == it.getString(1)) {
                        put(uri, AlbumQuality(it.getInt(2), if (it.isNull(3)) null else it.getLong(3),
                            it.getInt(4), it.getFloat(5)))
                    }
                }
            }
        }
    }

    fun matches(query: String): Map<String, String> {
        val normalizedQuery = normalized(query)
        if (normalizedQuery.isEmpty() || (!canReadText && sceneDirectory == null)) return emptyMap()
        val tags = AlbumScene.entries.filter { it.matches(normalizedQuery) }
        val condition = buildString {
            append("model = ? AND (instr(text, ?) > 0")
            repeat(tags.size) { append(" OR instr(',' || scenes || ',', ?) > 0") }
            append(')')
        }
        val args = arrayOf(modelRevision, normalizedQuery, *tags.map { ",${it.name}," }.toTypedArray())
        return buildMap {
            db.readableDatabase.query("image_ai", arrayOf("uri", "version"), condition,
                args, null, null, null).use { cursor ->
                while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
            }
        }
    }

    fun tags(): Map<String, Pair<String, List<AlbumScene>>> = buildMap {
        if (sceneDirectory == null) return@buildMap
        db.readableDatabase.rawQuery("SELECT uri, version, scenes FROM image_ai WHERE scenes != '' AND model = ?",
            arrayOf(modelRevision)).use {
            while (it.moveToNext()) {
                val tags = it.getString(2).split(',').mapNotNull { name ->
                    AlbumScene.entries.firstOrNull { tag -> tag.name == name }
                }
                if (tags.isNotEmpty()) put(it.getString(0), it.getString(1) to tags)
            }
        }
    }

    suspend fun readText(uri: Uri, modified: Long, size: Long): List<AlbumTextLine> =
        withContext(Dispatchers.IO) {
            if (!canReadText) return@withContext emptyList()
            db.readableDatabase.query("image_ai", arrayOf("lines"), "uri = ? AND version = ? AND model = ?",
                arrayOf(uri.toString(), "$modified:$size", modelRevision), null, null, null).use {
                if (it.moveToFirst()) return@withContext decode(it.getString(0))
            }
            try {
                analyze(uri, withScenes = false)?.lines.orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: LinkageError) {
                Log.w(TAG, "Model runtime unavailable", error)
                emptyList()
            } catch (error: Exception) {
                Log.w(TAG, "Viewer text unavailable", error)
                emptyList()
            }
        }

    private data class Analysis(
        val lines: List<AlbumTextLine>,
        val scenes: List<AlbumScene>,
        val quality: AlbumQuality?,
        val faces: List<FloatArray>,
    )

    private suspend fun analyze(uri: Uri, withScenes: Boolean): Analysis? =
        inference.withLock {
            if (!withScenes && !canReadText) return@withLock null
            val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) {
                decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
                if (scale < 1f) decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1))
            }
            try {
                val lines = ocr?.read(image).orEmpty()
                val tags = if (withScenes) {
                    try {
                        scenes?.classify(image).orEmpty()
                    } catch (error: Exception) {
                        Log.w(TAG, "Scene analysis unavailable", error)
                        emptyList()
                    }
                } else emptyList()
                val quality = if (withScenes) AlbumQuality.inspect(image) else null
                val people = if (withScenes) {
                    try {
                        faceEngine()?.embeddings(image).orEmpty()
                    } catch (error: Exception) {
                        Log.w(TAG, "Face analysis unavailable", error)
                        emptyList()
                    }
                } else emptyList()
                Analysis(lines, tags, quality, people)
            } finally {
                image.recycle()
            }
        }

    private fun encode(lines: List<AlbumTextLine>): String = JSONArray().apply {
        lines.forEach { line ->
            put(JSONArray().put(line.text).put(line.left.toDouble()).put(line.top.toDouble())
                .put(line.right.toDouble()).put(line.bottom.toDouble()))
        }
    }.toString()

    private fun decode(value: String): List<AlbumTextLine> = JSONArray(value).let { rows ->
        List(rows.length()) { i ->
            val row = rows.getJSONArray(i)
            AlbumTextLine(row.getString(0), row.getDouble(1).toFloat(), row.getDouble(2).toFloat(),
                row.getDouble(3).toFloat(), row.getDouble(4).toFloat())
        }
    }

    private fun faceEngine(): AlbumFaces? {
        val directory = faceDirectory
        if (directory != loadedFaceDirectory) {
            loadedFaces?.close()
            loadedFaceDirectory = directory
            loadedFaces = loadModel("face") { directory?.let(::AlbumFaces) }
        }
        return loadedFaces
    }

    private fun <T> loadModel(feature: String, create: () -> T?): T? = try {
        create()
    } catch (error: LinkageError) {
        Log.w(TAG, "$feature runtime unavailable", error)
        null
    } catch (error: Exception) {
        Log.w(TAG, "$feature model unavailable", error)
        null
    }

    private fun findModels(required: List<String>, vararg locations: File): File? =
        locations.firstOrNull { root -> required.all { name ->
            root.resolve(name).let { it.isFile && it.canRead() && it.length() > 0 }
        } }

    private class Index(context: Context) :
        SQLiteOpenHelper(context, context.noBackupFilesDir.resolve("albums-ai.db").path, null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE image_ai (
                uri TEXT PRIMARY KEY, version TEXT NOT NULL, model TEXT NOT NULL,
                text TEXT NOT NULL, lines TEXT NOT NULL, scenes TEXT NOT NULL,
                quality INTEGER, perceptual_hash INTEGER, tone INTEGER, aspect REAL
            )""")
            createPeopleTables(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE image_ai ADD COLUMN quality INTEGER")
                db.execSQL("ALTER TABLE image_ai ADD COLUMN perceptual_hash INTEGER")
                db.execSQL("ALTER TABLE image_ai ADD COLUMN tone INTEGER")
                db.execSQL("ALTER TABLE image_ai ADD COLUMN aspect REAL")
                createPeopleTables(db)
            }
        }

        private fun createPeopleTables(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE faces (
                uri TEXT NOT NULL, version TEXT NOT NULL, ordinal INTEGER NOT NULL,
                person TEXT NOT NULL, vector BLOB NOT NULL, PRIMARY KEY (uri, ordinal)
            )""")
            db.execSQL("CREATE TABLE person_names (person TEXT PRIMARY KEY, name TEXT NOT NULL)")
        }
    }

    companion object {
        private const val TAG = "AlbumIntelligence"
        @Volatile private var instance: AlbumIntelligence? = null
        fun of(context: Context): AlbumIntelligence = instance ?: synchronized(this) {
            instance ?: AlbumIntelligence(context.applicationContext).also { instance = it }
        }

        private fun normalized(text: String) =
            Normalizer.normalize(text.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    }
}

internal val AlbumMedia.aiVersion get() = "$modified:$size"
