// SPDX-FileCopyrightText: 2024 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

package org.yuzu.yuzu_emu.fragments

import org.yuzu.yuzu_emu.utils.SakuraDialogs

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.R

class CoreErrorDialogFragment : DialogFragment() {
    // Set once the user has explicitly chosen Continue or Abort. onDismiss fires for every
    // dismissal (button clicks included), so without this guard it unconditionally overwrote
    // Abort's `false` with `true` — "Abort" could silently become "Continue".
    private var resultDecided = false

    private fun decide(result: Boolean) {
        resultDecided = true
        synchronized(NativeLibrary.coreErrorAlertLock) {
            NativeLibrary.coreErrorAlertResult = result
            NativeLibrary.coreErrorAlertDone = true
            NativeLibrary.coreErrorAlertLock.notifyAll()
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        SakuraDialogs.builder(requireActivity())
            .setTitle(requireArguments().getString(TITLE))
            .setMessage(requireArguments().getString(MESSAGE))
            .setPositiveButton(R.string.continue_button) { _: DialogInterface?, _: Int ->
                decide(true)
            }
            .setNegativeButton(R.string.abort_button) { _: DialogInterface?, _: Int ->
                decide(false)
            }
            // The emulation thread is waiting on this decision: back/outside dismissal must
            // not silently count as "Continue".
            .setCancelable(false)
            .create()
            .apply { setCanceledOnTouchOutside(false) }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (!resultDecided) {
            // Reached only via a non-button dismissal path; default to Continue so the
            // waiting core thread is never stranded, and record that we have decided.
            decide(true)
        }
    }

    companion object {
        const val TITLE = "Title"
        const val MESSAGE = "Message"

        fun newInstance(title: String, message: String): CoreErrorDialogFragment {
            val frag = CoreErrorDialogFragment()
            val args = Bundle()
            args.putString(TITLE, title)
            args.putString(MESSAGE, message)
            frag.arguments = args
            return frag
        }
    }
}
