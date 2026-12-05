// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: 2023 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

package org.yuzu.yuzu_emu.features.settings.model.view

import androidx.annotation.StringRes
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.features.input.NativeInput
import org.yuzu.yuzu_emu.features.input.model.NpadStyleIndex
import org.yuzu.yuzu_emu.features.settings.model.AbstractBooleanSetting
import org.yuzu.yuzu_emu.features.settings.model.AbstractSetting
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.features.settings.model.ByteSetting
import org.yuzu.yuzu_emu.features.settings.model.IntSetting
import org.yuzu.yuzu_emu.features.settings.model.LongSetting
import org.yuzu.yuzu_emu.features.settings.model.ShortSetting
import org.yuzu.yuzu_emu.features.settings.model.StringSetting
import org.yuzu.yuzu_emu.network.NetDataValidators
import org.yuzu.yuzu_emu.utils.GpuDriverHelper
import org.yuzu.yuzu_emu.utils.NativeConfig

/**
 * ViewModel abstraction for an Item in the RecyclerView powering SettingsFragments.
 * Each one corresponds to a [AbstractSetting] object, so this class's subclasses
 * should vaguely correspond to those subclasses. There are a few with multiple analogues
 * and a few with none (Headers, for example, do not correspond to anything in the ini
 * file.)
 */
abstract class SettingsItem(
    val setting: AbstractSetting,
    @StringRes val titleId: Int,
    val titleString: String,
    @StringRes val descriptionId: Int,
    val descriptionString: String
) {
    abstract val type: Int

    val title: String by lazy {
        if (titleId != 0) {
            return@lazy YuzuApplication.appContext.getString(titleId)
        }
        return@lazy titleString
    }

    val description: String by lazy {
        if (descriptionId != 0) {
            return@lazy YuzuApplication.appContext.getString(descriptionId)
        }
        return@lazy descriptionString
    }

    val isEditable: Boolean
        get() {
            // Can't change docked mode toggle when using handheld mode
            if (setting.key == BooleanSetting.USE_DOCKED_MODE.key) {
                return NativeInput.getStyleIndex(0) != NpadStyleIndex.Handheld
            }

            // Can't edit enable_qlaunch_button if firmware is not available
            if (setting.key == BooleanSetting.ENABLE_QLAUNCH_BUTTON.key) {
                return NativeLibrary.isFirmwareAvailable()
            }

            // Can't edit settings that aren't saveable in per-game config even if they are switchable
            if (NativeConfig.isPerGameConfigLoaded() && !setting.isSaveable) {
                return false
            }

            if (!NativeLibrary.isRunning()) return true

            // Prevent editing settings that were modified in per-game config while editing global
            // config
            if (!NativeConfig.isPerGameConfigLoaded() && !setting.global) {
                return false
            }

            return setting.isRuntimeModifiable
        }

    val needsRuntimeGlobal: Boolean
        get() = NativeLibrary.isRunning() && !setting.global &&
            !NativeConfig.isPerGameConfigLoaded()

    val clearable: Boolean
        get() = !setting.global && NativeConfig.isPerGameConfigLoaded()

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_SWITCH = 1
        const val TYPE_SINGLE_CHOICE = 2
        const val TYPE_SLIDER = 3
        const val TYPE_SUBMENU = 4
        const val TYPE_STRING_SINGLE_CHOICE = 5
        const val TYPE_DATETIME_SETTING = 6
        const val TYPE_RUNNABLE = 7
        const val TYPE_INPUT = 8
        const val TYPE_INT_SINGLE_CHOICE = 9
        const val TYPE_INPUT_PROFILE = 10
        const val TYPE_STRING_INPUT = 11
        const val TYPE_SPINBOX = 12
        const val TYPE_LAUNCHABLE = 13
        const val TYPE_PATH = 14
        const val TYPE_GPU_UNSWIZZLE = 15

        const val FASTMEM_COMBINED = "fastmem_combined"
        const val GPU_UNSWIZZLE_COMBINED = "gpu_unswizzle_combined"
        const val DEAD_PERFORMANCE_COMBINED = "dead_performance_combined"
        const val PANVK_DRIVER = "panvk_driver"

        val emptySetting = object : AbstractSetting {
            override val key: String = ""
            override val defaultValue: Any = false
            override val isSaveable = true
            override fun getValueAsString(needsGlobal: Boolean): String = ""
            override fun reset() {}
        }

        // Extension for putting SettingsItems into a hashmap without repeating yourself
        fun HashMap<String, SettingsItem>.put(item: SettingsItem) {
            put(item.setting.key, item)
        }

        // List of all general
        val settingsItems = HashMap<String, SettingsItem>().apply {
            put(StringInputSetting(StringSetting.DEVICE_NAME, titleId = R.string.device_name))
            put(
                StringInputSetting(
                    StringSetting.PROGRAM_ARGS,
                    titleId = R.string.program_args,
                    descriptionId = R.string.program_args_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_USE_SPEED_LIMIT,
                    titleId = R.string.frame_limit_enable,
                    descriptionId = R.string.frame_limit_enable_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_DYNA_STATE,
                    titleId = R.string.dyna_state,
                    descriptionId = R.string.dyna_state_description,
                    choicesId = R.array.dynaStateEntries,
                    valuesId = R.array.dynaStateValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_VERTEX_INPUT_DYNAMIC_STATE,
                    titleId = R.string.vertex_input_dynamic_state,
                    descriptionId = R.string.vertex_input_dynamic_state_description
                )
            )
            put(
                SliderSetting(
                    IntSetting.RENDERER_SAMPLE_SHADING,
                    titleId = R.string.sample_shading_fraction,
                    descriptionId = R.string.sample_shading_fraction_description,
                    units = "%"
                )
            )
            put(
                SliderSetting(
                    ShortSetting.RENDERER_SPEED_LIMIT,
                    titleId = R.string.frame_limit_slider,
                    descriptionId = R.string.frame_limit_slider_description,
                    min = 1,
                    max = 400,
                    units = "%"
                )
            )
            put(
                SliderSetting(
                    ShortSetting.RENDERER_TURBO_SPEED_LIMIT,
                    titleId = R.string.turbo_speed_limit,
                    descriptionId = R.string.turbo_speed_limit_description,
                    min = 1,
                    max = 400,
                    units = "%"
                )
            )
            put(
                SliderSetting(
                    ShortSetting.RENDERER_SLOW_SPEED_LIMIT,
                    titleId = R.string.slow_speed_limit,
                    descriptionId = R.string.slow_speed_limit_description,
                    min = 1,
                    max = 400,
                    units = "%"
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.AUDIO_MUTED,
                    titleId = R.string.audio_muted,
                    descriptionId = R.string.audio_muted_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.CPU_BACKEND,
                    titleId = R.string.cpu_backend,
                    choicesId = R.array.cpuBackendArm64Names,
                    valuesId = R.array.cpuBackendArm64Values
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.CPU_ACCURACY,
                    titleId = R.string.cpu_accuracy,
                    choicesId = R.array.cpuAccuracyNames,
                    valuesId = R.array.cpuAccuracyValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.PICTURE_IN_PICTURE,
                    titleId = R.string.picture_in_picture,
                    descriptionId = R.string.picture_in_picture_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.DEBUG_FLUSH_BY_LINE,
                    titleId = R.string.flush_by_line,
                    descriptionId = R.string.flush_by_line_description
                )
            )

            val dockedModeSetting = object : AbstractBooleanSetting {
                override val key = BooleanSetting.USE_DOCKED_MODE.key

                override fun getBoolean(needsGlobal: Boolean): Boolean {
                    if (NativeInput.getStyleIndex(0) == NpadStyleIndex.Handheld) {
                        return false
                    }
                    return BooleanSetting.USE_DOCKED_MODE.getBoolean(needsGlobal)
                }

                override fun setBoolean(value: Boolean) =
                    BooleanSetting.USE_DOCKED_MODE.setBoolean(value)

                override val defaultValue = BooleanSetting.USE_DOCKED_MODE.defaultValue

                override fun getValueAsString(needsGlobal: Boolean): String =
                    BooleanSetting.USE_DOCKED_MODE.getValueAsString(needsGlobal)

                override fun reset() = BooleanSetting.USE_DOCKED_MODE.reset()
            }

            put(
                SwitchSetting(
                    dockedModeSetting,
                    titleId = R.string.use_docked_mode,
                    descriptionId = R.string.use_docked_mode_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.MEMORY_LAYOUT,
                    titleId = R.string.memory_layout,
                    descriptionId = R.string.memory_layout_description,
                    choicesId = R.array.memoryNames,
                    valuesId = R.array.memoryValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.CORE_SYNC_CORE_SPEED,
                    titleId = R.string.use_sync_core,
                    descriptionId = R.string.use_sync_core_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.REGION_INDEX,
                    titleId = R.string.emulated_region,
                    choicesId = R.array.regionNames,
                    valuesId = R.array.regionValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.LANGUAGE_INDEX,
                    titleId = R.string.emulated_language,
                    choicesId = R.array.languageNames,
                    valuesId = R.array.languageValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.USE_CUSTOM_RTC,
                    titleId = R.string.use_custom_rtc,
                    descriptionId = R.string.use_custom_rtc_description
                )
            )
            put(
                StringInputSetting(
                    StringSetting.WEB_TOKEN,
                    titleId = R.string.web_token,
                    descriptionId = R.string.web_token_description,
                    onGenerate = {
                        val chars = "abcdefghijklmnopqrstuvwxyz"
                        (1..48).map { chars.random() }.joinToString("")
                    },
                    validator = NetDataValidators::token,
                    errorId = R.string.multiplayer_token_error
                )
            )

            put(
                StringInputSetting(
                    StringSetting.WEB_USERNAME,
                    titleId = R.string.web_username,
                    descriptionId = R.string.web_username_description,
                    validator = NetDataValidators::username,
                    errorId = R.string.multiplayer_username_error
                )
            )
            put(DateTimeSetting(LongSetting.CUSTOM_RTC, titleId = R.string.set_custom_rtc))
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_ACCURACY,
                    titleId = R.string.renderer_accuracy,
                    descriptionId = R.string.renderer_accuracy_description,
                    choicesId = R.array.rendererAccuracyNames,
                    valuesId = R.array.rendererAccuracyValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_NVDEC_EMULATION,
                    titleId = R.string.nvdec_emulation,
                    descriptionId = R.string.nvdec_emulation_description,
                    choicesId = R.array.rendererNvdecNames,
                    valuesId = R.array.rendererNvdecValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_ASTC_DECODE_METHOD,
                    titleId = R.string.accelerate_astc,
                    descriptionId = R.string.accelerate_astc_description,
                    choicesId = R.array.astcDecodingMethodNames,
                    valuesId = R.array.astcDecodingMethodValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_ASTC_CPU_ASSIST,
                    titleId = R.string.cpu_assist,
                    descriptionId = R.string.cpu_assist_description
                )
            )
            put(
                SliderSetting(
                    IntSetting.RENDERER_CPU_ASSIST_WORKERS,
                    titleId = R.string.cpu_assist_workers,
                    descriptionId = R.string.cpu_assist_workers_description,
                    min = 1,
                    max = 4,
                    units = ""
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_VRAM_USAGE_MODE,
                    titleId = R.string.vram_usage_mode,
                    descriptionId = R.string.vram_usage_mode_description,
                    choicesId = R.array.vramUsageMethodNames,
                    valuesId = R.array.vramUsageMethodValues
                )
            )

            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_RESOLUTION,
                    titleId = R.string.renderer_resolution,
                    choicesId = R.array.rendererResolutionNames,
                    valuesId = R.array.rendererResolutionValues,
                    warnChoices = (5..7).toList(),
                    warningMessage = R.string.warning_resolution
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.INVERT_CONFIRM_BACK_CONTROLLER_BUTTONS,
                    titleId = R.string.invert_confirm_back_controller_buttons,
                    descriptionId = R.string.invert_confirm_back_controller_buttons_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_INPUT_OVERLAY,
                    titleId = R.string.show_input_overlay,
                    descriptionId = R.string.show_input_overlay_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.OVERLAY_SNAP_TO_GRID,
                    titleId = R.string.overlay_snap_to_grid,
                    descriptionId = R.string.overlay_snap_to_grid_description
                )
            )
            put(
                SliderSetting(
                    IntSetting.OVERLAY_GRID_SIZE,
                    titleId = R.string.overlay_grid_size,
                    descriptionId = R.string.overlay_grid_size_description,
                    min = 16,
                    max = 128,
                    units = "px"
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_INPUT_OVERLAY_AUTO_HIDE,
                    titleId = R.string.enable_input_overlay_auto_hide,
                )
            )
            put(
                SpinBoxSetting(
                    IntSetting.INPUT_OVERLAY_AUTO_HIDE,
                    titleId = R.string.overlay_auto_hide,
                    descriptionId = R.string.overlay_auto_hide_description,
                    min = 1,
                    max = 999,
                    valueHint = R.string.seconds
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.HIDE_OVERLAY_ON_CONTROLLER_INPUT,
                    titleId = R.string.hide_overlay_on_controller_input,
                    descriptionId = R.string.hide_overlay_on_controller_input_description
                )
            )

            put(
                SwitchSetting(
                    BooleanSetting.SHOW_PERFORMANCE_OVERLAY,
                    R.string.enable_stats_overlay_,
                    descriptionId = R.string.stats_overlay_options_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.PERF_OVERLAY_BACKGROUND,
                    R.string.perf_overlay_background,
                    descriptionId = R.string.perf_overlay_background_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.PERF_OVERLAY_POSITION,
                    titleId = R.string.overlay_position,
                    descriptionId = R.string.overlay_position_description,
                    choicesId = R.array.statsPosition,
                    valuesId = R.array.staticThemeValues
                )
            )

            put(
                SwitchSetting(
                    BooleanSetting.SHOW_FPS,
                    R.string.show_fps,
                    descriptionId = R.string.show_fps_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_FRAMETIME,
                    R.string.show_frametime,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_APP_RAM_USAGE,
                    R.string.show_app_ram_usage,
                    descriptionId = R.string.show_app_ram_usage_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_SYSTEM_RAM_USAGE,
                    R.string.show_system_ram_usage,
                    descriptionId = R.string.show_system_ram_usage_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_BAT_TEMPERATURE,
                    R.string.show_bat_temperature,
                    descriptionId = 0
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.BAT_TEMPERATURE_UNIT,
                    R.string.bat_temperature_unit,
                    choicesId = R.array.temperatureUnitEntries,
                    valuesId = R.array.temperatureUnitValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_POWER_INFO,
                    R.string.show_power_info,
                    descriptionId = R.string.show_power_info_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_SHADERS_BUILDING,
                    R.string.show_shaders_building,
                    descriptionId = R.string.show_shaders_building_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_SKIP_STATS,
                    R.string.show_skip_stats,
                    descriptionId = R.string.show_skip_stats_description
                )
            )

            put(
                SwitchSetting(
                    BooleanSetting.SHOW_SOC_OVERLAY,
                    R.string.enable_soc_overlay,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SOC_OVERLAY_BACKGROUND,
                    R.string.perf_overlay_background,
                    descriptionId = 0
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.SOC_OVERLAY_POSITION,
                    titleId = R.string.overlay_position,
                    descriptionId = 0,
                    choicesId = R.array.statsPosition,
                    valuesId = R.array.staticThemeValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_BUILD_ID,
                    titleId = R.string.show_build_id,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_DRIVER_VERSION,
                    titleId = R.string.show_driver_version,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_DEVICE_MODEL,
                    titleId = R.string.show_device_model,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_GPU_MODEL,
                    titleId = R.string.show_gpu_model,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_SOC_MODEL,
                    titleId = R.string.show_soc_model,
                    descriptionId = 0
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_FW_VERSION,
                    titleId = R.string.show_fw_version,
                    descriptionId = 0
                )
            )

            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_VSYNC,
                    titleId = R.string.renderer_vsync,
                    choicesId = R.array.rendererVSyncNames,
                    valuesId = R.array.rendererVSyncValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_SCALING_FILTER,
                    titleId = R.string.renderer_scaling_filter,
                    choicesId = R.array.rendererScalingFilterNames,
                    valuesId = R.array.rendererScalingFilterValues
                )
            )
            put(
                SliderSetting(
                    IntSetting.FSR_SHARPENING_SLIDER,
                    titleId = R.string.fsr_sharpness,
                    descriptionId = R.string.fsr_sharpness_description,
                    units = "%"
                )
            )
            put(
                SliderSetting(
                    IntSetting.ANDROID_PIPELINE_WORKERS,
                    titleId = R.string.pipeline_worker_cores,
                    descriptionId = R.string.pipeline_worker_cores_description,
                    min = 2,
                    max = 8,
                    units = "cores"
                )
            )
            put(
                SliderSetting(
                    IntSetting.MALI_STREAM_BUFFER,
                    titleId = R.string.mali_stream_buffer,
                    descriptionId = R.string.mali_stream_buffer_description,
                    min = 16,
                    max = 256,
                    units = "MiB"
                )
            )
            put(
                SliderSetting(
                    IntSetting.ANDROID_VRAM_BUDGET,
                    titleId = R.string.vram_budget,
                    descriptionId = R.string.vram_budget_description,
                    min = 1024,
                    max = 3072,
                    units = "MiB"
                )
            )
            put(
                SliderSetting(
                    IntSetting.ANDROID_DRAW_BATCH,
                    titleId = R.string.draw_batch_size,
                    descriptionId = R.string.draw_batch_size_description,
                    min = 1024,
                    max = 16384,
                    units = "draws"
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_ANTI_ALIASING,
                    titleId = R.string.renderer_anti_aliasing,
                    choicesId = R.array.rendererAntiAliasingNames,
                    valuesId = R.array.rendererAntiAliasingValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_SCREEN_LAYOUT,
                    titleId = R.string.renderer_screen_layout,
                    choicesId = R.array.rendererScreenLayoutNames,
                    valuesId = R.array.rendererScreenLayoutValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_ASPECT_RATIO,
                    titleId = R.string.renderer_aspect_ratio,
                    choicesId = R.array.rendererAspectRatioNames,
                    valuesId = R.array.rendererAspectRatioValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.VERTICAL_ALIGNMENT,
                    titleId = R.string.vertical_alignment,
                    descriptionId = 0,
                    choicesId = R.array.verticalAlignmentEntries,
                    valuesId = R.array.verticalAlignmentValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_USE_DISK_SHADER_CACHE,
                    titleId = R.string.use_disk_shader_cache,
                    descriptionId = R.string.use_disk_shader_cache_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_FORCE_MAX_CLOCK,
                    titleId = R.string.renderer_force_max_clock,
                    descriptionId = R.string.renderer_force_max_clock_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_ASYNCHRONOUS_GPU_EMULATION,
                    titleId = R.string.renderer_asynchronous_gpu_emulation,
                    descriptionId = R.string.renderer_asynchronous_gpu_emulation_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_ASYNC_PRESENTATION,
                    titleId = R.string.renderer_async_presentation,
                    descriptionId = R.string.renderer_async_presentation_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_ASYNC_DIRECT_PRESENT,
                    titleId = R.string.renderer_async_direct_present,
                    descriptionId = R.string.renderer_async_direct_present_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_MAXWELL_BYPASS,
                    titleId = R.string.renderer_maxwell_bypass,
                    descriptionId = R.string.renderer_maxwell_bypass_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_CLEAR_LOADOP,
                    titleId = R.string.renderer_clear_loadop,
                    descriptionId = R.string.renderer_clear_loadop_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_CLEAR_LOADOP_PARTIAL,
                    titleId = R.string.renderer_clear_loadop_partial,
                    descriptionId = R.string.renderer_clear_loadop_partial_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_TILEFLOW_COUNTERS,
                    titleId = R.string.renderer_tileflow_counters,
                    descriptionId = R.string.renderer_tileflow_counters_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_DRS,
                    titleId = R.string.renderer_drs,
                    descriptionId = R.string.renderer_drs_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_STORE_ELISION,
                    titleId = R.string.renderer_store_elision,
                    descriptionId = R.string.renderer_store_elision_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_RELAXED_PRECISION,
                    titleId = R.string.renderer_relaxed_precision,
                    descriptionId = R.string.renderer_relaxed_precision_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_MALI_FAST_MATH,
                    titleId = R.string.renderer_mali_fast_math,
                    descriptionId = R.string.renderer_mali_fast_math_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NONUNIFORM_GATING,
                    titleId = R.string.renderer_nonuniform_gating,
                    descriptionId = R.string.renderer_nonuniform_gating_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_UMA_ZERO_COPY,
                    titleId = R.string.renderer_uma_zero_copy,
                    descriptionId = R.string.renderer_uma_zero_copy_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_DESCRIPTOR_CACHE,
                    titleId = R.string.renderer_descriptor_cache,
                    descriptionId = R.string.renderer_descriptor_cache_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_FAST_TLB,
                    titleId = R.string.renderer_fast_tlb,
                    descriptionId = R.string.renderer_fast_tlb_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.FORCE_IMPLICIT_LOD_EXPLICIT,
                    titleId = R.string.force_implicit_lod_explicit,
                    descriptionId = R.string.force_implicit_lod_explicit_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NO_GEOMETRY_STREAMS,
                    titleId = R.string.renderer_no_geometry_streams,
                    descriptionId = R.string.renderer_no_geometry_streams_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NO_ASTC_DECODE_MODE,
                    titleId = R.string.renderer_no_astc_decode_mode,
                    descriptionId = R.string.renderer_no_astc_decode_mode_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NO_TEXTURE_RESCALE,
                    titleId = R.string.renderer_no_texture_rescale,
                    descriptionId = R.string.renderer_no_texture_rescale_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NO_VERTEX_COMPACTION,
                    titleId = R.string.renderer_no_vertex_compaction,
                    descriptionId = R.string.renderer_no_vertex_compaction_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NO_GPU_ROBUST_ACCESS,
                    titleId = R.string.renderer_no_gpu_robust_access,
                    descriptionId = R.string.renderer_no_gpu_robust_access_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_UINT_TEXEL_BUFFERS,
                    titleId = R.string.renderer_uint_texel_buffers,
                    descriptionId = R.string.renderer_uint_texel_buffers_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_BCN_TO_ASTC,
                    titleId = R.string.renderer_bcn_to_astc,
                    descriptionId = R.string.renderer_bcn_to_astc_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_AFBC_LAYOUTS,
                    titleId = R.string.renderer_afbc_layouts,
                    descriptionId = R.string.renderer_afbc_layouts_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_LDR_32BPP_PRESENT,
                    titleId = R.string.renderer_ldr_32bpp_present,
                    descriptionId = R.string.renderer_ldr_32bpp_present_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_OPTIMAL_ATTACHMENTS,
                    titleId = R.string.renderer_optimal_attachments,
                    descriptionId = R.string.renderer_optimal_attachments_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_FEEDBACK_LOOP_LAYOUT,
                    titleId = R.string.renderer_feedback_loop_layout,
                    descriptionId = R.string.renderer_feedback_loop_layout_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_NARROW_PASS_BARRIERS,
                    titleId = R.string.renderer_narrow_pass_barriers,
                    descriptionId = R.string.renderer_narrow_pass_barriers_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SKIP_CPU_READBACK,
                    titleId = R.string.skip_cpu_readback,
                    descriptionId = R.string.skip_cpu_readback_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.APPROX_OCCLUSION_QUERIES,
                    titleId = R.string.approx_occlusion_queries,
                    descriptionId = R.string.approx_occlusion_queries_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_DRAW_STATE_CACHE,
                    titleId = R.string.renderer_draw_state_cache,
                    descriptionId = R.string.renderer_draw_state_cache_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_DRAW_BURST,
                    titleId = R.string.renderer_draw_burst,
                    descriptionId = R.string.renderer_draw_burst_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_FLUSH_GOVERNOR,
                    titleId = R.string.renderer_flush_governor,
                    descriptionId = R.string.renderer_flush_governor_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_ADAPTIVE_FRAME_SKIP,
                    titleId = R.string.renderer_adaptive_frame_skip,
                    descriptionId = R.string.renderer_adaptive_frame_skip_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_STATIC_FRAME_SKIP,
                    titleId = R.string.renderer_static_frame_skip,
                    descriptionId = R.string.renderer_static_frame_skip_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_CORE_PINNING,
                    titleId = R.string.renderer_core_pinning,
                    descriptionId = R.string.renderer_core_pinning_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.DMA_ACCURACY,
                    titleId = R.string.dma_accuracy,
                    descriptionId = R.string.dma_accuracy_description,
                    choicesId = R.array.dmaAccuracyNames,
                    valuesId = R.array.dmaAccuracyValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.GPU_FENCE_BEHAVIOR,
                    titleId = R.string.gpu_fence_behavior,
                    descriptionId = R.string.gpu_fence_behavior_description,
                    choicesId = R.array.gpuFenceBehaviorNames,
                    valuesId = R.array.gpuFenceBehaviorValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.FRAME_PACING_MODE,
                    titleId = R.string.frame_pacing_mode,
                    descriptionId = R.string.frame_pacing_mode_description,
                    choicesId = R.array.framePacingModeNames,
                    valuesId = R.array.framePacingModeValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS,
                    titleId = R.string.renderer_asynchronous_shaders,
                    descriptionId = R.string.renderer_asynchronous_shaders_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.FAST_GPU_TIME,
                    titleId = R.string.fast_gpu_time,
                    descriptionId = R.string.fast_gpu_time_description,
                    choicesId = R.array.gpuEntries,
                    valuesId = R.array.gpuValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.GPU_UNSWIZZLE_TEXTURE_SIZE,
                    titleId = R.string.gpu_unswizzle_texture_size,
                    descriptionId = R.string.gpu_unswizzle_texture_size_description,
                    choicesId = R.array.gpuTextureSizeSwizzleEntries,
                    valuesId = R.array.gpuTextureSizeSwizzleValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.GPU_UNSWIZZLE_STREAM_SIZE,
                    titleId = R.string.gpu_unswizzle_stream_size,
                    descriptionId = R.string.gpu_unswizzle_stream_size_description,
                    choicesId = R.array.gpuSwizzleEntries,
                    valuesId = R.array.gpuSwizzleValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.GPU_UNSWIZZLE_CHUNK_SIZE,
                    titleId = R.string.gpu_unswizzle_chunk_size,
                    descriptionId = R.string.gpu_unswizzle_chunk_size_description,
                    choicesId = R.array.gpuSwizzleChunkEntries,
                    valuesId = R.array.gpuSwizzleChunkValues
                )
            )
            put(
                GpuUnswizzleSetting(
                    titleId = R.string.gpu_unswizzle_settings,
                    descriptionId = R.string.gpu_unswizzle_settings_description,
                    textureSizeChoicesId = R.array.gpuTextureSizeSwizzleEntries,
                    textureSizeValuesId = R.array.gpuTextureSizeSwizzleValues,
                    streamSizeChoicesId = R.array.gpuSwizzleEntries,
                    streamSizeValuesId = R.array.gpuSwizzleValues,
                    chunkSizeChoicesId = R.array.gpuSwizzleChunkEntries,
                    chunkSizeValuesId = R.array.gpuSwizzleChunkValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.FAST_CPU_TIME,
                    titleId = R.string.fast_cpu_time,
                    descriptionId = R.string.fast_cpu_time_description,
                    choicesId = R.array.clockNames,
                    valuesId = R.array.clockValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.USE_CUSTOM_CPU_TICKS,
                    titleId = R.string.custom_cpu_ticks,
                    descriptionId = R.string.custom_cpu_ticks_description
                )
            )
            put(
                SpinBoxSetting(
                    IntSetting.CPU_TICKS,
                    titleId = R.string.cpu_ticks,
                    descriptionId = 0,
                    valueHint = R.string.cpu_ticks,
                    min = 77,
                    max = 65535
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SKIP_CPU_INNER_INVALIDATION,
                    titleId = R.string.skip_cpu_inner_invalidation,
                    descriptionId = R.string.skip_cpu_inner_invalidation_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.FIX_BLOOM_EFFECTS,
                    titleId = R.string.fix_bloom_effects,
                    descriptionId = R.string.fix_bloom_effects_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RESCALE_HACK,
                    titleId = R.string.rescale_hack,
                    descriptionId = R.string.rescale_hack_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.EMULATE_BGR565,
                    titleId = R.string.emulate_bgr565,
                    descriptionId = R.string.emulate_bgr565_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.CPUOPT_UNSAFE_HOST_MMU,
                    titleId = R.string.cpuopt_unsafe_host_mmu,
                    descriptionId = R.string.cpuopt_unsafe_host_mmu_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHADOW_COMPARE_BYPASS,
                    titleId = R.string.shadow_compare_bypass,
                    descriptionId = R.string.shadow_compare_bypass_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHADOW_COMPARE_MANUAL_FLIP,
                    titleId = R.string.shadow_compare_manual_flip,
                    descriptionId = R.string.shadow_compare_manual_flip_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.FORCE_STATIC_VERTEX_INPUT,
                    titleId = R.string.force_static_vertex_input,
                    descriptionId = R.string.force_static_vertex_input_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_REACTIVE_FLUSHING,
                    titleId = R.string.renderer_reactive_flushing,
                    descriptionId = R.string.renderer_reactive_flushing_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.MALI_AFRC,
                    titleId = R.string.mali_afrc,
                    descriptionId = R.string.mali_afrc_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.FRAME_GEN,
                    titleId = R.string.frame_gen,
                    descriptionId = R.string.frame_gen_description
                )
            )
            put(
                SliderSetting(
                    IntSetting.FRAME_GEN_MULTIPLIER,
                    titleId = R.string.frame_gen_multiplier,
                    descriptionId = R.string.frame_gen_multiplier_description,
                    min = 2,
                    max = 4,
                    units = "x"
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ASR_JITTER,
                    titleId = R.string.asr_jitter,
                    descriptionId = R.string.asr_jitter_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ASR_MV_REUSE,
                    titleId = R.string.asr_mv_reuse,
                    descriptionId = R.string.asr_mv_reuse_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.NATIVE_GPU_MODE,
                    titleId = R.string.native_gpu_mode,
                    descriptionId = R.string.native_gpu_mode_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.HLE_PERFORMANCE_PRESET,
                    titleId = R.string.hle_performance_preset,
                    descriptionId = R.string.hle_performance_preset_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.FAKE_SYSTEM_APPLETS,
                    titleId = R.string.fake_system_applets,
                    descriptionId = R.string.fake_system_applets_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.NO_WELL,
                    titleId = R.string.no_well,
                    descriptionId = R.string.no_well_description
                )
            )
            val panvkDriver = object : AbstractBooleanSetting {
                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    GpuDriverHelper.isPanVkInstalled()

                override fun setBoolean(value: Boolean) {
                    GpuDriverHelper.setPanVkEnabled(value)
                }

                override val key: String = PANVK_DRIVER
                override val isRuntimeModifiable: Boolean = false
                override val defaultValue: Boolean = false
                override val isSwitchable: Boolean = false
                override val pairedSettingKey: String = ""
                override var global: Boolean = true
                override val isSaveable: Boolean = false

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean(needsGlobal).toString()

                override fun reset() = setBoolean(defaultValue)
            }
            // PanVK builds need a patched vendor driver; hooking one of these packages on an
            // Adreno device (or without the patch) crashes on the first Vulkan instance. Only
            // expose the toggle on Mali hardware.
            if (!GpuDriverHelper.isAdrenoGpu()) {
                put(
                    SwitchSetting(
                        panvkDriver,
                        titleId = R.string.panvk_driver,
                        descriptionId = R.string.panvk_driver_description
                    )
                )
            }
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_BUFFER_HISTORY,
                    titleId = R.string.enable_buffer_history,
                    descriptionId = R.string.enable_buffer_history_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_GPU_BUFFER_READBACK,
                    titleId = R.string.enable_gpu_buffer_readback,
                    descriptionId = R.string.enable_gpu_buffer_readback_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS,
                    titleId = R.string.use_optimized_vertex_buffers,
                    descriptionId = R.string.use_optimized_vertex_buffers_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SYNC_MEMORY_OPERATIONS,
                    titleId = R.string.sync_memory_operations,
                    descriptionId = R.string.sync_memory_operations_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.BUFFER_REORDER_DISABLE,
                    titleId = R.string.buffer_reorder_disable,
                    descriptionId = R.string.buffer_reorder_disable_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.MAX_ANISOTROPY,
                    titleId = R.string.anisotropic_filtering,
                    descriptionId = R.string.anisotropic_filtering_description,
                    choicesId = R.array.anisoEntries,
                    valuesId = R.array.anisoValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.AUDIO_OUTPUT_ENGINE,
                    titleId = R.string.audio_output_engine,
                    choicesId = R.array.outputEngineEntries,
                    valuesId = R.array.outputEngineValues
                )
            )
            put(
                SliderSetting(
                    ByteSetting.AUDIO_VOLUME,
                    titleId = R.string.audio_volume,
                    descriptionId = R.string.audio_volume_description,
                    units = "%"
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.FAST_AUDIO_DSP,
                    titleId = R.string.fast_audio_dsp,
                    descriptionId = R.string.fast_audio_dsp_description
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.RENDERER_BACKEND,
                    titleId = R.string.renderer_api,
                    choicesId = R.array.rendererApiNames,
                    valuesId = R.array.rendererApiValues
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.UI_MOTION_STYLE,
                    titleId = R.string.ui_motion_style,
                    descriptionId = R.string.ui_motion_style_description,
                    choicesId = R.array.uiMotionStyleNames,
                    valuesId = R.array.uiMotionStyleValues
                )
            )
            put(
                SliderSetting(
                    IntSetting.UI_MOTION_SCALE,
                    titleId = R.string.ui_motion_scale,
                    descriptionId = R.string.ui_motion_scale_description,
                    min = 50,
                    max = 200,
                    units = "%"
                )
            )
            put(
                SliderSetting(
                    IntSetting.UI_PRESS_SCALE,
                    titleId = R.string.ui_press_scale,
                    descriptionId = R.string.ui_press_scale_description,
                    min = 90,
                    max = 100,
                    units = "%"
                )
            )
            put(
                SliderSetting(
                    IntSetting.UI_MOTION_BOUNCE,
                    titleId = R.string.ui_motion_bounce,
                    descriptionId = R.string.ui_motion_bounce_description,
                    min = 0,
                    max = 50,
                    units = "%"
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.UI_PRESS_FEEDBACK,
                    titleId = R.string.ui_press_feedback,
                    descriptionId = R.string.ui_press_feedback_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.UI_HAPTIC_FEEDBACK,
                    titleId = R.string.ui_haptic_feedback,
                    descriptionId = R.string.ui_haptic_feedback_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.UI_SOUND_FEEDBACK,
                    titleId = R.string.ui_sound_feedback,
                    descriptionId = R.string.ui_sound_feedback_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.UI_TRANSITION_ANIMATION,
                    titleId = R.string.ui_transition_animation,
                    descriptionId = R.string.ui_transition_animation_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.UI_LAUNCH_SPRING,
                    titleId = R.string.ui_launch_spring,
                    descriptionId = R.string.ui_launch_spring_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.HIDE_GAME_TITLES,
                    titleId = R.string.library_hide_titles,
                    descriptionId = R.string.library_hide_titles_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_UPDATE_CHECKS,
                    titleId = R.string.enable_update_checks,
                    descriptionId = R.string.enable_update_checks_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.SHOW_UPDATE_BUTTON,
                    titleId = R.string.show_update_button,
                    descriptionId = R.string.show_update_button_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_QUICK_SETTINGS,
                    titleId = R.string.enable_quick_settings,
                    descriptionId = R.string.enable_quick_settings_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_FOLDER_BUTTON,
                    titleId = R.string.enable_folder_button,
                    descriptionId = R.string.enable_folder_button_description,
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_QLAUNCH_BUTTON,
                    titleId = R.string.enable_qlaunch_button,
                    descriptionId = R.string.enable_qlaunch_button_description,
                )
            )
            put(
                SingleChoiceSetting(
                    IntSetting.APP_LANGUAGE,
                    titleId = R.string.app_language,
                    descriptionId = R.string.app_language_description,
                    choicesId = R.array.appLanguageNames,
                    valuesId = R.array.appLanguageValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_DEBUG,
                    titleId = R.string.renderer_debug,
                    descriptionId = R.string.renderer_debug_description
                )
            )
            // BCn texture patching debug override
            put(
                SwitchSetting(
                    BooleanSetting.RENDERER_PATCH_OLD_QCOM_DRIVERS,
                    titleId = R.string.patch_old_qcom_drivers,
                    descriptionId = R.string.patch_old_qcom_drivers_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.USE_AUTO_STUB,
                    titleId = R.string.use_auto_stub,
                    descriptionId = R.string.use_auto_stub_description
                )
            )
            put(
                SpinBoxSetting(
                    ShortSetting.DEBUG_KNOBS,
                    titleId = R.string.debug_knobs,
                    descriptionId = R.string.debug_knobs_description,
                    valueHint = R.string.debug_knobs_hint,
                    min = 0,
                    max = 65535
                )
            )

            // GPU Logging settings
            put(
                SingleChoiceSetting(
                    ByteSetting.GPU_LOG_LEVEL,
                    titleId = R.string.gpu_log_level,
                    descriptionId = R.string.gpu_log_level_description,
                    choicesId = R.array.gpuLogLevelEntries,
                    valuesId = R.array.gpuLogLevelValues
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.GPU_LOG_VULKAN_CALLS,
                    titleId = R.string.gpu_log_vulkan_calls,
                    descriptionId = R.string.gpu_log_vulkan_calls_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.DUMP_GUEST_SHADERS,
                    titleId = R.string.dump_guest_shaders,
                    descriptionId = R.string.dump_guest_shaders_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.GPU_LOG_SHADER_DUMPS,
                    titleId = R.string.gpu_log_shader_dumps,
                    descriptionId = R.string.gpu_log_shader_dumps_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.DUMP_MACROS,
                    titleId = R.string.dump_macros,
                    descriptionId = R.string.dump_macros_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.GPU_LOG_MEMORY_TRACKING,
                    titleId = R.string.gpu_log_memory_tracking,
                    descriptionId = R.string.gpu_log_memory_tracking_description
                )
            )
            put(
                SwitchSetting(
                    BooleanSetting.GPU_LOG_DRIVER_DEBUG,
                    titleId = R.string.gpu_log_driver_debug,
                    descriptionId = R.string.gpu_log_driver_debug_description
                )
            )
            put(
                SpinBoxSetting(
                    IntSetting.GPU_LOG_RING_BUFFER_SIZE,
                    titleId = R.string.gpu_log_ring_buffer_size,
                    descriptionId = R.string.gpu_log_ring_buffer_size_description,
                    valueHint = R.string.gpu_log_ring_buffer_size_hint,
                    min = 64,
                    max = 4096
                )
            )

            val fastmem = object : AbstractBooleanSetting {
                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    BooleanSetting.FASTMEM.getBoolean() &&
                        BooleanSetting.FASTMEM_EXCLUSIVES.getBoolean()

                override fun setBoolean(value: Boolean) {
                    BooleanSetting.FASTMEM.setBoolean(value)
                    BooleanSetting.FASTMEM_EXCLUSIVES.setBoolean(value)
                }

                override val key: String = FASTMEM_COMBINED
                override val isRuntimeModifiable: Boolean = false
                override val defaultValue: Boolean = true
                override val isSwitchable: Boolean = true
                override val pairedSettingKey: String = ""
                override var global: Boolean
                    get() {
                        return BooleanSetting.FASTMEM.global &&
                            BooleanSetting.FASTMEM_EXCLUSIVES.global
                    }
                    set(value) {
                        BooleanSetting.FASTMEM.global = value
                        BooleanSetting.FASTMEM_EXCLUSIVES.global = value
                    }

                override val isSaveable = true

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean().toString()

                override fun reset() = setBoolean(defaultValue)
            }
            put(SwitchSetting(fastmem, R.string.fastmem))

            val deadPerformance = object : AbstractBooleanSetting {
                override fun getBoolean(needsGlobal: Boolean): Boolean =
                    BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS.getBoolean() &&
                        BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS.getBoolean()

                override fun setBoolean(value: Boolean) {
                    BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS.setBoolean(value)
                    BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS.setBoolean(value)
                }

                override val key: String = DEAD_PERFORMANCE_COMBINED
                override val isRuntimeModifiable: Boolean = false
                override val defaultValue: Boolean = true
                override val isSwitchable: Boolean = true
                override val pairedSettingKey: String = ""
                override var global: Boolean
                    get() {
                        return BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS.global &&
                            BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS.global
                    }
                    set(value) {
                        BooleanSetting.RENDERER_ASYNCHRONOUS_SHADERS.global = value
                        BooleanSetting.USE_OPTIMIZED_VERTEX_BUFFERS.global = value
                    }

                override val isSaveable = true

                override fun getValueAsString(needsGlobal: Boolean): String =
                    getBoolean().toString()

                override fun reset() = setBoolean(defaultValue)
            }
            put(
                SwitchSetting(
                    deadPerformance,
                    titleId = R.string.dead_performance,
                    descriptionId = R.string.dead_performance_description
                )
            )

            // Applet Settings
            put(
                SingleChoiceSetting(
                    IntSetting.SWKBD_APPLET,
                    titleId = R.string.swkbd_applet,
                    choicesId = R.array.appletEntries,
                    valuesId = R.array.appletValues
                )
            )

            put(
                SwitchSetting(
                    BooleanSetting.AIRPLANE_MODE,
                    titleId = R.string.airplane_mode,
                    descriptionId = R.string.airplane_mode_description
                )
            )

            put(
                SwitchSetting(
                    BooleanSetting.ENABLE_OVERLAY,
                    titleId = R.string.enable_overlay,
                    descriptionId = R.string.enable_overlay_description
                )
            )
        }
    }
}
