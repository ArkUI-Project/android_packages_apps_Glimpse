/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: built-in copy editor and filtered album review sessions.
 */

package org.arkui.albums

import android.app.KeyguardManager
import android.app.SharedElementCallback
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.transition.Transition
import android.transition.TransitionListenerAdapter
import android.transition.TransitionInflater
import android.transition.TransitionManager
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.os.bundleOf
import androidx.core.util.Consumer
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.arkui.albums.datasources.MediaError
import org.arkui.albums.albums.AlbumEditorActivity
import org.arkui.albums.albums.AlbumPrivacyGate
import org.arkui.albums.albums.AlbumPrivacySession
import org.arkui.albums.albums.AlbumReviewFilter
import org.arkui.albums.albums.AlbumTransitions
import org.arkui.albums.ext.buildEditIntent
import org.arkui.albums.ext.buildShareIntent
import org.arkui.albums.ext.buildUseAsIntent
import org.arkui.albums.ext.createDeleteRequest
import org.arkui.albums.ext.createFavoriteRequest
import org.arkui.albums.ext.createTrashRequest
import org.arkui.albums.ext.isSameMediaItem
import org.arkui.albums.ext.setBarsVisibility
import org.arkui.albums.models.Album
import org.arkui.albums.models.AlbumType
import org.arkui.albums.models.Media
import org.arkui.albums.models.MediaType
import org.arkui.albums.models.MotionPhoto
import org.arkui.albums.models.RequestStatus
import org.arkui.albums.ui.dialogs.MediaInfoBottomSheetDialog
import org.arkui.albums.ui.recyclerview.MediaViewerAdapter
import org.arkui.albums.utils.MediaDialogsUtils
import org.arkui.albums.utils.PermissionsChecker
import org.arkui.albums.utils.PermissionsUtils
import org.arkui.albums.viewmodels.IntentsViewModel
import org.arkui.albums.viewmodels.IntentsViewModel.ParsedIntent
import org.arkui.albums.viewmodels.LocalPlayerViewModel
import java.text.SimpleDateFormat

/**
 * An activity used to view one or mode medias.
 */
class ViewActivity : AppCompatActivity(R.layout.activity_view) {
    // View models
    private val viewModel by viewModels<LocalPlayerViewModel>()
    private val intentsViewModel by viewModels<IntentsViewModel>()

    // Views
    private val adjustButton by lazy { findViewById<MaterialButton>(R.id.adjustButton) }
    private val appBarLayout by lazy { findViewById<AppBarLayout>(R.id.appBarLayout) }
    private val bottomSheetLinearLayout by lazy { findViewById<LinearLayout>(R.id.bottomSheetLinearLayout) }
    private val deleteButton by lazy { findViewById<MaterialButton>(R.id.deleteButton) }
    private val favoriteButton by lazy { findViewById<MaterialButton>(R.id.favoriteButton) }
    private val infoButton by lazy { toolbar.menu.findItem(R.id.info) }
    private val motionPhotoToggleButton by lazy { toolbar.menu.findItem(R.id.motionPhoto) }
    private val shareButton by lazy { findViewById<MaterialButton>(R.id.shareButton) }
    private val toolbar by lazy { findViewById<MaterialToolbar>(R.id.toolbar) }
    private val useAsButton by lazy { toolbar.menu.findItem(R.id.useAs) }
    private val viewPager by lazy { findViewById<ViewPager2>(R.id.viewPager) }
    private val launchImage by lazy { findViewById<ImageView>(R.id.launchImage) }

    // System services
    private val keyguardManager by lazy { getSystemService(KeyguardManager::class.java) }

    private var lastVideoUriPlayed: Uri? = null
    private var sharedMediaUri: String? = null
    private var sharedImage: View? = null
    private var returning = false
    private var sharedTransitionStarted = false
    private var entryTransitionComplete = false
    private var initialImageReady = false

    // Adapter
    private val mediaViewerAdapter by lazy {
        MediaViewerAdapter(
            localPlayerViewModel = viewModel,
            onNavigate = { forward ->
                viewPager.adapter?.let { adapter ->
                    val currentPosition = viewPager.currentItem

                    val newPosition = if (forward) {
                        currentPosition + 1
                    } else {
                        currentPosition - 1
                    }

                    if (newPosition in 0 until adapter.itemCount) {
                        viewPager.setCurrentItem(newPosition, true)
                    }
                }
            },
            sharedMediaUri = sharedMediaUri,
            allowTextRecognition = !intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false),
            onImageReady = { _, uri ->
                if (uri.isSameMediaItem(sharedMediaUri?.let(Uri::parse))) {
                    initialImageReady = true
                    releaseLaunchPreview()
                }
            },
        )
    }

    private var lastProcessedMedia: Media? = null

    // Contracts
    private val deleteUriContract =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            val succeeded = it.resultCode != RESULT_CANCELED

            MediaDialogsUtils.showDeleteForeverResultSnackbar(
                this,
                bottomSheetLinearLayout,
                succeeded, 1,
                bottomSheetLinearLayout,
            )
        }

    private val trashUriContract =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            val succeeded = it.resultCode != RESULT_CANCELED

            MediaDialogsUtils.showMoveToTrashResultSnackbar(
                this,
                bottomSheetLinearLayout,
                succeeded, 1,
                bottomSheetLinearLayout,
                lastProcessedMedia?.let { trashedMedia ->
                    { trashMedia(trashedMedia, false) }
                },
            )

            lastProcessedMedia = null
        }

    private val restoreUriFromTrashContract =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            val succeeded = it.resultCode != RESULT_CANCELED

            MediaDialogsUtils.showRestoreFromTrashResultSnackbar(
                this,
                bottomSheetLinearLayout,
                succeeded, 1,
                bottomSheetLinearLayout,
                lastProcessedMedia?.let { trashedMedia ->
                    { trashMedia(trashedMedia, true) }
                },
            )
        }

    private val favoriteContract =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            // Do nothing
        }

    private val onPageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            super.onPageSelected(position)

            this@ViewActivity.viewModel.setMediaPosition(position)
        }
    }

    private val mediaInfoBottomSheetDialogCallbacks = MediaInfoBottomSheetDialog.Callbacks(this)

    // Intents
    private val intentListener = Consumer<Intent> { intentsViewModel.onIntent(it) }

    // Permissions
    private val permissionsChecker = PermissionsChecker(this, PermissionsUtils.mainPermissions)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requiresAuthentication = intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false)
        if (requiresAuthentication) {
            AlbumPrivacyGate(this)
        }
        sharedMediaUri = intent.getStringExtra(AlbumTransitions.EXTRA_SHARED_MEDIA)
            .takeIf { !requiresAuthentication || AlbumPrivacySession.unlocked }
        if (sharedMediaUri != null) {
            AlbumTransitions.configureSharedElements(this)
            val completionListener = object : TransitionListenerAdapter() {
                override fun onTransitionEnd(transition: Transition) {
                    entryTransitionComplete = true
                    releaseLaunchPreview()
                }

                override fun onTransitionCancel(transition: Transition) {
                    entryTransitionComplete = true
                    releaseLaunchPreview()
                }
            }
            window.sharedElementEnterTransition?.addListener(completionListener)
            window.enterTransition?.addListener(completionListener)
            if (savedInstanceState == null) {
                val name = AlbumTransitions.mediaName(Uri.parse(checkNotNull(sharedMediaUri)))
                launchImage.setImageDrawable(AlbumTransitions.takePreview(name))
                if (launchImage.drawable != null) {
                    launchImage.transitionName = name
                    launchImage.visibility = View.VISIBLE
                    sharedImage = launchImage
                }
                supportPostponeEnterTransition()
                window.decorView.doOnPreDraw { startSharedTransition() }
            } else {
                sharedTransitionStarted = true
                entryTransitionComplete = true
            }
            setEnterSharedElementCallback(object : SharedElementCallback() {
                override fun onMapSharedElements(names: MutableList<String>, sharedElements: MutableMap<String, View>) {
                    val image = sharedImage
                    if (image == null || !image.isAttachedToWindow) {
                        names.clear()
                        sharedElements.clear()
                        return
                    }
                    names.firstOrNull()?.let { sharedElements[it] = image }
                }
            })
        } else {
            if (intent.getBooleanExtra(AlbumTransitions.EXTRA_INTERNAL_PAGE, false)) {
                AlbumTransitions.configurePageReturn(this)
            }
            sharedTransitionStarted = true
            entryTransitionComplete = true
        }

        // Enable edge-to-edge
        enableEdgeToEdge()

        // We only want to show this activity on top of the keyguard if we're being launched with
        // the ACTION_REVIEW_SECURE intent and the system is currently locked.
        if (keyguardManager.isKeyguardLocked && intent.action == MediaStore.ACTION_REVIEW_SECURE) {
            setShowWhenLocked(true)
        }

        ViewCompat.setOnApplyWindowInsetsListener(appBarLayout) { _, windowInsets ->
            val insets = windowInsets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            appBarLayout.updatePadding(left = insets.left, top = insets.top, right = insets.right)
            windowInsets
        }

        ViewCompat.setOnApplyWindowInsetsListener(bottomSheetLinearLayout) { _, windowInsets ->
            val insets = windowInsets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )

            bottomSheetLinearLayout.updatePadding(
                left = insets.left,
                right = insets.right,
                bottom = insets.bottom
            )
            updateSheetsHeight()

            windowInsets
        }

        // Attach the adapter to the view pager
        viewPager.adapter = mediaViewerAdapter
        listOf(appBarLayout, bottomSheetLinearLayout).forEach { bar ->
            bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSheetsHeight() }
        }

        toolbar.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.motionPhoto -> {
                    viewModel.toggleMotionPhotoEnabled()
                    true
                }
                R.id.info -> {
                    viewModel.displayedMedia.value?.let {
                        MediaInfoBottomSheetDialog(
                            this@ViewActivity,
                            it,
                            mediaInfoBottomSheetDialogCallbacks,
                            viewModel.secure.value,
                        ).show()
                    }
                    true
                }

                R.id.useAs -> {
                    viewModel.displayedMedia.value?.let {
                        startActivity(Intent.createChooser(buildUseAsIntent(it), null))
                    }
                    true
                }

                else -> false
            }
        }

        toolbar.setNavigationOnClickListener {
            finishAfterTransition()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = finishAfterTransition()
        })

        favoriteButton.setOnClickListener {
            viewModel.displayedMedia.value?.let {
                favoriteContract.launch(
                    contentResolver.createFavoriteRequest(
                        !it.isFavorite, it.uri
                    )
                )
            }
        }

        shareButton.setOnClickListener {
            viewModel.displayedMedia.value?.let {
                dismissKeyguardAndRun {
                    startActivity(
                        Intent.createChooser(
                            buildShareIntent(it),
                            null
                        )
                    )
                }
            }
        }

        adjustButton.setOnClickListener {
            viewModel.displayedMedia.value?.let {
                dismissKeyguardAndRun {
                    if (it.mediaType == MediaType.IMAGE && !it.isTrashed) {
                        AlbumTransitions.openPage(this, Intent(this, AlbumEditorActivity::class.java)
                            .setData(it.uri)
                            .putExtra(AlbumPrivacyGate.EXTRA_PROTECTED,
                                intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false)))
                    } else {
                        runCatching { startActivity(Intent.createChooser(buildEditIntent(it), null)) }
                            .onFailure {
                                Toast.makeText(this, R.string.albums_operation_error, Toast.LENGTH_SHORT).show()
                            }
                    }
                }
            }
        }

        deleteButton.setOnClickListener {
            viewModel.displayedMedia.value?.let {
                dismissKeyguardAndRun {
                    trashMedia(it)
                }
            }
        }

        deleteButton.setOnLongClickListener {
            viewModel.displayedMedia.value?.let {
                MediaDialogsUtils.openDeleteForeverDialog(this, it.uri) { uris ->
                    deleteUriContract.launch(contentResolver.createDeleteRequest(*uris))
                }

                true
            }

            false
        }


        viewPager.offscreenPageLimit = 2
        viewPager.registerOnPageChangeCallback(onPageChangeCallback)

        intentListener.accept(intent)
        addOnNewIntentListener(intentListener)

        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                permissionsChecker.withPermissionsGranted {
                    loadData()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (!intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false) || AlbumPrivacySession.unlocked) {
            viewModel.play()
        }
    }

    override fun onPause() {
        saveCurrentVideoPosition()

        viewModel.pause()

        super.onPause()
    }

    override fun onDestroy() {
        saveCurrentVideoPosition()

        if (isFinishing) AlbumReviewFilter.release(intent)

        removeOnNewIntentListener(intentListener)

        viewPager.unregisterOnPageChangeCallback(onPageChangeCallback)

        super.onDestroy()
    }

    private fun startSharedTransition() {
        if (sharedTransitionStarted || isFinishing || isDestroyed) return
        sharedTransitionStarted = true
        supportStartPostponedEnterTransition()
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        if (sharedImage == null) {
            entryTransitionComplete = true
            releaseLaunchPreview()
        }
    }

    private fun releaseLaunchPreview() {
        if (entryTransitionComplete && initialImageReady && !returning) {
            launchImage.visibility = View.INVISIBLE
            launchImage.setImageDrawable(null)
        }
    }

    override fun finishAfterTransition() {
        if (returning) return
        returning = true
        if (!sharedTransitionStarted) startSharedTransition()
        val currentMedia = mediaViewerAdapter.currentList.getOrNull(viewPager.currentItem)
            ?: viewModel.displayedMedia.value
        if (sharedMediaUri != null && currentMedia != null) {
            setResult(RESULT_OK, Intent().putExtra(AlbumTransitions.EXTRA_RETURN_MEDIA, currentMedia.uri.toString()))
            val drawable = mediaViewerAdapter.returnDrawable(viewPager.currentItem, currentMedia.uri)
            if (drawable != null) {
                AlbumTransitions.rememberReturnPreview(currentMedia.uri, drawable)
                launchImage.setImageDrawable(drawable.constantState?.newDrawable(resources)?.mutate() ?: drawable)
                launchImage.transitionName = AlbumTransitions.mediaName(Uri.parse(checkNotNull(sharedMediaUri)))
                launchImage.visibility = View.VISIBLE
                sharedImage = launchImage
            } else {
                sharedImage = null
            }
        } else {
            sharedImage = null
        }
        sharedImage?.doOnPreDraw { finishWithSharedElement() } ?: finishWithSharedElement()
    }

    private fun finishWithSharedElement() = super.finishAfterTransition()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        updateSheetsHeight()
    }

    private suspend fun loadData() {
        coroutineScope {
            launch {
                intentsViewModel.parsedIntent.collectLatest { parsedIntent ->
                    parsedIntent?.handle {
                        when (it) {
                            is ParsedIntent.ViewIntent,
                            is ParsedIntent.ReviewIntent,
                            is ParsedIntent.SecureReviewIntent -> {
                                viewModel.setParsedIntent(it)
                            }

                            else -> run {
                                Toast.makeText(
                                    this@ViewActivity,
                                    R.string.intent_action_not_supported,
                                    Toast.LENGTH_SHORT
                                ).show()
                                finish()
                            }
                        }

                    }
                }
            }

            launch {
                viewModel.mediasWithInitialPosition.collect {
                    when (it) {
                        is RequestStatus.Loading -> {
                            // Do nothing
                        }

                        is RequestStatus.Success -> {
                            val (medias, initialPosition) = it.data

                            mediaViewerAdapter.submitList(medias) {
                                initialPosition?.let { position ->
                                    viewPager.setCurrentItem(position, false)
                                    onPageChangeCallback.onPageSelected(position)
                                    viewModel.setMediaPosition(position)
                                }
                            }

                            if (medias.isEmpty()) {
                                // Get out of here
                                finish()
                            }
                        }

                        is RequestStatus.Error -> {
                            Log.e(LOG_TAG, "Failed to load medias, error: ${it.error}")

                            mediaViewerAdapter.submitList(listOf())

                            if (it.error == MediaError.NOT_FOUND) {
                                // Get out of here
                                finish()
                            }
                        }
                    }
                }
            }

            launch {
                viewModel.isPlaying.collectLatest { isPlaying ->
                    viewPager.keepScreenOn = isPlaying
                }
            }

            launch {
                viewModel.fullscreenMode.collectLatest { fullscreenMode ->
                    if (appBarLayout.isVisible == fullscreenMode) {
                        val transition = TransitionInflater.from(this@ViewActivity)
                            .inflateTransition(android.R.transition.fade)
                            .addTarget(appBarLayout).addTarget(bottomSheetLinearLayout)
                        TransitionManager.beginDelayedTransition(
                            findViewById(android.R.id.content), transition,
                        )
                        appBarLayout.visibility = if (fullscreenMode) View.INVISIBLE else View.VISIBLE
                        bottomSheetLinearLayout.visibility = if (fullscreenMode) View.INVISIBLE else View.VISIBLE
                    }

                    window.setBarsVisibility(systemBars = !fullscreenMode)

                    // If the sheets are being made visible again, update the values
                    if (!fullscreenMode) {
                        updateSheetsHeight()
                    }
                }
            }

            launch {
                viewModel.displayedMedia.collectLatest { displayedMedia ->
                    // Update date and time text
                    displayedMedia?.also {
                        toolbar.title = dateFormatter.format(it.dateModified)
                        toolbar.subtitle = timeFormatter.format(it.dateModified)
                    } ?: run {
                        toolbar.title = ""
                        toolbar.subtitle = ""
                    }

                    // Update favorite button
                    val isFavorite = displayedMedia?.isFavorite ?: false
                    favoriteButton.isSelected = isFavorite
                    favoriteButton.isChecked = isFavorite
                    favoriteButton.contentDescription = getString(
                        when (isFavorite) {
                            true -> R.string.file_action_remove_from_favorites
                            false -> R.string.file_action_add_to_favorites
                        }
                    )

                    // Update info button
                    infoButton.isVisible = displayedMedia != null

                    // Update delete button
                    val isTrashed = displayedMedia?.isTrashed ?: false
                    deleteButton.contentDescription = getString(when (isTrashed) {
                        true -> R.string.file_action_restore_from_trash
                        false -> R.string.file_action_move_to_trash
                    })
                    deleteButton.icon = AppCompatResources.getDrawable(this@ViewActivity,
                        when (isTrashed) {
                            true -> R.drawable.ic_restore_from_trash
                            false -> R.drawable.ic_delete
                        }
                    )

                    // Reset motion photo toggle button
                    viewModel.toggleMotionPhotoEnabled(false)
                }
            }

            launch {
                viewModel.displayedMediaToMotionPhoto.collectLatest { (displayedMedia, motionPhoto) ->
                    // Update ExoPlayer
                    displayedMedia?.let {
                        updateExoPlayer(it, motionPhoto)
                    }

                    val isPlayingMotionPhoto = motionPhoto != null
                    motionPhotoToggleButton.isChecked = isPlayingMotionPhoto
                    motionPhotoToggleButton.title = getString(
                        when (isPlayingMotionPhoto) {
                            true -> R.string.motion_photo_show_photo
                            false -> R.string.motion_photo_show_video
                        }
                    )

                    // Trigger a sheets height update
                    updateSheetsHeight()
                }
            }

            launch {
                viewModel.motionPhoto.collectLatest { motionPhoto ->
                    motionPhotoToggleButton.isVisible = motionPhoto != null
                }
            }

            launch {
                viewModel.secure.collectLatest { secure ->
                    // Update use as button
                    useAsButton.isVisible = !secure
                }
            }

            launch {
                viewModel.readOnly.collectLatest { readOnly ->
                    // Update favorite button
                    favoriteButton.isEnabled = !readOnly

                    // Update adjust button
                    adjustButton.isEnabled = !readOnly

                    // Update delete button
                    deleteButton.isEnabled = !readOnly
                }
            }
        }
    }

    /**
     * Update exoPlayer's status.
     * @param media The currently displayed [Media]
     */
    private fun updateExoPlayer(media: Media, motionPhoto: MotionPhoto?) {
        if (media.mediaType == MediaType.VIDEO) {
            if (media.uri != lastVideoUriPlayed) {
                saveCurrentVideoPosition()
                lastVideoUriPlayed = media.uri
                viewModel.setCurrentVideoUri(media.uri)
            }
        } else {
            saveCurrentVideoPosition()
            motionPhoto?.also(viewModel::playMotionPhoto) ?: viewModel.stop()

            // Make sure we will forcefully reload and restart the video
            lastVideoUriPlayed = null
        }
    }

    private fun saveCurrentVideoPosition() {
        viewModel.saveCurrentVideoPosition(lastVideoUriPlayed)
    }

    private fun trashMedia(media: Media, trash: Boolean = !media.isTrashed) {
        if (trash) {
            lastProcessedMedia = media
        }

        val contract = when (trash) {
            true -> trashUriContract
            false -> restoreUriFromTrashContract
        }

        contract.launch(
            contentResolver.createTrashRequest(
                trash, media.uri
            )
        )
    }

    private fun updateSheetsHeight() {
        // Both bars keep their measured bounds while hidden. Only the resting photo
        // fits inside these bounds; its zoomable canvas remains the full window.
        if (appBarLayout.height > 0 && bottomSheetLinearLayout.height > 0) {
            viewModel.setSheetsHeight(appBarLayout.height, bottomSheetLinearLayout.height)
        }
    }

    private fun dismissKeyguardAndRun(runnable: () -> Unit) {
        if (!keyguardManager.isKeyguardLocked) {
            runnable()
            return
        }

        keyguardManager.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    super.onDismissSucceeded()
                    runnable()
                }
            }
        )
    }

    companion object {
        private val LOG_TAG = ViewActivity::class.simpleName!!

        private val dateFormatter = SimpleDateFormat.getDateInstance()
        private val timeFormatter = SimpleDateFormat.getTimeInstance()

        val EXTRA_ALBUM_TYPE = "${ViewActivity::class.qualifiedName}.album_type"
        val EXTRA_ALBUM_URI = "${ViewActivity::class.qualifiedName}.album_uri"
        val EXTRA_MEDIA_TYPE = "${ViewActivity::class.qualifiedName}.media_type"
        val EXTRA_MIME_TYPE = "${ViewActivity::class.qualifiedName}.mime_type"

        /**
         * Create a [Bundle] to use as the extras for this activity.
         * @param albumType The [AlbumType] to display, null to use [albumUri]
         * @param albumUri The [Album] to display's bucket ID, if null, reels will be shown
         * @param fileType The [MediaType] to filter for
         * @param mimeType The MIME type to filter for
         */
        fun createBundle(
            albumType: AlbumType? = null,
            albumUri: Uri? = null,
            fileType: MediaType? = null,
            mimeType: String? = null,
        ) = bundleOf(
            EXTRA_ALBUM_TYPE to albumType,
            EXTRA_ALBUM_URI to albumUri,
            EXTRA_MEDIA_TYPE to fileType,
            EXTRA_MIME_TYPE to mimeType,
        )
    }
}
