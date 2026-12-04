// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.fragments

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.adapters.GameAdapter
import org.yuzu.yuzu_emu.databinding.DialogGameViewPickerBinding
import org.yuzu.yuzu_emu.utils.SuyuMotion

/**
 * Material 3 bottom sheet replacement for the library "view" PopupMenu: one row per library view
 * with icon, description and a checkmark on the active view, staggered entrance micro-animation
 * and press-scale feedback. The host fragment (GamesFragment) implements [Listener] and applies
 * the selection; portrait-only views are hidden in landscape, mirroring the old menu logic.
 */
class GameViewMenuFragment : BottomSheetDialogFragment() {
    private var _binding: DialogGameViewPickerBinding? = null
    private val binding get() = _binding!!

    private val currentViewType by lazy {
        requireArguments().getInt(ARG_CURRENT_TYPE, GameAdapter.VIEW_TYPE_GRID)
    }

    interface Listener {
        fun onGameViewSelected(viewType: Int)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogGameViewPickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!isLandscape) {
            binding.viewPickerRowCarousel.isVisible = false
            binding.viewPickerRowShowcase.isVisible = false
        }

        data class Row(val root: View, val check: View, val type: Int)
        val rows = listOf(
            Row(binding.viewPickerRowGrid, binding.viewPickerCheckGrid, GameAdapter.VIEW_TYPE_GRID),
            Row(
                binding.viewPickerRowGridCompact,
                binding.viewPickerCheckGridCompact,
                GameAdapter.VIEW_TYPE_GRID_COMPACT
            ),
            Row(binding.viewPickerRowList, binding.viewPickerCheckList, GameAdapter.VIEW_TYPE_LIST),
            Row(
                binding.viewPickerRowCinema,
                binding.viewPickerCheckCinema,
                GameAdapter.VIEW_TYPE_CINEMA
            ),
            Row(
                binding.viewPickerRowCarousel,
                binding.viewPickerCheckCarousel,
                GameAdapter.VIEW_TYPE_CAROUSEL
            ),
            Row(
                binding.viewPickerRowShowcase,
                binding.viewPickerCheckShowcase,
                GameAdapter.VIEW_TYPE_LANDSCAPE_SHOWCASE
            )
        )

        var visibleIndex = 0
        rows.forEach { row ->
            val selected = row.type == currentViewType
            row.check.isVisible = selected
            row.check.alpha = if (selected) 1f else 0f
            SuyuMotion.installPressFeedback(row.root, haptic = true)
            row.root.setOnClickListener {
                SuyuMotion.iconTapFeedback(row.check)
                (parentFragment as? Listener)?.onGameViewSelected(row.type)
                dismiss()
            }
            // Micro-animation: rows spring in one beat apart; the checkmark pops last.
            row.root.alpha = 0f
            SuyuMotion.springUp(row.root, fromTranslationY = 32f, delayMs = 50L + visibleIndex * 45L)
            visibleIndex++
        }
        SuyuMotion.pop(binding.viewPickerTitle, fromScale = 0.94f)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_CURRENT_TYPE = "current_type"
        const val TAG = "GameViewMenuFragment"

        fun show(fm: androidx.fragment.app.FragmentManager, currentViewType: Int) {
            val dialog = GameViewMenuFragment()
            dialog.arguments = Bundle().apply {
                putInt(ARG_CURRENT_TYPE, currentViewType)
            }
            dialog.show(fm, TAG)
        }
    }
}
