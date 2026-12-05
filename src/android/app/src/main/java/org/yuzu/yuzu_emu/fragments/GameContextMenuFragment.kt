// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.fragments

import android.content.DialogInterface
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Turns a SAF content URI (or a plain path) into the file name shown under the game title.
 * Content URIs percent-encode the document id, so the segment is decoded before the final path
 * component is taken.
 */
private fun decodeFileName(path: String): String {
    if (path.isBlank()) return path
    return runCatching {
        val uri = Uri.parse(path)
        val raw = uri.lastPathSegment ?: uri.path ?: path
        Uri.decode(raw)
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringAfterLast(':')
            .ifBlank { raw.substringAfterLast('/') }
    }.getOrDefault(path.substringAfterLast('/'))
}

/**
 * Material 3 game options bottom sheet, rendered in Compose. The fragment stays as the entry
 * point (long-press on a library card) so navigation and lifecycle handling are unchanged; the
 * visible content is built by [GameContextMenuContent] below.
 */
class GameContextMenuFragment : BottomSheetDialogFragment() {
    private val gamePath by lazy { requireArguments().getString(ARG_PATH) ?: "" }
    private val gameTitle by lazy { requireArguments().getString(ARG_TITLE) ?: "" }
    private val gameFileName by lazy { decodeFileName(gamePath) }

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
                    gameFileName = gameFileName,
                    gamePath = gamePath,
                    isPinned = { FavStore.has(gamePath) },
                    onPinToggled = { toggleFavorite() },
                    isPrivate = { PrivateGames.isPrivate(YuzuApplication.appContext, gamePath) },
                    onPrivateToggled = { togglePrivate() },
                    onPlay = { launchGame() },
                    onProperties = { openProperties() },
                    onRecompile = { recompileGame() }
                )
            }
        }
        return compose
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        // Let the library clear the selected-card treatment once the sheet is gone.
        parentFragmentManager.setFragmentResult(RESULT_KEY, Bundle())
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

    private fun launchGame() {
        val target = resolveGame() ?: return dismiss()
        PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)
            .edit()
            .putLong(target.keyLastPlayedTime, System.currentTimeMillis())
            .apply()
        val action = HomeNavigationDirections.actionGlobalEmulationActivity(target, true)
        dismiss()
        runCatching { findNavController().navigate(action) }
    }

    private fun openProperties() {
        val target = resolveGame() ?: return dismiss()
        val action = HomeNavigationDirections.actionGlobalPerGamePropertiesFragment(target)
        dismiss()
        runCatching { findNavController().navigate(action) }
    }

    /**
     * Queues the one-shot shader recompile marker, then launches. The caller holds a progress
     * state while this suspend function runs; file work happens on IO so the sheet stays
     * responsive.
     */
    private suspend fun recompileGame(): Boolean {
        val target = resolveGame() ?: return false
        if (target.programIdHex == "0") {
            toast(R.string.recompile_gpu)
            return false
        }

        val queued = withContext(Dispatchers.IO) {
            val cacheDir = File(
                DirectoryInitialization.userDirectory,
                "cache/shader/${target.programIdHex.lowercase()}"
            )
            val marker = File(cacheDir, "force_gpu_recompile.once")
            runCatching {
                (cacheDir.mkdirs() || cacheDir.isDirectory).also { created ->
                    if (created) marker.writeText("1")
                }
            }.getOrDefault(false)
        }

        if (!queued) {
            Toast.makeText(
                YuzuApplication.appContext,
                R.string.recompile_gpu_queue_failed,
                Toast.LENGTH_LONG
            ).show()
            return false
        }

        val preferences =
            PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)
        preferences.edit().putLong(target.keyLastPlayedTime, System.currentTimeMillis()).apply()
        val action = HomeNavigationDirections.actionGlobalEmulationActivity(target, true)
        runCatching {
            val activity = activity as? AppCompatActivity ?: return@runCatching
            Navigation.findNavController(activity, R.id.fragment_container).navigate(action)
        }.onFailure {
            Toast.makeText(
                YuzuApplication.appContext,
                R.string.recompile_gpu_queue_failed,
                Toast.LENGTH_LONG
            ).show()
            return false
        }
        dismiss()
        return true
    }

    companion object {
        private const val ARG_PATH = "path"
        private const val ARG_TITLE = "title"
        const val TAG = "GameContextMenuFragment"
        const val RESULT_KEY = "game_context_menu_result"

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

/** The sheet body, built from the shared [GameActionRow] so every action looks the same. */
@Composable
private fun GameContextMenuContent(
    gameTitle: String,
    gameFileName: String,
    gamePath: String,
    isPinned: () -> Boolean,
    onPinToggled: () -> Boolean,
    isPrivate: () -> Boolean,
    onPrivateToggled: () -> Boolean,
    onPlay: () -> Unit,
    onProperties: () -> Unit,
    onRecompile: suspend () -> Boolean
) {
    var pinned by remember { mutableStateOf(isPinned()) }
    var hidden by remember { mutableStateOf(isPrivate()) }
    var showRecompileDialog by remember { mutableStateOf(false) }
    var isRecompiling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(top = 8.dp, bottom = 24.dp)
    ) {
        // Drag handle: the sheet is dismissible by dragging, so advertise that affordance.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(32.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
            )
        }

        // Game identity: the friendly title first, then the underlying file name.
        Text(
            text = gameTitle,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = gameFileName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp)
        )

        Spacer(modifier = Modifier.height(16.dp))

        // The primary action sits above configuration so launching is always one tap away.
        Button(
            onClick = onPlay,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play),
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(R.string.play))
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(modifier = Modifier.height(8.dp))

        // Settings group: per-game configuration.
        GameSectionHeader(text = stringResource(R.string.game_settings_title))
        GameActionRow(
            iconRes = R.drawable.ic_settings,
            title = stringResource(R.string.game_properties),
            supporting = stringResource(R.string.game_properties_description),
            onClick = onProperties
        )

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider()
        Spacer(modifier = Modifier.height(8.dp))

        // Library group: how the game appears in the shelf.
        GameSectionHeader(text = stringResource(R.string.game_library_section))
        GameActionRow(
            iconRes = if (pinned) {
                R.drawable.ic_m3_favorite
            } else {
                R.drawable.ic_m3_favorite_border
            },
            title = stringResource(
                if (pinned) R.string.remove_from_favorites else R.string.pin_favorite
            ),
            supporting = stringResource(
                if (pinned) {
                    R.string.unpin_favorite_description
                } else {
                    R.string.pin_favorite_description
                }
            ),
            tint = if (pinned) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            onClick = { pinned = onPinToggled() }
        )

        GameActionRow(
            iconRes = R.drawable.ic_m3_visibility_off,
            title = stringResource(
                if (hidden) R.string.private_remove else R.string.private_add
            ),
            supporting = stringResource(
                if (hidden) {
                    R.string.private_remove_description
                } else {
                    R.string.private_add_description
                }
            ),
            onClick = { hidden = onPrivateToggled() }
        )

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider()
        Spacer(modifier = Modifier.height(8.dp))

        // Maintenance group: heavy, cache-related actions.
        GameSectionHeader(text = stringResource(R.string.game_maintenance_section))
        GameActionRow(
            iconRes = R.drawable.ic_refresh,
            title = stringResource(R.string.recompile_gpu),
            supporting = stringResource(
                if (isRecompiling) {
                    R.string.recompiling_shaders
                } else {
                    R.string.recompile_gpu_description
                }
            ),
            enabled = !isRecompiling,
            onClick = { showRecompileDialog = true },
            trailing = if (isRecompiling) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                }
            } else {
                null
            }
        )
    }

    if (showRecompileDialog) {
        AlertDialog(
            onDismissRequest = { showRecompileDialog = false },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_refresh),
                    contentDescription = null
                )
            },
            title = { Text(text = stringResource(R.string.recompile_gpu)) },
            text = { Text(text = stringResource(R.string.recompile_gpu_description)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRecompileDialog = false
                        scope.launch {
                            isRecompiling = true
                            try {
                                onRecompile()
                            } finally {
                                isRecompiling = false
                            }
                        }
                    }
                ) {
                    Text(text = stringResource(R.string.launch))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRecompileDialog = false }) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

/** Small group label that separates launch, settings, library and maintenance actions. */
@Composable
private fun GameSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
    )
}

/**
 * One action row: 24 dp leading icon, a headline plus supporting text, uniform vertical padding
 * and a full-width ripple. The row is a single tap target with at least a 48 dp minimum height.
 */
@Composable
private fun GameActionRow(
    iconRes: Int,
    title: String,
    supporting: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}

@Preview(name = "Game settings - light", showBackground = true)
@Composable
private fun GameContextMenuContentLightPreview() {
    GameContextMenuPreviewContent()
}

@Preview(
    name = "Game settings - dark",
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun GameContextMenuContentDarkPreview() {
    GameContextMenuPreviewContent()
}

@Preview(name = "Game action row", showBackground = true)
@Composable
private fun GameActionRowPreview() {
    SuyuM3Theme {
        Surface {
            Column(modifier = Modifier.padding(24.dp)) {
                GameActionRow(
                    iconRes = R.drawable.ic_m3_favorite_border,
                    title = "Pin to favorites",
                    supporting = "Show this game in the favorites row at the top of the library.",
                    onClick = {}
                )
            }
        }
    }
}

@Composable
private fun GameContextMenuPreviewContent() {
    SuyuM3Theme {
        Surface {
            GameContextMenuContent(
                gameTitle = "The Legend of Zelda",
                gameFileName = "game.nsp",
                gamePath = "content://games/game.nsp",
                isPinned = { true },
                onPinToggled = { true },
                isPrivate = { false },
                onPrivateToggled = { false },
                onPlay = {},
                onProperties = {},
                onRecompile = { true }
            )
        }
    }
}
