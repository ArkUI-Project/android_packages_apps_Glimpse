/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 * Uses the SurfaceControl progressive blur API also used by ArkAssistant.
 */
package org.arkui.albums.albums

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.PopupWindow
import androidx.core.view.ViewCompat
import com.google.android.material.color.MaterialColors
import java.util.function.Consumer
import kotlin.math.roundToInt

/** A separate application window is required: blur must sample the photos below the controls. */
class PlatformBlurPanel(private val host: AlbumBlurHost) : AlbumBlurHost.Attachment {
    private val manager = host.context.getSystemService(WindowManager::class.java)
    private val preferences = host.context.getSharedPreferences("albums", 0)
    private var systemBlur = manager.isCrossWindowBlurEnabled
    private var controls: View? = null
    private var originalParams: ViewGroup.LayoutParams? = null
    private var popup: PopupWindow? = null
    private var panel: Panel? = null
    private var closed = false
    private val position = IntArray(2)
    private var geometry = intArrayOf(-1, -1, -1, -1)
    private val density = host.resources.displayMetrics.density
    private val ramp = (88 * density).roundToInt()
    private val observer = host.viewTreeObserver
    private val enabled get() = systemBlur && preferences.getBoolean("progressive_blur", false)
    private val blurListener = Consumer<Boolean> {
        systemBlur = it
        panel?.invalidate()
        host.invalidate()
    }
    private val preferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "progressive_blur") {
            panel?.invalidate()
            host.invalidate()
        }
    }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        synchronize()
        true
    }

    init {
        observer.addOnPreDrawListener(preDraw)
        manager.addCrossWindowBlurEnabledListener(host.context.mainExecutor, blurListener)
        preferences.registerOnSharedPreferenceChangeListener(preferencesListener)
    }

    private fun synchronize() {
        if (closed || !host.isAttachedToWindow) return
        if (controls == null) {
            if (host.width <= 0 || host.height <= 0 || host.childCount != 1) return
            val child = host.getChildAt(0)
            controls = child
            originalParams = child.layoutParams
            host.reserveHeight(host.height)
            host.removeView(child)
            val content = Panel().also { panel = it }
            content.addView(child, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            popup = PopupWindow(content, host.width, host.height + ramp, false).apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                isTouchable = true
                isOutsideTouchable = false
                setTouchModal(false)
                setIsLaidOutInScreen(true)
                // The controls already reserve the gesture inset as padding. Fitting the
                // popup to the inset display frame would move the whole panel above it.
                isClippingEnabled = false
                isAttachedInDecor = false
                elevation = 0f
                animationStyle = 0
                enterTransition = null
                exitTransition = null
                inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
        }
        val child = controls ?: return
        val window = popup ?: return
        // Keep focus in the activity and hide controls when a dialog, search, or fullscreen
        // viewer hides their anchor. Include ancestor alpha during existing fade animations.
        var alpha = 1f
        var ancestor: View? = host
        while (ancestor != null) {
            alpha *= ancestor.alpha
            ancestor = ancestor.parent as? View
        }
        if (!host.isShown || !host.hasWindowFocus() || child.visibility != View.VISIBLE || alpha <= 0f) {
            if (window.isShowing) window.dismiss()
            return
        }
        host.getLocationOnScreen(position)
        // Measure after reparenting as well: the motion-photo button can change the toolbar height.
        child.measure(View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val height = child.measuredHeight
        if (height <= 0) return
        host.reserveHeight(height)
        val values = intArrayOf(position[0], position[1] - ramp, host.width, height + ramp)
        panel?.apply {
            this.alpha = alpha
            updateAppearance()
        }
        if (!window.isShowing) {
            window.width = values[2]
            window.height = values[3]
            window.showAtLocation(host, Gravity.TOP or Gravity.LEFT, values[0], values[1])
            geometry = values
        } else if (!geometry.contentEquals(values)) {
            window.update(values[0], values[1], values[2], values[3])
            geometry = values
        }
    }

    private inner class Panel : FrameLayout(host.context) {
        private val paint = Paint()
        private val location = IntArray(2)
        private var lastEnabled: Boolean? = null
        private val tint = MaterialColors.getColor(host,
            com.google.android.material.R.attr.colorSurfaceContainer)
        private val touchRegion = ViewTreeObserver.OnComputeInternalInsetsListener { insets ->
            insets.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            val gestureInset = host.rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())
                ?.bottom ?: 0
            insets.touchableRegion.set(0, ramp, width, (height - gestureInset).coerceAtLeast(ramp))
        }
        private val blur = ViewTreeObserver.OnPreDrawListener {
            updateAppearance()
            val root = viewRootImpl
            val surface = root?.surfaceControl
            if (surface != null && surface.isValid) {
                getLocationInSurface(location)
                SurfaceControl.Transaction().use { transaction ->
                    if (enabled && width > 0 && height > 0) {
                        transaction.setProgressiveBlurRegion(surface, location[0].toFloat(),
                            location[1].toFloat(), (location[0] + width).toFloat(),
                            (location[1] + height).toFloat(), (56 * density).roundToInt().coerceIn(1, 256))
                    } else {
                        transaction.setBlurRegions(surface, emptyArray())
                    }
                    root.applyTransactionOnDraw(transaction)
                }
            }
            true
        }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> insets }
        }

        fun updateAppearance() {
            if (lastEnabled == enabled) return
            lastEnabled = enabled
            host.setBlurExtent(if (enabled) ramp else 0)
            controls?.background?.mutate()?.alpha = if (enabled) 190 else 255
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnComputeInternalInsetsListener(touchRegion)
            viewTreeObserver.addOnPreDrawListener(blur)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!enabled) return
            val rgb = tint and 0x00ffffff
            paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(),
                intArrayOf(rgb, rgb or 0x18000000, rgb or 0x80000000.toInt()),
                floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnComputeInternalInsetsListener(touchRegion)
            viewTreeObserver.removeOnPreDrawListener(blur)
            viewRootImpl?.surfaceControl?.takeIf { it.isValid }?.let { surface ->
                SurfaceControl.Transaction().use { it.setBlurRegions(surface, emptyArray()).apply() }
            }
            super.onDetachedFromWindow()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        if (observer.isAlive) observer.removeOnPreDrawListener(preDraw)
        manager.removeCrossWindowBlurEnabledListener(blurListener)
        preferences.unregisterOnSharedPreferenceChangeListener(preferencesListener)
        popup?.dismiss()
        controls?.let { child ->
            (child.parent as? ViewGroup)?.removeView(child)
            child.background?.alpha = 255
            host.addView(child, originalParams)
        }
        host.reserveHeight(0)
        host.setBlurExtent(0)
        controls = null
        popup = null
        panel = null
    }
}
