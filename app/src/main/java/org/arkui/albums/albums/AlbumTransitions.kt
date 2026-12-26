/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.transition.Transition
import android.transition.TransitionInflater
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.ImageView
import androidx.core.app.ActivityOptionsCompat
import org.arkui.albums.R
import org.arkui.albums.ext.isSameMediaItem

object AlbumTransitions {
    const val EXTRA_INTERNAL_PAGE = "org.arkui.albums.internal_page"
    const val EXTRA_SHARED_MEDIA = "org.arkui.albums.shared_media"
    const val EXTRA_RETURN_MEDIA = "org.arkui.albums.return_media"
    private var pendingPreview: Pair<String, Drawable>? = null
    private var returningPreview: Pair<Uri, Drawable>? = null
    fun mediaName(uri: Uri) = "album_media:$uri"
    fun albumName(key: String) = "album_cover:$key"

    fun pageOptions(context: Context): ActivityOptionsCompat =
        ActivityOptionsCompat.makeCustomAnimation(
            context, R.anim.album_page_enter, R.anim.album_page_cover,
        )

    fun openPage(activity: Activity, intent: Intent, sharedOptions: Bundle? = null) {
        intent.putExtra(EXTRA_INTERNAL_PAGE, true)
        activity.startActivity(intent, sharedOptions ?: pageOptions(activity).toBundle())
    }

    fun configurePageReturn(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_CLOSE,
                R.anim.album_page_reveal,
                R.anim.album_page_exit,
            )
        } else {
            activity.window.setWindowAnimations(R.style.Animation_Albums_Page)
        }
    }

    fun animateContent(view: View, offsetX: Float, offsetY: Float) {
        resetContent(view)
        if (!ValueAnimator.areAnimatorsEnabled()) return
        view.alpha = 0.7f
        view.translationX = offsetX
        view.translationY = offsetY
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setInterpolator(AnimationUtils.loadInterpolator(
                view.context, android.R.interpolator.fast_out_slow_in,
            ))
            .setDuration(ENTER_DURATION)
            .start()
    }

    fun resetContent(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
    }

    fun photoOptions(activity: Activity, view: View, uri: Uri): Bundle? {
        return sharedOptions(activity, view, mediaName(uri))
    }

    fun albumOptions(activity: Activity, view: View, key: String): Bundle? {
        return sharedOptions(activity, view, albumName(key))
    }

    private fun sharedOptions(activity: Activity, view: View, name: String): Bundle? {
        if (!ValueAnimator.areAnimatorsEnabled() || !view.isAttachedToWindow ||
            !view.isLaidOut || !view.isShown
        ) return null
        val drawable = (view as? ImageView)?.drawable ?: return null
        pendingPreview = name to (drawable.constantState?.newDrawable(activity.resources)?.mutate() ?: drawable)
        view.transitionName = name
        activity.window.apply {
            exitTransition = platformTransition(activity, android.R.transition.fade, ENTER_DURATION)
            reenterTransition = platformTransition(activity, android.R.transition.fade, RETURN_DURATION)
            sharedElementExitTransition = photoTransform(activity, ENTER_DURATION)
            sharedElementReenterTransition = photoTransform(activity, RETURN_DURATION)
            allowEnterTransitionOverlap = true
            allowReturnTransitionOverlap = true
            transitionBackgroundFadeDuration = RETURN_DURATION
        }
        return ActivityOptions.makeSceneTransitionAnimation(activity, view, view.transitionName).toBundle()
    }

    fun takePreview(name: String): Drawable? {
        val preview = pendingPreview
        pendingPreview = null
        return preview?.second?.takeIf { preview.first == name }
    }

    fun rememberReturnPreview(uri: Uri, drawable: Drawable) {
        returningPreview = uri to (drawable.constantState?.newDrawable()?.mutate() ?: drawable)
    }

    fun takeReturnPreview(uri: Uri): Drawable? {
        val preview = returningPreview
        returningPreview = null
        return preview?.second?.takeIf { preview.first.isSameMediaItem(uri) }
    }

    fun configureSharedElements(activity: Activity) {
        activity.window.apply {
            enterTransition = platformTransition(activity, android.R.transition.fade, ENTER_DURATION)
            returnTransition = platformTransition(activity, android.R.transition.fade, RETURN_DURATION)
            sharedElementEnterTransition = photoTransform(activity, ENTER_DURATION)
            sharedElementReturnTransition = photoTransform(activity, RETURN_DURATION)
            allowEnterTransitionOverlap = true
            allowReturnTransitionOverlap = true
            transitionBackgroundFadeDuration = RETURN_DURATION
        }
    }

    private fun photoTransform(context: Context, duration: Long): Transition =
        platformTransition(context, android.R.transition.move, duration)

    private fun platformTransition(context: Context, resource: Int, duration: Long): Transition =
        TransitionInflater.from(context).inflateTransition(resource).setDuration(duration)

    private const val ENTER_DURATION = 240L
    private const val RETURN_DURATION = 200L

}
