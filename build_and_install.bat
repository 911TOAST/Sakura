@echo off
setlocal EnableExtensions

rem Builds the signed Optimized Release APK and installs it over adb.
rem The build step expects a JDK 17+, Android SDK/NDK, initialized submodules and the signing
rem files referenced by build_signed_apks.bat. For a debug build use:
rem   src\android\gradlew.bat -p src\android :app:assembleOptimizedDebug
rem and then: install_apk.bat src\android\app\build\outputs\apk\optimized\debug\app-optimized-debug.apk

set "ROOT=%~dp0"
call "%ROOT%build_signed_apks.bat"
if errorlevel 1 (
    echo.
    echo Build failed; not installing.
    exit /b 1
)

call "%ROOT%install_apk.bat" "%ROOT%artifacts\Sakura-optimized-release.apk"
exit /b %ERRORLEVEL%
