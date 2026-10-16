/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.models

import java.nio.ByteBuffer

data class MotionPhoto(
    val metadata: Metadata,
    val videoBuffer: ByteBuffer,
) {
    data class Metadata(
        val version: Int,
        val presentationTimestampUs: Long? = null,
        val videoLength: Int,
        val videoMimeType: String,
    )
}
