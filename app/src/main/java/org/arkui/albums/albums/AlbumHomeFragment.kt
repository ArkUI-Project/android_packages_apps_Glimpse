/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-FileCopyrightText: 2023-2026 IacobIacob01
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 * ReFra browsing composition adapted to Albums's Android Views and MediaStore backend.
 */

package org.arkui.albums.albums

import android.Manifest
import android.app.Activity
import android.app.SharedElementCallback
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.transition.Transition
import android.transition.TransitionListenerAdapter
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.search.SearchView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.snackbar.Snackbar
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkui.albums.R
import org.arkui.albums.SettingsActivity
import org.arkui.albums.ViewActivity
import org.arkui.albums.models.AlbumType
import org.arkui.albums.models.MediaType
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import org.json.JSONArray

class AlbumHomeFragment : Fragment(R.layout.fragment_album_home) {
    private val library by viewModels<AlbumLibrary>()
    private lateinit var grid: RecyclerView
    private lateinit var adapter: AlbumGridAdapter
    private lateinit var searchAdapter: AlbumGridAdapter
    private lateinit var toolbar: MaterialToolbar
    private lateinit var navigation: BottomNavigationView
    private lateinit var navigationHost: AlbumBlurHost
    private lateinit var search: EditText
    private lateinit var searchView: SearchView
    private lateinit var searchGrid: RecyclerView
    private lateinit var backCallback: OnBackPressedCallback
    private var renderJob: Job? = null
    private var searchJob: Job? = null
    private var selecting = false
    private var busy = false
    private var shownMedia = emptyList<AlbumMedia>()
    private var searchMedia = emptyList<AlbumMedia>()
    private var windowInsets: WindowInsetsCompat? = null
    private var pendingWrite: String? = null
    private var pendingUris = emptyList<String>()
    private var pendingDestination: String? = null
    private var pendingName: String? = null
    private var mediaRequestActive = false
    private var retainSearchOnClose = false
    private var sharedGrid: RecyclerView? = null
    private var sharedAdapter: AlbumGridAdapter? = null
    private var sharedPhotoUri: Uri? = null
    private var reenterPending = false
    private var returningToGrid = false
    private var sharedReturnImage: View? = null
    private var reenterListener: TransitionListenerAdapter? = null
    private var reenterTransitions = emptyList<Transition>()
    private val isCollectionPage get() = arguments?.containsKey(AlbumCollectionActivity.EXTRA_COLLECTION) == true
    private val hasCollectionCover get() = arguments?.getString(AlbumCollectionActivity.EXTRA_COVER) != null
    private val isSearchOpen get() = searchView.currentTransitionState != SearchView.TransitionState.HIDDEN

    private val settingsRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK &&
            it.data?.getStringExtra(SettingsActivity.EXTRA_COLLECTION) == HIDDEN) {
            library.tab = 1
            navigation.menu.findItem(R.id.albumNavAlbums).isChecked = true
            openCollection(HIDDEN)
        }
    }

    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { library.refresh(); render() }

    private val mediaRequest = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        mediaRequestActive = false
        if (it.resultCode == Activity.RESULT_OK) {
            library.selection.clear()
            selecting = false
        }
        library.refresh()
        render()
    }

    private val writeRequest = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        val operation = pendingWrite
        val uris = pendingUris.toSet()
        val destination = pendingDestination
        val name = pendingName
        pendingWrite = null
        pendingUris = emptyList()
        pendingDestination = null
        pendingName = null
        busy = false
        if (it.resultCode == Activity.RESULT_OK && operation != null) {
            performOperation {
                val current = library.currentMedia()
                val media = current.filter { item -> item.uri.toString() in uris }
                check(media.size == uris.size)
                when (operation) {
                    "move" -> library.move(media, library.albums(current)
                        .first { album -> album.key == destination })
                    "rename" -> library.rename(media.single(), checkNotNull(name))
                }
            }
        } else {
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && isCollectionPage) {
            library.collection = arguments?.getString(AlbumCollectionActivity.EXTRA_COLLECTION)
            library.tab = 1
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pendingWrite = savedInstanceState?.getString("pendingWrite")
        pendingUris = savedInstanceState?.getStringArrayList("pendingUris").orEmpty()
        pendingDestination = savedInstanceState?.getString("pendingDestination")
        pendingName = savedInstanceState?.getString("pendingName")
        mediaRequestActive = savedInstanceState?.getBoolean("mediaRequestActive") ?: false
        selecting = savedInstanceState?.getBoolean("selecting") ?: library.selection.isNotEmpty()
        busy = pendingWrite != null
        grid = view.findViewById(R.id.albumGrid)
        toolbar = view.findViewById(R.id.albumToolbar)
        navigation = view.findViewById(R.id.albumNavigation)
        navigationHost = view.findViewById(R.id.albumNavigationHost)
        ViewCompat.setOnApplyWindowInsetsListener(navigation) { _, insets -> insets }
        searchView = view.findViewById(R.id.albumSearchOverlay)
        searchGrid = view.findViewById(R.id.albumSearchResults)
        search = searchView.editText
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI

        adapter = AlbumGridAdapter(::onPhoto, ::toggleSelection, ::openAlbum, ::albumMenu, ::openAction)
        searchAdapter = AlbumGridAdapter(::onPhoto, ::toggleSelection, { album, cover ->
            rememberSearch()
            openAlbum(album, cover)
        }, ::albumMenu, ::openAction)
        grid.adapter = adapter
        searchGrid.adapter = searchAdapter
        searchGrid.itemAnimator = null
        // Avoid expensive change animations when selection changes across a large grid.
        grid.itemAnimator = null
        adapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        searchAdapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        if (hasCollectionCover) {
            view.findViewById<View>(R.id.albumCoverHeader).isVisible = true
            val image = view.findViewById<ImageView>(R.id.albumCoverImage)
            val name = AlbumTransitions.albumName(checkNotNull(library.collection))
            image.transitionName = name
            image.setImageDrawable(AlbumTransitions.takePreview(name))
            if (image.drawable == null) {
                Glide.with(image).load(arguments?.getString(AlbumCollectionActivity.EXTRA_COVER))
                    .dontTransform().into(image)
            }
            view.findViewById<TextView>(R.id.albumCoverTitle).text =
                arguments?.getString(AlbumCollectionActivity.EXTRA_TITLE)
        }
        updateGridLayout()
        grid.doOnLayout { updateGridLayout() }

        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            windowInsets = insets
            updateContentInsets()
            insets
        }
        navigationHost.onContentInsetChanged = { updateContentInsets() }
        ViewCompat.requestApplyInsets(view)

        search.setText(library.search)
        search.doAfterTextChanged {
            library.search = it?.toString().orEmpty()
            searchJob?.cancel()
            searchJob = viewLifecycleOwner.lifecycleScope.launch { delay(180); render() }
        }
        search.setOnEditorActionListener { _, _, _ ->
            rememberSearch()
            ContextCompat.getSystemService(requireContext(), InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(search.windowToken, 0)
            search.clearFocus()
            true
        }
        view.findViewById<View>(R.id.albumClearRecent).setOnClickListener {
            requireContext().getSharedPreferences("albums", 0).edit().remove("recent_searches").apply()
            bindRecentSearches()
        }
        view.findViewById<View>(R.id.albumSearchIllustration).background =
            AlbumShapes.drawable(AlbumShapes.FLOWER).apply {
                setTint(view.color(com.google.android.material.R.attr.colorSecondary))
            }
        bindRecentSearches()
        view.findViewById<View>(R.id.albumAccessBanner).setOnClickListener { requestAccess() }
        navigation.selectedItemId = tabId(library.tab)
        navigation.setOnItemSelectedListener {
            val tab = when (it.itemId) {
                R.id.albumNavAlbums -> 1
                R.id.albumNavLibrary -> 2
                else -> 0
            }
            library.tab = tab
            library.collection = null
            clearSelection()
            search.setText("")
            grid.scrollToPosition(0)
            render()
            true
        }
        toolbar.setNavigationOnClickListener { goBack() }
        toolbar.setOnMenuItemClickListener { menu ->
            when (menu.itemId) {
                R.id.albumSearch -> searchView.show()
                R.id.albumSettings -> settingsMenu()
                R.id.albumSort -> sortMenu()
                R.id.albumCreate -> createAlbum()
                R.id.albumSelect -> { selecting = true; render() }
                R.id.albumSelectAll -> {
                    selecting = true
                    library.selection.addAll(shownMedia.take(MAX_OPERATION_ITEMS).map { it.uri })
                    if (shownMedia.size > MAX_OPERATION_ITEMS) message(R.string.albums_too_many)
                    render()
                }
                R.id.albumShare -> shareSelection()
                R.id.albumFavorite -> requestMediaChange("favorite")
                R.id.albumCopy -> destinationMenu(move = false)
                R.id.albumMove -> destinationMenu(move = true)
                R.id.albumRename -> renameSelection()
                R.id.albumCover -> selectedMedia().singleOrNull()?.let {
                    library.setCover(it.albumKey, it.uri); clearSelection(); render()
                }
                R.id.albumTrash -> requestMediaChange("trash")
                R.id.albumRestore -> requestMediaChange("restore")
                R.id.albumDeleteForever -> requestMediaChange("delete")
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = goBack()
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        searchView.addTransitionListener { _, _, state ->
            if (state == SearchView.TransitionState.SHOWING) bindRecentSearches()
            if (state == SearchView.TransitionState.HIDDEN) {
                if (!retainSearchOnClose) search.setText("")
                retainSearchOnClose = false
            }
            render()
        }
        view.findViewById<View>(R.id.albumEmptyIllustration).background =
            AlbumShapes.drawable(AlbumShapes.FLOWER).apply {
                setTint(view.color(com.google.android.material.R.attr.colorPrimaryContainer))
            }
        view.findViewById<View>(R.id.albumEmptyIllustration).setPadding(view.dp(20), view.dp(20), view.dp(20), view.dp(20))
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { library.snapshot.collect { render() } }
                launch {
                    library.operation.collect {
                        when (it) {
                            AlbumOperation.SUCCESS -> {
                                clearSelection()
                                message(R.string.albums_operation_done)
                                library.consumeOperation()
                            }
                            AlbumOperation.ERROR -> {
                                message(R.string.albums_operation_error)
                                library.consumeOperation()
                            }
                            else -> Unit
                        }
                        render()
                    }
                }
            }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        if (returningToGrid) return
        render()
        library.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingWrite", pendingWrite)
        outState.putStringArrayList("pendingUris", ArrayList(pendingUris))
        outState.putString("pendingDestination", pendingDestination)
        outState.putString("pendingName", pendingName)
        outState.putBoolean("mediaRequestActive", mediaRequestActive)
        outState.putBoolean("selecting", selecting)
        super.onSaveInstanceState(outState)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        grid.doOnLayout { updateGridLayout(); render() }
    }

    private fun updateContentInsets() {
        val root = view ?: return
        val insets = windowInsets ?: return
        if (!::navigation.isInitialized) return
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
        root.findViewById<View>(R.id.albumHeader).setPadding(bars.left, bars.top, bars.right, 0)
        navigation.setPadding(bars.left, 0, bars.right, bars.bottom)
        val showNavigation = !isCollectionPage && keyboard.bottom == 0 && !selecting && !isSearchOpen
        val navigationInset = if (showNavigation)
            maxOf(navigationHost.contentBottomInset, root.dp(80) + bars.bottom) else bars.bottom
        grid.setPadding(bars.left, 0, bars.right,
            if (keyboard.bottom > 0) keyboard.bottom + root.dp(24) else navigationInset + root.dp(16))
        val searchBottom = maxOf(keyboard.bottom, bars.bottom) + root.dp(24)
        searchGrid.setPadding(bars.left, 0, bars.right, searchBottom)
        root.findViewById<View>(R.id.albumSearchLanding).setPadding(bars.left, 0, bars.right, searchBottom)
        navigationHost.isVisible = showNavigation
    }

    private fun recentSearches(): List<String> = runCatching {
        val array = JSONArray(requireContext().getSharedPreferences("albums", 0)
            .getString("recent_searches", "[]"))
        (0 until array.length()).map { array.getString(it) }.filter { it.isNotBlank() }.distinct().take(6)
    }.getOrDefault(emptyList())

    private fun rememberSearch() {
        val query = search.text.toString().trim().take(120)
        if (query.isEmpty()) return
        val recent = (listOf(query) + recentSearches()).distinct().take(6)
        requireContext().getSharedPreferences("albums", 0).edit()
            .putString("recent_searches", JSONArray(recent).toString()).apply()
    }

    private fun bindRecentSearches() {
        val root = view ?: return
        val recent = recentSearches()
        root.findViewById<View>(R.id.albumRecentSection).isVisible = recent.isNotEmpty()
        root.findViewById<ChipGroup>(R.id.albumRecentQueries).apply {
            removeAllViews()
            recent.forEach { query ->
                addView(Chip(context).apply {
                    text = query
                    isCheckable = false
                    minHeight = root.dp(48)
                    setEnsureMinTouchTargetSize(true)
                    setOnClickListener { search.setText(query); search.setSelection(query.length); search.requestFocus() }
                })
            }
        }
    }

    override fun onDestroyView() {
        clearReenterListener()
        returningToGrid = false
        sharedReturnImage = null
        if (reenterPending) activity?.supportStartPostponedEnterTransition()
        reenterPending = false
        sharedGrid = null
        sharedAdapter = null
        sharedPhotoUri = null
        activity?.setExitSharedElementCallback(null as SharedElementCallback?)
        renderJob?.cancel()
        searchJob?.cancel()
        navigationHost.onContentInsetChanged = null
        windowInsets = null
        grid.adapter = null
        searchGrid.adapter = null
        super.onDestroyView()
    }

    private fun hasAccess(): Boolean {
        fun granted(permission: String) = ContextCompat.checkSelfPermission(requireContext(), permission) ==
            PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= 33) {
            granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                (Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        } else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun requestAccess() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) buildList {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }.toTypedArray() else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        permissionRequest.launch(permissions)
    }

    private fun updateGridLayout() {
        if (view == null) return
        val wide = resources.configuration.screenWidthDp >= 600
        navigation.itemIconGravity = if (wide) NavigationBarView.ITEM_ICON_GRAVITY_START
            else NavigationBarView.ITEM_ICON_GRAVITY_TOP
        val folders = library.collection == null && library.tab != 0 || library.collection == HIDDEN
        val spans = if (folders) { if (wide) 4 else 2 } else {
            if (wide) library.columns * 2 else library.columns
        }
        if ((grid.layoutManager as? GridLayoutManager)?.spanCount != spans) {
            grid.layoutManager = GridLayoutManager(requireContext(), spans).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) = if (adapter.isFullWidth(position)) spans else 1
                }
            }
        }
        val searchSpans = if (wide) library.columns * 2 else library.columns
        if ((searchGrid.layoutManager as? GridLayoutManager)?.spanCount != searchSpans) {
            searchGrid.layoutManager = GridLayoutManager(requireContext(), searchSpans).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) = when (searchAdapter.currentList.getOrNull(position)) {
                        is AlbumRow.Heading -> searchSpans
                        is AlbumRow.Folder -> maxOf(1, searchSpans / 2)
                        else -> 1
                    }
                }
            }
        }
    }

    private data class GridContent(
        val rows: List<AlbumRow>,
        val photos: List<AlbumMedia>,
        val searchRows: List<AlbumRow>,
        val matches: List<AlbumMedia>,
        val albumMatches: Int,
        val count: Int,
    )

    private fun render() {
        val root = view ?: return
        if (returningToGrid) return
        if (!::adapter.isInitialized) return
        val snapshot = library.snapshot.value
        busy = pendingWrite != null || mediaRequestActive || library.operation.value == AlbumOperation.RUNNING
        val collection = library.collection
        val folders = collection == HIDDEN || (collection == null && library.tab == 1)
        val hub = collection == null && library.tab == 2
        val searching = isSearchOpen
        selecting = selecting || library.selection.isNotEmpty()
        backCallback.isEnabled = searching || selecting || collection != null || library.search.isNotEmpty()
        navigationHost.isVisible = !isCollectionPage && !selecting && !searching &&
            ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) != true
        updateContentInsets()
        toolbar.navigationIcon = if (selecting) ContextCompat.getDrawable(requireContext(), R.drawable.ic_close)
            else if (collection != null) ContextCompat.getDrawable(requireContext(), R.drawable.ic_back) else null
        toolbar.navigationContentDescription = getString(if (selecting) R.string.albums_close else R.string.albums_back)
        val pageTitle = if (selecting) getString(R.string.albums_selected, library.selection.size) else when (collection) {
            AlbumLibrary.FAVORITES -> getString(R.string.albums_favorites)
            AlbumLibrary.TRASH -> getString(R.string.albums_trash)
            AlbumLibrary.VIDEOS -> getString(R.string.albums_videos)
            HIDDEN -> getString(R.string.albums_hidden)
            null -> getString(intArrayOf(R.string.albums_photos, R.string.albums_albums, R.string.albums_library)[library.tab])
            else -> arguments?.getString(AlbumCollectionActivity.EXTRA_TITLE)
                ?: getString(R.string.albums_albums)
        }
        toolbar.title = if (hasCollectionCover && !selecting) "" else pageTitle
        if (hasCollectionCover) root.findViewById<TextView>(R.id.albumCoverTitle).text = pageTitle
        root.findViewById<View>(R.id.albumProgress).isVisible = snapshot.loading || busy
        updateMenu(folders || hub)
        updateGridLayout()
        renderJob?.cancel()
        val access = hasAccess()
        root.findViewById<View>(R.id.albumAccessBanner).isVisible = access && Build.VERSION.SDK_INT >= 33 &&
            (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_MEDIA_IMAGES) !=
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_MEDIA_VIDEO) !=
                PackageManager.PERMISSION_GRANTED)
        val query = library.search.trim()
        val mainQuery = if (searching) "" else query
        val selected = library.selection.toSet()
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val content = withContext(Dispatchers.Default) {
                val available = access && !snapshot.failed
                val findMatches = available && searching && query.isNotEmpty()
                val albums = if (available && (folders || hub || findMatches)) {
                    library.albums(snapshot.media)
                } else emptyList()
                val photos = if (available && !folders && !hub) {
                    library.visibleMedia(snapshot.media, mainQuery, collection)
                } else emptyList()
                val mainRows = if (!available) emptyList() else when {
                    folders -> albums.filter {
                        (if (collection == HIDDEN) it.hidden else !it.hidden) && it.name.contains(mainQuery, true)
                    }.map { AlbumRow.Folder(it) }
                    hub -> hubRows(snapshot.media, albums)
                    else -> mediaRows(photos, selected, collection == AlbumLibrary.TRASH)
                }
                val matchedMedia = if (!findMatches) emptyList()
                    else library.visibleMedia(snapshot.media, query, collectionKey = null)
                val matchedAlbums = if (!findMatches) emptyList()
                    else albums.filter { !it.hidden && it.name.contains(query, true) }
                val resultRows = buildList<AlbumRow> {
                    if (matchedAlbums.isNotEmpty()) {
                        add(AlbumRow.Heading(getString(R.string.albums_albums), "search-albums"))
                        matchedAlbums.mapTo(this) { AlbumRow.Folder(it) }
                    }
                    if (matchedMedia.isNotEmpty()) {
                        add(AlbumRow.Heading(getString(R.string.albums_photos), "search-media"))
                        matchedMedia.mapTo(this) { AlbumRow.Photo(it, it.uri in selected) }
                    }
                }
                val count = when {
                    hub -> albums.sumOf { it.media.size }
                    folders -> mainRows.size
                    else -> photos.size
                }
                GridContent(mainRows, photos, resultRows, matchedMedia, matchedAlbums.size, count)
            }
            if (view !== root) return@launch
            val rows = content.rows
            val searchRows = content.searchRows
            shownMedia = content.photos
            searchMedia = content.matches
            if (!searching && library.selection.isNotEmpty() &&
                library.selection.retainAll(shownMedia.mapTo(hashSetOf()) { it.uri })) {
                render()
                return@launch
            }
            adapter.submitList(rows)
            searchAdapter.submitList(searchRows)
            toolbar.subtitle = if (selecting) null else resources.getQuantityString(
                R.plurals.albums_items, content.count, content.count)
            if (hasCollectionCover && !selecting) {
                root.findViewById<TextView>(R.id.albumCoverSummary).text = toolbar.subtitle
                toolbar.subtitle = null
            }
            root.findViewById<View>(R.id.albumSearchLanding).isVisible = query.isBlank()
            root.findViewById<View>(R.id.albumSearchResults).isVisible = query.isNotBlank()
            root.findViewById<TextView>(R.id.albumSearchSummary).apply {
                isVisible = query.isNotBlank()
                text = getString(R.string.albums_search_results, searchMedia.size, content.albumMatches)
            }
            root.findViewById<TextView>(R.id.albumSearchEmpty).apply {
                isVisible = query.isNotBlank() && searchRows.isEmpty() && !snapshot.loading
                setText(if (!access) R.string.albums_permission_message else R.string.albums_no_results_message)
            }
            val empty = (rows.isEmpty() || (shownMedia.isEmpty() &&
                collection == AlbumLibrary.TRASH)) && (!snapshot.loading || !access)
            root.findViewById<View>(R.id.albumEmpty).isVisible = empty
            root.findViewById<TextView>(R.id.albumEmptyTitle).setText(when {
                !access -> R.string.albums_permission_title
                snapshot.failed -> R.string.albums_error_title
                mainQuery.isNotBlank() -> R.string.albums_no_results
                else -> R.string.albums_empty_title
            })
            root.findViewById<TextView>(R.id.albumEmptyMessage).setText(when {
                !access -> R.string.albums_permission_message
                snapshot.failed -> R.string.albums_error_message
                collection == AlbumLibrary.TRASH -> R.string.albums_trash_message
                mainQuery.isNotBlank() -> R.string.albums_no_results_message
                else -> R.string.albums_empty_message
            })
            root.findViewById<MaterialButton>(R.id.albumEmptyAction).apply {
                isVisible = empty && (!access || snapshot.failed || folders)
                setText(when {
                    !access -> R.string.albums_grant_access
                    snapshot.failed -> R.string.albums_retry
                    else -> R.string.albums_create
                })
                setOnClickListener {
                    when {
                        !access -> requestAccess()
                        snapshot.failed -> library.refresh()
                        else -> createAlbum()
                    }
                }
            }
        }
    }

    private fun mediaRows(media: List<AlbumMedia>, selected: Set<Uri>, trash: Boolean): List<AlbumRow> {
        val formatter = if (library.groupByDate && library.sort < 2) {
            DateFormat.getDateInstance(DateFormat.FULL)
        } else null
        val zone = formatter?.timeZone
        // Apply the offset of each instant so local dates also work across DST changes.
        fun localDay(time: Long) = Math.floorDiv(time + (zone?.getOffset(time) ?: 0), TimeUnit.DAYS.toMillis(1))
        val today = localDay(System.currentTimeMillis())
        return buildList(media.size) {
            var previous = Long.MIN_VALUE
            if (trash) {
                add(AlbumRow.Heading(getString(R.string.albums_trash_message), "trash-info"))
            }
            media.forEach {
                if (formatter != null) {
                    val day = localDay(it.timestamp)
                    if (day != previous) {
                        val date = formatter.format(Date(it.timestamp))
                        val label = when (day) {
                            today -> getString(R.string.albums_today)
                            today - 1 -> getString(R.string.albums_yesterday)
                            else -> date
                        }
                        add(AlbumRow.Heading(label, date))
                        previous = day
                    }
                }
                add(AlbumRow.Photo(it, it.uri in selected))
            }
        }
    }

    private fun hubRows(media: List<AlbumMedia>, albums: List<DeviceAlbum>): List<AlbumRow> {
        fun count(number: Int) = resources.getQuantityString(R.plurals.albums_items, number, number)
        val visible = albums.filterNot { it.hidden }.flatMap { it.media }
        return listOf(
            AlbumRow.Action(getString(R.string.albums_favorites), count(visible.count { it.favorite }), R.drawable.ic_album_heart,
                AlbumLibrary.FAVORITES, visible.firstOrNull { it.favorite }?.uri),
            AlbumRow.Action(getString(R.string.albums_videos), count(visible.count { it.video }), R.drawable.ic_video_camera_back,
                AlbumLibrary.VIDEOS, visible.firstOrNull { it.video }?.uri),
            AlbumRow.Heading(getString(R.string.albums_manage), "collection-management"),
            AlbumRow.Action(getString(R.string.albums_trash), count(media.count { it.trashed }), R.drawable.ic_delete, AlbumLibrary.TRASH),
        )
    }

    private fun updateMenu(folders: Boolean) {
        val count = library.selection.size
        val selected = count > 0
        val trash = library.collection == AlbumLibrary.TRASH
        toolbar.menu.findItem(R.id.albumSearch).isVisible = !selecting
        toolbar.menu.findItem(R.id.albumSettings).isVisible = !selecting
        toolbar.menu.findItem(R.id.albumSort).isVisible = !selecting && !(library.tab == 2 && library.collection == null)
        toolbar.menu.findItem(R.id.albumCreate).isVisible = !selecting && library.tab == 1 && library.collection != HIDDEN
        toolbar.menu.findItem(R.id.albumSelect).isVisible = !selecting && !folders
        toolbar.menu.findItem(R.id.albumSelectAll).isVisible = !folders
        toolbar.menu.findItem(R.id.albumShare).isVisible = selected && !trash
        toolbar.menu.findItem(R.id.albumFavorite).isVisible = selected && !trash
        toolbar.menu.findItem(R.id.albumCopy).isVisible = selected && !trash
        toolbar.menu.findItem(R.id.albumMove).isVisible = selected && !trash
        toolbar.menu.findItem(R.id.albumRename).isVisible = count == 1 && !trash
        toolbar.menu.findItem(R.id.albumCover).isVisible = count == 1 && !trash
        toolbar.menu.findItem(R.id.albumTrash).isVisible = selected && !trash
        toolbar.menu.findItem(R.id.albumRestore).isVisible = selected && trash
        toolbar.menu.findItem(R.id.albumDeleteForever).isVisible = selected && trash
        for (index in 0 until toolbar.menu.size()) toolbar.menu.getItem(index).isEnabled = !busy
    }

    private fun toggleSelection(media: AlbumMedia) {
        if (busy) return
        if (searchView.isShowing) {
            retainSearchOnClose = true
            library.tab = 0
            library.collection = null
            navigation.menu.findItem(R.id.albumNavPhotos).isChecked = true
            searchView.hide()
        }
        selecting = true
        if (!library.selection.remove(media.uri)) {
            if (library.selection.size >= MAX_OPERATION_ITEMS) { message(R.string.albums_too_many); return }
            library.selection.add(media.uri)
        }
        render()
    }

    private fun clearSelection() {
        selecting = false
        library.selection.clear()
    }

    private fun onPhoto(media: AlbumMedia, sharedView: View) {
        if (busy) return
        if (selecting) { toggleSelection(media); return }
        val fromSearch = searchView.isShowing
        sharedGrid = if (fromSearch) searchGrid else grid
        sharedAdapter = if (fromSearch) searchAdapter else adapter
        sharedPhotoUri = media.uri
        sharedReturnImage = null
        configureSharedPhotoMapping()
        if (fromSearch) rememberSearch()
        val collection = if (fromSearch) null else library.collection
        val type = when (collection) {
            AlbumLibrary.FAVORITES -> AlbumType.FAVORITES
            AlbumLibrary.TRASH -> AlbumType.TRASH
            null, AlbumLibrary.VIDEOS -> AlbumType.REELS
            else -> null
        }
        val albumUri = if (type == null) MediaStore.Files.getContentUri("external").buildUpon()
            .appendPath("albums").appendPath(media.bucketId.toString()).build() else null
        val intent = Intent(requireContext(), ViewActivity::class.java).apply {
            action = MediaStore.ACTION_REVIEW
            setDataAndType(media.uri, media.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(AlbumPrivacyGate.EXTRA_PROTECTED,
                requireActivity().intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false) ||
                    AlbumPrivacyGate.isHiddenCollection(requireContext(), media.albumKey))
            putExtras(ViewActivity.createBundle(type, albumUri, when {
                collection == AlbumLibrary.VIDEOS -> MediaType.VIDEO
                else -> null
            }))
            val hideAlbums = collection == null || collection == AlbumLibrary.FAVORITES ||
                collection == AlbumLibrary.VIDEOS
            val hiddenBuckets = if (hideAlbums) library.hiddenBucketIds(library.snapshot.value.media)
                else emptySet()
            putExtras(AlbumReviewFilter.extras(if (fromSearch) searchMedia else shownMedia,
                hiddenBuckets, library.search,
                library.sort, if (collection == AlbumLibrary.VIDEOS) 2 else 0))
        }
        val options = if (media.video || sharedAdapter?.photoView(media.uri, checkNotNull(sharedGrid)) == null) null
            else AlbumTransitions.photoOptions(requireActivity(), sharedView, media.uri)
        if (!media.video && options != null) intent.putExtra(AlbumTransitions.EXTRA_SHARED_MEDIA, media.uri.toString())
        startActivity(intent, options)
    }

    fun onViewerReenter(uri: Uri) {
        if (view == null) return
        val preview = AlbumTransitions.takeReturnPreview(uri)
        sharedPhotoUri = uri
        val target = sharedGrid ?: if (searchView.isShowing) searchGrid else grid
        val targetAdapter = sharedAdapter ?: if (searchView.isShowing) searchAdapter else adapter
        sharedGrid = target
        sharedAdapter = targetAdapter
        configureSharedPhotoMapping()
        val position = targetAdapter.photoPosition(uri)
        if (position < 0) return
        returningToGrid = true
        renderJob?.cancel()
        clearReenterListener()
        reenterTransitions = listOfNotNull(requireActivity().window.sharedElementReenterTransition,
            requireActivity().window.reenterTransition)
        reenterListener = object : TransitionListenerAdapter() {
            override fun onTransitionEnd(transition: Transition) {
                if (transition !is android.transition.Fade || sharedReturnImage == null) finishGridReturn()
            }
            override fun onTransitionCancel(transition: Transition) = finishGridReturn()
        }
        reenterTransitions.forEach { it.addListener(checkNotNull(reenterListener)) }
        requireActivity().supportPostponeEnterTransition()
        reenterPending = true
        if (targetAdapter.photoView(uri, target) == null) {
            (target.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(position, target.paddingTop)
        }
        target.doOnPreDraw {
            sharedReturnImage = targetAdapter.prepareReturnPhoto(uri, target, preview)
            finishReenter()
            if (reenterTransitions.isEmpty()) finishGridReturn()
        }
    }

    private fun configureSharedPhotoMapping() {
        requireActivity().setExitSharedElementCallback(object : SharedElementCallback() {
            override fun onMapSharedElements(names: MutableList<String>, sharedElements: MutableMap<String, View>) {
                val image = sharedReturnImage?.takeIf { it.isAttachedToWindow } ?: sharedPhotoUri?.let { uri ->
                    sharedGrid?.let { sharedAdapter?.photoView(uri, it) }
                }
                sharedElements.clear()
                if (image == null) names.clear()
                else names.firstOrNull()?.let { sharedElements[it] = image }
            }
        })
    }

    private fun finishReenter() {
        if (!reenterPending) return
        reenterPending = false
        activity?.supportStartPostponedEnterTransition()
    }

    private fun clearReenterListener() {
        reenterListener?.let { listener -> reenterTransitions.forEach { it.removeListener(listener) } }
        reenterTransitions = emptyList()
        reenterListener = null
    }

    private fun finishGridReturn() {
        clearReenterListener()
        if (!returningToGrid) return
        returningToGrid = false
        sharedReturnImage = null
        sharedPhotoUri?.let { sharedAdapter?.reloadPhoto(it) }
        if (view != null) {
            render()
            library.refresh()
        }
    }

    private fun openAlbum(album: DeviceAlbum, cover: View) {
        if (busy) return
        val sourceGrid = if (searchView.isShowing) searchGrid else grid
        val sourceAdapter = if (searchView.isShowing) searchAdapter else adapter
        requireActivity().setExitSharedElementCallback(object : SharedElementCallback() {
            override fun onMapSharedElements(names: MutableList<String>, sharedElements: MutableMap<String, View>) {
                val image = sourceAdapter.albumView(album.key, sourceGrid)
                sharedElements.clear()
                if (image == null) names.clear()
                else names.firstOrNull()?.let { sharedElements[it] = image }
            }
        })
        val intent = Intent(requireContext(), AlbumCollectionActivity::class.java)
            .putExtra(AlbumCollectionActivity.EXTRA_COLLECTION, album.key)
            .putExtra(AlbumPrivacyGate.EXTRA_PROTECTED, album.hidden)
            .putExtra(AlbumCollectionActivity.EXTRA_TITLE, album.name)
            .putExtra(AlbumCollectionActivity.EXTRA_COVER, album.cover?.uri?.toString())
        val options = if (album.cover != null) AlbumTransitions.albumOptions(requireActivity(), cover, album.key) else null
        intent.putExtra(AlbumCollectionActivity.EXTRA_SHARED_COVER, options != null)
        startActivity(intent, options)
    }

    private fun openCollection(key: String) {
        if (busy) return
        startActivity(Intent(requireContext(), AlbumCollectionActivity::class.java)
            .putExtra(AlbumCollectionActivity.EXTRA_COLLECTION, key))
    }

    private fun openAction(action: String) = openCollection(action)

    private fun goBack() {
        when {
            isSearchOpen -> searchView.hide()
            selecting -> clearSelection()
            library.search.isNotEmpty() -> search.setText("")
            isCollectionPage -> requireActivity().finishAfterTransition()
            else -> {
                library.collection = null
            }
        }
        render()
    }

    private fun albumMenu(album: DeviceAlbum, anchor: View) {
        if (busy) return
        val popup = androidx.appcompat.widget.PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, if (album.pinned) R.string.albums_unpin else R.string.albums_pin)
        popup.menu.add(0, 2, 1, if (album.hidden) R.string.albums_unhide else R.string.albums_hide)
        if (album.media.isEmpty()) popup.menu.add(0, 3, 2, R.string.albums_remove_empty)
        popup.setOnMenuItemClickListener {
            if (it.itemId == 1) {
                library.toggleAlbumFlag("pinned", album.key); render()
            } else if (it.itemId == 3) {
                library.removeEmptyAlbum(album); render()
            } else if (album.hidden) {
                library.toggleAlbumFlag("hidden", album.key); render()
            } else {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.albums_hide)
                    .setMessage(R.string.albums_hide_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        library.toggleAlbumFlag("hidden", album.key); render()
                    }.show().also { dialog -> AlbumPrivacyGate.protectDialog(requireContext(), dialog) }
            }
            true
        }
        popup.show()
    }

    private fun createAlbum(after: ((DeviceAlbum) -> Unit)? = null) {
        if (busy) return
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.albums_album_name)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val container = LinearLayout(requireContext()).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.albums_create)
            .setMessage(R.string.albums_create_message).setView(container)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (!library.createAlbum(name)) input.error = getString(R.string.albums_invalid_name) else {
                    dialog.dismiss()
                    render()
                    after?.invoke(library.albums(library.snapshot.value.media).first {
                        it.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY && it.path == "Pictures/$name/"
                    })
                }
            }
        }
        AlbumPrivacyGate.protectDialog(requireContext(), dialog)
        dialog.show()
    }

    private fun sortMenu() {
        val dialog = BottomSheetDialog(requireContext())
        AlbumPrivacyGate.protectDialog(requireContext(), dialog)
        val context = dialog.context
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), dp(24))
            addView(BottomSheetDragHandleView(context), LinearLayout.LayoutParams(-1, -2))
        }
        fun label(text: Int, large: Boolean = false) {
            content.addView(TextView(context).apply {
                setText(text)
                setTextAppearance(if (large) com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall
                    else com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
                setPadding(0, dp(16), 0, dp(12))
                ViewCompat.setAccessibilityHeading(this, true)
            })
        }
        label(R.string.albums_sort, large = true)
        val sortLabels = intArrayOf(R.string.albums_sort_newest, R.string.albums_sort_oldest,
            R.string.albums_sort_name, R.string.albums_sort_size)
        val sortGroup = MaterialButtonToggleGroup(context).apply {
            orientation = LinearLayout.VERTICAL
            isSingleSelection = true
            isSelectionRequired = true
        }
        val sortIds = sortLabels.map { title ->
            View.generateViewId().also { id ->
                sortGroup.addView(MaterialButton(context, null,
                    com.google.android.material.R.attr.materialButtonTonalStyle).apply {
                    this.id = id
                    setText(title)
                }, LinearLayout.LayoutParams(-1, content.dp(52)))
            }
        }
        content.addView(sortGroup, LinearLayout.LayoutParams(-1, -2))
        sortGroup.check(sortIds[library.sort])
        sortGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { library.sort = sortIds.indexOf(id); render() }
        }
        label(R.string.albums_grid_columns)
        val columns = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val columnIds = (2..6).map { count ->
            View.generateViewId().also { id ->
                columns.addView(MaterialButton(context, null,
                    com.google.android.material.R.attr.materialButtonTonalStyle).apply {
                    this.id = id
                    text = count.toString()
                    minWidth = 0
                    setPadding(0, 0, 0, 0)
                }, LinearLayout.LayoutParams(0, content.dp(48), 1f))
            }
        }
        content.addView(columns, LinearLayout.LayoutParams(-1, -2))
        columns.check(columnIds[library.columns - 2])
        columns.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { library.columns = columnIds.indexOf(id) + 2; render() }
        }
        content.addView(MaterialSwitch(context).apply {
            setText(R.string.albums_group_dates)
            isChecked = library.groupByDate
            minimumHeight = content.dp(64)
            setOnCheckedChangeListener { _, checked ->
                library.groupByDate = checked
                render()
            }
        }, LinearLayout.LayoutParams(-1, -2))
        content.addView(MaterialButton(context).apply {
            setText(android.R.string.ok)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(ScrollView(context).apply { addView(content) })
        dialog.show()
    }

    private fun selectedMedia() = library.snapshot.value.media.filter { it.uri in library.selection }

    private fun boundedSelection(): List<AlbumMedia> {
        val items = selectedMedia()
        if (items.size > MAX_OPERATION_ITEMS) {
            message(R.string.albums_too_many)
            return emptyList()
        }
        return items
    }

    private fun requestMediaChange(action: String) {
        val items = boundedSelection()
        if (items.isEmpty() || busy) return
        val launch = {
            try {
                val uris = items.map { it.uri }
                val pending = when (action) {
                    "favorite" -> MediaStore.createFavoriteRequest(requireContext().contentResolver, uris,
                        !items.all { it.favorite })
                    "delete" -> MediaStore.createDeleteRequest(requireContext().contentResolver, uris)
                    else -> MediaStore.createTrashRequest(requireContext().contentResolver, uris, action == "trash")
                }
                mediaRequestActive = true
                mediaRequest.launch(IntentSenderRequest.Builder(pending).build())
                render()
            } catch (error: Exception) {
                mediaRequestActive = false
                message(R.string.albums_operation_error)
                render()
            }
        }
        if (action == "delete") MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.albums_delete_forever)
            .setMessage(getString(R.string.albums_delete_message, items.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.albums_delete_forever) { _, _ -> launch() }.show()
            .also { AlbumPrivacyGate.protectDialog(requireContext(), it) }
        else launch()
    }

    private fun shareSelection() {
        val items = boundedSelection()
        if (items.isEmpty()) return
        val intent = Intent(if (items.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = when {
                items.all { it.video } -> "video/*"
                items.none { it.video } -> "image/*"
                else -> "*/*"
            }
            if (items.size == 1) putExtra(Intent.EXTRA_STREAM, items.single().uri)
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            clipData = ClipData.newUri(requireContext().contentResolver, "", items.first().uri).apply {
                items.drop(1).forEach { addItem(ClipData.Item(it.uri)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, null)) }
            .onFailure { message(R.string.albums_operation_error) }
    }

    private fun destinationMenu(move: Boolean) {
        val items = boundedSelection()
        if (items.isEmpty() || busy) return
        val canShowHidden = requireActivity().intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false)
        val albums = library.albums(library.snapshot.value.media).filter {
            (!it.hidden || canShowHidden) &&
                (!move || items.all { media -> media.volume == it.volume }) &&
                items.any { media -> media.albumKey != it.key }
        }
        val labels = albums.map { "${it.name}\n${it.path}" } + getString(R.string.albums_create)
        fun complete(album: DeviceAlbum) {
            if (move) requestWrite("move", items, album.key) else performOperation { library.copy(items, album) }
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (move) R.string.albums_move else R.string.albums_copy)
            .setItems(labels.toTypedArray()) { _, index ->
                if (index == albums.size) createAlbum { album ->
                    if (move && items.any { it.volume != album.volume }) message(R.string.albums_operation_error)
                    else complete(album)
                } else complete(albums[index])
            }.show().also { AlbumPrivacyGate.protectDialog(requireContext(), it) }
    }

    private fun renameSelection() {
        val item = selectedMedia().singleOrNull() ?: return
        val input = EditText(requireContext()).apply { setText(item.name); isSingleLine = true }
        val container = LinearLayout(requireContext()).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.albums_rename)
            .setMessage(R.string.albums_rename_message).setView(container)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (!AlbumLibrary.validName(name)) input.error = getString(R.string.albums_invalid_name)
                else { dialog.dismiss(); requestWrite("rename", listOf(item), name = name) }
            }
        }
        AlbumPrivacyGate.protectDialog(requireContext(), dialog)
        dialog.show()
    }

    private fun requestWrite(action: String, items: List<AlbumMedia>, destination: String? = null, name: String? = null) {
        try {
            pendingWrite = action
            pendingUris = items.map { it.uri.toString() }
            pendingDestination = destination
            pendingName = name
            busy = true
            val request = MediaStore.createWriteRequest(requireContext().contentResolver, items.map { it.uri })
            writeRequest.launch(IntentSenderRequest.Builder(request).build())
            render()
        } catch (error: Exception) {
            pendingWrite = null
            busy = false
            message(R.string.albums_operation_error)
            render()
        }
    }

    private fun performOperation(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        library.runOperation(operation)
        render()
    }

    private fun settingsMenu() {
        settingsRequest.launch(SettingsActivity.createIntent(requireContext()))
    }

    private fun message(text: Int) {
        view?.let { Snackbar.make(it, text, Snackbar.LENGTH_LONG).setAnchorView(navigationHost).show() }
    }

    private fun tabId(tab: Int) = intArrayOf(R.id.albumNavPhotos, R.id.albumNavAlbums, R.id.albumNavLibrary)[tab]

    companion object {
        private const val HIDDEN = "@hidden"
        private const val MAX_OPERATION_ITEMS = 200
    }
}
