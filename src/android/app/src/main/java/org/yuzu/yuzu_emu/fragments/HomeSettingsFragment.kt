// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.fragments

import org.yuzu.yuzu_emu.utils.SakuraDialogs

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textview.MaterialTextView
import androidx.preference.PreferenceManager
import org.yuzu.yuzu_emu.databinding.DialogCarouselTuningBinding
import org.yuzu.yuzu_emu.databinding.DialogLibraryCustomizationBinding
import org.yuzu.yuzu_emu.databinding.DialogLogoAnimationBinding
import org.yuzu.yuzu_emu.views.CarouselRecyclerView
import org.yuzu.yuzu_emu.utils.LibraryAppearance
import org.yuzu.yuzu_emu.HomeNavigationDirections
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.adapters.HomeSettingAdapter
import org.yuzu.yuzu_emu.databinding.FragmentHomeSettingsBinding
import org.yuzu.yuzu_emu.features.DocumentProvider
import org.yuzu.yuzu_emu.features.dashboard.PerfDashboardActivity
import org.yuzu.yuzu_emu.features.music.MusicActivity
import org.yuzu.yuzu_emu.features.dashboard.showTweaksSheet
import org.yuzu.yuzu_emu.features.stats.PlaytimeStatsActivity
import org.yuzu.yuzu_emu.features.fetcher.SpacingItemDecoration
import org.yuzu.yuzu_emu.features.settings.model.Settings
import org.yuzu.yuzu_emu.features.settings.model.IntSetting
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.features.settings.ui.SettingsSubscreen
import org.yuzu.yuzu_emu.model.DriverViewModel
import org.yuzu.yuzu_emu.model.HomeSetting
import org.yuzu.yuzu_emu.model.HomeViewModel
import org.yuzu.yuzu_emu.ui.main.MainActivity
import org.yuzu.yuzu_emu.utils.FileUtil
import org.yuzu.yuzu_emu.utils.GpuDriverHelper
import org.yuzu.yuzu_emu.utils.Log
import org.yuzu.yuzu_emu.utils.NativeConfig

class HomeSettingsFragment : Fragment() {
    private var _binding: FragmentHomeSettingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var mainActivity: MainActivity

    private companion object {
        // Enum ordinals from Common::Settings. Kept literal so the fragment does not depend on the
        // generated settings bridge for values that never change.
        const val RESOLUTION_0_5X = 1   // ResolutionSetup::Res1_2X
        const val RESOLUTION_0_75X = 2  // ResolutionSetup::Res3_4X
        const val SCALING_BILINEAR = 1  // ScalingFilter::Bilinear
        const val ANTI_ALIASING_NONE = 0 // AntiAliasing::None
        const val ANISOTROPY_DEFAULT = 0 // AnisotropyMode::Default
    }

    private val homeViewModel: HomeViewModel by activityViewModels()
    private val driverViewModel: DriverViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        homeViewModel.setStatusBarShadeVisibility(visible = false)
        mainActivity = requireActivity() as MainActivity
        binding.settingsBackButton.setOnClickListener {
            findNavController().popBackStack()
        }

        // Swipe from the left edge to slide the panel back out.
        binding.root.onSwipeBack = {
            if (isAdded) {
                findNavController().popBackStack()
            }
        }

        val optionsList: MutableList<HomeSetting> = mutableListOf<HomeSetting>().apply {
            // One tap to the biggest frame-rate lever on Mali: fewer shaded pixels.
            add(
                HomeSetting(
                    R.string.performance_preset_title,
                    R.string.performance_preset_description,
                    R.drawable.ic_m3_speed,
                    { showPerformancePresetDialog() }
                )
            )
            // Library appearance: artwork first, titles optional, picture optional.
            add(
                HomeSetting(
                    R.string.library_hide_titles,
                    R.string.library_hide_titles_description,
                    R.drawable.ic_m3_view_agenda,
                    { toggleGameTitles() }
                )
            )
            // Deep customization of the library front end: corners, artwork shape, sorting extras.
            add(
                HomeSetting(
                    R.string.library_customization_title,
                    R.string.library_customization_description,
                    R.drawable.ic_m3_tune,
                    { showLibraryCustomizationDialog() }
                )
            )
            // Exposes the carousel preferences the view already consumes.
            add(
                HomeSetting(
                    R.string.carousel_tuning_title,
                    R.string.carousel_tuning_description,
                    R.drawable.ic_m3_view_carousel,
                    { showCarouselTuningDialog() }
                )
            )
            // Wordmark motion on the library screen: style, speed, intensity.
            add(
                HomeSetting(
                    R.string.logo_animation_title,
                    R.string.logo_animation_description,
                    R.drawable.ic_m3_new_releases,
                    { showLogoAnimationDialog() }
                )
            )
            add(
                HomeSetting(
                    R.string.wallpapers_title,
                    R.string.wallpapers_description,
                    R.drawable.ic_album,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.WALLPAPERS,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            // Live performance tooling used to be reachable only from the in-game menu.
            add(
                HomeSetting(
                    R.string.dashboard_title,
                    R.string.dashboard_description,
                    R.drawable.ic_m3_dashboard,
                    {
                        startActivity(
                            Intent(requireContext(), PerfDashboardActivity::class.java)
                        )
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.playtime_title,
                    R.string.playtime_description,
                    R.drawable.ic_m3_history,
                    {
                        startActivity(
                            Intent(requireContext(), PlaytimeStatsActivity::class.java)
                        )
                    }
                )
            )
            // Play-time music lives in the menu, not over the game: search, queue and transport.
            add(
                HomeSetting(
                    R.string.play_music_title,
                    R.string.play_music_description,
                    R.drawable.ic_m3_music_note,
                    {
                        startActivity(
                            Intent(requireContext(), MusicActivity::class.java)
                        )
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.tweaks_title,
                    R.string.tweaks_description,
                    R.drawable.ic_frames,
                    { showTweaksSheet(mainActivity) }
                )
            )
            add(
                HomeSetting(
                    R.string.advanced_settings,
                    R.string.settings_description,
                    R.drawable.ic_m3_tune,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsActivity(
                            null,
                            Settings.MenuTag.SECTION_ROOT
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.app_settings,
                    R.string.app_settings_description,
                    R.drawable.ic_m3_settings,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsActivity(
                            null,
                            Settings.MenuTag.SECTION_APP_SETTINGS
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.preferences_controls,
                    R.string.preferences_controls_description,
                    R.drawable.ic_m3_sports_esports,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsActivity(
                            null,
                            Settings.MenuTag.SECTION_INPUT
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.profile_manager,
                    R.string.profile_manager_description,
                    R.drawable.ic_account_circle,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.PROFILE_MANAGER,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.gpu_driver_manager,
                    R.string.install_gpu_driver_description,
                    R.drawable.ic_m3_developer_board,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.DRIVER_MANAGER,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    },
                    details = driverViewModel.selectedDriverTitle
                )
            )
            if (GpuDriverHelper.isAdrenoGpu()) {
                add(
                    HomeSetting(
                        R.string.freedreno_settings_title,
                        R.string.gpu_driver_settings,
                        R.drawable.ic_graphics,
                        {
                            val action =
                                HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                                    SettingsSubscreen.FREEDRENO_SETTINGS,
                                    null
                                )
                            binding.root.findNavController().navigate(action)
                        }
                    )
                )
            }
            add(
                HomeSetting(
                    R.string.multiplayer,
                    R.string.multiplayer_description,
                    R.drawable.ic_two_users,
                    {
                        mainActivity.displayMultiplayerDialog()
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.applets,
                    R.string.applets_description,
                    R.drawable.ic_m3_apps,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.APPLET_LAUNCHER,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    },
                    { NativeLibrary.isFirmwareAvailable() },
                    R.string.applets_error_firmware,
                    R.string.applets_error_description
                )
            )
            add(
                HomeSetting(
                    R.string.manage_yuzu_data,
                    R.string.manage_yuzu_data_description,
                    R.drawable.ic_install,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.INSTALLABLE,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.manage_game_folders,
                    R.string.select_games_folder_description,
                    R.drawable.ic_m3_create_new_folder,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.GAME_FOLDERS,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.storage_cleanup,
                    R.string.storage_cleanup_description,
                    R.drawable.ic_delete,
                    {
                        StorageCleanupDialogFragment.newInstance()
                            .show(parentFragmentManager, StorageCleanupDialogFragment.TAG)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.verify_installed_content,
                    R.string.verify_installed_content_description,
                    R.drawable.ic_check_circle,
                    {
                        ProgressDialogFragment.newInstance(
                            requireActivity(),
                            titleId = R.string.verifying,
                            cancellable = true
                        ) { progressCallback, _ ->
                            val result = NativeLibrary.verifyInstalledContents(progressCallback)
                            return@newInstance if (progressCallback.invoke(100, 100)) {
                                // Invoke the progress callback to check if the process was cancelled
                                MessageDialogFragment.newInstance(
                                    titleId = R.string.verify_no_result,
                                    descriptionId = R.string.verify_no_result_description
                                )
                            } else if (result.isEmpty()) {
                                MessageDialogFragment.newInstance(
                                    titleId = R.string.verify_success,
                                    descriptionId = R.string.operation_completed_successfully
                                )
                            } else {
                                val failedNames = result.joinToString("\n")
                                val errorMessage = YuzuApplication.appContext.getString(
                                    R.string.verification_failed_for,
                                    failedNames
                                )
                                MessageDialogFragment.newInstance(
                                    titleId = R.string.verify_failure,
                                    descriptionString = errorMessage
                                )
                            }
                        }.show(parentFragmentManager, ProgressDialogFragment.TAG)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.share_log,
                    R.string.share_log_description,
                    R.drawable.ic_log,
                    { shareLog() }
                )
            )
            add(
                HomeSetting(
                    R.string.share_gpu_log,
                    R.string.share_gpu_log_description,
                    R.drawable.ic_graphics,
                    { shareGpuLog() }
                )
            )
            add(
                HomeSetting(
                    R.string.open_user_folder,
                    R.string.open_user_folder_description,
                    R.drawable.ic_m3_folder_open,
                    { openFileManager() }
                )
            )
            add(
                HomeSetting(
                    R.string.system_information,
                    R.string.system_information_description,
                    R.drawable.ic_system,
                    {
                        SystemInfoDialogFragment.newInstance()
                            .show(parentFragmentManager, SystemInfoDialogFragment.TAG)
                    }
                )
            )
            add(
                HomeSetting(
                    R.string.about,
                    R.string.about_description,
                    R.drawable.ic_info_outline,
                    {
                        val action = HomeNavigationDirections.actionGlobalSettingsSubscreenActivity(
                            SettingsSubscreen.ABOUT,
                            null
                        )
                        binding.root.findNavController().navigate(action)
                    }
                )
            )
        }

        binding.homeSettingsList.apply {
            layoutManager =
                GridLayoutManager(requireContext(), resources.getInteger(R.integer.grid_columns))
            adapter = HomeSettingAdapter(
                requireActivity() as AppCompatActivity,
                viewLifecycleOwner,
                optionsList
            )
            val spacing = resources.getDimensionPixelSize(R.dimen.spacing_small)
            addItemDecoration(SpacingItemDecoration(spacing))
        }

        setInsets()
    }

    override fun onResume() {
        super.onResume()
        driverViewModel.updateDriverNameForGame(null)
    }

    private fun toggleGameTitles() {
        val hideTitles = !BooleanSetting.HIDE_GAME_TITLES.getBoolean()
        BooleanSetting.HIDE_GAME_TITLES.setBoolean(hideTitles)
        NativeConfig.saveGlobalConfig()
        Toast.makeText(
            requireContext(),
            if (hideTitles) R.string.library_titles_hidden else R.string.library_titles_shown,
            Toast.LENGTH_SHORT
        ).show()
    }

    /** Library appearance: corner radius, artwork shape and sorting extras, saved on Save. */
    private fun showLibraryCustomizationDialog() {
        val binding = DialogLibraryCustomizationBinding.inflate(layoutInflater)

        val corner = LibraryAppearance.cardCornerDp(requireContext())
        binding.sliderCorner.value = corner.toFloat().coerceIn(
            binding.sliderCorner.valueFrom,
            binding.sliderCorner.valueTo
        )
        binding.textCornerLabel.text = if (corner == 0) {
            getString(R.string.library_card_corner_follow)
        } else {
            "${getString(R.string.library_card_corner)} — ${corner}dp"
        }
        binding.sliderCorner.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val dp = value.toInt()
            binding.textCornerLabel.text = if (dp == 0) {
                getString(R.string.library_card_corner_follow)
            } else {
                "${getString(R.string.library_card_corner)} — ${dp}dp"
            }
        }

        when (LibraryAppearance.artworkAspect(requireContext())) {
            1 -> binding.radioAspectSquare.isChecked = true
            2 -> binding.radioAspectLandscape.isChecked = true
            3 -> binding.radioAspectPoster.isChecked = true
            else -> binding.radioAspectDefault.isChecked = true
        }

        binding.switchFavoritesFirst.isChecked = LibraryAppearance.favoritesFirst(requireContext())
        binding.switchHidePlayed.isChecked = LibraryAppearance.hidePlayed(requireContext())

        SakuraDialogs.builder(requireContext())
            .setTitle(R.string.library_customization_title)
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
                preferences.edit {
                    putInt(LibraryAppearance.PREF_CARD_CORNER_DP, binding.sliderCorner.value.toInt())
                    putInt(
                        LibraryAppearance.PREF_ARTWORK_ASPECT,
                        when {
                            binding.radioAspectSquare.isChecked -> 1
                            binding.radioAspectLandscape.isChecked -> 2
                            binding.radioAspectPoster.isChecked -> 3
                            else -> 0
                        }
                    )
                    putBoolean(LibraryAppearance.PREF_FAVORITES_FIRST, binding.switchFavoritesFirst.isChecked)
                    putBoolean(LibraryAppearance.PREF_HIDE_PLAYED, binding.switchHidePlayed.isChecked)
                }
                LibraryAppearance.bumpLibraryEpoch(requireContext())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Carousel tuning: writes the same keys CarouselRecyclerView reads, saved on Save. */
    private fun showCarouselTuningDialog() {
        val binding = DialogCarouselTuningBinding.inflate(layoutInflater)
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val res = requireContext().resources

        fun label(text: MaterialTextView, format: String, value: Int) {
            text.text = String.format(format, value)
        }

        val cardSize = preferences.getFloat(
            CarouselRecyclerView.CAROUSEL_CARD_SIZE_FACTOR,
            res.getFraction(R.fraction.carousel_card_size_factor, 1, 1)
        )
        binding.sliderCardSize.value = (cardSize * 100f).coerceIn(50f, 100f)
        binding.sliderCardSize.addOnChangeListener { _, value, fromUser ->
            if (fromUser) label(
                binding.textCardSizeLabel,
                getString(R.string.carousel_card_size) + " — %d%%",
                value.toInt()
            )
        }

        val overlap = preferences.getFloat(
            CarouselRecyclerView.CAROUSEL_OVERLAP_FACTOR,
            res.getFraction(R.fraction.carousel_overlap_factor, 1, 1)
        )
        binding.sliderOverlap.value = (overlap * 100f).coerceIn(0f, 50f)
        binding.sliderOverlap.addOnChangeListener { _, value, fromUser ->
            if (fromUser) label(
                binding.textOverlapLabel,
                getString(R.string.carousel_overlap) + " — %d%%",
                value.toInt()
            )
        }

        val borderScale = preferences.getFloat(
            CarouselRecyclerView.CAROUSEL_BORDERCARDS_SCALE,
            res.getFraction(R.fraction.carousel_bordercards_scale, 1, 1)
        )
        binding.sliderBorderScale.value = (borderScale * 100f).coerceIn(0f, 100f)

        val borderAlpha = preferences.getFloat(
            CarouselRecyclerView.CAROUSEL_BORDERCARDS_ALPHA,
            res.getFraction(R.fraction.carousel_bordercards_alpha, 1, 1)
        )
        binding.sliderBorderAlpha.value = (borderAlpha * 100f).coerceIn(0f, 100f)

        val fling = preferences.getFloat(
            CarouselRecyclerView.CAROUSEL_FLING_MULTIPLIER,
            res.getFraction(R.fraction.carousel_fling_multiplier, 1, 1)
        )
        binding.sliderFling.value = fling.coerceIn(1f, 5f)

        val maxFling = preferences.getInt(
            CarouselRecyclerView.CAROUSEL_MAX_FLING_COUNT,
            res.getInteger(R.integer.carousel_max_fling_count)
        )
        binding.sliderMaxFling.value = maxFling.coerceIn(1, 10).toFloat()

        SakuraDialogs.builder(requireContext())
            .setTitle(R.string.carousel_tuning_title)
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                preferences.edit {
                    putFloat(
                        CarouselRecyclerView.CAROUSEL_CARD_SIZE_FACTOR,
                        binding.sliderCardSize.value / 100f
                    )
                    putFloat(
                        CarouselRecyclerView.CAROUSEL_OVERLAP_FACTOR,
                        binding.sliderOverlap.value / 100f
                    )
                    putFloat(
                        CarouselRecyclerView.CAROUSEL_BORDERCARDS_SCALE,
                        binding.sliderBorderScale.value / 100f
                    )
                    putFloat(
                        CarouselRecyclerView.CAROUSEL_BORDERCARDS_ALPHA,
                        binding.sliderBorderAlpha.value / 100f
                    )
                    putFloat(CarouselRecyclerView.CAROUSEL_FLING_MULTIPLIER, binding.sliderFling.value)
                    putInt(CarouselRecyclerView.CAROUSEL_MAX_FLING_COUNT, binding.sliderMaxFling.value.toInt())
                }
                LibraryAppearance.bumpCarouselEpoch(requireContext())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Logo animation: wordmark style, speed and intensity on the library screen. */
    private fun showLogoAnimationDialog() {
        val binding = DialogLogoAnimationBinding.inflate(layoutInflater)
        val context = requireContext()

        when (LibraryAppearance.logoStyle(context)) {
            LibraryAppearance.LOGO_OFF -> binding.radioLogoOff.isChecked = true
            LibraryAppearance.LOGO_BREATHE -> binding.radioLogoBreathe.isChecked = true
            LibraryAppearance.LOGO_PULSE -> binding.radioLogoPulse.isChecked = true
            LibraryAppearance.LOGO_SWAY -> binding.radioLogoSway.isChecked = true
            LibraryAppearance.LOGO_COMBO -> binding.radioLogoCombo.isChecked = true
            else -> binding.radioLogoShimmer.isChecked = true
        }

        val speed = Math.round(LibraryAppearance.logoSpeed(context) * 100f)
        binding.sliderLogoSpeed.value = speed.coerceIn(50, 200).toFloat()
        binding.sliderLogoSpeed.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                binding.textLogoSpeedLabel.text =
                    getString(R.string.logo_animation_speed) + " — ${value.toInt()}%"
            }
        }

        val intensity = Math.round(LibraryAppearance.logoIntensity(context) * 100f)
        binding.sliderLogoIntensity.value = intensity.coerceIn(10, 150).toFloat()
        binding.sliderLogoIntensity.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                binding.textLogoIntensityLabel.text =
                    getString(R.string.logo_animation_intensity) + " — ${value.toInt()}%"
            }
        }

        SakuraDialogs.builder(context)
            .setTitle(R.string.logo_animation_title)
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                PreferenceManager.getDefaultSharedPreferences(context).edit {
                    putInt(
                        LibraryAppearance.PREF_LOGO_STYLE,
                        when {
                            binding.radioLogoOff.isChecked -> LibraryAppearance.LOGO_OFF
                            binding.radioLogoBreathe.isChecked -> LibraryAppearance.LOGO_BREATHE
                            binding.radioLogoPulse.isChecked -> LibraryAppearance.LOGO_PULSE
                            binding.radioLogoSway.isChecked -> LibraryAppearance.LOGO_SWAY
                            binding.radioLogoCombo.isChecked -> LibraryAppearance.LOGO_COMBO
                            else -> LibraryAppearance.LOGO_SHIMMER
                        }
                    )
                    putInt(LibraryAppearance.PREF_LOGO_SPEED, binding.sliderLogoSpeed.value.toInt())
                    putInt(
                        LibraryAppearance.PREF_LOGO_INTENSITY,
                        binding.sliderLogoIntensity.value.toInt()
                    )
                }
                LibraryAppearance.bumpLibraryEpoch(context)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showPerformancePresetDialog() {
        val choices = arrayOf(
            getString(R.string.performance_preset_max),
            getString(R.string.performance_preset_balanced)
        )
        SakuraDialogs.builder(requireContext())
            .setTitle(R.string.performance_preset_title)
            .setItems(choices) { _, which -> applyPerformancePreset(maximum = which == 0) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Fill rate is the dominant GPU cost on Mali, so the preset trades internal resolution for
     * frames and drops everything that shades or resamples extra pixels. Values mirror
     * Settings::ResolutionSetup / ScalingFilter / AntiAliasing.
     */
    private fun applyPerformancePreset(maximum: Boolean) {
        IntSetting.RENDERER_RESOLUTION.setInt(
            if (maximum) RESOLUTION_0_5X else RESOLUTION_0_75X
        )
        IntSetting.RENDERER_SCALING_FILTER.setInt(SCALING_BILINEAR)
        IntSetting.RENDERER_ANTI_ALIASING.setInt(ANTI_ALIASING_NONE)
        IntSetting.MAX_ANISOTROPY.setInt(ANISOTROPY_DEFAULT)
        NativeConfig.saveGlobalConfig()

        Toast.makeText(
            requireContext(),
            R.string.performance_preset_applied,
            Toast.LENGTH_LONG
        ).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun openFileManager() {
        // First, try to open the user data folder directly
        try {
            startActivity(getFileManagerIntentOnDocumentProvider(Intent.ACTION_VIEW))
            return
        } catch (_: ActivityNotFoundException) {
        }

        try {
            startActivity(getFileManagerIntentOnDocumentProvider("android.provider.action.BROWSE"))
            return
        } catch (_: ActivityNotFoundException) {
        }

        // Just try to open the file manager, try the package name used on "normal" phones
        try {
            startActivity(getFileManagerIntent("com.google.android.documentsui"))
            showNoLinkNotification()
            return
        } catch (_: ActivityNotFoundException) {
        }

        try {
            // Next, try the AOSP package name
            startActivity(getFileManagerIntent("com.android.documentsui"))
            showNoLinkNotification()
            return
        } catch (_: ActivityNotFoundException) {
        }

        Toast.makeText(
            requireContext(),
            resources.getString(R.string.no_file_manager),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun getFileManagerIntent(packageName: String): Intent {
        // Fragile, but some phones don't expose the system file manager in any better way
        val intent = Intent(Intent.ACTION_MAIN)
        intent.setClassName(packageName, "com.android.documentsui.files.FilesActivity")
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        return intent
    }

    private fun getFileManagerIntentOnDocumentProvider(action: String): Intent {
        val authority = "${requireContext().packageName}.user"
        val intent = Intent(action)
        intent.addCategory(Intent.CATEGORY_DEFAULT)
        intent.data = DocumentsContract.buildRootUri(authority, DocumentProvider.ROOT_ID)
        intent.addFlags(
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        return intent
    }

    private fun showNoLinkNotification() {
        val builder = NotificationCompat.Builder(
            requireContext(),
            getString(R.string.notice_notification_channel_id)
        )
            .setSmallIcon(R.drawable.ic_stat_notification_logo)
            .setContentTitle(getString(R.string.notification_no_directory_link))
            .setContentText(getString(R.string.notification_no_directory_link_description))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
        // TODO: Make the click action for this notification lead to a help article

        with(NotificationManagerCompat.from(requireContext())) {
            if (ActivityCompat.checkSelfPermission(
                    requireContext(),
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(
                    requireContext(),
                    resources.getString(R.string.notification_permission_not_granted),
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            notify(0, builder.build())
        }
    }

    // Share the current log if we just returned from a game but share the old log
    // if we just started the app and the old log exists.
    private fun shareLog() {
        val currentLog = DocumentFile.fromSingleUri(
            mainActivity,
            DocumentsContract.buildDocumentUri(
                DocumentProvider.AUTHORITY,
                "${DocumentProvider.ROOT_ID}/log/suyu_log.txt"
            )
        )!!
        val oldLog = DocumentFile.fromSingleUri(
            mainActivity,
            DocumentsContract.buildDocumentUri(
                DocumentProvider.AUTHORITY,
                "${DocumentProvider.ROOT_ID}/log/suyu_log.txt.old.txt"
            )
        )!!

        val intent = Intent(Intent.ACTION_SEND)
            .setDataAndType(currentLog.uri, FileUtil.TEXT_PLAIN)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!Log.gameLaunched && oldLog.exists()) {
            intent.putExtra(Intent.EXTRA_STREAM, oldLog.uri)
            startActivity(Intent.createChooser(intent, getText(R.string.share_log)))
        } else if (currentLog.exists()) {
            intent.putExtra(Intent.EXTRA_STREAM, currentLog.uri)
            startActivity(Intent.createChooser(intent, getText(R.string.share_log)))
        } else {
            Toast.makeText(
                requireContext(),
                getText(R.string.share_log_missing),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun shareGpuLog() {
        val currentLog = DocumentFile.fromSingleUri(
            mainActivity,
            DocumentsContract.buildDocumentUri(
                DocumentProvider.AUTHORITY,
                "${DocumentProvider.ROOT_ID}/log/suyu_gpu.log"
            )
        )!!
        val oldLog = DocumentFile.fromSingleUri(
            mainActivity,
            DocumentsContract.buildDocumentUri(
                DocumentProvider.AUTHORITY,
                "${DocumentProvider.ROOT_ID}/log/suyu_gpu.log.old.txt"
            )
        )!!

        val intent = Intent(Intent.ACTION_SEND)
            .setDataAndType(currentLog.uri, FileUtil.TEXT_PLAIN)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!Log.gameLaunched && oldLog.exists()) {
            intent.putExtra(Intent.EXTRA_STREAM, oldLog.uri)
            startActivity(Intent.createChooser(intent, getText(R.string.share_gpu_log)))
        } else if (currentLog.exists()) {
            intent.putExtra(Intent.EXTRA_STREAM, currentLog.uri)
            startActivity(Intent.createChooser(intent, getText(R.string.share_gpu_log)))
        } else {
            Toast.makeText(
                requireContext(),
                getText(R.string.share_gpu_log_missing),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun setInsets() =
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val barInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())

            // Same rule as the library: on gesture-nav devices the pill and the cutout both live
            // in the bottom band, and barInsets.bottom alone left the last row underneath them.
            val bottomInset = maxOf(
                barInsets.bottom,
                cutoutInsets.bottom,
                windowInsets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom
            )

            binding.scrollViewSettings.updatePadding(
                top = barInsets.top + resources.getDimensionPixelSize(R.dimen.spacing_small),
                bottom = bottomInset + resources.getDimensionPixelSize(R.dimen.spacing_large)
            )

            binding.linearLayoutSettings.updatePadding(
                left = barInsets.left + cutoutInsets.left +
                    resources.getDimensionPixelSize(R.dimen.spacing_large),
                right = barInsets.right + cutoutInsets.right +
                    resources.getDimensionPixelSize(R.dimen.spacing_large)
            )

            windowInsets
        }
}
