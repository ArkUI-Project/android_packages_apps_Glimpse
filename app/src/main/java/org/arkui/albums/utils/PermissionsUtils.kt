/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: support partial media permissions and optional location access.
 */

package org.arkui.albums.utils

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.arkui.albums.R
import org.arkui.albums.ext.manageMediaPermissionDialogDismissed

/**
 * App's permissions utils.
 */
object PermissionsUtils {
    fun mainPermissionsGranted(context: Context) = hasMediaAccess(context)

    // ArkUI: image-only, video-only and Android 14 selected-photo grants are usable.
    // Location is optional; denying it must not prevent browsing the library.
    fun hasMediaAccess(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 33) {
        permissionGranted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
            permissionGranted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
            (Build.VERSION.SDK_INT >= 34 &&
                permissionGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
    } else permissionGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun permissionGranted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun permissionsGranted(context: Context, permissions: Array<String>) = permissions.all {
        permissionGranted(context, it)
    }

    /**
     * Permissions required to run the app
     */
    val mainPermissions = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            if (Build.VERSION.SDK_INT >= 34) {
                add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
        } else {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }.toTypedArray()

    fun showManageMediaPermissionDialogIfNeeded(context: Context) {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

        if (canManageMedia(context) || sharedPreferences.manageMediaPermissionDialogDismissed) {
            return
        }

        MaterialAlertDialogBuilder(context).setTitle(R.string.manage_media_permission_title)
            .setMessage(R.string.manage_media_permission_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // If the user already opted this app for media management elsewhere (e.g. Settings)
                // while the dialog was open we can skip requesting it again.
                if (canManageMedia(context)) {
                    return@setPositiveButton
                }

                context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                })
            }.setNeutralButton(android.R.string.cancel) { _, _ ->
                sharedPreferences.manageMediaPermissionDialogDismissed = true
            }.show()
    }

    private fun canManageMedia(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || MediaStore.canManageMedia(context)
}
