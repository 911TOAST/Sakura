#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright 2026 Sakura contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Regression invariants for STABILITY_REPORT DB-12..DB-21 (Android lifecycle).

Static source checks (no Android SDK build available in the audit
environment). Each check fails on the pre-fix code shape described in
STABILITY_REPORT.md.
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
BASE = ROOT / "src/android/app/src/main"
failures = []


def check(name, ok):
    print(f"{'OK  ' if ok else 'FAIL'} {name}")
    if not ok:
        failures.append(name)


def read(rel):
    return (BASE / rel).read_text()


native = read("jni/native.cpp")
check("DB-13 inline keyboard null-checked x2",
      native.count("if (auto* keyboard = EmulationSession::GetInstance().SoftwareKeyboard())") == 2
      and "SoftwareKeyboard()->SubmitInlineKeyboard" not in native)
check("DB-12 double run() rejected natively",
      "NativeLibrary.run ignored: emulation already running" in native)
pause = native[native.index("void EmulationSession::PauseEmulation()"):]
pause = pause[:pause.index("void EmulationSession::RunEmulation()")]
halt = pause[pause.index("void EmulationSession::HaltEmulation()"):]
check("DB-15 pause/unpause/halt atomic fast-path before lock",
      pause.count("if (!m_is_running.load())") >= 2
      and "m_is_running = false;\n    m_cv.notify_one();\n    std::scoped_lock lock(m_mutex);" in halt)

fragment = read("java/org/yuzu/yuzu_emu/fragments/EmulationFragment.kt")
cp = fragment[fragment.index("fun changeProgram(programIndex: Int)"):]
cp = cp[:cp.index("// Surface callbacks")]
check("DB-14 changeProgram joins off the caller thread",
      "NativeEmulationRestart" in cp and "oldThread?.join()" in cp
      and "emulationThread.join()" not in cp)

activity = read("java/org/yuzu/yuzu_emu/activities/EmulationActivity.kt")
destroy = activity[activity.index("override fun onDestroy() {"):]
destroy = destroy[:destroy.index("override fun onUserLeaveHint()")]
check("DB-18 PiP receiver unregistered in onDestroy",
      "unregisterReceiver(pictureInPictureReceiver)" in destroy)
svc = activity[activity.index("fun stopForegroundService(activity: Activity)"):]
svc = svc[:svc.index("\n    }", svc.index("runCatching"))]
check("DB-21 stopForegroundService guarded",
      "runCatching { activity.startForegroundService(startIntent) }" in svc)

nfc = read("java/org/yuzu/yuzu_emu/utils/NfcReader.kt")
check("DB-16 NFC read contained and connection closed",
      "amiibo.use {" in nfc and "catch (e: Exception)" in nfc)

kb = read("java/org/yuzu/yuzu_emu/applets/keyboard/SoftwareKeyboard.kt")
check("DB-17 keyboard applet null-safe + bounded wait",
      "dataLock.wait(30000)" in kb and "insets!!" not in kb
      and "emulationActivity!!" not in kb and "sEmulationActivity.get()!!" not in kb)

settings = read("java/org/yuzu/yuzu_emu/features/settings/ui/SettingsActivity.kt")
check("DB-19 settings reset tolerates missing file",
      "settingsFile.exists() && !settingsFile.delete()" in settings)

dirinit = read("java/org/yuzu/yuzu_emu/utils/DirectoryInitialization.kt")
check("DB-20 external files dir falls back instead of !!",
      "?: YuzuApplication.appContext.filesDir" in dirinit
      and "getExternalFilesDir(null)!!" not in dirinit)

gf = read("java/org/yuzu/yuzu_emu/fragments/GameFoldersFragment.kt")
check("DB-21 GameFolders SAF guarded + state-saved show guard",
      gf.count("runCatching {\n            requireContext()") == 2
      and "if (!isStateSaved)" in gf)

main = read("java/org/yuzu/yuzu_emu/ui/main/MainActivity.kt")
check("DB-21 MainActivity SAF guarded",
      main.count("runCatching {\n            contentResolver.takePersistableUriPermission") == 2)

inst = read("java/org/yuzu/yuzu_emu/utils/InstallableActions.kt")
check("DB-21 InstallableActions SAF guarded",
      "runCatching {\n            activity.contentResolver.takePersistableUriPermission" in inst)

print()
if failures:
    print(f"check_android_lifecycle: FAIL ({len(failures)} invariant(s))")
    sys.exit(1)
print("check_android_lifecycle: PASS")
