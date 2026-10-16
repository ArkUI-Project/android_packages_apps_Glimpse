/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.fragments

import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.request.RequestOptions
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.arkui.albums.R
import org.arkui.albums.ext.getViewProperty
import org.arkui.albums.ext.loadThumbnail
import org.arkui.albums.ext.updatePadding
import org.arkui.albums.models.Album
import org.arkui.albums.models.RequestStatus
import org.arkui.albums.models.Thumbnail
import org.arkui.albums.ui.recyclerview.AlbumThumbnailLayoutManager
import org.arkui.albums.ui.recyclerview.SimpleListAdapter
import org.arkui.albums.ui.recyclerview.UniqueItemDiffCallback
import org.arkui.albums.utils.PermissionsChecker
import org.arkui.albums.utils.PermissionsUtils
import org.arkui.albums.viewmodels.AlbumsViewModel
import org.arkui.albums.viewmodels.IntentsViewModel

/**
 * An albums list visualizer.
 */
class AlbumsFragment : Fragment(R.layout.fragment_albums) {
    // View models
    private val albumsViewModel by viewModels<AlbumsViewModel>()
    private val intentsViewModel by activityViewModels<IntentsViewModel>()

    // Views
    private val noMediaLinearLayout by getViewProperty<LinearLayout>(R.id.noMediaLinearLayout)
    private val recyclerView by getViewProperty<RecyclerView>(R.id.recyclerView)

    // RecyclerView
    private val adapter by lazy {
        object : SimpleListAdapter<Album, View>(
            UniqueItemDiffCallback(),
            { parent ->
                LayoutInflater.from(parent.context).inflate(
                    R.layout.album_thumbnail_view, parent, false
                )
            }
        ) {
            // Views
            private val ViewHolder.descriptionTextView
                get() = view.findViewById<TextView>(R.id.descriptionTextView)!!
            private val ViewHolder.itemsCountTextView
                get() = view.findViewById<TextView>(R.id.itemsCountTextView)!!
            private val ViewHolder.thumbnailImageView
                get() = view.findViewById<ImageView>(R.id.thumbnailImageView)!!

            override fun ViewHolder.onPrepareView() {
                view.setOnClickListener {
                    item?.let {
                        when (intentsViewModel.isPicking.value) {
                            true -> findNavController().navigate(
                                R.id.action_albumsFragment_to_fragment_album,
                                AlbumFragment.createBundle(albumUri = it.uri)
                            )

                            false -> findNavController().navigate(
                                R.id.action_mainFragment_to_fragment_album,
                                AlbumFragment.createBundle(albumUri = it.uri)
                            )
                        }
                    }
                }
            }

            override fun ViewHolder.onBindView(item: Album) {
                descriptionTextView.text = item.name
                item.mediaCount?.let { mediaCount ->
                    itemsCountTextView.text = view.resources.getQuantityString(
                        R.plurals.album_thumbnail_items, mediaCount, mediaCount
                    )
                }

                thumbnailImageView.loadThumbnail(
                    item.thumbnail,
                    options = RequestOptions()
                        .override(
                            Thumbnail.MAX_THUMBNAIL_SIZE,
                            Thumbnail.MAX_THUMBNAIL_SIZE
                        )
                        .centerCrop()
                )
            }
        }
    }

    // Permissions
    private val permissionsChecker = PermissionsChecker(this, PermissionsUtils.mainPermissions)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Insets
        ViewCompat.setOnApplyWindowInsetsListener(recyclerView) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )

            recyclerView.updatePadding(
                insets,
                start = true,
                end = true,
            )

            windowInsets
        }

        val context = requireContext()

        recyclerView.layoutManager = AlbumThumbnailLayoutManager(context)
        recyclerView.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                permissionsChecker.withPermissionsGranted {
                    loadData()
                }
            }
        }
    }

    override fun onDestroyView() {
        recyclerView.layoutManager = null
        recyclerView.adapter = null

        super.onDestroyView()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        recyclerView.layoutManager = AlbumThumbnailLayoutManager(requireContext())
    }

    private suspend fun loadData() {
        coroutineScope {
            launch {
                intentsViewModel.parsedIntent.collectLatest {
                    when (it) {
                        is IntentsViewModel.ParsedIntent.PickIntent -> {
                            albumsViewModel.loadAlbums(
                                AlbumsViewModel.AlbumsRequest(
                                    mediaType = it.mediaType,
                                    mimeType = it.mimeType,
                                )
                            )
                        }

                        else -> albumsViewModel.loadAlbums(
                            AlbumsViewModel.AlbumsRequest()
                        )
                    }
                }
            }

            launch {
                albumsViewModel.albums.collectLatest {
                    when (it) {
                        is RequestStatus.Loading -> {
                            // Do nothing
                        }

                        is RequestStatus.Success -> {
                            adapter.submitList(it.data)

                            val isEmpty = it.data.isEmpty()
                            recyclerView.isVisible = !isEmpty
                            noMediaLinearLayout.isVisible = isEmpty
                        }

                        is RequestStatus.Error -> {
                            Log.e(LOG_TAG, "Failed to load albums, error: ${it.error}")

                            recyclerView.isVisible = false
                            noMediaLinearLayout.isVisible = true
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val LOG_TAG = AlbumsFragment::class.simpleName!!
    }
}
