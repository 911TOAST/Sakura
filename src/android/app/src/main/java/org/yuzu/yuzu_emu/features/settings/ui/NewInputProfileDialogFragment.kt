// SPDX-FileCopyrightText: 2024 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

package org.yuzu.yuzu_emu.features.settings.ui

import org.yuzu.yuzu_emu.utils.SakuraDialogs

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import org.yuzu.yuzu_emu.databinding.DialogEditTextBinding
import org.yuzu.yuzu_emu.features.settings.model.view.InputProfileSetting
import org.yuzu.yuzu_emu.R

class NewInputProfileDialogFragment : DialogFragment() {
    private var position = 0

    private val settingsViewModel: SettingsViewModel by activityViewModels()

    private lateinit var binding: DialogEditTextBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        position = requireArguments().getInt(POSITION)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        // Restored after activity recreation without clickedItem: dismiss instead of crashing
        // on the force-cast below.
        val item = settingsViewModel.clickedItem as? InputProfileSetting
        if (item == null) {
            dismissAllowingStateLoss()
            return androidx.appcompat.app.AlertDialog.Builder(requireContext()).create()
        }
        binding = DialogEditTextBinding.inflate(layoutInflater)
        // The shared dialog_edit_text layout declares inputType="none"; without this the
        // soft keyboard may never appear for the one field this dialog exists for.
        binding.editText.inputType = InputType.TYPE_CLASS_TEXT
        binding.editText.requestFocus()

        val setting = item
        val dialog = SakuraDialogs.builder(requireContext())
            .setTitle(R.string.enter_profile_name)
            .setPositiveButton(android.R.string.ok) { _, _ -> }
            .setNegativeButton(android.R.string.cancel, null)
            .setView(binding.root)
            .create()
        // Re-install the positive listener after show so an invalid name or a failed
        // creation keeps the dialog (and the typed name) instead of self-dismissing.
        dialog.setOnShowListener {
            (dialog as? AlertDialog)?.getButton(DialogInterface.BUTTON_POSITIVE)
                ?.setOnClickListener {
                    val profileName = binding.editText.text.toString()
                    if (!setting.isProfileNameValid(profileName)) {
                        Toast.makeText(
                            requireContext(),
                            R.string.invalid_profile_name,
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    if (!setting.createProfile(profileName)) {
                        Toast.makeText(
                            requireContext(),
                            R.string.profile_name_already_exists,
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        settingsViewModel.setAdapterItemChanged(position)
                        dialog.dismiss()
                    }
                }
        }
        return dialog
    }

    companion object {
        const val TAG = "NewInputProfileDialogFragment"

        const val POSITION = "Position"

        fun newInstance(
            settingsViewModel: SettingsViewModel,
            profileSetting: InputProfileSetting,
            position: Int
        ): NewInputProfileDialogFragment {
            settingsViewModel.clickedItem = profileSetting

            val args = Bundle()
            args.putInt(POSITION, position)
            val fragment = NewInputProfileDialogFragment()
            fragment.arguments = args
            return fragment
        }
    }
}
