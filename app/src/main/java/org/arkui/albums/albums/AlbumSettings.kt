/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */
package org.arkui.albums.albums

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkui.albums.R
import org.arkui.albums.SettingsActivity
import org.arkui.albums.ai.AlbumIntelligence

object AlbumSettings {
    const val ROOT = "root"
    const val ABOUT = "about"
    const val LICENSES = "licenses"

    fun page(name: String?): SettingsActivity.SettingsFragment = when (name) {
        "appearance" -> Appearance()
        "browsing" -> Browsing()
        "sort" -> Sort()
        "playback" -> Playback()
        "permissions" -> Permissions()
        "people" -> People()
        ABOUT -> About()
        LICENSES -> Licenses()
        else -> Root()
    }

    abstract class Page : SettingsActivity.SettingsFragment() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            super.onCreatePreferences(savedInstanceState, rootKey)
            preferenceManager.sharedPreferencesName = "albums"
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
            populate()
        }

        abstract fun populate()

        protected fun row(title: Int, summary: Int = 0, destination: String? = null): Preference =
            Preference(preferenceManager.context).apply {
                setTitle(title)
                if (summary != 0) setSummary(summary)
                isIconSpaceReserved = false
                if (destination != null) {
                    widgetLayoutResource = R.layout.album_preference_arrow
                    setOnPreferenceClickListener {
                        (requireActivity() as SettingsActivity).openPage(destination)
                        true
                    }
                }
                preferenceScreen.addPreference(this)
            }

        protected fun toggle(keyName: String, title: Int, summary: Int, default: Boolean) {
            preferenceScreen.addPreference(SwitchPreferenceCompat(preferenceManager.context).apply {
                key = keyName
                setTitle(title)
                setSummary(summary)
                setDefaultValue(default)
                isIconSpaceReserved = false
            })
        }
    }

    class Root : Page() {
        override fun populate() {
            preferenceScreen.key = "album_settings_root"
            row(R.string.albums_appearance, R.string.albums_appearance_summary, "appearance").setIcon(R.drawable.ic_settings)
            row(R.string.albums_browsing, R.string.albums_browsing_summary, "browsing").setIcon(R.drawable.ic_albums)
            row(R.string.albums_playback_settings, R.string.albums_playback_summary, "playback").setIcon(R.drawable.ic_motion_play)
            row(R.string.albums_permissions, R.string.albums_permissions_summary, "permissions").setIcon(R.drawable.ic_image)
            row(R.string.albums_ai_people, R.string.albums_ai_people_summary, "people").setIcon(R.drawable.ic_albums)
            row(R.string.albums_about, R.string.albums_about_summary, ABOUT).setIcon(R.drawable.ic_info)
        }
    }

    class Appearance : Page() {
        override val titleRes = R.string.albums_appearance
        override fun populate() {
            toggle("progressive_blur", R.string.albums_progressive_blur,
                R.string.albums_progressive_blur_summary, false)
            preferenceScreen.addPreference(AlbumSliderPreference(preferenceManager.context).apply {
                key = "columns"
                setTitle(R.string.albums_grid_columns)
                setSummary(R.string.albums_columns_summary)
                setRange(2, 6, 1)
                setDefaultValue(4)
                isIconSpaceReserved = false
            })
        }
    }

    class Browsing : Page() {
        override val titleRes = R.string.albums_browsing
        override fun populate() {
            row(R.string.albums_sort, 0, "sort")
            toggle("group_by_date", R.string.albums_group_dates, R.string.albums_group_date_summary, true)
            row(R.string.albums_hidden, R.string.albums_hidden_summary).setOnPreferenceClickListener {
                requireActivity().setResult(Activity.RESULT_OK,
                    Intent().putExtra(SettingsActivity.EXTRA_COLLECTION, "@hidden"))
                requireActivity().finishAfterTransition()
                true
            }
        }
    }

    class Sort : Page() {
        override val titleRes = R.string.albums_sort
        override fun populate() {
            val titles = intArrayOf(R.string.albums_sort_newest, R.string.albums_sort_oldest,
                R.string.albums_sort_name, R.string.albums_sort_size)
            val current = preferenceManager.sharedPreferences?.getInt("sort", 0) ?: 0
            titles.forEachIndexed { index, title ->
                preferenceScreen.addPreference(CheckBoxPreference(preferenceManager.context).apply {
                    key = "sort_$index"
                    isPersistent = false
                    setTitle(title)
                    isChecked = current == index
                    isIconSpaceReserved = false
                    widgetLayoutResource = R.layout.album_preference_radio
                    setOnPreferenceChangeListener { _, _ ->
                        preferenceManager.sharedPreferences?.edit()?.putInt("sort", index)?.apply()
                        titles.indices.forEach { item ->
                            findPreference<CheckBoxPreference>("sort_$item")?.isChecked = item == index
                        }
                        false
                    }
                })
            }
        }
    }

    class Playback : SettingsActivity.SettingsFragment(R.xml.root_preferences) {
        override val titleRes = R.string.albums_playback_settings
    }

    class Permissions : Page() {
        override val titleRes = R.string.albums_permissions
        private val request = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refresh()
        }
        override fun populate() {
            row(R.string.albums_media_access).apply {
                key = "media_access"
                setOnPreferenceClickListener {
                    request.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
                    true
                }
            }
            row(R.string.albums_open_settings, R.string.albums_app_permissions_summary).apply {
                setOnPreferenceClickListener {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${requireContext().packageName}")))
                    true
                }
            }
        }
        override fun onResume() {
            super.onResume()
            refresh()
        }
        private fun refresh() {
            fun granted(permission: String) = ContextCompat.checkSelfPermission(requireContext(), permission) ==
                PackageManager.PERMISSION_GRANTED
            val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
            val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
            findPreference<Preference>("media_access")?.setSummary(when {
                images && videos -> R.string.albums_access_full
                images || videos || granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ->
                    R.string.albums_partial_access
                else -> R.string.albums_access_none
            })
        }
    }

    class People : Page() {
        override val titleRes = R.string.albums_ai_people
        private val intelligence by lazy { AlbumIntelligence.of(requireContext()) }
        private val pickModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri ?: return@registerForActivityResult
            lifecycleScope.launch {
                try {
                    intelligence.importPeopleModels(uri)
                    refresh()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isAdded) Toast.makeText(requireContext(), R.string.albums_ai_import_failed, Toast.LENGTH_LONG).show()
                }
            }
        }

        override fun populate() {
            row(R.string.albums_ai_import_people).apply {
                key = "people_model"
                setOnPreferenceClickListener {
                    pickModel.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    true
                }
            }
            row(R.string.albums_ai_clear_people).apply {
                key = "clear_people"
                setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.albums_ai_clear_people)
                        .setMessage(R.string.albums_ai_clear_people_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            lifecycleScope.launch {
                                try {
                                    intelligence.clearPeople()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    if (isAdded) Toast.makeText(requireContext(), R.string.albums_error_message,
                                        Toast.LENGTH_LONG).show()
                                } finally {
                                    if (isAdded) refresh()
                                }
                            }
                        }.show()
                    true
                }
            }
            refresh()
        }

        private fun refresh() {
            findPreference<Preference>("clear_people")?.isVisible = intelligence.canGroupPeople
            findPreference<Preference>("people_model")?.apply {
                val ready = intelligence.canGroupPeople
                isEnabled = !ready
                setSummary(if (ready) R.string.albums_ai_people_ready else R.string.albums_ai_people_research)
            }
        }
    }

    class About : Page() {
        override val titleRes = R.string.albums_about
        override fun populate() {
            row(R.string.ark_albums_name, R.string.albums_about_message).isSelectable = false
            row(R.string.albums_licenses, R.string.albums_licenses_summary, LICENSES)
        }
    }

    class Licenses : Page() {
        override val titleRes = R.string.albums_licenses
        override fun populate() {
            row(R.string.albums_licenses).apply {
                key = "license_text"
                isSelectable = false
                layoutResource = R.layout.album_preference_license
            }
        }
        override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            viewLifecycleOwner.lifecycleScope.launch {
                val body = withContext(Dispatchers.IO) {
                    resources.openRawResource(R.raw.albums_notice).bufferedReader().use { it.readText() } +
                        "\n\n" + resources.openRawResource(R.raw.albums_apache_license).bufferedReader().use { it.readText() }
                }
                findPreference<Preference>("license_text")?.summary = body
            }
        }
    }
}
