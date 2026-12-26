/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-FileCopyrightText: 2023-2026 IacobIacob01
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 * ReFra's date sections, rounded album covers and media badges, adapted to Views.
 */

package org.arkui.albums.albums

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import org.arkui.albums.R
import org.arkui.albums.ext.isSameMediaItem
import java.text.DateFormat
import java.util.Date

internal sealed class AlbumRow(val key: String) {
    data class Heading(val label: String, val section: String) : AlbumRow("heading:$section")
    data class Photo(val media: AlbumMedia, val selected: Boolean) : AlbumRow("media:${media.uri}")
    data class Memories(val section: String, val items: List<AlbumMemory>, val hero: Boolean = false) :
        AlbumRow("memories:$section")
    data class Folder(val album: DeviceAlbum) : AlbumRow("album:${album.key}")
    data class Action(val title: String, val subtitle: String, val icon: Int, val action: String,
        val preview: Uri? = null) :
        AlbumRow("action:$action")
}

internal class AlbumGridAdapter(
    private val onPhotoClick: (AlbumMedia, View) -> Unit,
    private val onPhotoLongClick: (AlbumMedia) -> Unit,
    private val onAlbumClick: (DeviceAlbum, View) -> Unit,
    private val onAlbumLongClick: (DeviceAlbum, View) -> Unit,
    private val onAction: (String) -> Unit,
) : ListAdapter<AlbumRow, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<AlbumRow>() {
    override fun areItemsTheSame(oldItem: AlbumRow, newItem: AlbumRow) = oldItem.key == newItem.key
    override fun areContentsTheSame(oldItem: AlbumRow, newItem: AlbumRow) = oldItem == newItem
}) {
    fun photoPosition(uri: Uri) = currentList.indexOfFirst {
        it is AlbumRow.Photo && it.media.uri.isSameMediaItem(uri)
    }

    fun photoView(uri: Uri, grid: RecyclerView): ImageView? {
        val position = photoPosition(uri)
        if (position < 0) return null
        val holder = grid.findViewHolderForAdapterPosition(position) as? PhotoHolder ?: return null
        return holder.image.takeIf { holder.mediaUri?.isSameMediaItem(uri) == true && holder.imageReady }
    }

    fun prepareReturnPhoto(uri: Uri, grid: RecyclerView, preview: Drawable?): ImageView? {
        val position = photoPosition(uri)
        if (position < 0) return null
        val holder = grid.findViewHolderForAdapterPosition(position) as? PhotoHolder ?: return null
        if (holder.mediaUri?.isSameMediaItem(uri) != true) return null
        if (preview != null) {
            Glide.with(holder.image).clear(holder.image)
            holder.image.setImageDrawable(preview)
            holder.imageReady = true
        }
        return holder.image.takeIf { holder.imageReady }
    }

    fun reloadPhoto(uri: Uri) {
        val position = photoPosition(uri)
        if (position >= 0) notifyItemChanged(position)
    }

    fun albumView(key: String, grid: RecyclerView): ImageView? {
        val position = currentList.indexOfFirst { it is AlbumRow.Folder && it.album.key == key }
        if (position < 0) return null
        val holder = grid.findViewHolderForAdapterPosition(position) as? FolderHolder ?: return null
        return holder.image.takeIf { holder.albumKey == key }
    }

    fun isFullWidth(position: Int) = when (currentList.getOrNull(position)) {
        is AlbumRow.Heading -> true
        is AlbumRow.Action, is AlbumRow.Memories -> true
        else -> false
    }

    override fun getItemViewType(position: Int) = when (val row = getItem(position)) {
        is AlbumRow.Heading -> 0
        is AlbumRow.Photo -> 1
        is AlbumRow.Folder -> 2
        is AlbumRow.Memories -> if (row.hero) 5 else 6
        is AlbumRow.Action -> if (getItem(position).key == "action:${AlbumLibrary.TRASH}") 4 else 3
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val context = parent.context
        return when (viewType) {
            0 -> HeadingHolder(TextView(context).apply {
                setPadding(dp(24), dp(24), dp(24), dp(16))
                textSize = 20f
                letterSpacing = -0.02f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
                ViewCompat.setAccessibilityHeading(this, true)
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            })
            1 -> PhotoHolder(SquareCard(context).apply {
                radius = dp(10).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
            })
            2 -> FolderHolder(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(20))
                val shape = ShapeAppearanceModel.builder().setAllCornerSizes(dp(30).toFloat()).build()
                background = RippleDrawable(
                    ColorStateList.valueOf(color(androidx.appcompat.R.attr.colorControlHighlight)),
                    MaterialShapeDrawable(shape).apply {
                        fillColor = ColorStateList.valueOf(color(com.google.android.material.R.attr.colorSurfaceContainerLow))
                    }, MaterialShapeDrawable(shape).apply { setTint(Color.WHITE) })
                clipToOutline = true
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    setMargins(dp(8), dp(8), dp(8), dp(8))
                }
            })
            5, 6 -> MemoryHolder(AlbumMemoryCarousel(context, viewType == 5, onAction).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            })
            else -> ActionHolder(MaterialCardView(context).apply {
                radius = dp(28).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(color(com.google.android.material.R.attr.colorSurfaceContainerHigh))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    setMargins(dp(16), dp(6), dp(16), dp(6))
                }
            }, compact = viewType == 4)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is AlbumRow.Heading -> (holder as HeadingHolder).text.text = row.label
            is AlbumRow.Photo -> (holder as PhotoHolder).bind(row)
            is AlbumRow.Folder -> (holder as FolderHolder).bind(row.album)
            is AlbumRow.Memories -> (holder as MemoryHolder).carousel.bind(row.items)
            is AlbumRow.Action -> (holder as ActionHolder).bind(row)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        when (holder) {
            is PhotoHolder -> {
                holder.mediaUri = null
                holder.imageReady = false
                clearAlbumImage(holder.image)
            }
            is FolderHolder -> clearAlbumImage(holder.image)
            is ActionHolder -> clearAlbumImage(holder.image)
        }
        super.onViewRecycled(holder)
    }

    private class MemoryHolder(val carousel: AlbumMemoryCarousel) : RecyclerView.ViewHolder(carousel)

    private class HeadingHolder(val text: TextView) : RecyclerView.ViewHolder(text)

    private inner class PhotoHolder(val card: SquareCard) : RecyclerView.ViewHolder(card) {
        var mediaUri: Uri? = null
        var imageReady = false
        val image = ImageView(card.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val badge = TextView(card.context).apply {
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(12), dp(6), dp(5))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0xb3000000.toInt()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val check = ImageView(card.context).apply {
            setImageResource(R.drawable.ic_check_circle)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setBackgroundColor(0x553b5590)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val heart = ImageView(card.context).apply {
            setImageResource(R.drawable.ic_album_heart)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            card.isTransitionGroup = false
            card.addView(FrameLayout(card.context).apply {
                addView(image, FrameLayout.LayoutParams(-1, -1))
                addView(badge, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                addView(heart, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.START).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
                addView(check, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }, ViewGroup.LayoutParams(-1, -1))
        }

        fun bind(row: AlbumRow.Photo) {
            val media = row.media
            mediaUri = media.uri
            imageReady = false
            ViewCompat.setTransitionName(image, AlbumTransitions.mediaName(media.uri))
            Glide.with(image).load(media.uri).disallowHardwareConfig().dontTransform()
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>,
                        isFirstResource: Boolean): Boolean {
                        if (mediaUri == media.uri) imageReady = false
                        return false
                    }

                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?,
                        dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        if (mediaUri == media.uri) imageReady = true
                        return false
                    }
                })
                .placeholder(R.drawable.thumbnail_placeholder).into(image)
            check.isVisible = row.selected
            heart.isVisible = media.favorite
            card.strokeWidth = if (row.selected) card.dp(3) else 0
            card.strokeColor = card.color(androidx.appcompat.R.attr.colorPrimary)
            card.isSelected = row.selected
            val parts = mutableListOf<String>()
            if (media.video) {
                val seconds = media.duration / 1000
                parts += String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
            }
            if (media.trashed && media.expires > 0) {
                parts += card.context.getString(R.string.albums_expires,
                    DateFormat.getDateInstance(DateFormat.SHORT).format(Date(media.expires)))
            }
            badge.text = parts.joinToString(" · ")
            badge.isVisible = parts.isNotEmpty()
            card.contentDescription = buildString {
                append(media.name)
                append(", ")
                append(DateFormat.getDateInstance().format(Date(media.timestamp)))
                if (media.favorite) append(", ${card.context.getString(R.string.albums_favorites)}")
                if (parts.isNotEmpty()) append(", ${parts.joinToString()}")
            }
            ViewCompat.setStateDescription(card, card.context.getString(
                if (row.selected) R.string.albums_selected_state else R.string.albums_not_selected_state))
            card.setOnClickListener { onPhotoClick(media, image) }
            card.setOnLongClickListener { onPhotoLongClick(media); true }
        }
    }

    private inner class FolderHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        var albumKey: String? = null
        val image = ImageView(root.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val cover = SquareCard(root.context).apply {
            radius = dp(22).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(color(com.google.android.material.R.attr.colorSurfaceContainer))
            addView(image, ViewGroup.LayoutParams(-1, -1))
        }
        private val title = TextView(root.context).apply {
            textSize = 20f
            letterSpacing = -0.02f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(12), dp(8), 0)
        }
        private val subtitle = TextView(root.context).apply {
            textSize = 14f
            setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(dp(8), dp(4), dp(8), 0)
        }

        init {
            root.addView(cover, LinearLayout.LayoutParams(-1, -2))
            root.addView(title)
            root.addView(subtitle)
            root.isFocusable = true
            root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            listOf(cover, image, title, subtitle).forEach {
                it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        fun bind(album: DeviceAlbum) {
            albumKey = album.key
            image.transitionName = AlbumTransitions.albumName(album.key)
            cover.shapeAppearanceModel = ShapeAppearanceModel.builder()
                .setAllCornerSizes(root.dp(22).toFloat())
                .setTopRightCornerSize(root.dp(if (album.pinned) 48 else 22).toFloat()).build()
            title.text = album.name
            subtitle.text = root.resources.getQuantityString(R.plurals.albums_items,
                album.media.size, album.media.size)
            if (album.pinned) subtitle.append(" · ${root.context.getString(R.string.albums_pinned)}")
            image.scaleType = if (album.cover == null) ImageView.ScaleType.CENTER else ImageView.ScaleType.CENTER_CROP
            Glide.with(image).load(album.cover?.uri).disallowHardwareConfig().dontTransform()
                .placeholder(R.drawable.ic_albums).into(image)
            root.contentDescription = "${title.text}, ${subtitle.text}"
            root.setOnClickListener { onAlbumClick(album, image) }
            root.setOnLongClickListener { onAlbumLongClick(album, root); true }
        }
    }

    private inner class ActionHolder(val card: MaterialCardView, compact: Boolean) : RecyclerView.ViewHolder(card) {
        val image = ImageView(card.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val cover = MaterialCardView(card.context).apply {
            radius = dp(20).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            addView(image, ViewGroup.LayoutParams(-1, -1))
        }
        private val icon = ImageView(card.context)
        private val title = TextView(card.context).apply {
            textSize = if (compact) 18f else 24f
            setTypeface(typeface, Typeface.BOLD)
        }
        private val subtitle = TextView(card.context).apply { textSize = 14f }
        private val content = LinearLayout(card.context).apply {
            orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (compact) 88 else 168)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        private val text = LinearLayout(card.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }

        init {
            content.addView(icon, LinearLayout.LayoutParams(card.dp(44), card.dp(44)).apply {
                if (compact) marginEnd = card.dp(16) else bottomMargin = card.dp(12)
            })
            content.addView(text, if (compact) LinearLayout.LayoutParams(0, -2, 1f)
                else LinearLayout.LayoutParams(-1, -2))
            card.addView(FrameLayout(card.context).apply {
                addView(content, FrameLayout.LayoutParams(-1, -2))
                if (!compact) addView(cover, FrameLayout.LayoutParams(dp(104), dp(120),
                    Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(20) })
            }, ViewGroup.LayoutParams(-1, -2))
        }

        fun bind(row: AlbumRow.Action) {
            val colors = when (row.action) {
                AlbumLibrary.FAVORITES -> com.google.android.material.R.attr.colorPrimaryContainer to
                    com.google.android.material.R.attr.colorOnPrimaryContainer
                AlbumLibrary.VIDEOS -> com.google.android.material.R.attr.colorTertiaryContainer to
                    com.google.android.material.R.attr.colorOnTertiaryContainer
                else -> com.google.android.material.R.attr.colorSurfaceContainerHigh to
                    com.google.android.material.R.attr.colorOnSurface
            }
            val tone = card.color(colors.second)
            card.setCardBackgroundColor(card.color(colors.first))
            title.setTextColor(tone)
            subtitle.setTextColor(tone)
            icon.background = AlbumShapes.drawable(if (row.action == AlbumLibrary.FAVORITES)
                AlbumShapes.HEART else AlbumShapes.COOKIE_4).apply { setTint(tone) }
            icon.setPadding(card.dp(10), card.dp(10), card.dp(10), card.dp(10))
            icon.setImageResource(row.icon)
            icon.imageTintList = ColorStateList.valueOf(card.color(colors.first))
            title.text = row.title
            subtitle.text = row.subtitle
            cover.isVisible = row.preview != null
            content.setPadding(card.dp(20), card.dp(20),
                card.dp(if (row.preview != null) 144 else 20), card.dp(20))
            if (row.preview != null) Glide.with(image).load(row.preview).disallowHardwareConfig().centerCrop().into(image)
            else Glide.with(image).clear(image)
            card.contentDescription = "${row.title}, ${row.subtitle}"
            card.setOnClickListener { onAction(row.action) }
        }
    }

    private class SquareCard(context: Context) : MaterialCardView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec,
                View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.EXACTLY))
        }
    }
}

internal fun View.dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
internal fun View.color(attribute: Int) = MaterialColors.getColor(this, attribute)

// RecyclerView recycles its children while the activity is being torn down;
// Glide.with(view) throws IllegalArgumentException for a destroyed activity.
internal fun clearAlbumImage(image: ImageView) {
    var context: Context? = image.context
    while (context != null) {
        if (context is Activity) {
            if (context.isDestroyed) return
            break
        }
        context = (context as? ContextWrapper)?.baseContext
    }
    Glide.with(image).clear(image)
}
