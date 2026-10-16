/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.albums

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.arkui.albums.R
import java.lang.ref.WeakReference

/** Protects a hidden collection and its viewer/editor with the trusted system password UI. */
internal class AlbumPrivacyGate(private val activity: AppCompatActivity) : DefaultLifecycleObserver {
    private val content = activity.findViewById<View>(android.R.id.content)
    private val accessibility = content.importantForAccessibility
    private val dialogs = mutableListOf<WeakReference<Dialog>>()
    private var authenticating = false
    private val confirmation = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        authenticating = false
        if (activity.isFinishing || activity.isDestroyed) return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            AlbumPrivacySession.unlock()
            reveal()
        } else {
            AlbumPrivacySession.close()
        }
    }

    init {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        conceal()
        // Only the outstanding request survives recreation, never an authorization decision.
        authenticating = activity.savedStateRegistry.consumeRestoredStateForKey(STATE_KEY)
            ?.getBoolean("pending") ?: false
        activity.savedStateRegistry.registerSavedStateProvider(STATE_KEY) {
            Bundle().apply { putBoolean("pending", authenticating) }
        }
        AlbumPrivacySession.attach(activity, this)
        activity.lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        if (AlbumPrivacySession.unlocked) reveal() else conceal()
    }

    override fun onResume(owner: LifecycleOwner) {
        if (activity.isFinishing) return
        if (AlbumPrivacySession.unlocked) {
            reveal()
            return
        }
        conceal()
        if (authenticating) return
        authenticating = true
        try {
            // Settings handles both verification and initial system password setup. Do not
            // request a credential/token or fall back to an ordinary device unlock prompt.
            confirmation.launch(Intent(ACTION_CONFIRM).setClassName(
                "com.android.settings",
                "com.android.settings.arkui.privacy.PrivacyPasswordActivity",
            ))
        } catch (_: ActivityNotFoundException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    override fun onStop(owner: LifecycleOwner) = conceal()

    override fun onDestroy(owner: LifecycleOwner) {
        AlbumPrivacySession.detach(activity)
    }

    internal fun conceal() {
        content.visibility = View.INVISIBLE
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val openDialogs = dialogs.mapNotNull { it.get() }
        dialogs.clear()
        openDialogs.forEach { it.dismiss() }
    }

    internal fun protect(dialog: Dialog) {
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialogs.removeAll { it.get()?.isShowing != true }
        dialogs.add(WeakReference(dialog))
    }

    private fun reveal() {
        if (activity.isFinishing) return
        content.importantForAccessibility = accessibility
        content.visibility = View.VISIBLE
    }

    internal fun close() {
        conceal()
        activity.finish()
    }

    private fun unavailable() {
        authenticating = false
        Toast.makeText(activity, R.string.albums_privacy_unavailable, Toast.LENGTH_LONG).show()
        AlbumPrivacySession.close()
    }

    companion object {
        const val EXTRA_PROTECTED = "org.arkui.albums.albums.PROTECTED_CONTENT"
        // android.app.PrivacyPasswordManager.ACTION_CONFIRM; no credential-management API needed.
        private const val ACTION_CONFIRM = "org.arkui.settings.CONFIRM_PRIVACY_PASSWORD"
        private const val STATE_KEY = "albums_privacy_confirmation"

        fun isHiddenCollection(context: Context, collection: String?): Boolean =
            collection == "@hidden" || collection != null && collection in
                context.getSharedPreferences("albums", Context.MODE_PRIVATE)
                    .getStringSet("hidden", emptySet()).orEmpty()

        fun protectDialog(context: Context, dialog: Dialog) {
            var host = context
            while (host is ContextWrapper && host !is Activity) host = host.baseContext
            (host as? Activity)?.let { AlbumPrivacySession.protectDialog(it, dialog) }
        }
    }
}

/** In-memory authorization shared only while the user stays inside the hidden collection. */
internal object AlbumPrivacySession : Application.ActivityLifecycleCallbacks {
    private val started = mutableSetOf<Activity>()
    private val gates = mutableMapOf<Activity, AlbumPrivacyGate>()
    var unlocked = false
        private set

    fun install(application: Application) {
        application.registerActivityLifecycleCallbacks(this)
        application.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = lock()
        }, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
    }

    fun attach(activity: Activity, gate: AlbumPrivacyGate) { gates[activity] = gate }

    fun detach(activity: Activity) {
        gates.remove(activity)
        if (gates.isEmpty() && !activity.isChangingConfigurations) lock()
    }

    fun protectDialog(activity: Activity, dialog: Dialog) { gates[activity]?.protect(dialog) }

    fun unlock() { unlocked = true }

    private fun lock() {
        unlocked = false
        gates.values.toList().forEach { it.conceal() }
    }

    fun close() {
        lock()
        gates.values.toList().forEach { it.close() }
    }

    override fun onActivityStarted(activity: Activity) { started.add(activity) }

    override fun onActivityStopped(activity: Activity) {
        started.remove(activity)
        if (started.isEmpty() && !activity.isChangingConfigurations) lock()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
