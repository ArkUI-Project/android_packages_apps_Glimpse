/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import org.arkui.albums.albums.AlbumHomeFragment
import org.arkui.albums.albums.AlbumTransitions

class MainActivity : AppCompatActivity(R.layout.activity_main) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Enable edge-to-edge
        enableEdgeToEdge()
    }

    override fun onActivityReenter(resultCode: Int, data: Intent?) {
        super.onActivityReenter(resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.getStringExtra(AlbumTransitions.EXTRA_RETURN_MEDIA) ?: return
        val host = supportFragmentManager.findFragmentById(R.id.navHostFragment)
        val albums = host?.childFragmentManager?.primaryNavigationFragment as? AlbumHomeFragment
        albums?.onViewerReenter(Uri.parse(uri))
    }
}
