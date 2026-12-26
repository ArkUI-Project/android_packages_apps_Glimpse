/* SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.arkui.albums.albums

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.card.MaterialCardView
import org.arkui.albums.R
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun AlbumMemory.title(context: Context): String = when (kind) {
    AlbumMemory.Kind.ON_THIS_DAY -> context.getString(R.string.albums_on_this_day)
    AlbumMemory.Kind.TRIP -> date.format(DateTimeFormatter.ofPattern(
        android.text.format.DateFormat.getBestDateTimePattern(
            context.resources.configuration.locales[0], "yMMMM"),
        context.resources.configuration.locales[0]))
    AlbumMemory.Kind.SCENE -> context.getString(R.string.albums_ai_scene_date,
        checkNotNull(scene).title(context), date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(context.resources.configuration.locales[0])))
    AlbumMemory.Kind.PERSON -> context.getString(R.string.albums_ai_scene_date,
        checkNotNull(person), date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(context.resources.configuration.locales[0])))
    AlbumMemory.Kind.RECENT -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
        .withLocale(context.resources.configuration.locales[0]))
}

internal class AlbumMemoryCarousel(
    context: Context,
    private val hero: Boolean,
    private val onOpen: (String) -> Unit,
) : LinearLayout(context) {
    private var memories = emptyList<AlbumMemory>()
    private val manager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    private val pager = PagerSnapHelper()
    private val indicator = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
        setPadding(0, dp(4), 0, dp(8))
    }
    private val cards = object : RecyclerView.Adapter<Card>() {
        override fun getItemCount() = memories.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card()
        override fun onBindViewHolder(holder: Card, position: Int) = holder.bind(memories[position])
        override fun onViewRecycled(holder: Card) = clearAlbumImage(holder.photo)
    }
    private val list = RecyclerView(context).apply {
        layoutManager = manager
        adapter = cards
        itemAnimator = null
        clipToPadding = false
        setPadding(dp(16), dp(6), dp(16), 0)
        pager.attachToRecyclerView(this)
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) refreshIndicator()
            }
        })
    }

    init {
        orientation = VERTICAL
        addView(list, LayoutParams(-1, dp(if (hero) 232 else 268)))
        if (hero) addView(indicator, LayoutParams(-1, -2))
    }

    fun bind(items: List<AlbumMemory>) {
        if (memories == items) return
        memories = items
        cards.notifyDataSetChanged()
        list.scrollToPosition(0)
        refreshIndicator(0)
    }

    private fun refreshIndicator(page: Int = pager.findSnapView(manager)?.let(manager::getPosition) ?: 0) {
        indicator.visibility = if (memories.size > 1) View.VISIBLE else View.GONE
        indicator.text = memories.indices.joinToString("  ") { if (it == page) "●" else "○" }
        indicator.contentDescription = if (memories.isEmpty()) null else
            context.getString(R.string.albums_memory_page, page + 1, memories.size)
    }

    private inner class Card : RecyclerView.ViewHolder(MaterialCardView(context)) {
        private val card = itemView as MaterialCardView
        val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            textSize = if (hero) 20f else 22f
            maxLines = 2
        }
        private val summary = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
        }

        init {
            card.radius = dp(28).toFloat()
            card.strokeWidth = 0
            card.cardElevation = 0f
            card.isFocusable = true
            card.setCardBackgroundColor(color(com.google.android.material.R.attr.colorSurfaceContainerHigh))
            card.addView(FrameLayout(context).apply {
                addView(photo, FrameLayout.LayoutParams(-1, -1))
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    setPadding(dp(18), dp(40), dp(18), dp(17))
                    background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.TRANSPARENT, 0xcc000000.toInt()))
                    addView(title)
                    addView(summary)
                }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                if (hero) addView(TextView(context).apply {
                    text = "↗"
                    textSize = 22f
                    gravity = Gravity.CENTER
                    setTextColor(Color.BLACK)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.WHITE)
                    }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(12)
                    marginEnd = dp(12)
                })
            }, ViewGroup.LayoutParams(-1, -1))
        }

        fun bind(memory: AlbumMemory) {
            val available = (list.width - list.paddingLeft - list.paddingRight).coerceAtLeast(dp(100))
            card.layoutParams = RecyclerView.LayoutParams(
                if (hero) available else (available * .84f).toInt(), -1).apply {
                if (!hero) marginEnd = dp(8)
            }
            title.text = memory.title(context)
            summary.text = resources.getQuantityString(R.plurals.albums_items,
                memory.items.size, memory.items.size)
            card.contentDescription = "${title.text}, ${summary.text}"
            card.setOnClickListener { onOpen(memory.id) }
            Glide.with(photo).load(memory.cover.uri).disallowHardwareConfig().centerCrop()
                .placeholder(R.drawable.thumbnail_placeholder).into(photo)
        }
    }
}
