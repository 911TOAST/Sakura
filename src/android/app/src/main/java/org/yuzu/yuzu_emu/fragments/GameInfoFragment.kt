// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.fragments

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.navArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.databinding.FragmentGameInfoBinding
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.model.GameVerificationResult
import org.yuzu.yuzu_emu.model.HomeViewModel
import org.yuzu.yuzu_emu.utils.GameMetadata
import org.yuzu.yuzu_emu.utils.SuyuMotion
import org.yuzu.yuzu_emu.utils.ViewUtils.setVisible
import org.yuzu.yuzu_emu.utils.ViewUtils.updateMargins

class GameInfoFragment : Fragment() {
    private var _binding: FragmentGameInfoBinding? = null
    private val binding get() = _binding!!

    private val homeViewModel: HomeViewModel by activityViewModels()

    private val args by navArgs<GameInfoFragmentArgs>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // NOTE: GameMetadata.getVersion() is a native call and used to run here on the
        // main thread. It is now loaded in onViewCreated on Dispatchers.IO (loadGameDetails).
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGameInfoBinding.inflate(inflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        homeViewModel.setStatusBarShadeVisibility(false)

        binding.apply {
            // Kinetic press-in on every tappable surface; touch listeners return false so the
            // existing click handlers run untouched.
            pathField.let { SuyuMotion.installPressFeedback(it) }
            programIdField.let { SuyuMotion.installPressFeedback(it) }
            developerField.let { SuyuMotion.installPressFeedback(it) }
            buttonCopy.let { SuyuMotion.installPressFeedback(it) }
            buttonVerifyIntegrity.let { SuyuMotion.installPressFeedback(it) }

            toolbarInfo.title = args.game.title
            toolbarInfo.setNavigationOnClickListener {
                requireActivity().onBackPressedDispatcher.onBackPressed()
            }

            val pathString = Uri.parse(args.game.path).path ?: ""
            path.setHint(R.string.path)
            pathField.setText(pathString)
            pathField.setOnClickListener { copyToClipboard(getString(R.string.path), pathString) }

            programId.setHint(R.string.program_id)
            // programIdHex is the literal "0" when the id is unknown; say so instead of
            // presenting a bogus ID that is also copied as if real.
            val programIdLabel = if (args.game.programIdHex == "0") {
                getString(R.string.unknown_value)
            } else {
                args.game.programIdHex
            }
            programIdField.setText(programIdLabel)
            programIdField.setOnClickListener {
                if (args.game.programIdHex != "0") {
                    copyToClipboard(getString(R.string.program_id), args.game.programIdHex)
                }
            }

            if (args.game.developer.isNotEmpty()) {
                developer.setHint(R.string.developer)
                developerField.setText(args.game.developer)
                developerField.setOnClickListener {
                    copyToClipboard(getString(R.string.developer), args.game.developer)
                }
            } else {
                developer.setVisible(false)
            }

            version.setHint(R.string.version)
            versionField.setText(args.game.version)
            versionField.setOnClickListener {
                copyToClipboard(getString(R.string.version), args.game.version)
            }
            // Hide the row entirely when no version is known (yet); loadGameDetails()
            // reveals it once the off-main probe returns a non-empty value.
            if (args.game.version.isEmpty()) {
                version.setVisible(false)
            }

            buttonCopy.setOnClickListener {
                SuyuMotion.iconTapFeedback(it)
                val details = buildString {
                    appendLine(args.game.title)
                    appendLine("${getString(R.string.path)} - $pathString")
                    if (args.game.programIdHex != "0") {
                        appendLine("${getString(R.string.program_id)} - ${args.game.programIdHex}")
                    }
                    if (args.game.developer.isNotEmpty()) {
                        appendLine("${getString(R.string.developer)} - ${args.game.developer}")
                    }
                    if (args.game.version.isNotEmpty()) {
                        appendLine("${getString(R.string.version)} - ${args.game.version}")
                    }
                }.trimEnd()
                copyToClipboard(args.game.title, details)
            }

            buttonVerifyIntegrity.setOnClickListener {
                ProgressDialogFragment.newInstance(
                    requireActivity(),
                    R.string.verifying,
                    true
                ) { progressCallback, _ ->
                    val result = GameVerificationResult.from(
                        NativeLibrary.verifyGameContents(
                            args.game.path,
                            progressCallback
                        )
                    )
                    return@newInstance when (result) {
                        GameVerificationResult.Success ->
                            MessageDialogFragment.newInstance(
                                titleId = R.string.verify_success,
                                descriptionId = R.string.operation_completed_successfully
                            )

                        GameVerificationResult.Failed ->
                            MessageDialogFragment.newInstance(
                                titleId = R.string.verify_failure,
                                descriptionId = R.string.verify_failure_description
                            )

                        GameVerificationResult.NotImplemented ->
                            MessageDialogFragment.newInstance(
                                titleId = R.string.verify_no_result,
                                descriptionId = R.string.verify_no_result_description
                            )
                    }
                }.show(parentFragmentManager, ProgressDialogFragment.TAG)
            }
        }

        loadGameDetails()

        // Play the entrance after the optional fields above decided whether they exist, so empty
        // rows never flash on their way out.
        animateContentEntrance()
        setInsets()
    }

    /**
     * Loads the version string and the launch requirements off the main thread. These are
     * native probes (GameMetadata / NativeLibrary / a config read); running them during
     * onCreate/onViewCreated janked the screen opening. Only facts the emulator already
     * knows are shown — firmware requirement is the compatibility signal Sakura actually
     * has; no playable/not-playable rating is invented.
     */
    private fun loadGameDetails() {
        val game = args.game
        viewLifecycleOwner.lifecycleScope.launch {
            val details = withContext(Dispatchers.IO) {
                val version = runCatching {
                    GameMetadata.getVersion(game.path, true)
                }.onFailure { android.util.Log.w(TAG, "Version probe failed", it) }
                    .getOrDefault(game.version)
                val hasProgramId = game.programIdHex != "0"
                val firmwareRequired = if (hasProgramId) {
                    // Same argument the launch path passes (GameAdapter), not the hex form.
                    runCatching { NativeLibrary.gameRequiresFirmware(game.programId) }
                        .getOrDefault(false)
                } else {
                    false
                }
                val firmwareAvailable = runCatching { NativeLibrary.isFirmwareAvailable() }
                    .getOrDefault(false)
                val fakeApplets = runCatching {
                    BooleanSetting.FAKE_SYSTEM_APPLETS.getBoolean()
                }.getOrDefault(false)
                Details(version, hasProgramId, firmwareRequired, firmwareAvailable, fakeApplets)
            }
            if (_binding == null) return@launch
            game.version = details.version
            binding.versionField.setText(details.version)
            binding.version.setVisible(details.version.isNotEmpty())
            binding.firmwareStatus?.setText(
                when {
                    !details.hasProgramId -> R.string.unknown_value
                    details.firmwareRequired && details.firmwareAvailable ->
                        R.string.firmware_required_installed

                    details.firmwareRequired -> R.string.firmware_required_missing
                    else -> R.string.firmware_not_required
                }
            )
            binding.fakeAppletsStatus?.setText(
                if (details.fakeApplets) R.string.fake_applets_enabled
                else R.string.fake_applets_disabled
            )
            binding.requirementsCard?.setVisible(true)
        }
    }

    private data class Details(
        val version: String,
        val hasProgramId: Boolean,
        val firmwareRequired: Boolean,
        val firmwareAvailable: Boolean,
        val fakeApplets: Boolean
    )

    companion object {
        private const val TAG = "GameInfoFragment"
    }

    /**
     * Staggered M3 entrance: every visible info block rises onto the emphasized decelerate curve.
     * Playable only through the shared motion tokens, so the interface style, speed and entrance
     * switches (and the system animator-off state) all apply.
     */
    private fun animateContentEntrance() {
        if (!ValueAnimator.areAnimatorsEnabled() || !SuyuMotion.entrancesEnabled()) {
            return
        }

        val context = requireContext()
        val rise = context.resources.getDimensionPixelSize(R.dimen.spacing_large).toFloat()
        var shown = 0
        for (index in 0 until binding.contentInfo.childCount) {
            val child = binding.contentInfo.getChildAt(index)
            if (child.visibility != View.VISIBLE) {
                continue
            }
            child.animate().cancel()
            child.alpha = 0f
            child.translationY = rise
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(SuyuMotion.staggerDelay(context, shown))
                .setDuration(SuyuMotion.durationMedium2(context))
                .setInterpolator(SuyuMotion.emphasizedDecelerate(context))
                .start()
            shown++
        }
    }

    private fun copyToClipboard(label: String, body: String) {
        SuyuMotion.performHaptic(binding.root)
        val clipBoard =
            requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, body)
        clipBoard.setPrimaryClip(clip)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(
                requireContext(),
                R.string.copied_to_clipboard,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun setInsets() =
        ViewCompat.setOnApplyWindowInsetsListener(
            binding.root
        ) { _: View, windowInsets: WindowInsetsCompat ->
            val barInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())

            val leftInsets = barInsets.left + cutoutInsets.left
            val rightInsets = barInsets.right + cutoutInsets.right

            binding.toolbarInfo.updateMargins(left = leftInsets, right = rightInsets)
            binding.scrollInfo.updateMargins(left = leftInsets, right = rightInsets)

            binding.contentInfo.updatePadding(bottom = barInsets.bottom)

            windowInsets
        }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
