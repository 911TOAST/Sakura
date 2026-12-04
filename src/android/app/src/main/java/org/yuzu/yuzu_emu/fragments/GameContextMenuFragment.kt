// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentManager
import androidx.navigation.Navigation
import androidx.navigation.fragment.findNavController
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.yuzu.yuzu_emu.HomeNavigationDirections
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.model.Game
import org.yuzu.yuzu_emu.model.GamesViewModel
import org.yuzu.yuzu_emu.ui.theme.SuyuM3Theme
import org.yuzu.yuzu_emu.utils.DirectoryInitialization
import org.yuzu.yuzu_emu.utils.FavStore
import org.yuzu.yuzu_emu.utils.PrivateGames
import org.yuzu.yuzu_emu.utils.SakuraDialogs
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import java.io.File

/**
 * Material 3 game options bottom sheet, rendered in Compose. The fragment stays as the entry
 * point (long-press on a library card) so navigation and lifecycle handling are unchanged; the
 * visible content is built by [GameContextMenuContent] below.
 */
class GameContextMenuFragment : BottomSheetDialogFragment() {
    private val gamePath by lazy { requireArguments().getString(ARG_PATH) ?: "" }
    private val gameTitle by lazy { requireArguments().getString(ARG_TITLE) ?: "" }

    private var game: Game? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val compose = ComposeView(requireContext())
        compose.setContent {
            SuyuM3Theme {
                GameContextMenuContent(
                    gameTitle = gameTitle,
                    gamePath = gamePath,
                    isPinned = { FavStore.has(gamePath) },
                    onPinToggled = { toggleFavorite() },
                    isPrivate = { PrivateGames.isPrivate(YuzuApplication.appContext, gamePath) },
                    onPrivateToggled = { togglePrivate() },
                    onProperties = { openProperties() },
                    onRecompile = { confirmRecompile() }
                )
            }
        }
        return compose
    }

    private fun resolveGame(): Game? {
        game?.let { return it }
        val found = ViewModelProvider(requireActivity())[GamesViewModel::class.java]
            .games.value.firstOrNull { it.path == gamePath }
        game = found
        return found
    }

    private fun bumpLibrary() {
        ViewModelProvider(requireActivity())[GamesViewModel::class.java].bumpFavorites()
    }

    private fun toast(res: Int) {
        Toast.makeText(YuzuApplication.appContext, res, Toast.LENGTH_SHORT).show()
    }

    private fun toggleFavorite(): Boolean {
        val added = FavStore.toggle(gamePath)
        toast(if (added) R.string.favorite_added else R.string.favorite_removed)
        bumpLibrary()
        return added
    }

    private fun togglePrivate(): Boolean {
        val nowPrivate = !PrivateGames.isPrivate(YuzuApplication.appContext, gamePath)
        if (nowPrivate) {
            confirmHideWithTutorial()
        } else {
            // Unhiding is already behind the shelf unlock, so no extra auth here.
            setPrivateState(nowPrivate)
        }
        return nowPrivate
    }

    /** Small tutorial on what hiding does, then fingerprint/credential auth before hiding. */
    private fun confirmHideWithTutorial() {
        val context = requireContext()
        val canAuth = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(context, R.string.private_no_auth, Toast.LENGTH_LONG).show()
            return
        }
        SakuraDialogs.builder(requireActivity())
            .setTitle(R.string.private_tutorial_title)
            .setMessage(R.string.private_tutorial_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.private_tutorial_continue) { _, _ ->
                authenticateBeforeHide()
            }
            .show()
    }

    private fun authenticateBeforeHide() {
        val context = requireContext()
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    if (!isAdded) return
                    setPrivateState(private = true)
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.private_lock_title))
            .setSubtitle(getString(R.string.private_lock_subtitle))
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }

    private fun setPrivateState(private: Boolean) {
        // Hiding a game also pulls its launcher shortcut; private games never
        // advertise themselves outside the library.
        PrivateGames.setPrivate(YuzuApplication.appContext, gamePath, private)
        if (private) {
            ShortcutManagerCompat.removeDynamicShortcuts(
                YuzuApplication.appContext,
                listOf(gamePath)
            )
        }
        toast(if (private) R.string.private_added else R.string.private_removed)
        bumpLibrary()
    }

    private fun openProperties() {
        val target = resolveGame() ?: return dismiss()
        val action = HomeNavigationDirections.actionGlobalPerGamePropertiesFragment(target)
        dismiss()
        runCatching { findNavController().navigate(action) }
    }

    private fun confirmRecompile() {
        val target = resolveGame() ?: return dismiss()
        if (target.programIdHex == "0") {
            toast(R.string.recompile_gpu)
            return
        }
        dismiss()
        SakuraDialogs.builder(requireActivity())
            .setTitle(R.string.recompile_gpu)
            .setMessage(R.string.recompile_gpu_description)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.launch) { _, _ -> queueAndLaunch(target) }
            .show()
    }

    private fun queueAndLaunch(game: Game) {
        val cacheDir = File(
            DirectoryInitialization.userDirectory,
            "cache/shader/${game.programIdHex.lowercase()}"
        )
        val marker = File(cacheDir, "force_gpu_recompile.once")
        val queued = runCatching {
            (cacheDir.mkdirs() || cacheDir.isDirectory).also { created ->
                if (created) marker.writeText("1")
            }
        }.getOrDefault(false)

        if (queued) {
            val preferences =
                PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)
            preferences.edit().putLong(game.keyLastPlayedTime, System.currentTimeMillis()).apply()
            val action = HomeNavigationDirections.actionGlobalEmulationActivity(game, true)
            runCatching {
                val activity = activity as? AppCompatActivity ?: return@runCatching
                Navigation.findNavController(activity, R.id.fragment_container).navigate(action)
            }.onFailure {
                Toast.makeText(
                    YuzuApplication.appContext,
                    R.string.recompile_gpu_queue_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            Toast.makeText(
                YuzuApplication.appContext,
                R.string.recompile_gpu_queue_failed,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    companion object {
        private const val ARG_PATH = "path"
        private const val ARG_TITLE = "title"
        const val TAG = "GameContextMenuFragment"

        fun show(fm: FragmentManager, path: String, title: String) {
            val dialog = GameContextMenuFragment()
            dialog.arguments = Bundle().apply {
                putString(ARG_PATH, path)
                putString(ARG_TITLE, title)
            }
            dialog.show(fm, TAG)
        }
    }
}

/**
 * The sheet body. Rows are still inline here; they become one reusable row composable in the
 * next change.
 */
@Composable
private fun GameContextMenuContent(
    gameTitle: String,
    gamePath: String,
    isPinned: () -> Boolean,
    onPinToggled: () -> Boolean,
    isPrivate: () -> Boolean,
    onPrivateToggled: () -> Boolean,
    onProperties: () -> Unit,
    onRecompile: () -> Unit
) {
    var pinned by remember { mutableStateOf(isPinned()) }
    var hidden by remember { mutableStateOf(isPrivate()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = 8.dp, bottom = 24.dp)
    ) {
        // Headline for the whole sheet: these actions configure how THIS game launches.
        Text(
            text = stringResource(R.string.game_settings_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = onProperties)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_settings),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp)
            ) {
                Text(
                    text = stringResource(R.string.game_properties),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.game_properties_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = { pinned = onPinToggled() })
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_m3_favorite),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp)
            ) {
                Text(
                    text = stringResource(
                        if (pinned) R.string.unpin_favorite else R.string.pin_favorite
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        if (pinned) {
                            R.string.unpin_favorite_description
                        } else {
                            R.string.pin_favorite_description
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = { hidden = onPrivateToggled() })
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_m3_visibility_off),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp)
            ) {
                Text(
                    text = stringResource(
                        if (hidden) R.string.private_remove else R.string.private_add
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        if (hidden) {
                            R.string.private_remove_description
                        } else {
                            R.string.private_add_description
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = onRecompile)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_refresh),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp)
            ) {
                Text(
                    text = stringResource(R.string.recompile_gpu),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.recompile_gpu_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
