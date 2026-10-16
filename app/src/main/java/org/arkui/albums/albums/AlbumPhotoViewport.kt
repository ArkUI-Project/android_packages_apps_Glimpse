/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import com.github.panpf.zoomimage.util.IntOffsetCompat
import com.github.panpf.zoomimage.util.IntSizeCompat
import com.github.panpf.zoomimage.util.ScaleFactorCompat
import com.github.panpf.zoomimage.util.SizeCompat
import com.github.panpf.zoomimage.zoom.AlignmentCompat
import com.github.panpf.zoomimage.zoom.ContentScaleCompat

/** Fits the resting photo between the controls, without restricting the zoomable canvas. */
internal data class AlbumPhotoViewport(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) : ContentScaleCompat, AlignmentCompat {
    override fun computeScaleFactor(srcSize: SizeCompat, dstSize: SizeCompat): ScaleFactorCompat =
        ContentScaleCompat.Fit.computeScaleFactor(srcSize, SizeCompat(
            (dstSize.width - left - right).coerceAtLeast(1f),
            (dstSize.height - top - bottom).coerceAtLeast(1f),
        ))

    override fun align(size: IntSizeCompat, space: IntSizeCompat, ltrLayout: Boolean): IntOffsetCompat =
        IntOffsetCompat(
            left + (space.width - left - right - size.width) / 2,
            top + (space.height - top - bottom - size.height) / 2,
        )
}
