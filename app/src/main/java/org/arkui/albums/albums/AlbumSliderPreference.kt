/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import android.content.Context
import android.content.res.TypedArray
import android.util.AttributeSet
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.slider.Slider
import org.arkui.albums.R
import kotlin.math.roundToInt

/** Integer preference using the same large Material slider treatment as system settings. */
class AlbumSliderPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    Preference(context, attrs, androidx.preference.R.attr.seekBarPreferenceStyle) {
    private var minimum = 0
    private var maximum = 100
    private var increment = 1
    private var current = 0

    init {
        layoutResource = R.layout.album_preference_slider
        isSelectable = false
        context.obtainStyledAttributes(attrs, intArrayOf(androidx.preference.R.attr.min,
            android.R.attr.max, androidx.preference.R.attr.seekBarIncrement)).use {
            minimum = it.getInt(0, 0)
            maximum = it.getInt(1, 100)
            increment = it.getInt(2, 1)
        }
    }

    fun setRange(min: Int, max: Int, step: Int) {
        require(max > min && step > 0 && (max - min) % step == 0)
        minimum = min
        maximum = max
        increment = step
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): Any = a.getInt(index, minimum)

    override fun onSetInitialValue(defaultValue: Any?) {
        val stored = getPersistedInt(defaultValue as? Int ?: minimum).coerceIn(minimum, maximum)
        current = (minimum + ((stored - minimum).toFloat() / increment).roundToInt() * increment)
            .coerceIn(minimum, maximum)
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val number = holder.findViewById(R.id.albumSliderValue) as TextView
        val slider = holder.findViewById(R.id.albumPreferenceSlider) as Slider
        number.text = current.toString()
        slider.clearOnChangeListeners()
        slider.valueTo = maximum.toFloat()
        slider.valueFrom = minimum.toFloat()
        slider.stepSize = increment.toFloat()
        slider.value = current.toFloat()
        slider.isEnabled = isEnabled
        slider.contentDescription = title
        slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                val next = value.roundToInt()
                if (callChangeListener(next)) {
                    current = next
                    persistInt(current)
                    number.text = current.toString()
                } else slider.value = current.toFloat()
            }
        }
    }
}
