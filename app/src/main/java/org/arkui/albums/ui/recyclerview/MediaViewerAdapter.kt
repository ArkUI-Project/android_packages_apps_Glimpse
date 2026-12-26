/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.ui.recyclerview

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.ViewCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.panpf.zoomimage.GlideZoomImageView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.arkui.albums.R
import org.arkui.albums.ai.AlbumIntelligence
import org.arkui.albums.albums.AlbumTransitions
import org.arkui.albums.albums.AlbumPhotoViewport
import org.arkui.albums.ext.isSameMediaItem
import org.arkui.albums.models.Media
import org.arkui.albums.models.MediaType
import org.arkui.albums.models.MotionPhoto
import org.arkui.albums.ui.MediaGestureListener
import org.arkui.albums.viewmodels.LocalPlayerViewModel

class MediaViewerAdapter(
    private val localPlayerViewModel: LocalPlayerViewModel,
    private val onNavigate: (forward: Boolean) -> Unit,
    private val sharedMediaUri: String? = null,
    private val allowTextRecognition: Boolean = true,
    private val onImageReady: (View?, Uri) -> Unit = { _, _ -> },
) : ListAdapter<Media, MediaViewerAdapter.MediaViewHolder>(UniqueItemDiffCallback()) {
    private var recyclerView: RecyclerView? = null
    private val sharedUri = sharedMediaUri?.let(Uri::parse)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        this.recyclerView = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    fun returnDrawable(position: Int, uri: Uri): Drawable? {
        val holder = recyclerView?.findViewHolderForAdapterPosition(position) as? MediaViewHolder
            ?: return null
        return holder.photoDrawable(uri)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = MediaViewHolder(
        LayoutInflater.from(parent.context).inflate(R.layout.media_view, parent, false),
    )

    override fun onBindViewHolder(holder: MediaViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewAttachedToWindow(holder: MediaViewHolder) {
        super.onViewAttachedToWindow(holder)

        holder.onViewAttachedToWindow()
    }

    override fun onViewDetachedFromWindow(holder: MediaViewHolder) {
        holder.onViewDetachedFromWindow()

        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: MediaViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    inner class MediaViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        // Views
        private val imageView = view.findViewById<GlideZoomImageView>(R.id.imageView)
        private var returningPhoto = false
        private var sheetsHeight = 0 to 0

        @OptIn(androidx.media3.common.util.UnstableApi::class)
        private val playerControlView =
            view.findViewById<PlayerControlView>(androidx.media3.ui.R.id.exo_controller)
        private val playerView = view.findViewById<PlayerView>(R.id.playerView)

        private var media: Media? = null
        private var motionPhoto: MotionPhoto? = null
        private var isCurrentlyDisplayedView = false
        private val mediaGestureListener = MediaGestureListener(
            context = itemView.context,
            onNavigate = onNavigate,
        )

        @OptIn(androidx.media3.common.util.UnstableApi::class)
        private val mediaPositionObserver: (Int?) -> Unit = { currentPosition: Int? ->
            isCurrentlyDisplayedView = currentPosition == bindingAdapterPosition

            val isVideo = media?.mediaType == MediaType.VIDEO || motionPhoto != null
            val isNowVideoPlayer = isCurrentlyDisplayedView && isVideo

            imageView.isVisible = !isNowVideoPlayer && !returningPhoto
            playerView.isVisible = isNowVideoPlayer

            if (!isNowVideoPlayer || localPlayerViewModel.fullscreenMode.value) {
                playerControlView.hideImmediately()
            } else {
                playerControlView.show()
            }

            val player = when (isNowVideoPlayer) {
                true -> localPlayerViewModel.exoPlayer
                false -> null
            }

            playerView.player = player
            playerControlView.player = player

            // Update media gesture listener
            updateMediaGestureListener(isNowVideoPlayer)

            // Update native seek buttons visibility
            if (isNowVideoPlayer) {
                updateNativeSeekButtons()
            }
        }

        private val sheetsHeightObserver = { sheetsHeight: Pair<Int, Int> ->
            this.sheetsHeight = sheetsHeight
            applyViewport()
        }

        private fun applyViewport() {
            val (top, bottom) = sheetsHeight
            val insets = ViewCompat.getRootWindowInsets(itemView)?.getInsetsIgnoringVisibility(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val viewport = AlbumPhotoViewport(insets?.left ?: 0, top, insets?.right ?: 0, bottom)
            imageView.zoomable.setContentScale(viewport)
            imageView.zoomable.setAlignment(viewport)
            imageView.zoomable.setLimitOffsetWithinBaseVisibleRect(false)
            playerView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = viewport.left
                topMargin = viewport.top
                rightMargin = viewport.right
                bottomMargin = viewport.bottom
            }
        }

        @OptIn(androidx.media3.common.util.UnstableApi::class)
        private val fullscreenModeObserver = { fullscreenMode: Boolean ->
            if (media?.mediaType == MediaType.VIDEO) {
                if (fullscreenMode) playerControlView.hide() else playerControlView.show()
            }
        }

        private val displayedMediaToMotionPhotoObserver = { it: Pair<Media?, MotionPhoto?> ->
            val (displayedMedia, motionPhoto) = it
            this.motionPhoto = motionPhoto
            // Trigger a refresh of the UI
            mediaPositionObserver(localPlayerViewModel.mediaPosition.value)
        }

        private var observersJob: Job? = null
        private var textJob: Job? = null
        private var textDialog: AlertDialog? = null

        private fun showTextAt(x: Float, y: Float) {
            val active = media ?: return
            if (!allowTextRecognition || !isCurrentlyDisplayedView || !imageView.isVisible ||
                active.mediaType != MediaType.IMAGE || active.isTrashed) return
            val engine = AlbumIntelligence.of(itemView.context)
            if (!engine.canReadText) return
            val origin = itemView.findViewTreeLifecycleOwner() ?: return
            textJob?.cancel()
            textJob = origin.lifecycleScope.launch {
                val lines = engine.readText(active.uri, active.dateModified.time, active.sizeBytes)
                if (!isCurrentlyDisplayedView || !imageView.isAttachedToWindow || media != active) return@launch
                val line = lines.filter { it.contains(x, y) }.minByOrNull { it.area } ?: return@launch
                val context = itemView.context
                val text = TextView(context).apply {
                    text = line.text
                    textSize = 18f
                    setTextIsSelectable(true)
                    val padding = (24 * resources.displayMetrics.density).toInt()
                    setPadding(padding, padding / 2, padding, padding / 2)
                }
                textDialog?.dismiss()
                textDialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.albums_ai_photo_text)
                    .setView(text)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.copy) { _, _ ->
                        val clip = ClipData.newPlainText(context.getString(R.string.albums_ai_photo_text), line.text)
                        if (android.os.Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                        if (android.os.Build.VERSION.SDK_INT < 33)
                            Toast.makeText(context, R.string.albums_ai_text_copied, Toast.LENGTH_SHORT).show()
                    }.show()
            }
        }


        init {
            imageView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) applyViewport()
            }
            imageView.setOnClickListener {
                localPlayerViewModel.toggleFullscreenMode()
            }
            imageView.onViewLongPressListener = com.github.panpf.zoomimage.view.zoom.OnViewLongPressListener { _, point ->
                val size = imageView.zoomable.contentSizeState.value
                if (size.width > 0 && size.height > 0) {
                    val content = imageView.zoomable.touchPointToContentPointF(point)
                    showTextAt(content.x / size.width, content.y / size.height)
                }
            }
            playerView.setOnClickListener {
                localPlayerViewModel.toggleFullscreenMode()
            }

            // A single touch listener handles both edge taps and double taps.
            imageView.setOnTouchListener(mediaGestureListener)
            playerView.setOnTouchListener(mediaGestureListener)
        }

        @OptIn(androidx.media3.common.util.UnstableApi::class)
        private fun updateMediaGestureListener(isVideoPlayer: Boolean) {
            mediaGestureListener.edgeTapNavigationEnabled =
                localPlayerViewModel.edgeTapNavigationEnabled

            mediaGestureListener.doubleTapSeekEnabled =
                isVideoPlayer && localPlayerViewModel.doubleTapToSeekEnabled

            mediaGestureListener.seekTimeSeconds = localPlayerViewModel.doubleTapToSeekSeconds
            mediaGestureListener.player = when (
                isVideoPlayer && localPlayerViewModel.doubleTapToSeekEnabled
            ) {
                true -> localPlayerViewModel.exoPlayer
                false -> null
            }
        }

        @OptIn(androidx.media3.common.util.UnstableApi::class)
        private fun updateNativeSeekButtons() {
            val hideButtons = localPlayerViewModel.hideNativeSeekButtons

            // Update PlayerView to show/hide rewind and fast-forward buttons
            playerView.setShowRewindButton(!hideButtons)
            playerView.setShowFastForwardButton(!hideButtons)
        }

        fun bind(media: Media) {
            if (this.media?.uri != media.uri) {
                textJob?.cancel()
                textDialog?.dismiss()
            }
            this.media = media
            returningPhoto = false
            Glide.with(imageView).load(media.uri).dontTransform().listener(object : RequestListener<Drawable> {
                private fun ready() {
                    imageView.post {
                        if (media.uri.isSameMediaItem(sharedUri) &&
                            this@MediaViewHolder.media?.uri == media.uri) {
                            onImageReady(imageView, media.uri)
                        }
                    }
                }
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>,
                    isFirstResource: Boolean): Boolean {
                    if (media.uri.isSameMediaItem(sharedUri)) {
                        onImageReady(null, media.uri)
                    }
                    return false
                }
                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?,
                    dataSource: DataSource, isFirstResource: Boolean): Boolean { ready(); return false }
            }).into(imageView)
        }

        fun photoDrawable(expectedUri: Uri): Drawable? {
            if (media?.mediaType != MediaType.IMAGE || motionPhoto != null) return null
            if (media?.uri != expectedUri) return null
            val drawable = imageView.drawable ?: return null
            returningPhoto = true
            imageView.visibility = View.INVISIBLE
            return drawable
        }

        fun recycle() {
            textJob?.cancel()
            textDialog?.dismiss()
            textDialog = null
            media = null
            returningPhoto = false
            Glide.with(imageView).clear(imageView)
        }

        fun onViewAttachedToWindow() {
            observersJob = itemView.findViewTreeLifecycleOwner()?.lifecycleScope?.launch {
                launch {
                    localPlayerViewModel.mediaPosition.collectLatest(mediaPositionObserver)
                }
                launch {
                    localPlayerViewModel.sheetsHeight.collectLatest(sheetsHeightObserver)
                }
                launch {
                    localPlayerViewModel.fullscreenMode.collectLatest(fullscreenModeObserver)
                }
                launch {
                    localPlayerViewModel.displayedMediaToMotionPhoto.collectLatest(
                        displayedMediaToMotionPhotoObserver
                    )
                }
            }
        }

        @OptIn(androidx.media3.common.util.UnstableApi::class)
        fun onViewDetachedFromWindow() {
            textJob?.cancel()
            textDialog?.dismiss()
            textDialog = null
            observersJob?.cancel()
            observersJob = null

            mediaGestureListener.player = null
            playerView.player = null
            playerControlView.player = null
        }
    }
}
