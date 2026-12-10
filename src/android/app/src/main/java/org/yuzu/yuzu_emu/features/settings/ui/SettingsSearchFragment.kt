// SPDX-FileCopyrightText: 2023 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

package org.yuzu.yuzu_emu.features.settings.ui

import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.divider.MaterialDividerItemDecoration
import info.debatty.java.stringsimilarity.Cosine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.databinding.FragmentSettingsSearchBinding
import org.yuzu.yuzu_emu.features.settings.model.view.SettingsItem
import org.yuzu.yuzu_emu.utils.NativeConfig
import org.yuzu.yuzu_emu.utils.ViewUtils.setVisible
import org.yuzu.yuzu_emu.utils.ViewUtils.updateMargins
import org.yuzu.yuzu_emu.utils.collect
import java.util.Locale

class SettingsSearchFragment : Fragment() {
    private var _binding: FragmentSettingsSearchBinding? = null
    private val binding get() = _binding!!

    private var settingsAdapter: SettingsAdapter? = null

    private var searchJob: Job? = null

    private val settingsViewModel: SettingsViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsSearchBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (savedInstanceState != null) {
            binding.searchText.setText(savedInstanceState.getString(SEARCH_TEXT))
        }

        settingsAdapter = SettingsAdapter(this, requireContext())

        val dividerDecoration = MaterialDividerItemDecoration(
            requireContext(),
            LinearLayoutManager.VERTICAL
        )
        dividerDecoration.isLastItemDecorated = false
        binding.settingsList.apply {
            adapter = settingsAdapter
            layoutManager = LinearLayoutManager(requireContext())
            addItemDecoration(dividerDecoration)
        }

        // Only grab focus/keyboard on a fresh entry; after rotation the user was already
        // looking at the results and the keyboard must not be forced back open.
        if (savedInstanceState == null) {
            focusSearch()
        }

        binding.backButton.setOnClickListener { settingsViewModel.setShouldNavigateBack(true) }
        binding.searchBackground.setOnClickListener { focusSearch() }
        binding.clearButton.setOnClickListener { binding.searchText.setText("") }
        binding.clearButton.setVisible(
            visible = binding.searchText.text.isNotEmpty(),
            gone = false
        )
        binding.searchText.doOnTextChanged { text, _, _, _ ->
            binding.clearButton.setVisible(visible = !text.isNullOrEmpty(), gone = false)
            scheduleSearch()
        }
        binding.searchText.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                searchJob?.cancel()
                runSearch()
                val imm = requireActivity()
                    .getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager?
                imm?.hideSoftInputFromWindow(binding.searchText.windowToken, 0)
                true
            } else {
                false
            }
        }
        settingsViewModel.shouldReloadSettingsList.collect(viewLifecycleOwner) {
            if (it) {
                settingsViewModel.setShouldReloadSettingsList(false)
                runSearch()
            }
        }

        runSearch()

        setInsets()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        _binding?.let { outState.putString(SEARCH_TEXT, it.searchText.text.toString()) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchJob?.cancel()
        searchJob = null
        settingsAdapter = null
        _binding = null
    }

    /** Debounces keystrokes so matching (and its JNI reads) never runs per-character on main. */
    private fun scheduleSearch() {
        searchJob?.cancel()
        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(200)
            runSearch()
        }
    }

    private fun runSearch() {
        val searchTerm = binding.searchText.text.toString().trim().lowercase(Locale.ROOT)
        if (searchTerm.isEmpty()) {
            binding.noResultsView.setVisible(visible = false, gone = false)
            settingsAdapter?.submitList(emptyList())
            return
        }

        searchJob?.cancel()
        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            val sortedList = withContext(Dispatchers.Default) {
                computeResults(searchTerm)
            }
            if (_binding == null) return@launch
            settingsAdapter?.submitList(sortedList)
            binding.noResultsView.setVisible(visible = sortedList.isEmpty(), gone = false)
        }
    }

    /**
     * Ranking runs off the main thread: exact/prefix/token matches on the title and
     * description beat fuzzy cosine similarity, which is only a fallback (and at a
     * stricter threshold than the old 0.08 that matched almost everything on short terms).
     */
    private fun computeResults(searchTerm: String): List<SettingsItem> {
        val tokens = searchTerm.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val similarityAlgorithm = if (searchTerm.length > 2) Cosine() else Cosine(1)
        // Snapshot paired-setting visibility in one pass, off the main thread.
        val pairedVisibility = mutableMapOf<String, Boolean>()

        val scored = SettingsItem.settingsItems.mapNotNull { holder ->
            val item = holder.value
            val title = item.title.lowercase(Locale.ROOT)
            val description = item.description.lowercase(Locale.ROOT)
            val haystack = "$title $description"
            val score = when {
                title == searchTerm -> 4.0
                title.startsWith(searchTerm) -> 3.0
                title.contains(searchTerm) -> 2.5
                tokens.all { it in haystack } -> 2.0
                description.contains(searchTerm) -> 1.5
                else -> {
                    val similarity = similarityAlgorithm.similarity(searchTerm, title)
                    if (similarity > 0.35) similarity else return@mapNotNull null
                }
            }
            val pairedKey = item.setting.pairedSettingKey
            if (pairedKey.isNotEmpty() && pairedKey !in pairedVisibility) {
                pairedVisibility[pairedKey] =
                    NativeConfig.getBoolean(pairedKey, false)
            }
            if (pairedKey.isNotEmpty() && pairedVisibility[pairedKey] != true) {
                null
            } else {
                score to item
            }
        }
        return scored.sortedByDescending { it.first }.map { it.second }
    }

    private fun focusSearch() {
        binding.searchText.requestFocus()
        val imm = requireActivity()
            .getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager?
        imm?.showSoftInput(binding.searchText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun setInsets() =
        ViewCompat.setOnApplyWindowInsetsListener(
            binding.root
        ) { _: View, windowInsets: WindowInsetsCompat ->
            val extraListSpacing = resources.getDimensionPixelSize(R.dimen.spacing_med)
            val sideMargin = resources.getDimensionPixelSize(R.dimen.spacing_medlarge)
            val topMargin = resources.getDimensionPixelSize(R.dimen.spacing_chip)

            val barInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())

            val leftInsets = barInsets.left + cutoutInsets.left
            val rightInsets = barInsets.right + cutoutInsets.right

            binding.settingsList.updatePadding(bottom = barInsets.bottom + extraListSpacing)
            binding.frameSearch.updatePadding(
                left = leftInsets + sideMargin,
                top = barInsets.top + topMargin,
                right = rightInsets + sideMargin
            )
            binding.noResultsView.updatePadding(
                left = leftInsets,
                right = rightInsets,
                bottom = barInsets.bottom
            )

            binding.settingsList.updateMargins(
                left = leftInsets + sideMargin,
                right = rightInsets + sideMargin
            )
            binding.divider.updateMargins(
                left = leftInsets + sideMargin,
                right = rightInsets + sideMargin
            )

            windowInsets
        }

    companion object {
        const val SEARCH_TEXT = "SearchText"
    }
}
