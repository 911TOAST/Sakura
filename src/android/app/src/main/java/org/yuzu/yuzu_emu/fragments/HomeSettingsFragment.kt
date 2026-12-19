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
import android.view.animation.PathInterpolator
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
import org.yuzu.yuzu_emu.HomeNavigationDirections
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.adapters.HomeSettingAdapter
import org.yuzu.yuzu_emu.databinding.FragmentHomeSettingsBinding
import org.yuzu.yuzu_emu.features.DocumentProvider
import org.yuzu.yuzu_emu.features.dashboard.PerfDashboardActivity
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
        setupHeroParallax()
        animateHeroAndCards()
    }

    private fun setupHeroParallax() {
        binding.scrollViewSettings.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val clampedScroll = scrollY.coerceAtLeast(0).toFloat()
            binding.homeSettingsHeroCard.translationY = clampedScroll * 0.14f
            val fadeProgress = (clampedScroll / 220f).coerceIn(0f, 1f)
            binding.settingsSubtitle.alpha = 1f - (fadeProgress * 0.55f)
            binding.settingsEyebrow.alpha = 1f - (fadeProgress * 0.35f)
        }
    }

    private fun animateHeroAndCards() {
        val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
        binding.homeSettingsHeroCard.apply {
            alpha = 0f
            translationY = 24f
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(emphasized)
                .start()
        }
        binding.homeSettingsList.apply {
            alpha = 0f
            translationY = 32f
            animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(60L)
                .setDuration(320L)
                .setInterpolator(emphasized)
                .start()
        }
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
