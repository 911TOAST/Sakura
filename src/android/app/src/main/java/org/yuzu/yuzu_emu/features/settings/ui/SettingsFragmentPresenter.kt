// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.settings.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.widget.Toast
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.activities.EmulationActivity
import org.yuzu.yuzu_emu.features.input.NativeInput
import org.yuzu.yuzu_emu.features.input.model.AnalogDirection
import org.yuzu.yuzu_emu.features.input.model.NativeAnalog
import org.yuzu.yuzu_emu.features.input.model.NativeButton
import org.yuzu.yuzu_emu.features.input.model.NpadStyleIndex
import org.yuzu.yuzu_emu.features.settings.model.AbstractBooleanSetting
import org.yuzu.yuzu_emu.features.settings.model.AbstractIntSetting
import org.yuzu.yuzu_emu.features.settings.model.AbstractStringSetting
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.features.settings.model.ByteSetting
import org.yuzu.yuzu_emu.features.settings.model.IntSetting
import org.yuzu.yuzu_emu.features.settings.model.LongSetting
import org.yuzu.yuzu_emu.features.settings.model.Settings
import org.yuzu.yuzu_emu.features.settings.model.Settings.MenuTag
import org.yuzu.yuzu_emu.features.settings.model.ShortSetting
import org.yuzu.yuzu_emu.features.settings.model.StringSetting
import org.yuzu.yuzu_emu.features.settings.model.view.*
import org.yuzu.yuzu_emu.utils.GpuDriverHelper
import org.yuzu.yuzu_emu.utils.InputHandler
import org.yuzu.yuzu_emu.utils.NativeConfig
import org.yuzu.yuzu_emu.utils.DirectoryInitialization
import org.yuzu.yuzu_emu.ui.theme.ThemeController
import org.yuzu.yuzu_emu.utils.FullscreenHelper
import org.yuzu.yuzu_emu.utils.FontManager
import org.yuzu.yuzu_emu.utils.LosslessDllHelper
import org.yuzu.yuzu_emu.utils.IconHelper
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import org.yuzu.yuzu_emu.fragments.MessageDialogFragment

class SettingsFragmentPresenter(
    private val settingsViewModel: SettingsViewModel,
    private val adapter: SettingsAdapter,
    private var menuTag: MenuTag,
    private var activity: FragmentActivity?,
    private val onPickFontFolder: () -> Unit = {},
    private val onImportLosslessDll: () -> Unit = {}
) {
    private var settingsList = ArrayList<SettingsItem>()

    private val context get() = YuzuApplication.appContext

    // Extension for altering settings list based on each setting's properties
    fun ArrayList<SettingsItem>.add(key: String) {
        val item = SettingsItem.settingsItems[key]!!
        if (settingsViewModel.game != null && !item.setting.isSwitchable) {
            return
        }

        if (!NativeConfig.isPerGameConfigLoaded() && !NativeLibrary.isRunning()) {
            item.setting.global = true
        }

        val pairedSettingKey = item.setting.pairedSettingKey

        if (pairedSettingKey.isNotEmpty()) {
            val needsGlobal = getNeedsGlobalForKey(pairedSettingKey)
            val pairedSettingValue = NativeConfig.getBoolean(
                pairedSettingKey,
                needsGlobal
            )
            if (!pairedSettingValue) return
        }
        add(item)
    }

    private fun getNeedsGlobalForKey(key: String): Boolean {
        return if (NativeLibrary.isRunning() && !NativeConfig.isPerGameConfigLoaded()) {
            !NativeConfig.usingGlobal(key)
        } else {
            NativeConfig.usingGlobal(key)
        }
    }

    private fun isSharpnessScalingFilterSelected(): Boolean {
        val needsGlobal = getNeedsGlobalForKey(IntSetting.RENDERER_SCALING_FILTER.key)
        val selectedFilter = IntSetting.RENDERER_SCALING_FILTER.getInt(needsGlobal)
        return selectedFilter in resolveSharpnessScalingFilterValues()
    }

    private fun resolveSharpnessScalingFilterValues(): Set<Int> {
        val names = context.resources.getStringArray(R.array.rendererScalingFilterNames)
        val values = context.resources.getIntArray(R.array.rendererScalingFilterValues)
        val sharpnessFilterNames = setOf(
            context.getString(R.string.scaling_filter_fsr),
            context.getString(R.string.scaling_filter_sgsr),
            context.getString(R.string.scaling_filter_sgsr_edge),
        )
        return names.asSequence()
            .mapIndexedNotNull { index, name ->
                if (name in sharpnessFilterNames && index in values.indices) values[index] else null
            }
            .toSet()
    }

    // Allows you to show/hide abstract settings based on the paired setting key
    private fun ArrayList<SettingsItem>.addAbstract(item: SettingsItem) {
        val pairedSettingKey = item.setting.pairedSettingKey
        if (pairedSettingKey.isNotEmpty()) {
            val pairedSettingsItem =
                this.firstOrNull { it.setting.key == pairedSettingKey } ?: return
            val pairedSetting = pairedSettingsItem.setting as AbstractBooleanSetting
            if (!pairedSetting.getBoolean(!NativeConfig.isPerGameConfigLoaded())) return
        }
        add(item)
    }

    fun onViewCreated() {
        loadSettingsList()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun loadSettingsList(notifyDataSetChanged: Boolean = false) {
        val sl = ArrayList<SettingsItem>()
        when (menuTag) {
            MenuTag.SECTION_ROOT -> addConfigSettings(sl)
            MenuTag.SECTION_SYSTEM -> addSystemSettings(sl)
            MenuTag.SECTION_RENDERER -> addGraphicsSettings(sl)
            MenuTag.SECTION_RENDERER_ADVANCED -> addGraphicsAdvancedSettings(sl)
            MenuTag.SECTION_EXPERIMENTS -> addExperimentSettings(sl)
            MenuTag.SECTION_PERFORMANCE_STATS -> addPerformanceOverlaySettings(sl)
            MenuTag.SECTION_SOC_OVERLAY -> addSocOverlaySettings(sl)
            MenuTag.SECTION_INPUT_OVERLAY -> addInputOverlaySettings(sl)
            MenuTag.SECTION_AUDIO -> addAudioSettings(sl)
            MenuTag.SECTION_INPUT -> addInputSettings(sl)
            MenuTag.SECTION_INPUT_PLAYER_ONE -> addInputPlayer(sl, 0)
            MenuTag.SECTION_INPUT_PLAYER_TWO -> addInputPlayer(sl, 1)
            MenuTag.SECTION_INPUT_PLAYER_THREE -> addInputPlayer(sl, 2)
            MenuTag.SECTION_INPUT_PLAYER_FOUR -> addInputPlayer(sl, 3)
            MenuTag.SECTION_INPUT_PLAYER_FIVE -> addInputPlayer(sl, 4)
            MenuTag.SECTION_INPUT_PLAYER_SIX -> addInputPlayer(sl, 5)
            MenuTag.SECTION_INPUT_PLAYER_SEVEN -> addInputPlayer(sl, 6)
            MenuTag.SECTION_INPUT_PLAYER_EIGHT -> addInputPlayer(sl, 7)
            MenuTag.SECTION_APP_SETTINGS -> addThemeSettings(sl)
            MenuTag.SECTION_DEBUG -> addDebugSettings(sl)
            MenuTag.SECTION_FREEDRENO -> addFreedrenoSettings(sl)
            MenuTag.SECTION_APPLETS -> addAppletSettings(sl)
            MenuTag.SECTION_CUSTOM_PATHS -> addCustomPathsSettings(sl)
        }
        settingsList = sl
        adapter.submitList(settingsList) {
            if (notifyDataSetChanged) {
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun addConfigSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(
                SubmenuSetting(
                    titleId = R.string.preferences_system,
                    descriptionId = R.string.preferences_system_description,
                    iconId = R.drawable.ic_system_settings,
                    menuKey = MenuTag.SECTION_SYSTEM
                )
            )
            add(
                SubmenuSetting(
                    titleId = R.string.preferences_graphics,
                    descriptionId = R.string.preferences_graphics_description,
                    iconId = R.drawable.ic_graphics,
                    menuKey = MenuTag.SECTION_RENDERER
                )
            )
            add(
                SubmenuSetting(
                    titleId = R.string.experiments,
                    descriptionId = R.string.experiments_description,
                    iconId = R.drawable.ic_m3_tune,
                    menuKey = MenuTag.SECTION_EXPERIMENTS
                )
            )
            if (!NativeConfig.isPerGameConfigLoaded()) {
                add(
                    SubmenuSetting(
                        titleId = R.string.stats_overlay_options,
                        descriptionId = R.string.stats_overlay_options_description,
                        iconId = R.drawable.ic_frames,
                        menuKey = MenuTag.SECTION_PERFORMANCE_STATS
                    )
                )

                add(
                    SubmenuSetting(
                        titleId = R.string.soc_overlay_options,
                        descriptionId = R.string.soc_overlay_options_description,
                        iconId = R.drawable.ic_system,
                        menuKey = MenuTag.SECTION_SOC_OVERLAY
                    )
                )
                add(
                    SubmenuSetting(
                        titleId = R.string.input_overlay_options,
                        iconId = R.drawable.ic_controller,
                        descriptionId = R.string.input_overlay_options_description,
                        menuKey = MenuTag.SECTION_INPUT_OVERLAY
                    )
                )
            }
            add(
                SubmenuSetting(
                    titleId = R.string.preferences_audio,
                    descriptionId = R.string.preferences_audio_description,
                    iconId = R.drawable.ic_audio,
                    menuKey = MenuTag.SECTION_AUDIO
                )
            )
            add(
                SubmenuSetting(
                    titleId = R.string.applets_menu,
                    descriptionId = R.string.applets_menu_description,
                    iconId = R.drawable.ic_applet,
                    menuKey = MenuTag.SECTION_APPLETS
                )
            )
            if (!NativeConfig.isPerGameConfigLoaded()) {
                add(
                    SubmenuSetting(
                        titleId = R.string.preferences_custom_paths,
                        descriptionId = R.string.preferences_custom_paths_description,
                        iconId = R.drawable.ic_folder_open,
                        menuKey = MenuTag.SECTION_CUSTOM_PATHS
                    )
                )
            }
            add(
                RunnableSetting(
                    titleId = R.string.reset_to_default,
                    descriptionId = R.string.reset_to_default_description,
                    isRunnable = !NativeLibrary.isRunning(),
                    iconId = R.drawable.ic_restore
                ) { settingsViewModel.setShouldShowResetSettingsDialog(true) }
            )
        }
    }

    private fun addSystemSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(StringSetting.DEVICE_NAME.key)
            add(BooleanSetting.RENDERER_USE_SPEED_LIMIT.key)
            add(ShortSetting.RENDERER_SPEED_LIMIT.key)
            add(ShortSetting.RENDERER_TURBO_SPEED_LIMIT.key)
            add(ShortSetting.RENDERER_SLOW_SPEED_LIMIT.key)
            add(BooleanSetting.USE_DOCKED_MODE.key)
            add(IntSetting.REGION_INDEX.key)
            add(IntSetting.LANGUAGE_INDEX.key)
            add(BooleanSetting.USE_CUSTOM_RTC.key)
            add(LongSetting.CUSTOM_RTC.key)

            add(HeaderSetting(R.string.cpu))
            add(IntSetting.CPU_BACKEND.key)
            add(IntSetting.CPU_ACCURACY.key)
            add(IntSetting.FAST_CPU_TIME.key)
            add(BooleanSetting.CORE_SYNC_CORE_SPEED.key)

            add(IntSetting.MEMORY_LAYOUT.key)
            add(BooleanSetting.USE_CUSTOM_CPU_TICKS.key)
            add(IntSetting.CPU_TICKS.key)

            if (!NativeConfig.isPerGameConfigLoaded()) {
                add(HeaderSetting(R.string.network))
                add(StringSetting.WEB_TOKEN.key)
                add(StringSetting.WEB_USERNAME.key)

                add(HeaderSetting(R.string.discord))
                // Mode, credentials and the activity customiser all live on one page: three
                // transports plus a dozen activity fields do not belong in a list that has to
                // stay scannable.
                add(
                    LaunchableSetting(
                        titleId = R.string.discord_rich_presence,
                        descriptionId = R.string.discord_rich_presence_page_description
                    ) { context ->
                        android.content.Intent(
                            context,
                            org.yuzu.yuzu_emu.activities.DiscordPresenceActivity::class.java
                        )
                    }
                )
            }
        }
    }

    // The main graphics list is kept deliberately short: DEAD PERFORMANCE up top, the handful of
    // settings people actually change, then display. Everything else lives behind
    // SECTION_RENDERER_ADVANCED, reachable by long-pressing DEAD PERFORMANCE or via the submenu row.
    private fun addGraphicsSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            // add(IntSetting.RENDERER_NVDEC_EMULATION.key)

            add(SettingsItem.DEAD_PERFORMANCE_COMBINED)
            add(BooleanSetting.HLE_PERFORMANCE_PRESET.key)
            add(BooleanSetting.FAKE_SYSTEM_APPLETS.key)

            add(IntSetting.RENDERER_RESOLUTION.key)
            add(IntSetting.RENDERER_VSYNC.key)
            add(IntSetting.RENDERER_SCALING_FILTER.key)
            if (isSharpnessScalingFilterSelected()) {
                add(IntSetting.FSR_SHARPENING_SLIDER.key)
            }
            add(IntSetting.RENDERER_ANTI_ALIASING.key)
            add(BooleanSetting.RENDERER_USE_DISK_SHADER_CACHE.key)

            add(HeaderSetting(R.string.display))

            add(IntSetting.RENDERER_SCREEN_LAYOUT.key)
            add(IntSetting.RENDERER_ASPECT_RATIO.key)
            add(IntSetting.VERTICAL_ALIGNMENT.key)
            add(BooleanSetting.PICTURE_IN_PICTURE.key)

            add(
                SubmenuSetting(
                    titleId = R.string.graphics_advanced,
                    descriptionId = R.string.graphics_advanced_description,
                    iconId = R.drawable.ic_graphics,
                    menuKey = MenuTag.SECTION_RENDERER_ADVANCED
                )
            )
        }
    }

    private fun addGraphicsAdvancedSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(HeaderSetting(R.string.advanced))

            add(IntSetting.RENDERER_ACCURACY.key)
            add(IntSetting.DMA_ACCURACY.key)
            add(IntSetting.GPU_FENCE_BEHAVIOR.key)
            add(IntSetting.FRAME_PACING_MODE.key)
            add(IntSetting.MAX_ANISOTROPY.key)
            add(IntSetting.RENDERER_VRAM_USAGE_MODE.key)
            add(IntSetting.RENDERER_ASTC_DECODE_METHOD.key)

            add(BooleanSetting.SYNC_MEMORY_OPERATIONS.key)
            // Force max clock drives TurboMode, whose Android path is adrenotools_set_turbo(),
            // so the toggle is inert on Mali/PowerVR parts (MediaTek, Exynos, Kirin).
            if (GpuDriverHelper.isAdrenoGpu()) {
                add(BooleanSetting.RENDERER_FORCE_MAX_CLOCK.key)
            }
            add(BooleanSetting.RENDERER_REACTIVE_FLUSHING.key)
            add(BooleanSetting.MALI_AFRC.key)
            add(BooleanSetting.FRAME_GEN.key)
            add(IntSetting.FRAME_GEN_MULTIPLIER.key)
            add(BooleanSetting.ASR_JITTER.key)
            add(BooleanSetting.ASR_MV_REUSE.key)
            add(
                RunnableSetting(
                    titleId = R.string.frame_gen_import_dll,
                    descriptionString = if (LosslessDllHelper.isInstalled()) {
                        context.getString(R.string.frame_gen_dll_installed)
                    } else {
                        context.getString(R.string.frame_gen_dll_missing)
                    },
                    isRunnable = true,
                    iconId = R.drawable.ic_folder_open
                ) { onImportLosslessDll() }
            )
            add(BooleanSetting.NATIVE_GPU_MODE.key)
            add(BooleanSetting.NO_WELL.key)
            add(BooleanSetting.ENABLE_BUFFER_HISTORY.key)
            add(BooleanSetting.ENABLE_GPU_BUFFER_READBACK.key)
            add(BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS.key)

            add(HeaderSetting(R.string.hacks))

            add(IntSetting.FAST_GPU_TIME.key)
            add(BooleanSetting.RENDERER_STATIC_FRAME_SKIP.key)
            add(BooleanSetting.SKIP_CPU_INNER_INVALIDATION.key)
            add(BooleanSetting.FIX_BLOOM_EFFECTS.key)
            add(BooleanSetting.EMULATE_BGR565.key)
            add(BooleanSetting.RESCALE_HACK.key)
            add(BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS.key)
            add(IntSetting.ANDROID_PIPELINE_WORKERS.key)
            add(IntSetting.MALI_STREAM_BUFFER.key)
            add(IntSetting.ANDROID_VRAM_BUDGET.key)
            add(IntSetting.ANDROID_DRAW_BATCH.key)
            add(BooleanSetting.RENDERER_ASYNCHRONOUS_GPU_EMULATION.key)
            add(BooleanSetting.RENDERER_ASYNC_PRESENTATION.key)
            add(BooleanSetting.RENDERER_ASYNC_DIRECT_PRESENT.key)
            add(BooleanSetting.RENDERER_MAXWELL_BYPASS.key)
            add(BooleanSetting.RENDERER_CLEAR_LOADOP.key)
            add(BooleanSetting.RENDERER_CLEAR_LOADOP_PARTIAL.key)
            add(BooleanSetting.RENDERER_DRS.key)
            add(BooleanSetting.RENDERER_TILEFLOW_COUNTERS.key)
            add(BooleanSetting.RENDERER_STORE_ELISION.key)
            add(BooleanSetting.SKIP_CPU_READBACK.key)
            add(BooleanSetting.APPROX_OCCLUSION_QUERIES.key)
            add(BooleanSetting.RENDERER_RELAXED_PRECISION.key)
            add(BooleanSetting.RENDERER_BCN_TO_ASTC.key)
            add(BooleanSetting.RENDERER_AFBC_LAYOUTS.key)
            add(BooleanSetting.RENDERER_LDR_32BPP_PRESENT.key)
            add(SettingsItem.GPU_UNSWIZZLE_COMBINED)

            add(HeaderSetting(R.string.extensions))

            add(IntSetting.RENDERER_DYNA_STATE.key)
            add(BooleanSetting.RENDERER_VERTEX_INPUT_DYNAMIC_STATE.key)
            add(IntSetting.RENDERER_SAMPLE_SHADING.key)
        }
    }

    // Every quality-neutral performance switch the build actually implements, in one place, so a
    // regression can be bisected one row at a time instead of comparing the whole advanced screen
    // against a default. Resolution, scaling, filtering and compression are deliberately absent:
    // nothing on this page changes the rendered image. Resolution scaling is the one setting that
    // is guaranteed to move frame time by tens of percent, and it is excluded because it trades
    // image quality for it.
    private val experimentSettings = listOf(
        BooleanSetting.RENDERER_MAXWELL_BYPASS,
        BooleanSetting.RENDERER_DRAW_STATE_CACHE,
        BooleanSetting.RENDERER_DRAW_BURST,
        BooleanSetting.RENDERER_CLEAR_LOADOP,
        BooleanSetting.RENDERER_STORE_ELISION,
        BooleanSetting.RENDERER_RELAXED_PRECISION,
        BooleanSetting.RENDERER_BCN_TO_ASTC,
        BooleanSetting.RENDERER_AFBC_LAYOUTS,
        BooleanSetting.RENDERER_OPTIMAL_ATTACHMENTS,
        BooleanSetting.RENDERER_FEEDBACK_LOOP_LAYOUT,
        BooleanSetting.RENDERER_CORE_PINNING,
        BooleanSetting.RENDERER_ASYNC_DIRECT_PRESENT,
        BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS,
        BooleanSetting.ENABLE_BUFFER_HISTORY,
        BooleanSetting.ENABLE_GPU_BUFFER_READBACK,
        BooleanSetting.RENDERER_FAST_TLB,
        BooleanSetting.RENDERER_UMA_ZERO_COPY,
        BooleanSetting.RENDERER_UINT_TEXEL_BUFFERS,
        BooleanSetting.RENDERER_NARROW_PASS_BARRIERS,
        BooleanSetting.RENDERER_DESCRIPTOR_CACHE,
        BooleanSetting.RENDERER_NONUNIFORM_GATING,
        BooleanSetting.RENDERER_FLUSH_GOVERNOR,
        BooleanSetting.RENDERER_NO_GEOMETRY_STREAMS,
        BooleanSetting.RENDERER_NO_VERTEX_COMPACTION,
        BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS,
        BooleanSetting.SHADOW_COMPARE_BYPASS,
        BooleanSetting.FORCE_STATIC_VERTEX_INPUT,
        BooleanSetting.NO_WELL,
        BooleanSetting.RENDERER_NO_ASTC_DECODE_MODE,
        BooleanSetting.RENDERER_NO_GPU_ROBUST_ACCESS,
        BooleanSetting.RENDERER_NO_TEXTURE_RESCALE,
        BooleanSetting.RENDERER_MALI_FAST_MATH,
        BooleanSetting.FORCE_IMPLICIT_LOD_EXPLICIT,
        BooleanSetting.SHADOW_COMPARE_MANUAL_FLIP,
        BooleanSetting.RENDERER_ASYNC_PRESENTATION,
        BooleanSetting.RENDERER_REACTIVE_FLUSHING,
        BooleanSetting.SKIP_CPU_INNER_INVALIDATION,
        BooleanSetting.SKIP_CPU_READBACK,
        BooleanSetting.APPROX_OCCLUSION_QUERIES
    )

    private fun addExperimentSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            // A switch that flips every row to off in one tap. Turning experiments on one at a time
            // only means something against a known baseline, and resetting them by hand across
            // three screens is exactly how a bisect gets silently mixed up.
            add(
                RunnableSetting(
                    titleId = R.string.experiments_reset_all,
                    descriptionId = R.string.experiments_reset_all_description,
                    isRunnable = true,
                    iconId = R.drawable.ic_restore
                ) {
                    experimentSettings.forEach { it.setBoolean(false) }
                    settingsViewModel.setShouldReloadSettingsList(true)
                }
            )

            add(HeaderSetting(R.string.experiments_group_draw))
            add(BooleanSetting.RENDERER_MAXWELL_BYPASS.key)
            add(BooleanSetting.RENDERER_DRAW_STATE_CACHE.key)
            add(BooleanSetting.RENDERER_DRAW_BURST.key)
            add(BooleanSetting.RENDERER_CLEAR_LOADOP.key)
            add(BooleanSetting.RENDERER_CLEAR_LOADOP_PARTIAL.key)
            add(BooleanSetting.RENDERER_STORE_ELISION.key)
            add(BooleanSetting.RENDERER_BCN_TO_ASTC.key)
            add(BooleanSetting.RENDERER_AFBC_LAYOUTS.key)
            add(BooleanSetting.RENDERER_OPTIMAL_ATTACHMENTS.key)
            add(BooleanSetting.RENDERER_FEEDBACK_LOOP_LAYOUT.key)
            add(BooleanSetting.RENDERER_DESCRIPTOR_CACHE.key)
            add(BooleanSetting.RENDERER_NONUNIFORM_GATING.key)
            add(BooleanSetting.RENDERER_FLUSH_GOVERNOR.key)
            add(BooleanSetting.RENDERER_NO_GEOMETRY_STREAMS.key)
            add(BooleanSetting.RENDERER_NO_VERTEX_COMPACTION.key)

            add(HeaderSetting(R.string.experiments_group_present))
            add(BooleanSetting.RENDERER_DRS.key)
            add(BooleanSetting.RENDERER_CORE_PINNING.key)
            add(BooleanSetting.RENDERER_ASYNC_DIRECT_PRESENT.key)

            add(HeaderSetting(R.string.experiments_group_memory))
            add(BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS.key)
            add(BooleanSetting.ENABLE_BUFFER_HISTORY.key)
            add(BooleanSetting.ENABLE_GPU_BUFFER_READBACK.key)
            add(BooleanSetting.RENDERER_FAST_TLB.key)
            add(BooleanSetting.RENDERER_UMA_ZERO_COPY.key)
            add(BooleanSetting.RENDERER_UINT_TEXEL_BUFFERS.key)
            add(BooleanSetting.RENDERER_NARROW_PASS_BARRIERS.key)

            add(HeaderSetting(R.string.experiments_group_shaders))
            add(BooleanSetting.RENDERER_RELAXED_PRECISION.key)
            add(BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS.key)
            add(BooleanSetting.SHADOW_COMPARE_BYPASS.key)
            add(BooleanSetting.FORCE_STATIC_VERTEX_INPUT.key)
            add(BooleanSetting.NO_WELL.key)
            add(BooleanSetting.RENDERER_NO_ASTC_DECODE_MODE.key)
            add(BooleanSetting.RENDERER_NO_GPU_ROBUST_ACCESS.key)
            add(BooleanSetting.RENDERER_NO_TEXTURE_RESCALE.key)
            add(BooleanSetting.RENDERER_MALI_FAST_MATH.key)

            add(HeaderSetting(R.string.experiments_group_risky))
            add(BooleanSetting.RENDERER_ASYNC_PRESENTATION.key)
            add(BooleanSetting.RENDERER_REACTIVE_FLUSHING.key)
            add(BooleanSetting.SKIP_CPU_INNER_INVALIDATION.key)
            add(BooleanSetting.SKIP_CPU_READBACK.key)
            add(BooleanSetting.APPROX_OCCLUSION_QUERIES.key)
            add(BooleanSetting.FORCE_IMPLICIT_LOD_EXPLICIT.key)
            add(BooleanSetting.SHADOW_COMPARE_MANUAL_FLIP.key)
        }
    }

    private fun addPerformanceOverlaySettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(HeaderSetting(R.string.stats_overlay_customization))
            add(BooleanSetting.SHOW_PERFORMANCE_OVERLAY.key)
            add(BooleanSetting.PERF_OVERLAY_BACKGROUND.key)
            add(IntSetting.PERF_OVERLAY_POSITION.key)

            add(HeaderSetting(R.string.stats_overlay_items))
            add(BooleanSetting.SHOW_FPS.key)
            add(BooleanSetting.SHOW_FRAMETIME.key)
            add(BooleanSetting.SHOW_APP_RAM_USAGE.key)
            add(BooleanSetting.SHOW_SYSTEM_RAM_USAGE.key)
            add(BooleanSetting.SHOW_BAT_TEMPERATURE.key)
            add(IntSetting.BAT_TEMPERATURE_UNIT.key)
            add(BooleanSetting.SHOW_POWER_INFO.key)
            add(BooleanSetting.SHOW_SHADERS_BUILDING.key)
            add(BooleanSetting.SHOW_SKIP_STATS.key)
        }
    }

    private fun addInputOverlaySettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(BooleanSetting.SHOW_INPUT_OVERLAY.key)
            add(BooleanSetting.OVERLAY_SNAP_TO_GRID.key)
            add(IntSetting.OVERLAY_GRID_SIZE.key)
            add(
                LaunchableSetting(
                    titleId = R.string.edit_overlay_layout,
                    descriptionId = R.string.edit_overlay_layout_description,
                    launchIntent = { context ->
                        EmulationActivity.launchForOverlayEdit(context)
                    }
                )
            )
            add(HeaderSetting(R.string.input_overlay_behavior))
            add(BooleanSetting.ENABLE_INPUT_OVERLAY_AUTO_HIDE.key)
            add(IntSetting.INPUT_OVERLAY_AUTO_HIDE.key)
            add(BooleanSetting.HIDE_OVERLAY_ON_CONTROLLER_INPUT.key)
        }
    }

    private fun addSocOverlaySettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(HeaderSetting(R.string.stats_overlay_customization))
            add(BooleanSetting.SHOW_SOC_OVERLAY.key)
            add(BooleanSetting.SOC_OVERLAY_BACKGROUND.key)
            add(IntSetting.SOC_OVERLAY_POSITION.key)

            add(HeaderSetting(R.string.stats_overlay_items))
            add(BooleanSetting.SHOW_BUILD_ID.key)
            add(BooleanSetting.SHOW_DRIVER_VERSION.key)
            add(BooleanSetting.SHOW_DEVICE_MODEL.key)
            add(BooleanSetting.SHOW_GPU_MODEL.key)

            // the Build.SOC_MODEL API is 31+ only
            if (Build.VERSION.SDK_INT >= 31) {
                add(BooleanSetting.SHOW_SOC_MODEL.key)
            }

            add(BooleanSetting.SHOW_FW_VERSION.key)
        }
    }

    private fun addAudioSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(BooleanSetting.AUDIO_MUTED.key)
            add(IntSetting.AUDIO_OUTPUT_ENGINE.key)
            add(ByteSetting.AUDIO_VOLUME.key)
            add(BooleanSetting.FAST_AUDIO_DSP.key)
        }
    }

    private fun addInputSettings(sl: ArrayList<SettingsItem>) {
        settingsViewModel.currentDevice = 0

        if (NativeConfig.isPerGameConfigLoaded()) {
            NativeInput.loadInputProfiles()
            val profiles = NativeInput.getInputProfileNames().toMutableList()
            profiles.add(0, "")
            val prettyProfiles = profiles.toTypedArray()
            prettyProfiles[0] =
                context.getString(R.string.use_global_input_configuration)
            sl.apply {
                for (i in 0 until 8) {
                    add(
                        IntSingleChoiceSetting(
                            getPerGameProfileSetting(profiles, i),
                            titleString = getPlayerProfileString(i + 1),
                            choices = prettyProfiles,
                            values = IntArray(profiles.size) { it }.toTypedArray()
                        )
                    )
                }
            }
            return
        }

        val getConnectedIcon: (Int) -> Int = { playerIndex: Int ->
            if (NativeInput.getIsConnected(playerIndex)) {
                R.drawable.ic_controller
            } else {
                R.drawable.ic_controller_disconnected
            }
        }

        val inputSettings = NativeConfig.getInputSettings(true)
        sl.apply {
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(1),
                    descriptionString = inputSettings[0].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_ONE,
                    iconId = getConnectedIcon(0)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(2),
                    descriptionString = inputSettings[1].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_TWO,
                    iconId = getConnectedIcon(1)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(3),
                    descriptionString = inputSettings[2].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_THREE,
                    iconId = getConnectedIcon(2)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(4),
                    descriptionString = inputSettings[3].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_FOUR,
                    iconId = getConnectedIcon(3)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(5),
                    descriptionString = inputSettings[4].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_FIVE,
                    iconId = getConnectedIcon(4)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(6),
                    descriptionString = inputSettings[5].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_SIX,
                    iconId = getConnectedIcon(5)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(7),
                    descriptionString = inputSettings[6].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_SEVEN,
                    iconId = getConnectedIcon(6)
                )
            )
            add(
                SubmenuSetting(
                    titleString = Settings.getPlayerString(8),
                    descriptionString = inputSettings[7].profileName,
                    menuKey = MenuTag.SECTION_INPUT_PLAYER_EIGHT,
                    iconId = getConnectedIcon(7)
                )
            )
        }
    }

    private fun getPlayerProfileString(player: Int): String =
        context.getString(R.string.player_num_profile, player)

    private fun getPerGameProfileSetting(
        profiles: List<String>,
        playerIndex: Int
    ): AbstractIntSetting {
        return object : AbstractIntSetting {
            private val players
                get() = NativeConfig.getInputSettings(false)

            override val key = ""

            override fun getInt(needsGlobal: Boolean): Int {
                val currentProfile = players[playerIndex].profileName
                profiles.forEachIndexed { i, profile ->
                    if (profile == currentProfile) {
                        return i
                    }
                }
                return 0
            }

            override fun setInt(value: Int) {
                NativeInput.loadPerGameConfiguration(playerIndex, value, profiles[value])
                NativeInput.connectControllers(playerIndex)
                NativeConfig.saveControlPlayerValues()
            }

            override val defaultValue = 0

            override fun getValueAsString(needsGlobal: Boolean): String = getInt().toString()

            override fun reset() = setInt(defaultValue)

            override var global = true

            override val isRuntimeModifiable = true

            override val isSaveable = true
        }
    }

    private fun addFreedrenoSettings(sl: ArrayList<SettingsItem>) {
        // No additional settings needed here - the SubmenuSetting handles navigation
        // This method is kept for consistency with other menu sections
    }

    private fun addAppletSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(IntSetting.SWKBD_APPLET.key)
            add(BooleanSetting.AIRPLANE_MODE.key)
            add(BooleanSetting.ENABLE_OVERLAY.key)
        }
    }
    private fun addInputPlayer(sl: ArrayList<SettingsItem>, playerIndex: Int) {
        sl.apply {
            val connectedSetting = object : AbstractBooleanSetting {
                override val key = "connected"

                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    NativeInput.getIsConnected(playerIndex)

                override fun setBoolean(value: Boolean) =
                    NativeInput.connectControllers(playerIndex, value)

                override val defaultValue = playerIndex == 0

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean(needsGlobal).toString()

                override fun reset() = setBoolean(defaultValue)
            }
            add(SwitchSetting(connectedSetting, R.string.connected))

            val styleTags = NativeInput.getSupportedStyleTags(playerIndex)
            val npadType = object : AbstractIntSetting {
                override val key = "npad_type"
                override fun getInt(needsGlobal: Boolean): Int {
                    val styleIndex = NativeInput.getStyleIndex(playerIndex)
                    return styleTags.indexOfFirst { it == styleIndex }
                }

                override fun setInt(value: Int) {
                    NativeInput.setStyleIndex(playerIndex, styleTags[value])
                    settingsViewModel.setReloadListAndNotifyDataset(true)
                }

                override val defaultValue = NpadStyleIndex.Fullkey.int
                override fun getValueAsString(needsGlobal: Boolean): String = getInt().toString()
                override fun reset() = setInt(defaultValue)
                override val pairedSettingKey: String = "connected"
            }
            addAbstract(
                IntSingleChoiceSetting(
                    npadType,
                    titleId = R.string.controller_type,
                    choices = styleTags.map { context.getString(it.nameId) }
                        .toTypedArray(),
                    values = IntArray(styleTags.size) { it }.toTypedArray()
                )
            )

            InputHandler.updateControllerData()

            val autoMappingSetting = object : AbstractIntSetting {
                override val key = "auto_mapping_device"

                override fun getInt(needsGlobal: Boolean): Int = -1

                override fun setInt(value: Int) {
                    val registeredController = InputHandler.registeredControllers[value + 1]
                    val displayName = registeredController.get(
                        "display",
                        context.getString(R.string.unknown)
                    )
                    NativeInput.updateMappingsWithDefault(
                        playerIndex,
                        registeredController,
                        displayName
                    )
                    Toast.makeText(
                        context,
                        context.getString(R.string.attempted_auto_map, displayName),
                        Toast.LENGTH_SHORT
                    ).show()
                    settingsViewModel.setReloadListAndNotifyDataset(true)
                }

                override val defaultValue = -1

                override fun getValueAsString(needsGlobal: Boolean) = getInt().toString()

                override fun reset() = setInt(defaultValue)

                override val isRuntimeModifiable: Boolean = true
            }

            val unknownString = context.getString(R.string.unknown)
            val prettyAutoMappingControllerList = InputHandler.registeredControllers.mapNotNull {
                val port = it.get("port", -1)
                return@mapNotNull if (port == 100 || port == -1) {
                    null
                } else {
                    it.get("display", unknownString)
                }
            }.toTypedArray()
            add(
                IntSingleChoiceSetting(
                    autoMappingSetting,
                    titleId = R.string.auto_map,
                    descriptionId = R.string.auto_map_description,
                    choices = prettyAutoMappingControllerList,
                    values = IntArray(prettyAutoMappingControllerList.size) { it }.toTypedArray()
                )
            )

            val mappingFilterSetting = object : AbstractIntSetting {
                override val key = "mapping_filter"

                override fun getInt(needsGlobal: Boolean): Int = settingsViewModel.currentDevice

                override fun setInt(value: Int) {
                    settingsViewModel.currentDevice = value
                }

                override val defaultValue = 0

                override fun getValueAsString(needsGlobal: Boolean) = getInt().toString()

                override fun reset() = setInt(defaultValue)

                override val isRuntimeModifiable: Boolean = true
            }

            val prettyControllerList = InputHandler.registeredControllers.mapNotNull {
                return@mapNotNull if (it.get("port", 0) == 100) {
                    null
                } else {
                    it.get("display", unknownString)
                }
            }.toTypedArray()
            add(
                IntSingleChoiceSetting(
                    mappingFilterSetting,
                    titleId = R.string.input_mapping_filter,
                    descriptionId = R.string.input_mapping_filter_description,
                    choices = prettyControllerList,
                    values = IntArray(prettyControllerList.size) { it }.toTypedArray()
                )
            )

            add(InputProfileSetting(playerIndex))
            add(
                RunnableSetting(titleId = R.string.reset_to_default, isRunnable = true) {
                    settingsViewModel.setShouldShowResetInputDialog(true)
                }
            )

            val styleIndex = NativeInput.getStyleIndex(playerIndex)

            // Buttons
            when (styleIndex) {
                NpadStyleIndex.Fullkey,
                NpadStyleIndex.Handheld,
                NpadStyleIndex.JoyconDual -> {
                    add(HeaderSetting(R.string.buttons))
                    add(ButtonInputSetting(playerIndex, NativeButton.A, R.string.button_a))
                    add(ButtonInputSetting(playerIndex, NativeButton.B, R.string.button_b))
                    add(ButtonInputSetting(playerIndex, NativeButton.X, R.string.button_x))
                    add(ButtonInputSetting(playerIndex, NativeButton.Y, R.string.button_y))
                    add(ButtonInputSetting(playerIndex, NativeButton.Plus, R.string.button_plus))
                    add(ButtonInputSetting(playerIndex, NativeButton.Minus, R.string.button_minus))
                    add(ButtonInputSetting(playerIndex, NativeButton.Home, R.string.button_home))
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.Capture,
                            R.string.button_capture
                        )
                    )
                }

                NpadStyleIndex.JoyconLeft -> {
                    add(HeaderSetting(R.string.buttons))
                    add(ButtonInputSetting(playerIndex, NativeButton.Minus, R.string.button_minus))
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.Capture,
                            R.string.button_capture
                        )
                    )
                }

                NpadStyleIndex.JoyconRight -> {
                    add(HeaderSetting(R.string.buttons))
                    add(ButtonInputSetting(playerIndex, NativeButton.A, R.string.button_a))
                    add(ButtonInputSetting(playerIndex, NativeButton.B, R.string.button_b))
                    add(ButtonInputSetting(playerIndex, NativeButton.X, R.string.button_x))
                    add(ButtonInputSetting(playerIndex, NativeButton.Y, R.string.button_y))
                    add(ButtonInputSetting(playerIndex, NativeButton.Plus, R.string.button_plus))
                    add(ButtonInputSetting(playerIndex, NativeButton.Home, R.string.button_home))
                }

                NpadStyleIndex.GameCube -> {
                    add(HeaderSetting(R.string.buttons))
                    add(ButtonInputSetting(playerIndex, NativeButton.A, R.string.button_a))
                    add(ButtonInputSetting(playerIndex, NativeButton.B, R.string.button_b))
                    add(ButtonInputSetting(playerIndex, NativeButton.X, R.string.button_x))
                    add(ButtonInputSetting(playerIndex, NativeButton.Y, R.string.button_y))
                    add(ButtonInputSetting(playerIndex, NativeButton.Plus, R.string.start_pause))
                }

                else -> {
                    // No-op
                }
            }

            when (styleIndex) {
                NpadStyleIndex.Fullkey,
                NpadStyleIndex.Handheld,
                NpadStyleIndex.JoyconDual,
                NpadStyleIndex.JoyconLeft -> {
                    add(HeaderSetting(R.string.dpad))
                    add(ButtonInputSetting(playerIndex, NativeButton.DUp, R.string.up))
                    add(ButtonInputSetting(playerIndex, NativeButton.DDown, R.string.down))
                    add(ButtonInputSetting(playerIndex, NativeButton.DLeft, R.string.left))
                    add(ButtonInputSetting(playerIndex, NativeButton.DRight, R.string.right))
                }

                else -> {
                    // No-op
                }
            }

            // Left stick
            when (styleIndex) {
                NpadStyleIndex.Fullkey,
                NpadStyleIndex.Handheld,
                NpadStyleIndex.JoyconDual,
                NpadStyleIndex.JoyconLeft -> {
                    add(HeaderSetting(R.string.left_stick))
                    addAll(getStickDirections(playerIndex, NativeAnalog.LStick))
                    add(ButtonInputSetting(playerIndex, NativeButton.LStick, R.string.pressed))
                    addAll(getExtraStickSettings(playerIndex, NativeAnalog.LStick))
                }

                NpadStyleIndex.GameCube -> {
                    add(HeaderSetting(R.string.control_stick))
                    addAll(getStickDirections(playerIndex, NativeAnalog.LStick))
                    addAll(getExtraStickSettings(playerIndex, NativeAnalog.LStick))
                }

                else -> {
                    // No-op
                }
            }

            // Right stick
            when (styleIndex) {
                NpadStyleIndex.Fullkey,
                NpadStyleIndex.Handheld,
                NpadStyleIndex.JoyconDual,
                NpadStyleIndex.JoyconRight -> {
                    add(HeaderSetting(R.string.right_stick))
                    addAll(getStickDirections(playerIndex, NativeAnalog.RStick))
                    add(ButtonInputSetting(playerIndex, NativeButton.RStick, R.string.pressed))
                    addAll(getExtraStickSettings(playerIndex, NativeAnalog.RStick))
                }

                NpadStyleIndex.GameCube -> {
                    add(HeaderSetting(R.string.c_stick))
                    addAll(getStickDirections(playerIndex, NativeAnalog.RStick))
                    addAll(getExtraStickSettings(playerIndex, NativeAnalog.RStick))
                }

                else -> {
                    // No-op
                }
            }

            // L/R, ZL/ZR, and SL/SR
            when (styleIndex) {
                NpadStyleIndex.Fullkey,
                NpadStyleIndex.Handheld -> {
                    add(HeaderSetting(R.string.triggers))
                    add(ButtonInputSetting(playerIndex, NativeButton.L, R.string.button_l))
                    add(ButtonInputSetting(playerIndex, NativeButton.R, R.string.button_r))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZL, R.string.button_zl))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZR, R.string.button_zr))
                }

                NpadStyleIndex.JoyconDual -> {
                    add(HeaderSetting(R.string.triggers))
                    add(ButtonInputSetting(playerIndex, NativeButton.L, R.string.button_l))
                    add(ButtonInputSetting(playerIndex, NativeButton.R, R.string.button_r))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZL, R.string.button_zl))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZR, R.string.button_zr))
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SLLeft,
                            R.string.button_sl_left
                        )
                    )
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SRLeft,
                            R.string.button_sr_left
                        )
                    )
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SLRight,
                            R.string.button_sl_right
                        )
                    )
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SRRight,
                            R.string.button_sr_right
                        )
                    )
                }

                NpadStyleIndex.JoyconLeft -> {
                    add(HeaderSetting(R.string.triggers))
                    add(ButtonInputSetting(playerIndex, NativeButton.L, R.string.button_l))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZL, R.string.button_zl))
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SLLeft,
                            R.string.button_sl_left
                        )
                    )
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SRLeft,
                            R.string.button_sr_left
                        )
                    )
                }

                NpadStyleIndex.JoyconRight -> {
                    add(HeaderSetting(R.string.triggers))
                    add(ButtonInputSetting(playerIndex, NativeButton.R, R.string.button_r))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZR, R.string.button_zr))
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SLRight,
                            R.string.button_sl_right
                        )
                    )
                    add(
                        ButtonInputSetting(
                            playerIndex,
                            NativeButton.SRRight,
                            R.string.button_sr_right
                        )
                    )
                }

                NpadStyleIndex.GameCube -> {
                    add(HeaderSetting(R.string.triggers))
                    add(ButtonInputSetting(playerIndex, NativeButton.R, R.string.button_z))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZL, R.string.button_l))
                    add(ButtonInputSetting(playerIndex, NativeButton.ZR, R.string.button_r))
                }

                else -> {
                    // No-op
                }
            }

            add(HeaderSetting(R.string.vibration))
            val vibrationEnabledSetting = object : AbstractBooleanSetting {
                override val key = "vibration"

                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    NativeConfig.getInputSettings(true)[playerIndex].vibrationEnabled

                override fun setBoolean(value: Boolean) {
                    val settings = NativeConfig.getInputSettings(true)
                    settings[playerIndex].vibrationEnabled = value
                    NativeConfig.setInputSettings(settings, true)
                }

                override val defaultValue = true

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean(needsGlobal).toString()

                override fun reset() = setBoolean(defaultValue)
            }
            add(SwitchSetting(vibrationEnabledSetting, R.string.vibration))

            val useSystemVibratorSetting = object : AbstractBooleanSetting {
                override val key = ""

                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    NativeConfig.getInputSettings(true)[playerIndex].useSystemVibrator

                override fun setBoolean(value: Boolean) {
                    val settings = NativeConfig.getInputSettings(true)
                    settings[playerIndex].useSystemVibrator = value
                    NativeConfig.setInputSettings(settings, true)
                }

                override val defaultValue = playerIndex == 0

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean(needsGlobal).toString()

                override fun reset() = setBoolean(defaultValue)

                override val pairedSettingKey: String = "vibration"
            }
            addAbstract(SwitchSetting(useSystemVibratorSetting, R.string.use_system_vibrator))

            val vibrationStrengthSetting = object : AbstractIntSetting {
                override val key = ""

                override fun getInt(needsGlobal: Boolean): Int =
                    NativeConfig.getInputSettings(true)[playerIndex].vibrationStrength

                override fun setInt(value: Int) {
                    val settings = NativeConfig.getInputSettings(true)
                    settings[playerIndex].vibrationStrength = value
                    NativeConfig.setInputSettings(settings, true)
                }

                override val defaultValue = 100

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getInt(needsGlobal).toString()

                override fun reset() = setInt(defaultValue)

                override val pairedSettingKey: String = "vibration"
            }
            addAbstract(
                SliderSetting(vibrationStrengthSetting, R.string.vibration_strength, units = "%")
            )
        }
    }

    // Convenience function for creating AbstractIntSettings for modifier range/stick range/stick deadzones
    private fun getStickIntSettingFromParam(
        playerIndex: Int,
        paramName: String,
        stick: NativeAnalog,
        defaultValue: Float
    ): AbstractIntSetting =
        object : AbstractIntSetting {
            val params get() = NativeInput.getStickParam(playerIndex, stick)

            override val key = ""

            override fun getInt(needsGlobal: Boolean): Int =
                (params.get(paramName, defaultValue) * 100).toInt()

            override fun setInt(value: Int) {
                val tempParams = params
                tempParams.set(paramName, value.toFloat() / 100)
                NativeInput.setStickParam(playerIndex, stick, tempParams)
            }

            override val defaultValue = (defaultValue * 100).toInt()

            override fun getValueAsString(needsGlobal: Boolean): String =
                getInt(needsGlobal).toString()

            override fun reset() = setInt(this.defaultValue)
        }

    private fun getExtraStickSettings(
        playerIndex: Int,
        nativeAnalog: NativeAnalog
    ): List<SettingsItem> {
        val stickIsController =
            NativeInput.isController(NativeInput.getStickParam(playerIndex, nativeAnalog))
        val modifierRangeSetting =
            getStickIntSettingFromParam(playerIndex, "modifier_scale", nativeAnalog, 0.5f)
        val stickRangeSetting =
            getStickIntSettingFromParam(playerIndex, "range", nativeAnalog, 0.95f)
        val stickDeadzoneSetting =
            getStickIntSettingFromParam(playerIndex, "deadzone", nativeAnalog, 0.15f)

        val out = mutableListOf<SettingsItem>().apply {
            if (stickIsController) {
                add(SliderSetting(stickRangeSetting, titleId = R.string.range, min = 25, max = 150))
                add(SliderSetting(stickDeadzoneSetting, R.string.deadzone))
            } else {
                add(ModifierInputSetting(playerIndex, NativeAnalog.LStick, R.string.modifier))
                add(SliderSetting(modifierRangeSetting, R.string.modifier_range))
            }
        }
        return out
    }

    private fun getStickDirections(player: Int, stick: NativeAnalog): List<AnalogInputSetting> =
        listOf(
            AnalogInputSetting(
                player,
                stick,
                AnalogDirection.Up,
                R.string.up
            ),
            AnalogInputSetting(
                player,
                stick,
                AnalogDirection.Down,
                R.string.down
            ),
            AnalogInputSetting(
                player,
                stick,
                AnalogDirection.Left,
                R.string.left
            ),
            AnalogInputSetting(
                player,
                stick,
                AnalogDirection.Right,
                R.string.right
            )
        )

    private fun addThemeSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            val theme: AbstractIntSetting = object : AbstractIntSetting {
                override fun getInt(needsGlobal: Boolean): Int = IntSetting.THEME.getInt()
                override fun setInt(value: Int) {
                    IntSetting.THEME.setInt(value)
                    ThemeController.refresh()
                    settingsViewModel.setShouldRecreate(true)
                }

                override val key: String = IntSetting.THEME.key
                override val isRuntimeModifiable: Boolean = IntSetting.THEME.isRuntimeModifiable
                override fun getValueAsString(needsGlobal: Boolean): String =
                    IntSetting.THEME.getValueAsString()

                override val defaultValue: Int = IntSetting.THEME.defaultValue
                override fun reset() {
                    IntSetting.THEME.setInt(defaultValue)
                    ThemeController.refresh()
                    settingsViewModel.setShouldRecreate(true)
                }
            }

            add(HeaderSetting(R.string.interface_motion))
            add(IntSetting.UI_MOTION_STYLE.key)
            add(IntSetting.UI_MOTION_SCALE.key)
            add(IntSetting.UI_MOTION_BOUNCE.key)
            add(IntSetting.UI_PRESS_SCALE.key)
            add(BooleanSetting.UI_PRESS_FEEDBACK.key)
            add(BooleanSetting.UI_HAPTIC_FEEDBACK.key)
            add(BooleanSetting.UI_SOUND_FEEDBACK.key)
            add(BooleanSetting.UI_TRANSITION_ANIMATION.key)
            add(BooleanSetting.UI_LAUNCH_SPRING.key)

            add(HeaderSetting(R.string.interface_look))

            val gameTileSize: AbstractIntSetting = object : AbstractIntSetting {
                private val preferences = androidx.preference.PreferenceManager
                    .getDefaultSharedPreferences(context)

                override fun getInt(needsGlobal: Boolean): Int = preferences
                    .getInt(Settings.PREF_GAME_TILE_SIZE, 0)

                override fun setInt(value: Int) {
                    preferences.edit { putInt(Settings.PREF_GAME_TILE_SIZE, value.coerceIn(-1, 1)) }
                }

                override val key: String = Settings.PREF_GAME_TILE_SIZE
                override val isRuntimeModifiable: Boolean = true
                override val isSwitchable: Boolean = false
                override val isSaveable: Boolean = true
                override val pairedSettingKey: String = ""
                override var global: Boolean = true
                override fun getValueAsString(needsGlobal: Boolean): String = getInt().toString()
                override val defaultValue: Int = 0
                override fun reset() {
                    preferences.edit { remove(Settings.PREF_GAME_TILE_SIZE) }
                }
            }
            add(
                SingleChoiceSetting(
                    gameTileSize,
                    titleId = R.string.game_tile_size,
                    descriptionId = R.string.game_tile_size_description,
                    choicesId = R.array.gameTileSizeEntries,
                    valuesId = R.array.gameTileSizeValues
                )
            )

            val themeMode: AbstractIntSetting = object : AbstractIntSetting {
                override fun getInt(needsGlobal: Boolean): Int = IntSetting.THEME_MODE.getInt()
                override fun setInt(value: Int) {
                    IntSetting.THEME_MODE.setInt(value)
                    ThemeController.refresh()
                }

                override val key: String = IntSetting.THEME_MODE.key
                override val isRuntimeModifiable: Boolean =
                    IntSetting.THEME_MODE.isRuntimeModifiable

                override fun getValueAsString(needsGlobal: Boolean): String =
                    IntSetting.THEME_MODE.getValueAsString()

                override val defaultValue: Int = IntSetting.THEME_MODE.defaultValue
                override fun reset() {
                    IntSetting.THEME_MODE.setInt(defaultValue)
                    ThemeController.refresh()
                }
            }

            add(
                SingleChoiceSetting(
                    themeMode,
                    titleId = R.string.change_theme_mode,
                    choicesId = R.array.themeModeEntries,
                    valuesId = R.array.themeModeValues
                )
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(
                    SingleChoiceSetting(
                        theme,
                        titleId = R.string.change_app_theme,
                        choicesId = R.array.themeEntriesA12,
                        valuesId = R.array.themeValuesA12
                    )
                )
            } else {
                add(
                    SingleChoiceSetting(
                        theme,
                        titleId = R.string.change_app_theme,
                        choicesId = R.array.themeEntries,
                        valuesId = R.array.themeValues
                    )
                )
            }

            val staticThemeColor: AbstractIntSetting = object : AbstractIntSetting {
                override fun getInt(needsGlobal: Boolean): Int =
                    IntSetting.STATIC_THEME_COLOR.getInt(needsGlobal)

                override fun setInt(value: Int) {
                    IntSetting.STATIC_THEME_COLOR.setInt(value)
                    ThemeController.refresh()
                    settingsViewModel.setShouldRecreate(true)
                }

                override val key: String = IntSetting.STATIC_THEME_COLOR.key
                override val isRuntimeModifiable: Boolean = true

                override fun getValueAsString(needsGlobal: Boolean): String =
                    IntSetting.STATIC_THEME_COLOR.getValueAsString(needsGlobal)

                override val defaultValue: Any = IntSetting.STATIC_THEME_COLOR.defaultValue

                override fun reset() {
                    IntSetting.STATIC_THEME_COLOR.reset()
                    ThemeController.refresh()
                    settingsViewModel.setShouldRecreate(true)
                }
            }

            if (IntSetting.THEME.getInt() != 1) {
                add(
                    SingleChoiceSetting(
                        staticThemeColor,
                        titleId = R.string.static_theme_color,
                        choicesId = R.array.staticThemeNames,
                        valuesId = R.array.staticThemeValues
                    )
                )
            }

            // Fonts come from the app's own preferences rather than the native config: the list
            // depends on files in a folder on the device and can change without a new build.
            val fonts = FontManager.availableFonts(context)
            val fontLabels = Array(fonts.size) { fonts[it].label }
            val labelToId = fonts.associate { it.label to it.id }
            val appFont: AbstractStringSetting = object : AbstractStringSetting {
                override fun getString(needsGlobal: Boolean): String =
                    FontManager.selectedLabel(context)

                override fun setString(value: String) {
                    FontManager.setSelectedId(
                        context,
                        labelToId[value] ?: FontManager.DEFAULT_FONT_ID
                    )
                    settingsViewModel.setShouldRecreate(true)
                }

                override val key: String = "app_font"
                override val defaultValue: Any = FontManager.DEFAULT_FONT_ID
                override val isRuntimeModifiable: Boolean = true
                override val isSaveable: Boolean = true
                override val isSwitchable: Boolean = true
                override val pairedSettingKey: String = ""
                override var global: Boolean = true

                override fun getValueAsString(needsGlobal: Boolean): String = getString(needsGlobal)

                override fun reset() {
                    FontManager.setSelectedId(context, FontManager.DEFAULT_FONT_ID)
                    settingsViewModel.setShouldRecreate(true)
                }
            }
            add(
                StringSingleChoiceSetting(
                    appFont,
                    titleId = R.string.change_app_font,
                    choices = fontLabels,
                    values = fontLabels
                )
            )

            val folder = FontManager.folderUri(context)
            val folderDescription = if (folder == null) {
                context.getString(R.string.font_custom_folder_description)
            } else {
                context.getString(
                    R.string.font_folder_selected,
                    folder.lastPathSegment ?: folder.toString()
                )
            }
            add(
                RunnableSetting(
                    titleId = R.string.font_custom_folder,
                    descriptionString = folderDescription,
                    isRunnable = true
                ) { onPickFontFolder() }
            )

            val blackBackgrounds: AbstractBooleanSetting = object : AbstractBooleanSetting {
                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    BooleanSetting.BLACK_BACKGROUNDS.getBoolean()

                override fun setBoolean(value: Boolean) {
                    BooleanSetting.BLACK_BACKGROUNDS.setBoolean(value)
                    ThemeController.refresh()
                    settingsViewModel.setShouldRecreate(true)
                }

                override val key: String = BooleanSetting.BLACK_BACKGROUNDS.key
                override val isRuntimeModifiable: Boolean =
                    BooleanSetting.BLACK_BACKGROUNDS.isRuntimeModifiable

                override fun getValueAsString(needsGlobal: Boolean): String =
                    BooleanSetting.BLACK_BACKGROUNDS.getValueAsString()

                override val defaultValue: Boolean = BooleanSetting.BLACK_BACKGROUNDS.defaultValue
                override fun reset() {
                    BooleanSetting.BLACK_BACKGROUNDS
                        .setBoolean(BooleanSetting.BLACK_BACKGROUNDS.defaultValue)
                    ThemeController.refresh()
                    settingsViewModel.setShouldRecreate(true)
                }
            }

            add(
                SwitchSetting(
                    blackBackgrounds,
                    titleId = R.string.use_black_backgrounds,
                    descriptionId = R.string.use_black_backgrounds_description
                )
            )

            val fullscreenSetting: AbstractBooleanSetting = object : AbstractBooleanSetting {
                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    FullscreenHelper.isFullscreenEnabled(context)

                override fun setBoolean(value: Boolean) {
                    FullscreenHelper.setFullscreenEnabled(context, value)
                    settingsViewModel.setShouldRecreate(true)
                }

                override val key: String = Settings.PREF_APP_FULLSCREEN
                override val isRuntimeModifiable: Boolean = true
                override val pairedSettingKey: String = ""
                override val isSwitchable: Boolean = false
                override var global: Boolean = true
                override val isSaveable: Boolean = true
                override val defaultValue: Boolean = Settings.APP_FULLSCREEN_DEFAULT

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean(needsGlobal).toString()

                override fun reset() {
                    setBoolean(defaultValue)
                }
            }

            add(
                SwitchSetting(
                    fullscreenSetting,
                    titleId = R.string.fullscreen_mode,
                    descriptionId = R.string.fullscreen_mode_description
                )
            )

            val iconSet: AbstractIntSetting = object : AbstractIntSetting {
                override fun getInt(needsGlobal: Boolean): Int = IconHelper.getIcon(context)
                override fun setInt(value: Int) = IconHelper.setIcon(context, value)
                override val key: String = IconHelper.KEY
                override val isRuntimeModifiable: Boolean = true
                override val pairedSettingKey: String = ""
                override val isSwitchable: Boolean = false
                override var global: Boolean = true
                override val isSaveable: Boolean = true
                override val defaultValue: Int = IconHelper.DEF
                override fun getValueAsString(needsGlobal: Boolean): String = getInt(needsGlobal).toString()
                override fun reset() = setInt(defaultValue)
            }
            add(
                SingleChoiceSetting(
                    iconSet,
                    titleId = R.string.change_app_icon,
                    descriptionId = R.string.change_app_icon_description,
                    choicesId = R.array.appIconEntries,
                    valuesId = R.array.appIconValues
                )
            )

            add(HeaderSetting(R.string.interface_library))
            add(BooleanSetting.HIDE_GAME_TITLES.key)
            add(
                RunnableSetting(
                    titleId = R.string.wallpapers_title,
                    descriptionId = R.string.wallpapers_description,
                    isRunnable = true,
                    iconId = R.drawable.ic_m3_folder_open
                ) {
                    val intent = Intent(
                        activity ?: YuzuApplication.appContext,
                        SettingsSubscreenActivity::class.java
                    ).apply {
                        putExtra("destination", SettingsSubscreen.WALLPAPERS)
                        if (activity == null) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    (activity ?: YuzuApplication.appContext).startActivity(intent)
                }
            )

            if (!NativeConfig.isPerGameConfigLoaded()) {
                add(HeaderSetting(R.string.stats_overlay_options))
                addPerformanceOverlaySettings(this)
                add(HeaderSetting(R.string.soc_overlay_options))
                addSocOverlaySettings(this)
                add(HeaderSetting(R.string.input_overlay_options))
                addInputOverlaySettings(this)
            }

            add(HeaderSetting(R.string.interface_buttons))
            add(BooleanSetting.ENABLE_QUICK_SETTINGS.key)
            add(BooleanSetting.ENABLE_FOLDER_BUTTON.key)
            add(BooleanSetting.ENABLE_QLAUNCH_BUTTON.key)
            add(BooleanSetting.INVERT_CONFIRM_BACK_CONTROLLER_BUTTONS.key)
            if (!NativeLibrary.isFirmwareAvailable()) {
                BooleanSetting.ENABLE_QLAUNCH_BUTTON.setBoolean(false)
            }

            add(HeaderSetting(R.string.interface_updates))
            add(IntSetting.APP_LANGUAGE.key)
            if (NativeLibrary.isUpdateCheckerEnabled()) {
                add(BooleanSetting.ENABLE_UPDATE_CHECKS.key)
                add(BooleanSetting.SHOW_UPDATE_BUTTON.key)
            }
        }
    }

    private fun addDebugSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(HeaderSetting(R.string.gpu))

            add(IntSetting.RENDERER_BACKEND.key)
            add(BooleanSetting.BUFFER_REORDER_DISABLE.key)

            add(HeaderSetting(R.string.cpu))

            // CPU backend and accuracy are intentionally not exposed: 64-bit code always uses NCE.
            add(BooleanSetting.USE_AUTO_STUB.key)
            add(SettingsItem.FASTMEM_COMBINED)
            add(BooleanSetting.CPUOPT_UNSAFE_HOST_MMU.key)

            if (!NativeConfig.isPerGameConfigLoaded()) {
                add(HeaderSetting(R.string.log))

                add(BooleanSetting.DEBUG_FLUSH_BY_LINE.key)
            }

            add(HeaderSetting(R.string.general))

            add(ShortSetting.DEBUG_KNOBS.key)
            add(StringSetting.PROGRAM_ARGS.key)

            if (!NativeConfig.isPerGameConfigLoaded()) {
                add(HeaderSetting(R.string.gpu_logging_header))
                add(ByteSetting.GPU_LOG_LEVEL.key)
                add(BooleanSetting.GPU_LOG_VULKAN_CALLS.key)
                add(BooleanSetting.DUMP_GUEST_SHADERS.key)
                add(BooleanSetting.GPU_LOG_SHADER_DUMPS.key)
                add(BooleanSetting.DUMP_MACROS.key)
                add(BooleanSetting.GPU_LOG_MEMORY_TRACKING.key)
                add(BooleanSetting.GPU_LOG_DRIVER_DEBUG.key)
                add(IntSetting.GPU_LOG_RING_BUFFER_SIZE.key)
            }
        }
    }

    private fun addCustomPathsSettings(sl: ArrayList<SettingsItem>) {
        sl.apply {
            add(
                PathSetting(
                    titleId = R.string.custom_save_directory,
                    descriptionId = R.string.custom_save_directory_description,
                    iconId = R.drawable.ic_save,
                    pathType = PathSetting.PathType.SAVE_DATA,
                    defaultPathGetter = { NativeConfig.getDefaultSaveDir() },
                    currentPathGetter = { NativeConfig.getSaveDir() },
                    pathSetter = { path -> NativeConfig.setSaveDir(path) }
                )
            )
            add(
                PathSetting(
                    titleId = R.string.custom_nand_directory,
                    descriptionId = R.string.custom_nand_directory_description,
                    iconId = R.drawable.ic_folder_open,
                    pathType = PathSetting.PathType.NAND,
                    defaultPathGetter = { DirectoryInitialization.userDirectory + "/nand" },
                    currentPathGetter = { NativeConfig.getNandDir() },
                    pathSetter = { path -> NativeConfig.setNandDir(path) }
                )
            )
            add(
                PathSetting(
                    titleId = R.string.custom_sdmc_directory,
                    descriptionId = R.string.custom_sdmc_directory_description,
                    iconId = R.drawable.ic_folder_open,
                    pathType = PathSetting.PathType.SDMC,
                    defaultPathGetter = { DirectoryInitialization.userDirectory + "/sdmc" },
                    currentPathGetter = { NativeConfig.getSdmcDir() },
                    pathSetter = { path -> NativeConfig.setSdmcDir(path) }
                )
            )
        }
    }
}
