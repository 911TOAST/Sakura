// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2023 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#include <vector>

#include <android/native_window_jni.h>
#include "common/android/applets/software_keyboard.h"
#include "core/core.h"
#include "core/file_sys/registered_cache.h"
#include "core/hle/service/acc/profile_manager.h"
#include "core/perf_stats.h"
#include "frontend_common/content_manager.h"
#include "jni/emu_window/emu_window.h"
#include "video_core/rasterizer_interface.h"

#pragma once

class EmulationSession final {
public:
    explicit EmulationSession();
    ~EmulationSession() = default;

    static EmulationSession& GetInstance();
    const Core::System& System() const;
    Core::System& System();
    FileSys::ManualContentProvider* GetContentProvider();
    InputCommon::InputSubsystem& GetInputSubsystem();

    const EmuWindow_Android& Window() const;
    EmuWindow_Android& Window();
    /// Non-owning pointer to the live EmuWindow, or nullptr. Unlike Window() this never
    /// dereferences a null window; callers must not retain the pointer across a shutdown.
    EmuWindow_Android* WindowPtr() const;
    bool HasWindow() const;
    ANativeWindow* NativeWindow() const;
    void SetNativeWindow(ANativeWindow* native_window);
    void SurfaceChanged();
    /// The SurfaceView was destroyed: tell the EmuWindow there is no surface any more and
    /// retire (do not immediately release) the native window. See SetNativeWindow.
    void SurfaceDestroyed();
    void OnTouchPressed(int id, float x, float y);
    void OnTouchMoved(int id, float x, float y);
    void OnTouchReleased(int id);

    void InitializeGpuDriver(const std::string& hook_lib_dir, const std::string& custom_driver_dir,
                             const std::string& custom_driver_name,
                             const std::string& file_redirect_dir);

    /// Handle for the Vulkan loader currently in use (system driver or injected custom driver).
    const std::shared_ptr<Common::DynamicLibrary>& DriverLibrary() const {
        return m_vulkan_library;
    }

    bool IsRunning() const;
    bool IsPaused() const;
    void PauseEmulation();
    void UnPauseEmulation();
    void HaltEmulation();
    void RunEmulation();
    void ShutdownEmulation();

    const Core::PerfStatsResults& PerfStats();
    int ShadersBuilding();
    int ShadersBuilt();
    void ConfigureFilesystemProvider(const std::string& filepath);
    void ConfigureFilesystemProviderFromGameFolder(const std::string& filepath);
    void InitializeSystem(bool reload);
    void SetAppletId(int applet_id);
    Core::SystemResultStatus InitializeEmulation(const std::string& filepath,
                                                 const std::size_t program_index,
                                                 const bool frontend_initiated);

    Common::Android::SoftwareKeyboard::AndroidKeyboard* SoftwareKeyboard();

    static void OnEmulationStarted();

    static u64 GetProgramId(JNIEnv* env, jstring jprogramId);

private:
    // Retires a replaced/destroyed native window. The caller must hold m_surface_mutex.
    // A live VkSurfaceKHR may still reference the window, so the ANativeWindow reference is
    // only dropped once the renderer is gone (ShutdownEmulation / next InitializeEmulation).
    void RetireNativeWindowLocked(ANativeWindow* native_window);
    void ReleaseRetiredNativeWindowsLocked();

    static void LoadDiskCacheProgress(VideoCore::LoadCallbackStage stage, int progress, int max);
    static void OnEmulationStopped(Core::SystemResultStatus result);
    static void ChangeProgram(std::size_t program_index);

private:
    // Window management. m_native_window / m_retired_native_windows / m_window creation and
    // reset are serialized by m_surface_mutex. Lock ordering: m_mutex -> m_surface_mutex.
    std::unique_ptr<EmuWindow_Android> m_window;
    ANativeWindow* m_native_window{};
    std::vector<ANativeWindow*> m_retired_native_windows;
    mutable std::mutex m_surface_mutex;

    // Core emulation
    Core::System m_system;
    InputCommon::InputSubsystem m_input_subsystem;
    Core::PerfStatsResults m_perf_stats{};
    int m_shaders_building{0};
    std::shared_ptr<FileSys::VfsFilesystem> m_vfs;
    std::string m_filepath;
    Core::SystemResultStatus m_load_result{Core::SystemResultStatus::ErrorNotInitialized};
    std::atomic<bool> m_is_running = false;
    std::atomic<bool> m_is_paused = false;
    Common::Android::SoftwareKeyboard::AndroidKeyboard* m_software_keyboard{};
    std::unique_ptr<FileSys::ManualContentProvider> m_manual_provider;
    int m_applet_id{1};

    // GPU driver parameters
    std::shared_ptr<Common::DynamicLibrary> m_vulkan_library;

    // Synchronization
    std::condition_variable_any m_cv;
    mutable std::mutex m_mutex;

    // Program index for next boot
    std::atomic<s32> m_next_program_index = -1;
};
