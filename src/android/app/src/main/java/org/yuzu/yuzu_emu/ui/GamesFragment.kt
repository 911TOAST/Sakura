// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.ui

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.yuzu.yuzu_emu.HomeNavigationDirections
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.adapters.GameAdapter
import org.yuzu.yuzu_emu.databinding.FragmentGamesBinding
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.model.AppletInfo
import org.yuzu.yuzu_emu.model.Game
import org.yuzu.yuzu_emu.fragments.GameContextMenuFragment
import org.yuzu.yuzu_emu.fragments.GameViewMenuFragment
import org.yuzu.yuzu_emu.model.GamesViewModel
import org.yuzu.yuzu_emu.model.HomeViewModel
import org.yuzu.yuzu_emu.model.UpdateViewModel
import org.yuzu.yuzu_emu.ui.main.MainActivity
import org.yuzu.yuzu_emu.views.CarouselRecyclerView
import org.yuzu.yuzu_emu.utils.FavStore
import org.yuzu.yuzu_emu.utils.SuyuMotion
import org.yuzu.yuzu_emu.utils.ViewUtils.updateMargins
import org.yuzu.yuzu_emu.utils.collect
import info.debatty.java.stringsimilarity.Jaccard
import info.debatty.java.stringsimilarity.JaroWinkler
import java.util.Locale
import androidx.core.content.edit
import androidx.core.view.doOnNextLayout
import androidx.core.content.ContextCompat
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.yuzu.yuzu_emu.utils.ArtworkColors
import org.yuzu.yuzu_emu.utils.BrandAnimation
import org.yuzu.yuzu_emu.utils.LibraryBackgroundApplier
import org.yuzu.yuzu_emu.utils.LibraryAppearance
import org.yuzu.yuzu_emu.utils.PrivateGames
import org.yuzu.yuzu_emu.utils.UiLayout

class GamesFragment : Fragment(), GameViewMenuFragment.Listener {
    private var _binding: FragmentGamesBinding? = null
    private val binding get() = _binding!!

    private var lastViewType: Int = GameAdapter.VIEW_TYPE_GRID
    private var fallbackBottomInset: Int = 0
    private var displayedGameCount: Int = 0
    private var navigatingToSettings: Boolean = false
    private var isLoadingGames: Boolean = false
    private var hasAnimatedEntrance: Boolean = false
    private var emptyStateShown: Boolean = false

    // The fuzzy search (Jaccard/Jaro-Winkler over the whole library) is too heavy to run on
    // every keystroke; text changes are debounced through this job.
    private var searchDebounceJob: Job? = null

    // Looping brand decorators for this screen, cancelled in onDestroyView.
    private val brandAnimators = mutableListOf<Animator>()

    // Set while the settings panel is on top so the pill drops on the way in and rises on the
    // way back instead of replaying the whole library entrance underneath the sliding panel.
    private var pillDroppedForSettings: Boolean = false

    /** Tracks the last title-visibility state so returning from settings only rebinds on change. */
    private var appliedHideTitles: Boolean = false

    /** Tracks the layout preset so a change made in Settings rebuilds the list on return. */
    private var appliedUiLayoutId: Int = -1
    private var appliedGameTileSizeStep: Int = Int.MIN_VALUE
    private var appliedLibraryEpoch: Int = LibraryAppearance.libraryEpoch(YuzuApplication.appContext)
    private var appliedCarouselEpoch: Int = LibraryAppearance.carouselEpoch(YuzuApplication.appContext)

    private val updateViewModel: UpdateViewModel by activityViewModels()
    private var lastKnownUpdate: NativeLibrary.UpdateResult? = null

    companion object {
        private const val SEARCH_TEXT = "SearchText"
        private const val PREF_SORT_TYPE = "GamesSortType"
        private const val PREF_SORT_ORDER = "GamesSortOrder"
        private const val SORT_ALPHABETICAL = "alphabetical"
        private const val SORT_DESCENDING = "alphabetical_desc"
        private const val SORT_MENU_ALPHABETICAL = 1
        private const val SORT_MENU_DESCENDING = 2
        private const val SMALL_LIBRARY_THRESHOLD = 6
    }

    private val gamesViewModel: GamesViewModel by activityViewModels()
    private val homeViewModel: HomeViewModel by activityViewModels()
    private lateinit var gameAdapter: GameAdapter

    private val preferences =
        PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)

    private lateinit var mainActivity: MainActivity
    private val getGamesDirectory =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { result ->
            if (result != null) {
                mainActivity.processGamesDir(result, true)
            }
        }

    private fun getCurrentViewType(): Int {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val key = if (isLandscape) CarouselRecyclerView.CAROUSEL_VIEW_TYPE_LANDSCAPE else CarouselRecyclerView.CAROUSEL_VIEW_TYPE_PORTRAIT
        val layout = UiLayout.current(requireContext())
        // Sakura uses a wide-artwork showcase in landscape and the familiar grid in portrait.
        val fallback = if (isLandscape && layout == UiLayout.SAKURA) {
            GameAdapter.VIEW_TYPE_LANDSCAPE_SHOWCASE
        } else {
            viewTypeFor(layout.libraryStyle)
        }
        return preferences.getInt(key, fallback)
    }

    private fun viewTypeFor(style: UiLayout.LibraryStyle): Int = when (style) {
        UiLayout.LibraryStyle.GRID -> GameAdapter.VIEW_TYPE_GRID
        UiLayout.LibraryStyle.COMPACT_GRID -> GameAdapter.VIEW_TYPE_GRID_COMPACT
        UiLayout.LibraryStyle.LIST -> GameAdapter.VIEW_TYPE_LIST
        UiLayout.LibraryStyle.CAROUSEL -> GameAdapter.VIEW_TYPE_CAROUSEL
        UiLayout.LibraryStyle.CINEMA -> GameAdapter.VIEW_TYPE_CINEMA
    }

    /**
     * A layout preset can request a fixed column count. Presets that leave it at 0 use the
     * adaptive behaviour instead: as many columns as fit with a ~140 dp minimum cell, adjusted
     * by the user's tile-size preference.
     */
    private fun columnsFor(layout: UiLayout, defaultRes: Int, viewType: Int): Int {
        val tileSizeStep = UiLayout.gameTileSizeStep(requireContext())
        val configuredColumns = if (layout.libraryColumns > 0) {
            (layout.libraryColumns + tileSizeStep).coerceAtLeast(1)
        } else {
            val widthDp = resources.configuration.screenWidthDp
            if (widthDp <= 0) {
                resources.getInteger(defaultRes)
            } else {
                val density = resources.displayMetrics.density
                val horizontalPadding =
                    resources.getDimensionPixelSize(R.dimen.spacing_chip) * 2 / density
                val availableWidth = (widthDp - horizontalPadding).coerceAtLeast(1f)
                val minimumCellWidthDp = when {
                    tileSizeStep < 0 -> 180f
                    tileSizeStep > 0 -> 110f
                    else -> 140f
                }
                (availableWidth / minimumCellWidthDp).toInt().coerceAtLeast(1)
            }
        }
        val requested = configuredColumns.coerceAtLeast(1)
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) {
            return requested
        }
        val compact = viewType == GameAdapter.VIEW_TYPE_GRID_COMPACT
        val minimumCellWidthDp = when (tileSizeStep) {
            -1 -> if (compact) 270 else 300
            1 -> if (compact) 155 else 180
            else -> if (compact) 205 else 230
        }
        val widthDp = resources.configuration.screenWidthDp
        val widthBasedMaximum = if (widthDp > 0) (widthDp / minimumCellWidthDp).coerceAtLeast(1) else requested
        return minOf(requested, widthBasedMaximum)
    }

    /**
     * Older builds stored GamesSortType as an Int; reading it as a String would throw a
     * ClassCastException and crash the library screen on launch. Read defensively and, when a
     * stale Int is found, replace it with the current default so the bad value is repaired.
     */
    private fun readSortTypeAsString(): String? {
        val value = preferences.all[PREF_SORT_TYPE] ?: return null
        return when (value) {
            is String -> value
            is Number -> {
                preferences.edit { remove(PREF_SORT_TYPE) }
                null
            }
            else -> {
                preferences.edit { remove(PREF_SORT_TYPE) }
                null
            }
        }
    }

    private fun setCurrentViewType(type: Int) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val key = if (isLandscape) CarouselRecyclerView.CAROUSEL_VIEW_TYPE_LANDSCAPE else CarouselRecyclerView.CAROUSEL_VIEW_TYPE_PORTRAIT
        preferences.edit { putInt(key, type) }
    }
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGamesBinding.inflate(inflater)
        return binding.root
    }

    @SuppressLint("NotifyDataSetChanged")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        homeViewModel.setStatusBarShadeVisibility(true)
        mainActivity = requireActivity() as MainActivity
        navigatingToSettings = false

        val returningFromSettings = pillDroppedForSettings
        pillDroppedForSettings = false
        if (returningFromSettings) {
            // The library is already laid out behind the panel, so skip the tile stagger.
            hasAnimatedEntrance = true
        }

        if (savedInstanceState != null) {
            binding.searchText.setText(savedInstanceState.getString(SEARCH_TEXT))
        }

        gameAdapter = GameAdapter(
            requireActivity() as AppCompatActivity
        )
        // The options sheet reports its dismissal so the pressed/selected card can relax.
        parentFragmentManager.setFragmentResultListener(
            GameContextMenuFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, _ -> gameAdapter.setSelectedGame(null) }

        applyGridGamesBinding()
        appliedUiLayoutId = UiLayout.current(requireContext()).id
        appliedGameTileSizeStep = UiLayout.gameTileSizeStep(requireContext())

        binding.swipeRefresh.apply {
            (binding.swipeRefresh as? SwipeRefreshLayout)?.setOnRefreshListener {
                gamesViewModel.reloadGames(false)
            }
            (binding.swipeRefresh as? SwipeRefreshLayout)?.setProgressBackgroundColorSchemeColor(
                com.google.android.material.color.MaterialColors.getColor(
                    binding.swipeRefresh,
                    androidx.appcompat.R.attr.colorPrimary
                )
            )
            (binding.swipeRefresh as? SwipeRefreshLayout)?.setColorSchemeColors(
                com.google.android.material.color.MaterialColors.getColor(
                    binding.swipeRefresh,
                    com.google.android.material.R.attr.colorOnPrimary
                )
            )
            post {
                if (_binding == null) {
                    return@post
                }
                (binding.swipeRefresh as? SwipeRefreshLayout)?.isRefreshing = gamesViewModel.isReloading.value
            }
        }

        gamesViewModel.isReloading.collect(viewLifecycleOwner) {
            (binding.swipeRefresh as? SwipeRefreshLayout)?.isRefreshing = it
            isLoadingGames = it
            updateEmptyState()
        }
        gamesViewModel.games.collect(viewLifecycleOwner) {
            if (it.isNotEmpty()) {
                setAdapter(it)
                themeFromCoverArt()
            } else {
                gameAdapter.submitList(emptyList())
                gamesViewModel.setFilteredGames(emptyList())
                displayedGameCount = 0
                updateEmptyState()
            }
        }
        gamesViewModel.shouldSwapData.collect(
            viewLifecycleOwner,
            resetState = { gamesViewModel.setShouldSwapData(false) }
        ) {
            if (it) {
                setAdapter(gamesViewModel.games.value)
            }
        }
        gamesViewModel.shouldScrollToTop.collect(
            viewLifecycleOwner,
            resetState = { gamesViewModel.setShouldScrollToTop(false) }
        ) { if (it) scrollToTop() }

        gamesViewModel.favTick.collect(viewLifecycleOwner) {
            // Fired by favorite toggles and private-hiding alike; both can change the list
            // in any filter mode, so always re-run the filter.
            filterAndSearch()
        }

        gamesViewModel.shouldScrollAfterReload.collect(viewLifecycleOwner) { shouldScroll ->
            if (shouldScroll) {
                binding.gridGames.post {
                    (binding.gridGames as? CarouselRecyclerView)?.pendingScrollAfterReload = true
                    gameAdapter.notifyDataSetChanged()
                }
                gamesViewModel.setShouldScrollAfterReload(false)
            }
        }

        setupTopView()

        updateButtonsVisibility()
        displayedGameCount = gamesViewModel.games.value.size
        updateLibraryCount()

        binding.addDirectory.setOnClickListener {
            SuyuMotion.pop(binding.addDirectory, fromScale = 0.88f)
            chooseGamesDirectory()
        }

        binding.addGamesCta.setOnClickListener {
            SuyuMotion.pop(binding.addGamesCta, fromScale = 0.9f)
            chooseGamesDirectory()
        }

        binding.buttonEmptyAdd.setOnClickListener {
            if (gamesViewModel.games.value.isEmpty()) {
                chooseGamesDirectory()
            } else {
                resetLibraryFilters()
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.navBar) { _, _ ->
            WindowInsetsCompat.CONSUMED
        }

        setInsets()
        LibraryBackgroundApplier.applyTo(binding.root, viewLifecycleOwner)
        appliedHideTitles = BooleanSetting.HIDE_GAME_TITLES.getBoolean()

        updateViewModel.availableUpdate.collect(viewLifecycleOwner) { update ->
            lastKnownUpdate = update
            updateUpdatePill()
        }
        binding.updatePill.setOnClickListener {
            if (lastKnownUpdate != null) {
                findNavController().navigate(R.id.action_gamesFragment_to_updateFragment)
            }
        }

        if (returningFromSettings) {
            raisePill()
        } else {
            animateScreenEntrance()
        }

        themeFromCoverArt()
    }

    /**
     * Samples the first cover so the Compose surfaces (dashboard, quick tweaks) take their colours
     * from the library. Deliberately does not tint this screen: a full-bleed wash of one cover's
     * colour fought the theme instead of complementing it.
     */
    private fun themeFromCoverArt() {
        // Always resample: the first game can change (library refresh, deletion) and an empty
        // library must release the cover seed so the wallpaper's own seed can publish again.
        val game = gamesViewModel.games.value.firstOrNull()
        viewLifecycleOwner.lifecycleScope.launch {
            ArtworkColors.applyFromArtwork(viewLifecycleOwner, game)
        }
    }

    /** Distance the pill travels to clear the screen, including its inset margin. */
    private fun pillDropDistance(): Float {
        val navBar = binding.navBar
        val margin = (navBar.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val height = if (navBar.height > 0) {
            navBar.height
        } else {
            // Not laid out yet: fall back to the standard navigation bar height.
            (56 * resources.displayMetrics.density).toInt()
        }
        return (height + margin + resources.getDimensionPixelSize(R.dimen.spacing_med)).toFloat()
    }

    /** Sinks the pill off the bottom edge before the settings panel slides over it. */
    private fun dropPill() {
        val navBar = binding.navBar
        navBar.animate().cancel()
        navBar.animate()
            .translationY(pillDropDistance())
            .alpha(0f)
            .setDuration(SuyuMotion.durationShort4(requireContext()))
            .setInterpolator(SuyuMotion.emphasizedAccelerate(requireContext()))
            .start()
    }

    /** Brings the pill back up once the library is visible again. */
    private fun raisePill() {
        // Kinetic mode lifts the pill on a translation spring; tween keeps the emphasized curve.
        SuyuMotion.springUp(
            binding.navBar,
            fromTranslationY = pillDropDistance(),
            delayMs = 80L
        )
    }

    private fun animateScreenEntrance() {
        val decelerate = SuyuMotion.emphasizedDecelerate(requireContext())
        val duration = SuyuMotion.durationMedium2(requireContext())
        val rise = resources.getDimensionPixelSize(R.dimen.spacing_med).toFloat()
        val targets = listOf(
            binding.header,
            binding.libraryHeader,
            binding.frameSearch,
            binding.filterScroll,
            binding.navBar
        )

        targets.forEachIndexed { index, target ->
            target.animate().cancel()
            target.alpha = 0f
            target.translationY = rise
            target.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(index * 40L)
                .setDuration(duration)
                .setInterpolator(decelerate)
                .start()
        }

        binding.brandWordmarkText.animate().cancel()
        binding.brandWordmarkText.alpha = 0f
        binding.brandWordmarkText.scaleX = 0.55f
        binding.brandWordmarkText.scaleY = 0.55f
        binding.brandWordmarkText.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(60L)
            .setDuration(700L)
            .setInterpolator(decelerate)
            .start()

        // Ambient brand motion once the entrance settles: a light sweep across the wordmark,
        // width-only breathing, and a slow rock on the mark. Transforms and paint only.
        hasAnimatedEntrance = true
        startBrandMotion()
    }

    /**
     * Starts the wordmark motion chosen in Settings > Logo animation. Cheap by construction:
     * transforms and paint only, all owned by [brandAnimators] so pause/destroy cancels them.
     */
    private fun startBrandMotion() {
        if (_binding == null) return
        if (!ValueAnimator.areAnimatorsEnabled() || !SuyuMotion.entrancesEnabled()) return
        brandAnimators.clear()

        val context = requireContext()
        val style = LibraryAppearance.logoStyle(context)
        if (style == LibraryAppearance.LOGO_OFF) return
        val speed = LibraryAppearance.logoSpeed(context)
        val intensity = LibraryAppearance.logoIntensity(context)
        val wordmark = binding.brandWordmarkText

        val wantsShimmer =
            style == LibraryAppearance.LOGO_SHIMMER || style == LibraryAppearance.LOGO_COMBO
        val wantsBreathe =
            style == LibraryAppearance.LOGO_BREATHE || style == LibraryAppearance.LOGO_COMBO

        if (wantsShimmer) {
            BrandAnimation.startShimmer(wordmark, (3000L / speed).toLong().coerceAtLeast(500L))
        }
        if (wantsBreathe) {
            brandAnimators += BrandAnimation.breathe(
                wordmark,
                1f + 0.025f * intensity,
                (2400L / speed).toLong().coerceAtLeast(400L)
            )
        }
        when (style) {
            LibraryAppearance.LOGO_PULSE -> {
                // Uniform scale pulse: both axes share one PropertyValuesHolder pair so the
                // wordmark never skews.
                val amount = 1f + 0.05f * intensity
                val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, amount)
                val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, amount)
                brandAnimators += ObjectAnimator.ofPropertyValuesHolder(
                    wordmark, sx, sy
                ).apply {
                    duration = (2400L / speed).toLong().coerceAtLeast(400L)
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = AccelerateDecelerateInterpolator()
                    start()
                }
            }

            LibraryAppearance.LOGO_SWAY -> {
                brandAnimators += BrandAnimation.sway(
                    wordmark,
                    2.4f * intensity,
                    (3600L / speed).toLong().coerceAtLeast(600L)
                )
            }
        }
    }

    /**
     * Stops the decorative wordmark/mark motion. Called on every pause: three infinite animators
     * repainting a hidden screen is wasted GPU work on Mali.
     */
    private fun pauseBrandAnimation() {
        brandAnimators.forEach { it.cancel() }
        brandAnimators.clear()
        if (_binding != null) {
            BrandAnimation.stopShimmer(binding.brandWordmarkText)
        }
    }

    val applyGridGamesBinding = {
        (binding.gridGames as? RecyclerView)?.apply {
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val layout = UiLayout.current(requireContext())
            val currentViewType = getCurrentViewType()
            // The carousel preset is the one that may run in portrait; every other preset follows
            // the historical rule of falling back to a grid there.
            val carouselAllowed =
                isLandscape || layout.libraryStyle == UiLayout.LibraryStyle.CAROUSEL
            val landscapeOnlyView = currentViewType == GameAdapter.VIEW_TYPE_LANDSCAPE_SHOWCASE
            val savedViewType = when {
                currentViewType == GameAdapter.VIEW_TYPE_CAROUSEL && !carouselAllowed ->
                    GameAdapter.VIEW_TYPE_GRID
                landscapeOnlyView && !isLandscape -> GameAdapter.VIEW_TYPE_GRID
                else -> currentViewType
            }

            //This prevents Grid/List views from reusing scaled or otherwise modified ViewHolders left over from the carousel.
            adapter = null
            recycledViewPool.clear()

            gameAdapter.setViewType(savedViewType)
            binding.viewIcon.setImageResource(
                when (savedViewType) {
                    GameAdapter.VIEW_TYPE_GRID -> R.drawable.ic_m3_grid_view
                    GameAdapter.VIEW_TYPE_GRID_COMPACT -> R.drawable.ic_m3_view_module
                    GameAdapter.VIEW_TYPE_LIST -> R.drawable.ic_m3_view_agenda
                    GameAdapter.VIEW_TYPE_CAROUSEL -> R.drawable.ic_m3_view_carousel
                    GameAdapter.VIEW_TYPE_CINEMA -> R.drawable.ic_album
                    GameAdapter.VIEW_TYPE_LANDSCAPE_SHOWCASE -> R.drawable.ic_m3_view_module
                    else -> R.drawable.ic_m3_grid_view
                }
            )
            val viewNameRes = when (savedViewType) {
                GameAdapter.VIEW_TYPE_GRID -> R.string.view_name_grid
                GameAdapter.VIEW_TYPE_GRID_COMPACT -> R.string.view_name_compact_grid
                GameAdapter.VIEW_TYPE_LIST -> R.string.view_name_list
                GameAdapter.VIEW_TYPE_CAROUSEL -> R.string.view_name_carousel
                GameAdapter.VIEW_TYPE_CINEMA -> R.string.view_name_cinema
                GameAdapter.VIEW_TYPE_LANDSCAPE_SHOWCASE -> R.string.view_name_showcase
                else -> R.string.view_name_grid
            }
            val viewDescription = getString(
                R.string.home_change_view_current,
                getString(viewNameRes)
            )
            binding.viewButton.contentDescription = viewDescription
            binding.viewButton.tooltipText = viewDescription
            // Raw M3 emphasis swap for the view-mode glyph.
            binding.viewIcon.animate().cancel()
            binding.viewIcon.scaleX = 0.75f
            binding.viewIcon.scaleY = 0.75f
            binding.viewIcon.alpha = 0.4f
            binding.viewIcon.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(SuyuMotion.durationShort4(requireContext()))
                .setInterpolator(SuyuMotion.emphasizedDecelerate(requireContext()))
                .start()
            // Migrate the old "A–Z" pseudo-filter into the new independent sort preference.
            val storedFilter = readSortTypeAsString()
            if (storedFilter == SORT_ALPHABETICAL) {
                currentFilter = View.NO_ID
                currentSort = SORT_ALPHABETICAL
                preferences.edit {
                    putString(PREF_SORT_TYPE, "none")
                    putString(PREF_SORT_ORDER, SORT_ALPHABETICAL)
                }
            } else {
                currentFilter = stringToFilterId(storedFilter)
                currentSort = preferences.getString(PREF_SORT_ORDER, SORT_ALPHABETICAL)
                    ?: SORT_ALPHABETICAL
            }
            updateSortButton()

            // Set the correct layout manager
            layoutManager = when (savedViewType) {
                GameAdapter.VIEW_TYPE_GRID -> {
                    GridLayoutManager(context, columnsFor(layout, R.integer.game_columns_grid, savedViewType))
                }
                GameAdapter.VIEW_TYPE_GRID_COMPACT -> {
                    GridLayoutManager(context, columnsFor(layout, R.integer.game_columns_grid, savedViewType))
                }
                GameAdapter.VIEW_TYPE_LIST -> {
                    // The list always uses one column; preset column counts are for grids only.
                    GridLayoutManager(context, resources.getInteger(R.integer.game_columns_list))
                }
                GameAdapter.VIEW_TYPE_CINEMA -> {
                    // One full-width cover per row.
                    GridLayoutManager(context, 1)
                }
                GameAdapter.VIEW_TYPE_LANDSCAPE_SHOWCASE -> {
                    GridLayoutManager(
                        context,
                        columnsFor(layout, R.integer.game_columns_grid, savedViewType)
                    )
                }
                GameAdapter.VIEW_TYPE_CAROUSEL -> {
                    LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                }
                else -> throw IllegalArgumentException("Invalid view type: $savedViewType")
            }
            if (savedViewType == GameAdapter.VIEW_TYPE_CAROUSEL) {
                (binding.gridGames as? View)?.let { it -> ViewCompat.requestApplyInsets(it)}
                doOnNextLayout { //Carousel: important to avoid overlap issues
                    (this as? CarouselRecyclerView)?.notifyLaidOut(fallbackBottomInset)
                }
            } else {
                (this as? CarouselRecyclerView)?.setupCarousel(false)
            }
            adapter = gameAdapter
            lastViewType = savedViewType

            // Smoothness: the RecyclerView's size never depends on its children (rows are sized
            // per view type, the list itself is match_parent), so let it skip invalidate-on-layout.
            setHasFixedSize(true)
            // A deeper recycle cache keeps fast flings on the same few rebinds instead of
            // inflating rows mid-scroll on low-memory Mali devices.
            setItemViewCacheSize(6)

            // M3 list motion: reorders and filter changes settle on the same durations as the
            // rest of the app instead of the framework defaults. Change cross-fades are
            // disabled: they run on every scrolled-in rebind and read as flicker.
            itemAnimator = DefaultItemAnimator().apply {
                addDuration = SuyuMotion.durationMedium2(context)
                changeDuration = SuyuMotion.durationMedium2(context)
                moveDuration = SuyuMotion.durationMedium2(context)
                removeDuration = SuyuMotion.durationShort4(context)
                supportsChangeAnimations = false
            }

        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (_binding != null) {
            outState.putString(SEARCH_TEXT, binding.searchText.text.toString())
        }
    }

    override fun onPause() {
        super.onPause()
        // The private shelf never survives the library going to the background.
        PrivateGames.lock()
        // The brand sweep and sway are infinite animators; keeping them alive while the library
        // is behind another screen is pure per-frame work on the GPU thread.
        pauseBrandAnimation()
        // Every other lifecycle method guards the binding; a pause after the view is torn down
        // would otherwise crash on the dereference below.
        if (_binding == null) return
        if (getCurrentViewType() == GameAdapter.VIEW_TYPE_CAROUSEL) {
            saveCarouselScroll()
        }
    }

    override fun onResume() {
        super.onResume()
        navigatingToSettings = false
        if (_binding != null) {
            // onPause() drops the unlock, so a shelf left checked before going to the background
            // must be torn down here. Otherwise returning shows private games with no auth.
            if (!PrivateGames.isUnlocked() &&
                (currentFilter == R.id.filter_private || binding.filterPrivate.isVisible)
            ) {
                lockPrivateShelf()
            }
            if (hasAnimatedEntrance) startBrandMotion()
            // A layout preset picked in Settings changes the list manager, not just colors.
            val layoutId = UiLayout.current(requireContext()).id
            val tileSizeStep = UiLayout.gameTileSizeStep(requireContext())
            val libraryEpoch = LibraryAppearance.libraryEpoch(requireContext())
            val carouselEpoch = LibraryAppearance.carouselEpoch(requireContext())
            val libraryChanged = libraryEpoch != appliedLibraryEpoch
            val carouselChanged = carouselEpoch != appliedCarouselEpoch
            appliedLibraryEpoch = libraryEpoch
            appliedCarouselEpoch = carouselEpoch
            if (layoutId != appliedUiLayoutId || tileSizeStep != appliedGameTileSizeStep || carouselChanged) {
                appliedUiLayoutId = layoutId
                appliedGameTileSizeStep = tileSizeStep
                applyGridGamesBinding()
                if (carouselChanged) {
                    // Card size depends on the new factor; re-measure once laid out.
                    binding.gridGames.doOnNextLayout {
                        (binding.gridGames as? CarouselRecyclerView)?.notifyLaidOut(fallbackBottomInset)
                    }
                }
            }
            if (libraryChanged) {
                filterAndSearch()
                // Corner/aspect changes apply only at bind time; an identical filtered list is
                // a no-op diff for ListAdapter, so force a rebind to pick them up.
                gameAdapter.notifyDataSetChanged()
                // The logo style/speed/intensity may have changed in Settings.
                pauseBrandAnimation()
                if (hasAnimatedEntrance) startBrandMotion()
            }
            updateButtonsVisibility()
            updateEmptyState()
            updateUpdatePill()
            // Wallpaper settings can change while this screen is in the back stack.
            LibraryBackgroundApplier.applyTo(binding.root, viewLifecycleOwner)
            val hideTitles = BooleanSetting.HIDE_GAME_TITLES.getBoolean()
            if (hideTitles != appliedHideTitles) {
                appliedHideTitles = hideTitles
                gameAdapter.notifyDataSetChanged()
            }
            restoreCarouselScroll()
        }
    }

    /** Remembers where the carousel was, so a mode change or a pause can put it back. */
    private fun saveCarouselScroll() {
        (binding.gridGames as? CarouselRecyclerView)?.let {
            gamesViewModel.lastScrollPosition = it.getClosestChildPosition()
                .takeIf { position -> position != RecyclerView.NO_POSITION }
                ?: gamesViewModel.lastScrollPosition
        }
    }

    /** Re-applies the remembered carousel position; a no-op in every non-carousel mode. */
    private fun restoreCarouselScroll() {
        if (getCurrentViewType() != GameAdapter.VIEW_TYPE_CAROUSEL) return
        (binding.gridGames as? CarouselRecyclerView)?.let { carousel ->
            carousel.setupCarousel(true)
            carousel.restoreScrollState(gamesViewModel.lastScrollPosition)
        }
    }

    private fun setAdapter(games: List<Game>) {
        // `games` is the raw library, private titles included. Every list update must go through
        // the filter, even for the "All" chip with an empty search: skipping it there is what
        // let private games surface in the normal view (and again after any reload/return).
        filterAndSearch(games)
    }

    /**
     * Raw M3 reveal/conceal for the search-clear icon: emphasized fade, no snap.
     */
    private fun setSearchClearVisible(visible: Boolean) {
        if (visible) {
            if (binding.clearButton.visibility != View.INVISIBLE) return
            binding.clearButton.visibility = View.VISIBLE
            binding.clearButton.alpha = 0f
            // The icon pops in with a spring overshoot instead of just fading up.
            SuyuMotion.pop(binding.clearButton, fromScale = 0.7f)
            binding.clearButton.animate()
                .alpha(1f)
                .setDuration(SuyuMotion.durationShort4(requireContext()))
                .setInterpolator(SuyuMotion.emphasizedDecelerate(requireContext()))
                .start()
        } else {
            if (binding.clearButton.visibility == View.INVISIBLE) return
            if (binding.clearButton.alpha == 0f) {
                binding.clearButton.visibility = View.INVISIBLE
                return
            }
            binding.clearButton.animate()
                .alpha(0f)
                .setDuration(SuyuMotion.durationShort2(requireContext()))
                .setInterpolator(SuyuMotion.emphasizedAccelerate(requireContext()))
                .withEndAction {
                    val b = _binding ?: return@withEndAction
                    b.clearButton.visibility = View.INVISIBLE
                }
                .start()
        }
    }

    private fun setupTopView() {
        binding.searchText.doOnTextChanged() { text: CharSequence?, _: Int, _: Int, _: Int ->
            setSearchClearVisible(text.toString().isNotEmpty())
            // Debounce the (potentially expensive) filter+search run while typing. Uses the view
            // lifecycle: a fragment-lifecycle job could fire filterAndSearch() after the view is
            // torn down and crash on the binding dereference.
            searchDebounceJob?.cancel()
            searchDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(250)
                filterAndSearch()
            }
        }

        binding.clearButton.setOnClickListener {
            SuyuMotion.pop(binding.clearButton, fromScale = 0.86f)
            binding.searchText.setText("")
        }
        binding.searchBackground.setOnClickListener { focusSearch() }
        // The search pill breathes when it takes focus and settles when it lets it go.
        binding.searchText.setOnFocusChangeListener { _, hasFocus ->
            SuyuMotion.focusExpand(binding.searchBackground, hasFocus)
        }

        // Setup view button
        binding.viewButton.setOnClickListener {
            SuyuMotion.pop(binding.viewButton)
            showViewMenu(it)
        }

        // Setup quick filters. Sorting lives on its own button so filters only pick membership.
        when (currentFilter) {
            R.id.filter_recently_played -> binding.filterChips.check(R.id.filter_recent)
            R.id.filter_recently_added -> binding.filterChips.check(R.id.filter_new)
            R.id.filter_favorites -> binding.filterChips.check(R.id.filter_favorites)
            else -> binding.filterChips.check(R.id.filter_all)
        }
        binding.sortButton.setOnClickListener {
            SuyuMotion.pop(binding.sortButton)
            showSortMenu(it)
        }
        updateSortButton()
        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            // Unchecking the private chip re-locks the shelf and hides it again.
            if (R.id.filter_private !in checkedIds && currentFilter == R.id.filter_private) {
                lockPrivateShelf()
            }
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.filter_recent -> R.id.filter_recently_played
                R.id.filter_new -> R.id.filter_recently_added
                R.id.filter_favorites -> R.id.filter_favorites
                R.id.filter_private -> if (PrivateGames.isUnlocked()) R.id.filter_private else View.NO_ID
                else -> View.NO_ID
            }
            // Micro-animation: the tapped chip pops so the selection reads as an event,
            // not just a colour change.
            checkedIds.firstOrNull()?.let { id ->
                binding.filterChips.findViewById<View>(id)?.let { chip ->
                    SuyuMotion.pop(chip, fromScale = 0.92f)
                }
            }
            preferences.edit { putString(PREF_SORT_TYPE, filterIdToString(currentFilter)) }
            filterAndSearch()
        }

        // Discreet entry to the private shelf: long-press the library count. Nothing else on the
        // screen advertises it.
        binding.libraryCount.setOnLongClickListener {
            requestPrivateUnlock()
            true
        }

        // Setup the persistent bottom destinations
        binding.navBar.selectedItemId = R.id.nav_library
        binding.navBar.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_qlaunch -> {
                    launchQLaunch()
                    false
                }

                R.id.nav_settings -> {
                    navigateToSettings()
                    false
                }

                else -> true
            }
        }
    }

    private fun chooseGamesDirectory() {
        getGamesDirectory.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).data)
    }

    /** Asks the device's screen-lock authentication to reveal the private shelf. */
    private fun requestPrivateUnlock() {
        if (PrivateGames.isUnlocked() || _binding == null || !isAdded) return
        val context = requireContext()
        val canAuth = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(context, R.string.private_no_auth, Toast.LENGTH_LONG).show()
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (_binding == null || !isAdded) return
                    PrivateGames.unlock()
                    binding.filterPrivate.isVisible = true
                    binding.filterChips.check(R.id.filter_private)
                    filterAndSearch()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.private_unlock_title))
            .setSubtitle(getString(R.string.private_unlock_subtitle))
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }

    /** Hides and re-locks the private shelf. */
    private fun lockPrivateShelf() {
        PrivateGames.lock()
        if (_binding != null) {
            binding.filterPrivate.isVisible = false
        }
        if (currentFilter == R.id.filter_private) {
            currentFilter = View.NO_ID
            preferences.edit { putString(PREF_SORT_TYPE, filterIdToString(currentFilter)) }
            if (_binding != null) {
                binding.filterChips.check(R.id.filter_all)
            }
            filterAndSearch()
        }
    }

    private fun resetLibraryFilters() {
        currentFilter = View.NO_ID
        preferences.edit { putString(PREF_SORT_TYPE, filterIdToString(currentFilter)) }
        binding.filterChips.check(R.id.filter_all)
        binding.searchText.setText("")
        // The empty-state escape hatch must be able to recover from every customization that
        // can empty the list, or the user is stuck with an empty library.
        preferences.edit {
            putBoolean(LibraryAppearance.PREF_FAVORITES_FIRST, false)
            putBoolean(LibraryAppearance.PREF_HIDE_PLAYED, false)
        }
        PrivateGames.lock()
        // Hide the chip, don't detach it: a removed view can never be revealed by a later
        // long-press unlock, which would strand the private shelf for this screen.
        binding.filterPrivate.isVisible = false
        filterAndSearch()
    }

    private fun navigateToSettings() {
        if (navigatingToSettings) return
        navigatingToSettings = true
        pillDroppedForSettings = true
        // Let the pill visibly sink first, then hand over to the panel transition. The short
        // 160 ms beat is what makes the two motions read as one gesture instead of a cut.
        dropPill()
        binding.navBar.postDelayed({
            if (_binding != null && isAdded) {
                findNavController().navigate(R.id.action_gamesFragment_to_homeSettingsFragment)
            }
        }, 160L)
    }

    /** Sort is a menu of its own so it never competes with the filter chips. */
    private fun showSortMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, SORT_MENU_ALPHABETICAL, 0, R.string.home_filter_az)
        popup.menu.add(0, SORT_MENU_DESCENDING, 1, R.string.sort_za)
        popup.menu.setGroupCheckable(0, true, true)
        popup.menu.findItem(SORT_MENU_ALPHABETICAL).isChecked =
            currentSort == SORT_ALPHABETICAL
        popup.menu.findItem(SORT_MENU_DESCENDING).isChecked =
            currentSort == SORT_DESCENDING
        popup.setOnMenuItemClickListener { item ->
            currentSort = when (item.itemId) {
                SORT_MENU_DESCENDING -> SORT_DESCENDING
                else -> SORT_ALPHABETICAL
            }
            preferences.edit { putString(PREF_SORT_ORDER, currentSort) }
            updateSortButton()
            filterAndSearch()
            true
        }
        popup.show()
    }

    private fun updateSortButton() {
        if (_binding == null) return
        val label = getString(
            if (currentSort == SORT_DESCENDING) R.string.sort_za else R.string.home_filter_az
        )
        val description = getString(R.string.sort_games_current, label)
        binding.sortButton.contentDescription = description
        binding.sortButton.tooltipText = description
    }

    private fun showViewMenu(anchor: View) {
        // Material 3 bottom sheet replaces the PopupMenu; selection lands in
        // onGameViewSelected below.
        GameViewMenuFragment.show(childFragmentManager, getCurrentViewType())
    }

    override fun onGameViewSelected(viewType: Int) {
        // Save the position before the adapter is rebound; the old code called onPause() by
        // hand for the same reason, which re-ran every real onPause side effect.
        if (getCurrentViewType() == GameAdapter.VIEW_TYPE_CAROUSEL) {
            saveCarouselScroll()
        }
        setCurrentViewType(viewType)
        applyGridGamesBinding()
        if (viewType == GameAdapter.VIEW_TYPE_CAROUSEL) {
            restoreCarouselScroll()
        }
    }

    // Track current filter and sort independently: filters pick membership, sort picks order.
    private var currentFilter = View.NO_ID
    private var currentSort = SORT_ALPHABETICAL

    // R.id values are reassigned by AAPT2 on every build, so only stable string
    // identifiers may be persisted in SharedPreferences.
    private fun filterIdToString(id: Int): String = when (id) {
        R.id.filter_recently_played -> "recently_played"
        R.id.filter_recently_added -> "recently_added"
        R.id.filter_favorites -> "favorites"
        // The private shelf is a transient view, never a persisted filter.
        else -> "none"
    }

    private fun stringToFilterId(value: String?): Int = when (value) {
        "recently_played" -> R.id.filter_recently_played
        "recently_added" -> R.id.filter_recently_added
        "favorites" -> R.id.filter_favorites
        else -> View.NO_ID
    }

    private fun filterAndSearch(baseList: List<Game> = gamesViewModel.games.value) {
        val recentCutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        var working = baseList

        // Private games: on the private shelf only, invisible in every other view. The shelf
        // needs an active unlock; without one the filter falls back to the normal library.
        // Settle a stale shelf before deriving the mode, so the list this call submits is
        // always filtered — re-entering through check(filter_all) must not overwrite it with
        // the raw, private-inclusive library.
        if (currentFilter == R.id.filter_private && !PrivateGames.isUnlocked()) {
            currentFilter = View.NO_ID
            binding.filterPrivate.isVisible = false
            binding.filterChips.check(R.id.filter_all)
        }
        val privateMode = currentFilter == R.id.filter_private
        if (privateMode) {
            working = working.filter { PrivateGames.isPrivate(requireContext(), it.path) }
        } else {
            working = working.filter { !PrivateGames.isPrivate(requireContext(), it.path) }
        }

        // User customizations (Settings > Library customization), applied to every sort/filter.
        // The "recently played" chip keeps only games played within the cutoff, so stripping
        // them here would always produce an empty list; skip the pre-filter for that chip.
        if (LibraryAppearance.hidePlayed(requireContext()) &&
            currentFilter != R.id.filter_recently_played
        ) {
            working = working.filter {
                preferences.getLong(it.keyLastPlayedTime, 0L) <= recentCutoff
            }
        }
        // Filters only choose membership; the chosen sort decides their order.
        val filteredList: List<Game> = when (currentFilter) {
            R.id.filter_recently_played -> working.filter {
                preferences.getLong(it.keyLastPlayedTime, 0L) > recentCutoff
            }
            R.id.filter_recently_added -> working.filter {
                preferences.getLong(it.keyAddedToLibraryTime, 0L) > recentCutoff
            }
            R.id.filter_favorites -> working.filter { FavStore.has(it.path) }
            else -> working
        }

        val ordered = when (currentSort) {
            SORT_DESCENDING -> filteredList.sortedByDescending {
                it.title.lowercase(Locale.ROOT)
            }
            else -> filteredList.sortedBy { it.title.lowercase(Locale.ROOT) }
        }

        // "Favorites first" stays a user customization on top of the chosen sort.
        val sortedList = if (LibraryAppearance.favoritesFirst(requireContext())) {
            ordered.partition { FavStore.has(it.path) }.let { (favs, rest) -> favs + rest }
        } else {
            ordered
        }

        val searchTerm = binding.searchText.text.toString().trim().lowercase(Locale.ROOT)
        if (searchTerm.isEmpty()) {
            submitFilteredGames(sortedList)
            return
        }

        val directMatches = sortedList.mapNotNull { game ->
            val title = game.title.lowercase(Locale.ROOT)
            val score = when {
                title == searchTerm -> 4.0
                title.startsWith(searchTerm) -> 3.0
                title.contains(" $searchTerm") -> 2.0
                title.contains(searchTerm) -> 1.0
                else -> null
            }
            score?.let { ScoredGame(it, game) }
        }
        if (directMatches.isNotEmpty()) {
            submitFilteredGames(directMatches.sortedByDescending { it.score }.map { it.item })
            return
        }

        val searchAlgorithm = if (searchTerm.length > 1) Jaccard(2) else JaroWinkler()
        val fuzzyMatches = sortedList.mapNotNull { game ->
            val title = game.title.lowercase(Locale.ROOT)
            val score = searchAlgorithm.similarity(searchTerm, title)
            if (score > 0.03) ScoredGame(score, game) else null
        }.sortedByDescending { it.score }.map { it.item }

        submitFilteredGames(fuzzyMatches)
    }

    private fun submitFilteredGames(games: List<Game>) {
        val adapter = (binding.gridGames as? RecyclerView)?.adapter as? GameAdapter
        adapter?.submitList(games)
        gamesViewModel.setFilteredGames(games)
        displayedGameCount = games.size
        updateEmptyState()
    }

    private fun updateLibraryCount() {
        if (_binding == null) return
        val text = getString(
            if (displayedGameCount == 1) R.string.home_games_count_one
            else R.string.home_games_count,
            displayedGameCount
        )
        if (binding.libraryCount.text.toString() == text) return
        binding.libraryCount.text = text
        // The count pill settles instead of snapping when filters change the number.
        SuyuMotion.settleIn(binding.libraryCount)
    }

    private fun updateEmptyState() {
        if (_binding == null) return

        updateLibraryCount()

        val libraryIsEmpty = gamesViewModel.games.value.isEmpty()

        // With only a few games there is empty room under the grid; offer "Add games" there
        // instead of waiting for the user to find the FAB. Hidden while a search/filter narrows
        // the list, because the empty space then belongs to the results.
        val narrowed = binding.searchText.text.isNotBlank() || currentFilter != View.NO_ID
        binding.addGamesCta.isVisible = !libraryIsEmpty &&
            displayedGameCount in 1 until SMALL_LIBRARY_THRESHOLD &&
            !isLoadingGames &&
            !narrowed

        // The middle CTA replaces the FAB for small libraries, so never show both at once.
        val shouldShowFab = BooleanSetting.ENABLE_FOLDER_BUTTON.getBoolean() &&
            !libraryIsEmpty && !binding.addGamesCta.isVisible
        if (shouldShowFab) {
            if (binding.addDirectory.isOrWillBeHidden) binding.addDirectory.show()
        } else {
            if (binding.addDirectory.isOrWillBeShown) binding.addDirectory.hide()
        }
        val shouldShow = displayedGameCount == 0 && !isLoadingGames
        if (shouldShow != emptyStateShown) {
            emptyStateShown = shouldShow
            // Cancels any in-flight entrance/exit; its end action never fires on cancel.
            binding.emptyState.animate().cancel()
            if (shouldShow) {
                binding.emptyState.isVisible = true
                binding.emptyState.bringToFront()

                if (libraryIsEmpty) {
                    binding.emptyStateTitle.setText(R.string.empty_library_title)
                    binding.noticeText.setText(R.string.empty_library_message)
                    binding.buttonEmptyAdd.setText(R.string.choose_game_folder)
                    binding.buttonEmptyAdd.setIconResource(R.drawable.ic_m3_create_new_folder)
                } else {
                    binding.emptyStateTitle.setText(R.string.empty_results_title)
                    binding.noticeText.setText(R.string.empty_results_message)
                    binding.buttonEmptyAdd.setText(R.string.clear_search_and_filters)
                    binding.buttonEmptyAdd.setIconResource(R.drawable.ic_m3_close)
                }

                binding.emptyState.alpha = 0f
                binding.emptyState.translationY =
                    resources.getDimensionPixelSize(R.dimen.spacing_large).toFloat()
                binding.emptyState.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(SuyuMotion.durationMedium2(requireContext()))
                    .setInterpolator(SuyuMotion.emphasizedDecelerate(requireContext()))
                    .start()
            } else {
                // Raw M3 exit: quick emphasized-accelerate fade-out.
                binding.emptyState.animate()
                    .alpha(0f)
                    .setDuration(SuyuMotion.durationShort4(requireContext()))
                    .setInterpolator(SuyuMotion.emphasizedAccelerate(requireContext()))
                    .withEndAction {
                        val b = _binding ?: return@withEndAction
                        b.emptyState.isVisible = false
                    }
                    .start()
            }
        }
    }

    private inner class ScoredGame(val score: Double, val item: Game)

    private fun focusSearch() {
        binding.searchText.requestFocus()
        val imm = requireActivity()
            .getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager?
        imm?.showSoftInput(binding.searchText, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Reset transient view state so a fresh binding gets the correct entrance.
        emptyStateShown = false
        hasAnimatedEntrance = false
        brandAnimators.forEach { it.cancel() }
        brandAnimators.clear()
        _binding?.let {
            BrandAnimation.stopShimmer(it.brandWordmarkText)
            it.clearButton.animate().cancel()
            it.emptyState.animate().cancel()
        }
        _binding = null
    }

    private fun scrollToTop() {
        if (_binding != null) {
            (binding.gridGames as? CarouselRecyclerView)?.smoothScrollToPosition(0)
        }
    }

    private fun launchQLaunch() {
        try {
            val appletPath = NativeLibrary.getAppletLaunchPath(AppletInfo.QLaunch.entryId)
            if (appletPath.isEmpty()) {
                Toast.makeText(
                    requireContext(),
                    R.string.applets_error_applet,
                    Toast.LENGTH_SHORT
                ).show()
                return
            }

            NativeLibrary.setCurrentAppletId(AppletInfo.QLaunch.appletId)

            val qlaunchGame = Game(
                title = getString(R.string.qlaunch_applet),
                path = appletPath
            )

            val action = HomeNavigationDirections.actionGlobalEmulationActivity(qlaunchGame)
            findNavController().navigate(action)
        } catch (e: Exception) {
            Toast.makeText(
                requireContext(),
                "Failed to launch QLaunch: ${e.message}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun updateButtonsVisibility() {
        // Called from observers that can fire after the view is destroyed.
        if (_binding == null) {
            return
        }
        val showQLaunch = BooleanSetting.ENABLE_QLAUNCH_BUTTON.getBoolean()
        val isFirmwareAvailable = NativeLibrary.isFirmwareAvailable()

        val shouldShowQLaunch = showQLaunch && isFirmwareAvailable
        binding.navBar.menu.findItem(R.id.nav_qlaunch)?.isVisible = shouldShowQLaunch
    }

    private fun updateUpdatePill() {
        if (_binding == null) {
            return
        }
        binding.updatePill.isVisible =
            lastKnownUpdate != null && BooleanSetting.SHOW_UPDATE_BUTTON.getBoolean()
    }

    private fun setInsets() =
        ViewCompat.setOnApplyWindowInsetsListener(
            binding.root
        ) { _: View, windowInsets: WindowInsetsCompat ->
            val barInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            (binding.swipeRefresh as? SwipeRefreshLayout)?.setProgressViewEndTarget(
                false,
                barInsets.top + resources.getDimensionPixelSize(R.dimen.spacing_refresh_end)
            )

            val leftInset = barInsets.left + cutoutInsets.left
            val rightInset = barInsets.right + cutoutInsets.right
            val topInset = maxOf(barInsets.top, cutoutInsets.top)
            val bottomInset = maxOf(
                barInsets.bottom,
                cutoutInsets.bottom,
                windowInsets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom
            )

            val mlpSwipe = binding.swipeRefresh.layoutParams as ViewGroup.MarginLayoutParams
            mlpSwipe.leftMargin = leftInset
            mlpSwipe.rightMargin = rightInset
            binding.swipeRefresh.layoutParams = mlpSwipe

            val mlpHeader = binding.header.layoutParams as ViewGroup.MarginLayoutParams
            mlpHeader.leftMargin = leftInset
            mlpHeader.rightMargin = rightInset
            mlpHeader.topMargin = topInset
            binding.header.layoutParams = mlpHeader

            binding.libraryHeader.updatePadding(
                left = leftInset + resources.getDimensionPixelSize(R.dimen.spacing_chip),
                right = rightInset + resources.getDimensionPixelSize(R.dimen.spacing_chip)
            )
            binding.frameSearch.updateMargins(
                left = leftInset + resources.getDimensionPixelSize(R.dimen.spacing_chip),
                right = rightInset + resources.getDimensionPixelSize(R.dimen.spacing_chip)
            )
            binding.filterScroll.updatePadding(
                left = leftInset + resources.getDimensionPixelSize(R.dimen.spacing_chip),
                right = rightInset + resources.getDimensionPixelSize(R.dimen.spacing_chip)
            )

            val mlpNav = binding.navBar.layoutParams as ViewGroup.MarginLayoutParams
            mlpNav.leftMargin = leftInset + resources.getDimensionPixelSize(R.dimen.spacing_large)
            mlpNav.rightMargin = rightInset + resources.getDimensionPixelSize(R.dimen.spacing_large)
            mlpNav.bottomMargin =
                barInsets.bottom + resources.getDimensionPixelSize(R.dimen.spacing_medlarge)
            binding.navBar.layoutParams = mlpNav

            binding.gridGames.updatePadding(top = resources.getDimensionPixelSize(R.dimen.spacing_small))

            val mlpFab = binding.addDirectory.layoutParams as ViewGroup.MarginLayoutParams
            // The FAB is pinned to the end edge; apply the horizontal inset to the correct side
            // for the current layout direction instead of always the physical right.
            val isRtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            mlpFab.leftMargin = if (isRtl) rightInset + resources.getDimensionPixelSize(R.dimen.spacing_chip) else 0
            mlpFab.rightMargin = if (isRtl) 0 else rightInset + resources.getDimensionPixelSize(R.dimen.spacing_chip)
            binding.addDirectory.layoutParams = mlpFab

            fallbackBottomInset = bottomInset
            (binding.gridGames as? CarouselRecyclerView)?.notifyInsetsReady(bottomInset)
            windowInsets
        }
}
