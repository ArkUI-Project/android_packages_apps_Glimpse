/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.ai

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Imports the published research archive from a document selected by the device owner. */
internal object AlbumPeopleModels {
    private const val SIZE = 14_969_382L
    private const val SHA256 = "57d31b56b6ffa911c8a73cfc1707c73cab76efe7f13b75a05223bf42de47c72"

    fun install(input: InputStream, target: File) {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        if (target.isDirectory && AlbumFaces.requiredFiles.all { target.resolve(it).isFile }) return
        val temp = Files.createTempDirectory(parent.toPath(), "people-import-").toFile()
        try {
            val archive = temp.resolve("model.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            archive.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= SIZE)
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
                require(total == SIZE)
            }
            require(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == SHA256)
            val models = temp.resolve("models").apply { check(mkdir()) }
            ZipFile(archive).use { zip ->
                for (name in AlbumFaces.requiredFiles) {
                    val entry = requireNotNull(zip.getEntry(name))
                    require(!entry.isDirectory && entry.size in 1..SIZE)
                    zip.getInputStream(entry).use { source ->
                        models.resolve(name).outputStream().use { output -> source.copyTo(output) }
                    }
                }
            }
            Files.move(models.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.deleteRecursively()
        }
    }
}
