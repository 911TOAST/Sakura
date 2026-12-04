// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.ui.main

import org.yuzu.yuzu_emu.utils.SakuraDialogs

import android.content.Intent
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import org.yuzu.yuzu_emu.ui.theme.SakuraActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.splashscreen.SplashScreenViewProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.PreferenceManager
import kotlin.random.Random
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.databinding.ActivityMainBinding
import org.yuzu.yuzu_emu.dialogs.NetPlayDialog
import org.yuzu.yuzu_emu.features.settings.model.Settings
import org.yuzu.yuzu_emu.fragments.AddGameFolderDialogFragment
import org.yuzu.yuzu_emu.fragments.MessageDialogFragment
import org.yuzu.yuzu_emu.model.AddonViewModel
import org.yuzu.yuzu_emu.model.DriverViewModel
import org.yuzu.yuzu_emu.model.GamesViewModel
import org.yuzu.yuzu_emu.model.HomeViewModel
import android.os.Build
import org.yuzu.yuzu_emu.model.TaskViewModel
import org.yuzu.yuzu_emu.model.UpdateViewModel
import org.yuzu.yuzu_emu.utils.*
import org.yuzu.yuzu_emu.utils.ViewUtils.setVisible
import androidx.core.content.edit
import org.yuzu.yuzu_emu.activities.EmulationActivity
import kotlin.text.compareTo
import androidx.core.net.toUri
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.updater.APKDownloader
import org.yuzu.yuzu_emu.updater.APKInstaller
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.documentfile.provider.DocumentFile

class MainActivity : SakuraActivity() {
    private lateinit var binding: ActivityMainBinding



    private val homeViewModel: HomeViewModel by viewModels()
    private val gamesViewModel: GamesViewModel by viewModels()
    private val taskViewModel: TaskViewModel by viewModels()
    private val addonViewModel: AddonViewModel by viewModels()
    private val driverViewModel: DriverViewModel by viewModels()
    private val updateViewModel: UpdateViewModel by viewModels()

    private val CHECKED_DECRYPTION = "CheckedDecryption"
    private val PREF_SPLASH_VARIANT = "splashVariant"
    private val SPLASH_VARIANTS =
        intArrayOf(0, R.style.Theme_Yuzu_Splash_Orbits, R.style.Theme_Yuzu_Splash_Ring)
    private var checkedDecryption = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // The splash screen resolves its icon the moment installSplashScreen() reads the theme,
        // so the variant must be rolled and applied before that call - after super.onCreate is
        // too late, the boot animation would already be fixed.
        pickSplashVariant()
        val splashScreen = installSplashScreen()
        // Hold the branded sakura splash only until the storage directories are ready.
        splashScreen.setKeepOnScreenCondition {
            !DirectoryInitialization.areDirectoriesReady
        }
        // Hand the splash over with the app's motion language instead of the system's hard cut.
        splashScreen.setOnExitAnimationListener { provider ->
            dismissSplash(provider)
        }

        super.onCreate(savedInstanceState)
        NativeLibrary.initMultiplayer()

        binding = ActivityMainBinding.inflate(layoutInflater)

        setContentView(binding.root)

        if (savedInstanceState != null) {
            checkedDecryption = savedInstanceState.getBoolean(CHECKED_DECRYPTION)
        }
        if (!checkedDecryption) {
            val firstTimeSetup = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                .getBoolean(Settings.PREF_FIRST_APP_LAUNCH, true)
            if (!firstTimeSetup) {
                checkKeys()
            }
            checkedDecryption = true
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)

        window.statusBarColor =
            ContextCompat.getColor(applicationContext, android.R.color.transparent)
        window.navigationBarColor =
            ContextCompat.getColor(applicationContext, android.R.color.transparent)

        binding.statusBarShade.setBackgroundColor(
            ThemeHelper.getColorWithOpacity(
                ThemeHelper.getLauncherSurfaceColor(applicationContext),
                ThemeHelper.SYSTEM_BAR_ALPHA
            )
        )
        if (InsetsHelper.getSystemGestureType(applicationContext) != InsetsHelper.GESTURE_NAVIGATION) {
            binding.navigationBarShade.setBackgroundColor(
                ThemeHelper.getColorWithOpacity(
                    ThemeHelper.getLauncherSurfaceColor(applicationContext),
                    ThemeHelper.SYSTEM_BAR_ALPHA
                )
            )
        }

        val navHostFragment =
            supportFragmentManager.findFragmentById(R.id.fragment_container) as NavHostFragment
        setUpNavigation(navHostFragment.navController)

        homeViewModel.statusBarShadeVisible.collect(this) { showStatusBarShade(it) }
        homeViewModel.contentToInstall.collect(
            this,
            resetState = { homeViewModel.setContentToInstall(null) }
        ) {
            if (it != null) {
                installContent(it)
            }
        }
        homeViewModel.checkKeys.collect(this, resetState = { homeViewModel.setCheckKeys(false) }) {
            if (it) checkKeys()
        }

        // Dismiss previous notifications (should not happen unless a crash occurred)
        EmulationActivity.stopForegroundService(this)

        val firstTimeSetup = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                .getBoolean(Settings.PREF_FIRST_APP_LAUNCH, true)

        if (!firstTimeSetup && NativeLibrary.isUpdateCheckerEnabled() &&
            BooleanSetting.ENABLE_UPDATE_CHECKS.getBoolean() &&
            BooleanSetting.SHOW_UPDATE_BUTTON.getBoolean()
        ) {
            checkForUpdates()
        }
        setInsets()
        applyFullscreenPreference()

        // Surface the previous session's crash (if any) once the UI is attached.
        binding.root.post { showLastCrashReport() }
    }

    private fun showLastCrashReport() {
        if (isFinishing || isDestroyed) return
        val report = CrashReporter.peek(applicationContext) ?: return

        val padding = (16 * resources.displayMetrics.density).toInt()
        val reportView = TextView(this).apply {
            text = getString(R.string.crash_report_message) + "\n\n" + report
            typeface = Typeface.MONOSPACE
            textSize = 10f
            setTextIsSelectable(true)
            setPadding(padding, padding, padding, padding)
        }
        val scroller = ScrollView(this).apply {
            addView(reportView)
        }
        SakuraDialogs.builder(this)
            .setTitle(R.string.crash_report_title)
            .setView(scroller)
            .setPositiveButton(R.string.copy) { _, _ ->
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText(getString(R.string.crash_report_title), report)
                )
                Toast.makeText(this, R.string.copy, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.close) { _, _ -> }
            .setOnDismissListener { CrashReporter.clear(applicationContext) }
            .show()
    }

    private fun checkForUpdates() {
        Thread {
            val latestVersion = NativeLibrary.checkForUpdate()
            if (latestVersion != null) {
                runOnUiThread {
                    updateViewModel.setAvailableUpdate(latestVersion)
                }
            }
        }.start()
    }

    fun openLink(link: String) {
        val intent = Intent(Intent.ACTION_VIEW, link.toUri())
        startActivity(intent)
    }

    fun downloadAndInstallUpdate(release: NativeLibrary.UpdateResult) {
        // Scoped to the activity lifecycle: the detached CoroutineScope kept running (and
        // showing dialogs / toasts) after the activity was destroyed.
        lifecycleScope.launch(Dispatchers.IO) {
            val packageId = applicationContext.packageName
            // A release with no downloadable assets can't be installed; fall back to the
            // release page like UpdateFragment does.
            val asset = release.assets.firstOrNull()
            if (asset == null) {
                withContext(Dispatchers.Main) {
                    openLink(release.url)
                }
                return@launch
            }
            val artifact = asset.split("/").last()
            val apkFile = File(cacheDir, "update-$artifact.apk")

            withContext(Dispatchers.Main) {
                showDownloadProgressDialog()
            }

            val downloader = APKDownloader(asset, apkFile)
            downloader.download(
                onProgress = { progress ->
                    runOnUiThread {
                        updateDownloadProgress(progress)
                    }
                },
                onComplete = { success ->
                    runOnUiThread {
                        dismissDownloadProgressDialog()
                        if (success) {
                            val installer = APKInstaller(this@MainActivity)
                            installer.install(
                                apkFile,
                                onComplete = {
                                    Toast.makeText(
                                        this@MainActivity,
                                        R.string.update_installed_successfully,
                                        Toast.LENGTH_LONG
                                    ).show()
                                },
                                onFailure = { exception ->
                                    Toast.makeText(
                                        this@MainActivity,
                                        getString(R.string.update_install_failed, exception.message),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                        } else {
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.update_download_failed) + "\n\nURL: $asset",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            )
        }
    }

    private var progressDialog: androidx.appcompat.app.AlertDialog? = null
    private var progressBar: LinearProgressIndicator? = null
    private var progressMessage: MaterialTextView? = null

    private fun showDownloadProgressDialog() {
        // The download coroutine can outlive the activity; never touch its window then.
        if (isFinishing || isDestroyed) return
        val progressView = layoutInflater.inflate(R.layout.dialog_download_progress, null)
        progressBar = progressView.findViewById(R.id.download_progress_bar)
        progressMessage = progressView.findViewById(R.id.download_progress_message)

        progressDialog = SakuraDialogs.builder(this)
            .setTitle(R.string.downloading_update)
            .setView(progressView)
            .setCancelable(false)
            .create()
        progressDialog?.show()
    }

    private fun updateDownloadProgress(progress: Int) {
        progressBar?.progress = progress
        progressMessage?.text = getString(R.string.percent, progress)
    }

    private fun dismissDownloadProgressDialog() {
        if (isFinishing || isDestroyed) {
            progressDialog = null
            progressBar = null
            progressMessage = null
            return
        }
        progressDialog?.dismiss()
        progressDialog = null
        progressBar = null
        progressMessage = null
    }

    /**
     * Picks which boot screen this launch shows: the original blooming flower, the counter-
     * rotating petal orbits or the drawn-on ring. Like console boot logos, the look changes
     * between runs - a repeat is re-rolled so two launches in a row never show the same one.
     * Variant 0 keeps the base theme (no overlay needed); each variant is an empty-parent
     * style that only overrides the splash window attributes.
     */
    private fun pickSplashVariant() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        var variant = Random.nextInt(SPLASH_VARIANTS.size)
        val last = prefs.getInt(PREF_SPLASH_VARIANT, -1)
        if (variant == last && SPLASH_VARIANTS.size > 1) {
            variant = (variant + 1 + Random.nextInt(SPLASH_VARIANTS.size - 1)) % SPLASH_VARIANTS.size
        }
        prefs.edit().putInt(PREF_SPLASH_VARIANT, variant).apply()
        if (variant > 0) {
            theme.applyStyle(SPLASH_VARIANTS[variant], true)
        }
    }

    /**
     * Without this the splash vanishes in one system-driven cut and the main content pops in
     * underneath, static. Give the handoff the same motion language as the rest of the app: the
     * sakura icon blooms and lifts while the main content springs in beneath the fading splash.
     * The motion settings are honoured throughout - instant style removes every piece of it, and
     * the speed slider scales the durations through [SuyuMotion].
     */
    private fun dismissSplash(provider: SplashScreenViewProvider) {
        if (!SuyuMotion.animationsEnabled() || !this::binding.isInitialized) {
            provider.remove()
            return
        }
        if (SuyuMotion.entrancesEnabled()) {
            SuyuMotion.springIn(binding.root, fromScale = 0.97f)
        }
        val fade = SuyuMotion.durationMedium2(this)
        val ease = SuyuMotion.emphasizedDecelerate(this)
        provider.view.animate()
            .alpha(0f)
            .setDuration(fade)
            .setInterpolator(ease)
            .withEndAction { provider.remove() }
            .start()
        // The icon blooms past its resting size as the overlay it sits on dissolves away.
        // On some OEM/Android 16 builds the system splash view carries no icon sub-view and
        // SplashScreenViewProvider.iconView throws instead of returning null; degrade to just
        // fading the splash view in that case rather than crashing on splash exit.
        runCatching {
            provider.iconView.animate()
                .scaleX(1.15f)
                .scaleY(1.15f)
                .alpha(0f)
                .setDuration(fade)
                .setInterpolator(ease)
                .start()
        }
    }

    fun displayMultiplayerDialog() {
        val dialog = NetPlayDialog(this)
        dialog.show()
    }

    private fun checkKeys() {
        if (!NativeLibrary.areKeysPresent()) {
            MessageDialogFragment.newInstance(
                titleId = R.string.keys_missing,
                descriptionId = R.string.keys_missing_description,
                helpLinkId = R.string.keys_missing_help
            ).show(supportFragmentManager, MessageDialogFragment.TAG)
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(CHECKED_DECRYPTION, checkedDecryption)
    }

    fun finishSetup(navController: NavController) {
        navController.navigate(R.id.action_firstTimeSetupFragment_to_gamesFragment)
    }

    private fun setUpNavigation(navController: NavController) {
        val firstTimeSetup = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            .getBoolean(Settings.PREF_FIRST_APP_LAUNCH, true)

        if (firstTimeSetup && !homeViewModel.navigatedToSetup) {
            navController.navigate(R.id.firstTimeSetupFragment)
            homeViewModel.navigatedToSetup = true
        }
    }

    private fun showStatusBarShade(visible: Boolean) {
        binding.statusBarShade.animate().apply {
            if (visible) {
                binding.statusBarShade.setVisible(true)
                binding.statusBarShade.translationY = binding.statusBarShade.height.toFloat() * -2
                duration = 300
                translationY(0f)
                interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
            } else {
                duration = 300
                translationY(binding.statusBarShade.height.toFloat() * -2)
                interpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
            }
        }.withEndAction {
            if (!visible) {
                binding.statusBarShade.setVisible(visible = false, gone = false)
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        applyFullscreenPreference()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenPreference()
        }
    }

    private fun setInsets() = ViewCompat.setOnApplyWindowInsetsListener(
        binding.root
    ) { _: View, windowInsets: WindowInsetsCompat ->
        val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
        val mlpStatusShade = binding.statusBarShade.layoutParams as MarginLayoutParams
        mlpStatusShade.height = insets.top
        binding.statusBarShade.layoutParams = mlpStatusShade

        // The only situation where we care to have a nav bar shade is when it's at the bottom
        // of the screen where scrolling list elements can go behind it.
        val mlpNavShade = binding.navigationBarShade.layoutParams as MarginLayoutParams
        mlpNavShade.height = insets.bottom
        binding.navigationBarShade.layoutParams = mlpNavShade

        windowInsets
    }

    private fun applyFullscreenPreference() {
        FullscreenHelper.applyToActivity(this)
    }

    override fun onDestroy() {
        // A visible non-DialogFragment dialog at destroy time leaks its window; the download
        // progress is recreated by the next progress callback on the new instance.
        progressDialog?.dismiss()
        progressDialog = null
        progressBar = null
        progressMessage = null
        EmulationActivity.stopForegroundService(this)
        super.onDestroy()
    }

    val getGamesDirectory =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { result ->
            if (result != null) {
                processGamesDir(result)
            }
        }

    val getExternalContentDirectory =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { result ->
            if (result != null) {
                processExternalContentDir(result)
            }
        }

    fun processGamesDir(result: Uri, calledFromGameFragment: Boolean = false) {
        contentResolver.takePersistableUriPermission(
            result,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )

        val uriString = result.toString()
        val folder = gamesViewModel.folders.value.firstOrNull { it.uriString == uriString }
        if (folder != null) {
            Toast.makeText(
                applicationContext,
                R.string.folder_already_added,
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        // Showing a dialog after the fragment manager saved its state throws
        // IllegalStateException (e.g. when processGamesDir runs during a recreation).
        if (!supportFragmentManager.isStateSaved) {
            AddGameFolderDialogFragment.newInstance(uriString, calledFromGameFragment)
                .show(supportFragmentManager, AddGameFolderDialogFragment.TAG)
        }
    }

    fun processExternalContentDir(result: Uri) {
        contentResolver.takePersistableUriPermission(
            result,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )

        val uriString = result.toString()
        val folder = gamesViewModel.folders.value.firstOrNull {
            it.uriString == uriString && it.type == org.yuzu.yuzu_emu.model.DirectoryType.EXTERNAL_CONTENT
        }
        if (folder != null) {
            Toast.makeText(
                applicationContext,
                R.string.folder_already_added,
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val externalContentDir = org.yuzu.yuzu_emu.model.GameDir(uriString, false, org.yuzu.yuzu_emu.model.DirectoryType.EXTERNAL_CONTENT)
        gamesViewModel.addFolder(externalContentDir, savedFromGameFragment = false)
    }

    val getProdKey = registerForActivityResult(ActivityResultContracts.OpenDocument()) { result ->
        if (result != null) {
            processKey(result, "keys")
        }
    }

    val getAmiiboKey = registerForActivityResult(ActivityResultContracts.OpenDocument()) { result ->
        if (result != null) {
            processKey(result, "bin")
        }
    }

    fun processKey(result: Uri, extension: String = "keys") {
        InstallableActions.processKey(
            activity = this,
            fragmentManager = supportFragmentManager,
            gamesViewModel = gamesViewModel,
            result = result,
            extension = extension
        )
    }

    val getFirmware = registerForActivityResult(ActivityResultContracts.OpenDocument()) { result ->
        if (result != null) {
            processFirmware(result)
        }
    }

    fun processFirmware(result: Uri, onComplete: (() -> Unit)? = null) {
        InstallableActions.processFirmware(
            activity = this,
            fragmentManager = supportFragmentManager,
            homeViewModel = homeViewModel,
            result = result,
            onComplete = onComplete
        )
    }

    fun uninstallFirmware() {
        InstallableActions.uninstallFirmware(
            activity = this,
            fragmentManager = supportFragmentManager,
            homeViewModel = homeViewModel
        )
    }

    private fun installContent(documents: List<Uri>) {
        InstallableActions.installContent(
            activity = this,
            fragmentManager = supportFragmentManager,
            addonViewModel = addonViewModel,
            documents = documents
        )
    }

    val exportUserData = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { result ->
        if (result == null) {
            return@registerForActivityResult
        }
        InstallableActions.exportUserData(
            activity = this,
            fragmentManager = supportFragmentManager,
            result = result
        )
    }

    val importUserData =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { result ->
            if (result == null) {
                return@registerForActivityResult
            }
            InstallableActions.importUserData(
                activity = this,
                fragmentManager = supportFragmentManager,
                gamesViewModel = gamesViewModel,
                driverViewModel = driverViewModel,
                result = result
            )
        }
}
