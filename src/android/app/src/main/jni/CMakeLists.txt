# SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
# SPDX-License-Identifier: GPL-3.0-or-later

# SPDX-FileCopyrightText: 2023 yuzu Emulator Project
# SPDX-License-Identifier: GPL-3.0-or-later

add_library(yuzu-android SHARED
    emu_window/emu_window.cpp
    emu_window/emu_window.h
    native.cpp
    native.h
    native_config.cpp
    native_freedreno.cpp
    android_settings.cpp
    recomp_loader.cpp
    recomp_loader.h
    game_metadata.cpp
    native_log.cpp
    android_config.cpp
    android_config.h
    native_input.cpp
)

# The Android JNI lookup uses exported Java_* symbols. Keep them visible even
# when the release build enables hidden visibility for the rest of the library.
set_source_files_properties(
    native.cpp
    native_config.cpp
    game_metadata.cpp
    native_log.cpp
    native_input.cpp
    PROPERTIES COMPILE_OPTIONS "-fvisibility=default"
)

set_property(TARGET yuzu-android PROPERTY IMPORTED_LOCATION ${FFmpeg_LIBRARY_DIR})

target_link_libraries(yuzu-android PRIVATE audio_core common core input_common frontend_common video_core)
target_link_libraries(yuzu-android PRIVATE android camera2ndk EGL glad jnigraphics log)
# mimalloc allocator override (YUZU_ENABLE_MIMALLOC, OptimizedRelease): the static override
# library's malloc/new replace Bionic's for the whole shared object.
if (TARGET mimalloc)
    target_link_libraries(yuzu-android PRIVATE mimalloc)
    # Lets native.cpp tune the allocator for emulation (large OS pages, purge delay) through the
    # mimalloc option API; the header is only available when the override is actually built.
    target_compile_definitions(yuzu-android PRIVATE SAKURA_USE_MIMALLOC=1)
endif()
if (ARCHITECTURE_arm64)
    target_link_libraries(yuzu-android PRIVATE adrenotools)
endif()

target_link_libraries(yuzu-android PRIVATE ${FFmpeg_LIBRARIES} OpenSSL::SSL cpp-jwt::cpp-jwt)
if (ENABLE_UPDATE_CHECKER)
    target_compile_definitions(yuzu-android PUBLIC ENABLE_UPDATE_CHECKER)
endif()

set(CPACK_PACKAGE_EXECUTABLES ${CPACK_PACKAGE_EXECUTABLES} yuzu-android)

target_link_options(yuzu-android PRIVATE "-Wl,-Bsymbolic")
