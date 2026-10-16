/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import androidx.core.content.ContextCompat
import androidx.core.view.updateLayoutParams
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import org.arkui.albums.R

/** The same 20dp outer / 4dp inner corners and grouped rows used by SettingsLib. */
class AlbumPreferenceAdapter(group: PreferenceGroup) : PreferenceGroupAdapter(group) {
    private val outerRadius = if (group.key == "album_settings_root") 28 else 20
    override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        val view = holder.itemView
        val item = getItem(position) ?: return
        val density = view.resources.displayMetrics.density
        val category = item is PreferenceCategory
        val previous = if (position > 0) getItem(position - 1) else null
        val next = if (position + 1 < itemCount) getItem(position + 1) else null
        val first = previous == null || previous is PreferenceCategory || previous.parent != item.parent
        val last = next == null || next is PreferenceCategory || next.parent != item.parent
        view.updateLayoutParams<RecyclerView.LayoutParams> {
            topMargin = if (first || category) (12 * density).toInt() else (2 * density).toInt()
            bottomMargin = 0
        }
        if (category) {
            view.background = null
            return
        }
        val top = (if (first) outerRadius else 4) * density
        val bottom = (if (last) outerRadius else 4) * density
        val shape = ShapeAppearanceModel.builder()
            .setTopLeftCornerSize(top).setTopRightCornerSize(top)
            .setBottomLeftCornerSize(bottom).setBottomRightCornerSize(bottom).build()
        val fill = MaterialShapeDrawable(shape).apply {
            fillColor = ColorStateList.valueOf(ContextCompat.getColor(view.context,
                R.color.album_settings_card))
        }
        val mask = MaterialShapeDrawable(shape).apply { fillColor = ColorStateList.valueOf(-1) }
        view.background = RippleDrawable(ColorStateList.valueOf(MaterialColors.getColor(view,
            androidx.appcompat.R.attr.colorControlHighlight)), fill, mask)
    }
}
