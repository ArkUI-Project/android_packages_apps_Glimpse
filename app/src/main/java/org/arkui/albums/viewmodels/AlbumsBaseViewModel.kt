/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import org.arkui.albums.AlbumsApplication

open class AlbumsBaseViewModel(application: Application) : AndroidViewModel(application) {
    protected val mediaRepository = getApplication<AlbumsApplication>().mediaRepository

    @Suppress("EmptyMethod")
    final override fun <T : Application> getApplication() = super.getApplication<T>()
}
