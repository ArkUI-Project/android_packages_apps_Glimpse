/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: reset hidden-album authorization when leaving the app.
 */

package org.arkui.albums

import android.app.Application
import com.google.android.material.color.DynamicColors
import org.arkui.albums.albums.AlbumPrivacySession
import org.arkui.albums.repository.MediaRepository

class AlbumsApplication : Application() {
    val mediaRepository by lazy { MediaRepository(applicationContext) }

    override fun onCreate() {
        super.onCreate()

        AlbumPrivacySession.install(this)

        // Observe dynamic colors changes
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
