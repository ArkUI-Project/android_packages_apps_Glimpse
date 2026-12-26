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
import android.graphics.Rect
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
    private val popupBounds = Rect()
    private val density = host.resources.displayMetrics.density
    private val ramp = (88 * density).roundToInt()
    private val blurRadius = (56 * density).roundToInt().coerceIn(1, 256)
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
        panel?.apply {
            this.alpha = alpha
            updateAppearance()
        }
        val x = position[0]
        val y = position[1] - ramp
        val panelHeight = height + ramp
        if (!window.isShowing) {
            window.width = host.width
            window.height = panelHeight
            window.showAtLocation(host, Gravity.TOP or Gravity.LEFT, x, y)
        } else {
            if (popupBounds.left == x && popupBounds.top == y &&
                popupBounds.width() == host.width && popupBounds.height() == panelHeight) return
            window.update(x, y, host.width, panelHeight)
        }
        popupBounds.set(x, y, x + host.width, y + panelHeight)
    }

    private inner class Panel : FrameLayout(host.context) {
        private val paint = Paint()
        private val location = IntArray(2)
        private val region = Rect()
        private val appliedRegion = Rect()
        private var appliedLayerId = -1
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
            updateBlurRegion()
            true
        }

        private fun updateBlurRegion() {
            val root = viewRootImpl ?: return
            val surface = root.surfaceControl
            if (surface == null || !surface.isValid) {
                appliedLayerId = -1
                return
            }
            if (lastEnabled == true && width > 0 && height > 0) {
                getLocationInSurface(location)
                region.set(location[0], location[1], location[0] + width, location[1] + height)
            } else {
                region.setEmpty()
            }
            // The compositor keeps sampling live photos until the region changes. A
            // replacement layer needs its own transaction even at identical bounds.
            val layerId = surface.layerId
            if (layerId == appliedLayerId && region == appliedRegion) return
            SurfaceControl.Transaction().use { transaction ->
                if (region.isEmpty) {
                    transaction.setBlurRegions(surface, emptyArray())
                } else {
                    transaction.setProgressiveBlurRegion(surface, region.left.toFloat(),
                        region.top.toFloat(), region.right.toFloat(), region.bottom.toFloat(),
                        blurRadius)
                }
                if (root.applyTransactionOnDraw(transaction)) {
                    appliedLayerId = layerId
                    appliedRegion.set(region)
                }
            }
        }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> insets }
        }

        fun updateAppearance() {
            val showBlur = enabled
            if (lastEnabled == showBlur) return
            lastEnabled = showBlur
            host.setBlurExtent(if (showBlur) ramp else 0)
            controls?.background?.mutate()?.alpha = if (showBlur) 190 else 255
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnComputeInternalInsetsListener(touchRegion)
            viewTreeObserver.addOnPreDrawListener(blur)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (h == oldh || h <= 0) return
            val rgb = tint and 0x00ffffff
            paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                intArrayOf(rgb, rgb or 0x18000000, rgb or 0x80000000.toInt()),
                floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (lastEnabled != true) return
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }

        override fun onDetachedFromWindow() {
            appliedLayerId = -1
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
