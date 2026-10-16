/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import org.arkui.albums.R

/** Collections use the same system Activity navigation as settings and the editor. */
class AlbumCollectionActivity : AppCompatActivity(R.layout.activity_album_collection) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val requiresAuthentication = intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false) ||
            AlbumPrivacyGate.isHiddenCollection(this, intent.getStringExtra(EXTRA_COLLECTION))
        if (requiresAuthentication) {
            intent.putExtra(AlbumPrivacyGate.EXTRA_PROTECTED, true)
            AlbumPrivacyGate(this)
        }
        val shared = intent.getBooleanExtra(EXTRA_SHARED_COVER, false) &&
            (!requiresAuthentication || AlbumPrivacySession.unlocked)
        if (shared) {
            AlbumTransitions.configureSharedElements(this)
            if (savedInstanceState == null) supportPostponeEnterTransition()
        }
        if (savedInstanceState == null) {
            val page = AlbumHomeFragment().apply {
                arguments = Bundle(intent.extras ?: Bundle())
            }
            supportFragmentManager.beginTransaction()
                .replace(R.id.albumCollectionHost, page)
                .commitNow()
        }
        if (shared && savedInstanceState == null) {
            window.decorView.doOnPreDraw { supportStartPostponedEnterTransition() }
        }
    }

    override fun onActivityReenter(resultCode: Int, data: Intent?) {
        super.onActivityReenter(resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.getStringExtra(AlbumTransitions.EXTRA_RETURN_MEDIA) ?: return
        (supportFragmentManager.findFragmentById(R.id.albumCollectionHost) as? AlbumHomeFragment)
            ?.onViewerReenter(Uri.parse(uri))
    }

    companion object {
        const val EXTRA_COLLECTION = "album_collection"
        const val EXTRA_TITLE = "album_collection_title"
        const val EXTRA_COVER = "album_collection_cover"
        const val EXTRA_SHARED_COVER = "album_collection_shared_cover"
    }
}
