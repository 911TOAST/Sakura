// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: 2023 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

package org.yuzu.yuzu_emu

import org.yuzu.yuzu_emu.utils.SakuraDialogs

import android.content.DialogInterface
import android.net.Uri
import android.text.Html
import android.text.method.LinkMovementMethod
import android.view.Surface
import android.view.View
import android.widget.TextView
import androidx.annotation.Keep
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.lang.ref.WeakReference
import org.yuzu.yuzu_emu.activities.EmulationActivity
import org.yuzu.yuzu_emu.fragments.CoreErrorDialogFragment
import org.yuzu.yuzu_emu.utils.DocumentsTree
import org.yuzu.yuzu_emu.utils.FileUtil
import org.yuzu.yuzu_emu.utils.Log
import org.yuzu.yuzu_emu.model.InstallResult
import org.yuzu.yuzu_emu.model.Patch
import org.yuzu.yuzu_emu.model.GameVerificationResult
import org.yuzu.yuzu_emu.network.NetPlayManager
import org.yuzu.yuzu_emu.applets.web.WebBrowser

/**
 * Class which contains methods that interact
 * with the native side of the Yuzu code.
 */
object NativeLibrary {
    @Keep
    data class UpdateResult(
        var tag: String = "",
        var title: String = "",
        var body: String = "",
        var url: String = "",
        var assets: MutableList<String> = mutableListOf()
    ) {
        fun addAsset(asset: String) {
            assets.add(asset)
        }
    }

    // Read from the emulation thread (started/stopped callbacks) while written on the
    // main thread: without @Volatile the native thread can keep seeing a stale (or
    // already-destroyed) activity indefinitely.
    @Volatile
    @JvmField
    var sEmulationActivity = WeakReference<EmulationActivity?>(null)

    init {
        try {
            System.loadLibrary("yuzu-android")
        } catch (ex: UnsatisfiedLinkError) {
            error("[NativeLibrary] $ex")
        }
    }

    // These entry points are invoked from native code on arbitrary threads. A null path or
    // an uninitialized documents tree must degrade to the "missing" result the native side
    // already handles, not throw a Kotlin NPE into a pending JNI exception.

    @Keep
    @JvmStatic
    fun openContentUri(path: String?, openmode: String?): Int {
        if (path == null) return -1
        return if (DocumentsTree.isNativePath(path)) {
            YuzuApplication.documentsTree?.openContentUri(path, openmode) ?: -1
        } else {
            FileUtil.openContentUri(path, openmode)
        }
    }

    @Keep
    @JvmStatic
    fun getSize(path: String?): Long {
        if (path == null) return -1L
        return if (DocumentsTree.isNativePath(path)) {
            YuzuApplication.documentsTree?.getFileSize(path) ?: -1L
        } else {
            FileUtil.getFileSize(path)
        }
    }

    @Keep
    @JvmStatic
    fun exists(path: String?): Boolean {
        if (path == null) return false
        return if (DocumentsTree.isNativePath(path)) {
            YuzuApplication.documentsTree?.exists(path) ?: false
        } else {
            FileUtil.exists(path, suppressLog = true)
        }
    }

    @Keep
    @JvmStatic
    fun isDirectory(path: String?): Boolean {
        if (path == null) return false
        return if (DocumentsTree.isNativePath(path)) {
            YuzuApplication.documentsTree?.isDirectory(path) ?: false
        } else {
            FileUtil.isDirectory(path)
        }
    }

    @Keep
    @JvmStatic
    fun getParentDirectory(path: String): String =
        if (DocumentsTree.isNativePath(path)) {
            YuzuApplication.documentsTree?.getParentDirectory(path) ?: path
        } else {
            path
        }

    @Keep
    @JvmStatic
    fun getFilename(path: String): String =
        if (DocumentsTree.isNativePath(path)) {
            YuzuApplication.documentsTree?.getFilename(path) ?: path.substringAfterLast('/')
        } else {
            FileUtil.getFilename(Uri.parse(path))
        }

    @Keep
    @JvmStatic
    fun copyFileToStorage(source: String, destdir: String): Boolean {
        return FileUtil.copyUriToInternalStorage(
            source.toUri(),
            destdir
        ) != null
    }

    @Keep
    @JvmStatic
    fun getFileExtension(source: String): String {
        return FileUtil.getExtension(source.toUri())
    }

    external fun setAppDirectory(directory: String)

    /**
     * Installs a nsp or xci file to nand
     * @param filename String representation of file uri
     * @return int representation of [InstallResult]
     */
    external fun installFileToNand(
        filename: String,
        callback: (max: Long, progress: Long) -> Boolean
    ): Int

    external fun doesUpdateMatchProgram(programId: String, updatePath: String): Boolean

    external fun initializeGpuDriver(
        hookLibDir: String?,
        customDriverDir: String?,
        customDriverName: String?,
        fileRedirectDir: String?
    )

    external fun setVulkanLayers(layers: String)

    external fun getAvailableVulkanLayers(): Array<String>

    external fun reloadKeys(): Boolean

    external fun initializeSystem(reload: Boolean)

    /**
     * Begins emulation.
     */
    external fun run(path: String?, programIndex: Int, frontendInitiated: Boolean)

    // Surface Handling
    external fun surfaceChanged(surf: Surface?)

    external fun surfaceDestroyed()

    external fun getAppletCaptureBuffer(): ByteArray
    external fun getAppletCaptureWidth(): Int
    external fun getAppletCaptureHeight(): Int

    /**
     * Unpauses emulation from a paused state.
     */
    external fun unpauseEmulation()

    /**
     * Pauses emulation.
     */
    external fun pauseEmulation()

    /**
     * Stops emulation.
     */
    external fun stopEmulation()

    /**
     * Returns true if emulation is running (or is paused).
     */
    external fun isRunning(): Boolean

    /**
     * Returns true if emulation is paused.
     */
    external fun isPaused(): Boolean

    /**
     * Returns the performance stats for the current game
     */
    external fun getPerfStats(): DoubleArray

    external fun getAsrStats(): FloatArray

    external fun getSkipStats(): LongArray

    /**
     * Frametime mean in ms, the emulation speed ratio, and shaders still building.
     * Does not reset the counters, unlike [getPerfStats].
     */
    external fun peekPerfStats(): DoubleArray

    /**
     * Most recent frametimes in milliseconds, oldest first.
     */
    external fun getFrametimeHistory(limit: Int): DoubleArray

    /**
     * Returns the number of shaders being built
     */
    external fun getShadersBuilding(): Int

    external fun getShadersBuilt(): Int

    external fun getFrametimeLow(limit: Int): Double

    external fun fillFrametimeHistory(buf: DoubleArray): Int

    /**
     * Returns the current CPU backend.
     */
    external fun getCpuBackend(): String

    /**
     * Returns the current GPU Driver.
     */
    external fun getGpuDriver(): String

    external fun applySettings()

    external fun logSettings()

    external fun getDebugKnobAt(index: Int): Boolean

    /**
     * Set the current speed limit to the configured turbo speed.
     */
    external fun setTurboSpeedLimit(enabled: Boolean)

    /**
     * Set the current speed limit to the configured slow speed.
     */
    external fun setSlowSpeedLimit(enabled: Boolean)

    /**
     * Set the current speed limit to the configured standard speed.
     */
    external fun setStandardSpeedLimit(enabled: Boolean)

    external fun isTurboMode(): Boolean
    external fun isSlowMode(): Boolean

    /**
     * Returns Vulkan driver version / API version / GPU model
     */
    external fun getVulkanDriverVersion(): String
    external fun getVulkanApiVersion(): String
    external fun getGpuModel(): String
    external fun getGpuId(): String

    /**
     * Returns a summary of detailed information about the CPU.
     */
    external fun getCpuSummary(): String

    /**
     * Checks for available updates.
     */
    external fun checkForUpdate(): UpdateResult?

    /**
     * Returns whether the update checker is enabled through CMAKE options.
     */
    external fun isUpdateCheckerEnabled(): Boolean

    /**
     * Returns whether or not this is a nightly build.
     */
    external fun isNightlyBuild(): Boolean

    /**
     * Returns the build version generated by CMake (BUILD_VERSION).
     */
    external fun getBuildVersion(): String

    enum class CoreError {
        ErrorSystemFiles,
        ErrorSavestate,
        ErrorUnknown
    }

    /**
     *  playtime tracking
     */
    external fun playTimeManagerInit()
    external fun playTimeManagerStart()
    external fun playTimeManagerStop()
    external fun playTimeManagerGetPlayTime(programId: String): Long
    external fun playTimeManagerGetCurrentTitleId(): Long
    external fun playTimeManagerResetProgramPlayTime(programId: String)
    external fun playTimeManagerSetPlayTime(programId: String, playTimeSeconds: Long)

    var coreErrorAlertResult = false

    /**
     * Set (under [coreErrorAlertLock] by the dialog, or by the UI-thread poster when the
     * dialog cannot be shown) once the waiting native thread may return. Checked in a loop
     * so a notify that races the wait, or a spurious wakeup, can neither hang nor release
     * the emulation thread early.
     */
    @Volatile
    var coreErrorAlertDone = false
    val coreErrorAlertLock = Object()

    private fun onCoreErrorImpl(title: String, message: String) {
        val emulationActivity = sEmulationActivity.get()
        if (emulationActivity == null) {
            Log.error("[NativeLibrary] EmulationActivity not present")
            return
        }

        val fragment = CoreErrorDialogFragment.newInstance(title, message)
        fragment.show(emulationActivity.supportFragmentManager, "coreError")
    }

    /**
     * Handles a core error.
     *
     * @return true: continue; false: abort
     */
    fun onCoreError(error: CoreError?, details: String): Boolean {
        val emulationActivity = sEmulationActivity.get()
        if (emulationActivity == null) {
            Log.error("[NativeLibrary] EmulationActivity not present")
            return false
        }

        val title: String
        val message: String
        when (error) {
            CoreError.ErrorSystemFiles -> {
                title = emulationActivity.getString(R.string.system_archive_not_found)
                message = emulationActivity.getString(
                    R.string.system_archive_not_found_message,
                    details.ifEmpty { emulationActivity.getString(R.string.system_archive_general) }
                )
            }

            CoreError.ErrorSavestate -> {
                title = emulationActivity.getString(R.string.save_load_error)
                message = details
            }

            CoreError.ErrorUnknown -> {
                title = emulationActivity.getString(R.string.fatal_error)
                message = emulationActivity.getString(R.string.fatal_error_message)
            }

            else -> {
                return true
            }
        }

        if (emulationActivity.isFinishing || emulationActivity.isDestroyed) {
            Log.error("[NativeLibrary] EmulationActivity finishing, cannot show core error")
            return false
        }

        // Reset the completion flag before posting, so a fast dismiss/show-failure cannot
        // notify before the wait below starts (the old code could then wait forever).
        synchronized(coreErrorAlertLock) {
            coreErrorAlertResult = false
            coreErrorAlertDone = false
        }

        // Show the AlertDialog on the main thread. If it cannot be shown (activity gone,
        // state already saved, fragment commit failure) complete the request as "abort"
        // instead of leaving the native thread blocked on a dialog that will never exist.
        emulationActivity.runOnUiThread {
            val shown = try {
                if (!emulationActivity.isFinishing && !emulationActivity.isDestroyed &&
                    !emulationActivity.supportFragmentManager.isStateSaved
                ) {
                    onCoreErrorImpl(title, message)
                    true
                } else {
                    false
                }
            } catch (t: Throwable) {
                Log.error("[NativeLibrary] Failed to show core error dialog: ${t.message}")
                false
            }
            if (!shown) {
                synchronized(coreErrorAlertLock) {
                    coreErrorAlertResult = false
                    coreErrorAlertDone = true
                    coreErrorAlertLock.notifyAll()
                }
            }
        }

        // Wait until the dialog completes the request, tolerating spurious wakeups.
        synchronized(coreErrorAlertLock) {
            while (!coreErrorAlertDone) {
                try {
                    coreErrorAlertLock.wait()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    Log.error("[NativeLibrary] Interrupted waiting for core error dialog")
                    return false
                }
            }
        }

        return coreErrorAlertResult
    }

    @Keep
    @JvmStatic
    fun addNetPlayMessage(type: Int, message: String) {
        val emulationActivity = sEmulationActivity.get()
        if (emulationActivity != null) {
            emulationActivity.addNetPlayMessages(type, message)
        } else {
            NetPlayManager.addNetPlayMessage(type, message)
        }
    }

    @Keep
    @JvmStatic
    fun clearChat() {
        NetPlayManager.clearChat()
    }

    external fun initMultiplayer()

    @Keep
    @JvmStatic
    fun exitEmulationActivity(resultCode: Int) {
        val Success = 0
        val ErrorNotInitialized = 1
        val ErrorGetLoader = 2
        val ErrorSystemFiles = 3
        val ErrorSharedFont = 4
        val ErrorVideoCore = 5
        val ErrorUnknown = 6
        val ErrorLoader = 7

        val captionId: Int
        var descriptionId: Int
        when (resultCode) {
            ErrorVideoCore -> {
                captionId = R.string.loader_error_video_core
                descriptionId = R.string.loader_error_video_core_description
            }

            else -> {
                captionId = R.string.loader_error_encrypted
                descriptionId = R.string.loader_error_encrypted_roms_description
                if (!reloadKeys()) {
                    descriptionId = R.string.loader_error_encrypted_keys_description
                }
            }
        }

        val emulationActivity = sEmulationActivity.get()
        if (emulationActivity == null) {
            Log.warning("[NativeLibrary] EmulationActivity is null, can't exit.")
            return
        }

        // exitEmulationActivity is called from the emulation thread; everything that touches
        // the UI (including the dialog builder, which reads the activity theme) must run on
        // the UI thread, and a finishing activity must not be resurrected with a dialog.
        emulationActivity.runOnUiThread {
            if (emulationActivity.isFinishing || emulationActivity.isDestroyed) {
                Log.warning("[NativeLibrary] EmulationActivity finishing, skipping error dialog.")
                return@runOnUiThread
            }
            try {
                val alert = SakuraDialogs.builder(emulationActivity)
                    .setTitle(captionId)
                    .setMessage(
                        Html.fromHtml(
                            emulationActivity.getString(descriptionId),
                            Html.FROM_HTML_MODE_LEGACY
                        )
                    )
                    .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
                        emulationActivity.finish()
                    }
                    .setOnDismissListener { emulationActivity.finish() }
                    .create()
                alert.show()
                alert.findViewById<TextView>(android.R.id.message)?.movementMethod =
                    LinkMovementMethod.getInstance()
            } catch (t: Throwable) {
                Log.error("[NativeLibrary] Failed to show exit dialog: ${t.message}")
                emulationActivity.finish()
            }
        }
    }

    fun setEmulationActivity(emulationActivity: EmulationActivity?) {
        Log.debug("[NativeLibrary] Registering EmulationActivity.")
        sEmulationActivity = WeakReference(emulationActivity)
    }

    fun clearEmulationActivity() {
        Log.debug("[NativeLibrary] Unregistering EmulationActivity.")
        sEmulationActivity.clear()
    }

    /**
     * Clears the registration only if it still points at [emulationActivity]. On recreation
     * the new fragment registers before the old one detaches; the unconditional clear used
     * to wipe the new activity's registration, losing started/stopped callbacks.
     */
    fun clearEmulationActivity(emulationActivity: EmulationActivity?) {
        if (emulationActivity == null || sEmulationActivity.get() === emulationActivity) {
            clearEmulationActivity()
        }
    }

    @Keep
    @JvmStatic
    fun onEmulationStarted() {
        val emulationActivity = sEmulationActivity.get() ?: run {
            Log.warning("[NativeLibrary] EmulationActivity is null, can't notify start.")
            return
        }
        emulationActivity.onEmulationStarted()
    }

    @Keep
    @JvmStatic
    fun onEmulationStopped(status: Int) {
        val emulationActivity = sEmulationActivity.get() ?: run {
            Log.warning("[NativeLibrary] EmulationActivity is null, can't notify stop.")
            return
        }
        emulationActivity.onEmulationStopped(status)
    }

    @Keep
    @JvmStatic
    fun onProgramChanged(programIndex: Int) {
        val emulationActivity = sEmulationActivity.get() ?: run {
            Log.warning("[NativeLibrary] EmulationActivity is null, can't notify program change.")
            return
        }
        emulationActivity.onProgramChanged(programIndex)
    }

    /**
     * Logs the Yuzu version, Android version and, CPU.
     */
    external fun logDeviceInfo()

    /**
     * Submits inline keyboard text. Called on input for buttons that result text.
     * @param text Text to submit to the inline software keyboard implementation.
     */
    external fun submitInlineKeyboardText(text: String?)

    /**
     * Submits inline keyboard input. Used to indicate keys pressed that are not text.
     * @param key_code Android Key Code associated with the keyboard input.
     */
    external fun submitInlineKeyboardInput(key_code: Int)

    /**
     * Creates a generic user directory if it doesn't exist already
     */
    external fun initializeEmptyUserDirectory()

    /**
     * Gets the launch path for a given applet. It is the caller's responsibility to also
     * set the system's current applet ID before trying to launch the nca given by this function.
     *
     * @param id The applet entry ID
     * @return The applet's launch path
     */
    external fun getAppletLaunchPath(id: Long): String

    /**
     * Sets the system's current applet ID before launching.
     *
     * @param appletId One of the ids in the Service::AM::Applets::AppletId enum
     */
    external fun setCurrentAppletId(appletId: Int)

    /**
     * Launch external URL when Web applet and opens browser
     *
     * @param String URL
     */
    @Keep
    @JvmStatic
    fun openExternalUrl(url: String) {
        WebBrowser.openExternal(url)
    }

    /**
     * Sets the cabinet mode for launching the cabinet applet.
     *
     * @param cabinetMode One of the modes that corresponds to the enum in Service::NFP::CabinetMode
     */
    external fun setCabinetMode(cabinetMode: Int)

    /**
     * Checks whether NAND contents are available and valid.
     *
     * @return 'true' if firmware is available
     */
    external fun isFirmwareAvailable(): Boolean

    /**
     * Gets the firmware version.
     *
     * @return Reported firmware version
     */
    external fun firmwareVersion(): String

    /**
     * Check if a game requires firmware to be playable.
     *
     * @param programId The game's Program ID.
     * @return Whether or not the game requires firmware to be playable.
     */
    external fun gameRequiresFirmware(programId: String): Boolean

    /**
     * Installs keys from the specified path.
     *
     * @param path The path to install keys from.
     * @param ext What extension the keys should have.
     * @return The result code.
     */
    external fun installKeys(path: String, ext: String): Int

    /**
     * Checks the PatchManager for any addons that are available
     *
     * @param path Path to game file. Can be a [Uri].
     * @param programId String representation of a game's program ID
     * @return Array of available patches
     */
    external fun getPatchesForFile(path: String, programId: String): Array<Patch>?

    /**
     * Removes an update for a given [programId]
     * @param programId String representation of a game's program ID
     */
    external fun removeUpdate(programId: String)

    /**
     * Removes all DLC for a  [programId]
     * @param programId String representation of a game's program ID
     */
    external fun removeDLC(programId: String)

    /**
     * Removes a mod installed for a given [programId]
     * @param programId String representation of a game's program ID
     * @param name The name of a mod as given by [getPatchesForFile]. This corresponds with the name
     * of the mod's directory in a game's load folder.
     */
    external fun removeMod(programId: String, name: String)

    /**
     * Verifies all installed content
     * @param callback UI callback for verification progress. Return true in the callback to cancel.
     * @return Array of content that failed verification. Successful if empty.
     */
    external fun verifyInstalledContents(
        callback: (max: Long, progress: Long) -> Boolean
    ): Array<String>

    /**
     * Verifies the contents of a game
     * @param path String path to a game
     * @param callback UI callback for verification progress. Return true in the callback to cancel.
     * @return Int that is meant to be converted to a [GameVerificationResult]
     */
    external fun verifyGameContents(
        path: String,
        callback: (max: Long, progress: Long) -> Boolean
    ): Int

    /**
     * Gets the save location for a specific game
     *
     * @param programId String representation of a game's program ID
     * @return Save data path that may not exist yet
     */
    external fun getSavePath(programId: String): String

    /**
     * Gets the root save directory for the default profile as either
     * /user/save/account/<user id raw string> or /user/save/000...000/<user id>
     *
     * @param future If true, returns the /user/save/account/... directory
     * @return Save data path that may not exist yet
     */
    external fun getDefaultProfileSaveDataRoot(future: Boolean): String

    /**
     * Adds a file to the manual filesystem provider in our EmulationSession instance
     * @param path Path to the file we're adding. Can be a string representation of a [Uri] or
     * a normal path
     */
    external fun addFileToFilesystemProvider(path: String)

    /**
     * Adds a game-folder file to the manual filesystem provider, respecting the internal gate for
     * game-folder external-content mounting.
     */
    external fun addGameFolderFileToFilesystemProvider(path: String)

    /**
     * Clears all files added to the manual filesystem provider in our EmulationSession instance
     */
    external fun clearFilesystemProvider()

    /**
     * Gets the current virtual amiibo state reported by the core.
     *
     * @return Native enum value for the current amiibo state.
     */
    external fun getVirtualAmiiboState(): Int

    /**
     * Loads amiibo data into the currently running emulation session.
     *
     * @param data Raw amiibo file contents.
     * @return Native enum value representing the load result.
     */
    external fun loadAmiibo(data: ByteArray): Int

    /**
     * Checks if all necessary keys are present for decryption
     */
    external fun areKeysPresent(): Boolean

    /**
     * Updates the device power state to global variables
     */
    external fun updatePowerState(percentage: Int, isCharging: Boolean, hasBattery: Boolean)

    /**
     * Profile manager native calls
     */
    external fun getAllUsers(): Array<String>?
    external fun getUserUsername(uuid: String): String?
    external fun getUserCount(): Long
    external fun canCreateUser(): Boolean
    external fun createUser(uuid: String, username: String): Boolean
    external fun updateUserUsername(uuid: String, username: String): Boolean
    external fun removeUser(uuid: String): Boolean
    external fun getCurrentUser(): String?
    external fun setCurrentUser(uuid: String): Boolean
    external fun getUserImagePath(uuid: String): String?
    external fun saveUserImage(uuid: String, imagePath: String): Boolean
    external fun reloadProfiles()
    external fun getFirmwareAvatarCount(): Int
    external fun getFirmwareAvatarImage(index: Int): ByteArray?
    external fun getDefaultAccountBackupJpeg(): ByteArray
}
