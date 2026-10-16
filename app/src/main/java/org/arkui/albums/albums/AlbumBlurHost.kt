/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Reserves layout space while the platform build composites controls over the photo surface. */
class AlbumBlurHost @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {
    interface Attachment { fun close() }
    private var attachment: Attachment? = null
    private var reservedHeight = 0
    private var blurExtent = 0
    var onContentInsetChanged: (() -> Unit)? = null
    val contentBottomInset: Int get() = maxOf(height, reservedHeight) + blurExtent

    fun setBlurExtent(height: Int) {
        if (blurExtent == height) return
        blurExtent = height
        onContentInsetChanged?.invoke()
    }

    fun reserveHeight(height: Int) {
        if (reservedHeight == height) return
        reservedHeight = height
        requestLayout()
        onContentInsetChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        onContentInsetChanged?.invoke()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (childCount == 0 && reservedHeight > 0) {
            setMeasuredDimension(measuredWidth, resolveSize(reservedHeight, heightMeasureSpec))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The standalone SDK build retains the inline, opaque controls. Only the ROM build
        // contains this implementation, compiled against ArkUI's SurfaceControl API.
        attachment = try {
            Class.forName("org.arkui.albums.albums.PlatformBlurPanel")
                .getConstructor(AlbumBlurHost::class.java).newInstance(this) as Attachment
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    override fun onDetachedFromWindow() {
        attachment?.close()
        attachment = null
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        invalidate()
    }
}
