/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.ui.recyclerview

import android.content.Context
import org.arkui.albums.ext.px

class AlbumThumbnailLayoutManager(
    context: Context,
) : DisplayAwareGridLayoutManager(context, 2, 24.px)
