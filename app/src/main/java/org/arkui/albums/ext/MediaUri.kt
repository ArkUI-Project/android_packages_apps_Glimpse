/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.arkui.albums.ext

import android.content.ContentResolver
import android.net.Uri
import android.provider.MediaStore

/** The merged external collection and a concrete external volume can identify the same row. */
internal fun Uri.isSameMediaItem(other: Uri?): Boolean {
    if (this == other) return true
    if (other == null || scheme != ContentResolver.SCHEME_CONTENT ||
        other.scheme != ContentResolver.SCHEME_CONTENT ||
        authority != MediaStore.AUTHORITY || other.authority != MediaStore.AUTHORITY) return false
    val first = pathSegments
    val second = other.pathSegments
    if (first.size != 4 || second.size != 4 ||
        first[1] !in listOf("images", "video") || first[1] != second[1] ||
        first[2] != "media" || second[2] != "media" ||
        first[3].toLongOrNull() == null || first[3] != second[3] ||
        first[0] == MediaStore.VOLUME_INTERNAL || second[0] == MediaStore.VOLUME_INTERNAL) return false
    return first[0] == second[0] || first[0] == MediaStore.VOLUME_EXTERNAL ||
        second[0] == MediaStore.VOLUME_EXTERNAL
}
