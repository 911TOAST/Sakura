// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.model

import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.utils.GameHelper
import org.yuzu.yuzu_emu.utils.NativeConfig
import java.util.concurrent.atomic.AtomicBoolean

class GamesViewModel : ViewModel() {
    val games: StateFlow<List<Game>> get() = _games
    private val _games = MutableStateFlow(emptyList<Game>())

    val isReloading: StateFlow<Boolean> get() = _isReloading
    private val _isReloading = MutableStateFlow(false)

    private val reloading = AtomicBoolean(false)

    // Set when reloadGames() is called mid-scan: queued instead of silently dropped, so a
    // folder change made during a scan still triggers a fresh scan when this one finishes.
    private val pendingReload = AtomicBoolean(false)
    private val pendingDirectoriesChanged = AtomicBoolean(false)

    val scanFailed: StateFlow<Boolean> get() = _scanFailed
    private val _scanFailed = MutableStateFlow(false)

    fun clearScanFailed() {
        _scanFailed.value = false
    }

    val shouldSwapData: StateFlow<Boolean> get() = _shouldSwapData
    private val _shouldSwapData = MutableStateFlow(false)

    val shouldScrollToTop: StateFlow<Boolean> get() = _shouldScrollToTop
    private val _shouldScrollToTop = MutableStateFlow(false)

    val searchFocused: StateFlow<Boolean> get() = _searchFocused
    private val _searchFocused = MutableStateFlow(false)

    val favTick: StateFlow<Int> get() = _favTick
    private val _favTick = MutableStateFlow(0)

    fun bumpFavorites() {
        _favTick.value = _favTick.value + 1
    }

    val shouldScrollAfterReload: StateFlow<Boolean> get() = _shouldScrollAfterReload
    private val _shouldScrollAfterReload = MutableStateFlow(false)

    private val _folders = MutableStateFlow(mutableListOf<GameDir>())
    val folders = _folders.asStateFlow()

    private val _filteredGames = MutableStateFlow<List<Game>>(emptyList())

    var lastScrollPosition: Int = 0

    init {
        // Ensure keys are loaded so that ROM metadata can be decrypted.
        NativeLibrary.reloadKeys()

        getGameDirsAndExternalContent()
        reloadGames(directoriesChanged = false, firstStartup = true)
    }

    fun setGames(games: List<Game>) {
        val sortedList = games.sortedWith(
            compareBy(
                { it.title.lowercase(Locale.ROOT) },
                { it.path }
            )
        )

        _games.value = sortedList
    }

    fun setShouldSwapData(shouldSwap: Boolean) {
        _shouldSwapData.value = shouldSwap
    }

    fun setShouldScrollToTop(shouldScroll: Boolean) {
        _shouldScrollToTop.value = shouldScroll
    }

    fun setShouldScrollAfterReload(shouldScroll: Boolean) {
        _shouldScrollAfterReload.value = shouldScroll
    }

    fun setSearchFocused(searchFocused: Boolean) {
        _searchFocused.value = searchFocused
    }

    fun setFilteredGames(games: List<Game>) {
        _filteredGames.value = games
    }

    fun reloadGames(directoriesChanged: Boolean, firstStartup: Boolean = false) {
        if (!reloading.compareAndSet(false, true)) {
            // A scan is already running: queue one more pass instead of dropping the
            // request (previously a folder change during a scan was simply lost).
            pendingReload.set(true)
            if (directoriesChanged) {
                pendingDirectoriesChanged.set(true)
            }
            return
        }
        _isReloading.value = true

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                var isFirstStartup = firstStartup
                var dirsChanged = directoriesChanged
                while (true) {
                    try {
                        scanOnce(isFirstStartup, dirsChanged)
                    } catch (e: Exception) {
                        // Surfaced to the UI via scanFailed; the cached library stays visible.
                        Log.e("GamesViewModel", "Game scan failed", e)
                        _scanFailed.value = true
                    }
                    isFirstStartup = false
                    if (!pendingReload.compareAndSet(true, false)) {
                        break
                    }
                    dirsChanged = pendingDirectoriesChanged.getAndSet(false)
                }
                reloading.set(false)
                _isReloading.value = false
            }
        }
    }

    private fun scanOnce(firstStartup: Boolean, directoriesChanged: Boolean) {
                    if (firstStartup) {
                        // Retrieve list of cached games
                        val storedGames =
                            PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)
                                .getStringSet(GameHelper.KEY_GAMES, emptySet())
                        if (storedGames!!.isNotEmpty()) {
                            val deserializedGames = mutableSetOf<Game>()
                            storedGames.forEach {
                                val game: Game
                                try {
                                    game = Json.decodeFromString(it)
                                } catch (e: Exception) {
                                    // We don't care about any errors related to parsing the game cache
                                    return@forEach
                                }

                                val gameExists =
                                    DocumentFile.fromSingleUri(
                                        YuzuApplication.appContext,
                                        Uri.parse(game.path)
                                    )?.exists()
                                if (gameExists == true) {
                                    deserializedGames.add(game)
                                }
                            }
                            setGames(deserializedGames.toList())
                        }
                    }

                    setGames(GameHelper.getGames())
                    _shouldScrollAfterReload.value = true

                    if (directoriesChanged) {
                        setShouldSwapData(true)
                    }
    }

    fun addFolder(gameDir: GameDir, savedFromGameFragment: Boolean) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                when (gameDir.type) {
                    DirectoryType.GAME -> {
                        NativeConfig.addGameDir(gameDir)
                        val isFirstTimeSetup = PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)
                            .getBoolean(org.yuzu.yuzu_emu.features.settings.model.Settings.PREF_FIRST_APP_LAUNCH, true)
                        getGameDirsAndExternalContent(!isFirstTimeSetup)
                    }
                    DirectoryType.EXTERNAL_CONTENT -> {
                        addExternalContentDir(gameDir.uriString)
                        NativeConfig.saveGlobalConfig()
                        getGameDirsAndExternalContent()
                    }
                }
            }

            if (savedFromGameFragment) {
                NativeConfig.saveGlobalConfig()
                Toast.makeText(
                    YuzuApplication.appContext,
                    R.string.add_directory_success,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    fun removeFolder(gameDir: GameDir) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val gameDirs = _folders.value.toMutableList()
                val removedDirIndex = gameDirs.indexOf(gameDir)
                if (removedDirIndex != -1) {
                    gameDirs.removeAt(removedDirIndex)
                    when (gameDir.type) {
                        DirectoryType.GAME -> {
                            NativeConfig.setGameDirs(gameDirs.filter { it.type == DirectoryType.GAME }.toTypedArray())
                        }
                        DirectoryType.EXTERNAL_CONTENT -> {
                            removeExternalContentDir(gameDir.uriString)
                        }
                    }
                    getGameDirsAndExternalContent()
                }
            }
        }

    fun updateGameDirs() =
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val gameDirs = _folders.value.filter { it.type == DirectoryType.GAME }
                NativeConfig.setGameDirs(gameDirs.toTypedArray())
                getGameDirsAndExternalContent()
            }
        }

    fun onOpenGameFoldersFragment() =
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                getGameDirsAndExternalContent()
            }
        }

    fun onCloseGameFoldersFragment() {
        // Config save is disk/JNI work; keep it off the main thread like the reload below.
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                NativeConfig.saveGlobalConfig()
                getGameDirsAndExternalContent(true)
            }
        }
    }

    private fun getGameDirsAndExternalContent(reloadList: Boolean = false) {
        val gameDirs = NativeConfig.getGameDirs().toMutableList()
        val externalContentDirs = NativeConfig.getExternalContentDirs().map {
            GameDir(it, false, DirectoryType.EXTERNAL_CONTENT)
        }
        gameDirs.addAll(externalContentDirs)
        _folders.value = gameDirs
        if (reloadList) {
            reloadGames(true)
        }
    }

    private fun addExternalContentDir(path: String) {
        val currentDirs = NativeConfig.getExternalContentDirs().toMutableList()
        if (!currentDirs.contains(path)) {
            currentDirs.add(path)
            NativeConfig.setExternalContentDirs(currentDirs.toTypedArray())
            NativeConfig.saveGlobalConfig()
        }
    }

    private fun removeExternalContentDir(path: String) {
        val currentDirs = NativeConfig.getExternalContentDirs().toMutableList()
        currentDirs.remove(path)
        NativeConfig.setExternalContentDirs(currentDirs.toTypedArray())
        NativeConfig.saveGlobalConfig()
    }
}
