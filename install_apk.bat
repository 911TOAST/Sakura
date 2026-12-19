@echo off
setlocal EnableExtensions EnableDelayedExpansion

rem Installs the newest built Sakura APK over adb (replace + allow downgrade).
rem Usage:
rem   install_apk.bat                 -> picks the newest APK in artifacts\ or Gradle outputs
rem   install_apk.bat path\to\app.apk -> installs that APK
rem Set ANDROID_SERIAL=<serial> when more than one device is connected.
rem Set ADB_INSTALL_ARGS=--fastdeploy to pass extra flags to "adb install".

set "ROOT=%~dp0"
set "APK="
if not "%~1"=="" (
    if exist "%~f1" (
        set "APK=%~f1"
    ) else (
        echo ERROR: APK not found: %~1
        exit /b 1
    )
)

rem Locate adb: PATH first, then SDK/standalone locations.
set "ADB="
where adb >nul 2>nul
if not errorlevel 1 set "ADB=adb"
if not defined ADB if exist "%ROOT%..\platform-tools\adb.exe" set "ADB=%ROOT%..\platform-tools\adb.exe"
if not defined ADB if defined ANDROID_HOME if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if not defined ADB if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB if exist "C:\platform-tools\adb.exe" set "ADB=C:\platform-tools\adb.exe"
if not defined ADB (
    echo ERROR: adb.exe was not found. Install Android platform-tools or add adb to PATH.
    exit /b 1
)

rem Find the newest built APK when no path was given.
if not defined APK (
    for /f "usebackq delims=" %%F in (`powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-ChildItem -LiteralPath '%ROOT%artifacts','%ROOT%src\android\app\build\outputs\apk' -Filter *.apk -Recurse -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName"`) do set "APK=%%F"
)
if not defined APK (
    echo ERROR: No APK found under artifacts\ or src\android\app\build\outputs\apk\.
    echo Build one first with build_signed_apks.bat, or pass an APK path to this script.
    exit /b 1
)
if not exist "!APK!" (
    echo ERROR: APK not found: !APK!
    exit /b 1
)

rem Pick the device. adb hard-errors on multiple devices unless one is selected.
if defined ANDROID_SERIAL (
    set "SELECTED=!ANDROID_SERIAL!"
) else (
    set "COUNT=0"
    set "SINGLE="
    for /f "skip=1 tokens=1,2" %%A in ('"%ADB%" devices 2^>nul') do (
        if "%%B"=="device" (
            set /a COUNT+=1
            set "SINGLE=%%A"
        )
    )
    if "!COUNT!"=="0" (
        echo ERROR: No Android device or emulator is connected.
        "%ADB%" devices
        exit /b 1
    )
    if !COUNT! GTR 1 (
        echo ERROR: Multiple devices are connected. Set ANDROID_SERIAL to the target serial:
        "%ADB%" devices
        exit /b 1
    )
    set "SELECTED=!SINGLE!"
)

echo Installing:
echo   APK:    !APK!
echo   Device: !SELECTED!
"%ADB%" -s "!SELECTED!" install -r -d -t !ADB_INSTALL_ARGS! "!APK!"
if errorlevel 1 (
    echo.
    echo Install failed. If the app is already installed with a different signing key,
    echo uninstall the old package once, then run this script again.
    exit /b 1
)

echo Installed successfully on !SELECTED!.
endlocal
exit /b 0
