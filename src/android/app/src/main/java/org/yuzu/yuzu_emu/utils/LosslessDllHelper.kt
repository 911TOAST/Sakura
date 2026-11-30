// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * Helpers for the user-supplied Lossless.dll that LSFG frame generation needs.
 *
 * The DLL is expected at <user directory>/lossless/Lossless.dll; this keeps the
 * path in one place so the settings UI can import and verify it for the user
 * instead of asking them to copy the file manually.
 */
object LosslessDllHelper {
    private const val DLL_DIR = "lossless"
    private const val DLL_FILE = "Lossless.dll"
    private const val MIN_DLL_SIZE = 1024L

    fun dllFile(): File {
        val userDir = DirectoryInitialization.userDirectory
            ?: throw IOException("User directory is not initialized")
        return File(File(userDir, DLL_DIR), DLL_FILE)
    }

    fun isInstalled(): Boolean {
        val file = dllFile()
        return file.isFile && file.length() >= MIN_DLL_SIZE
    }

    /**
     * Copies the picked document to the expected location, replacing any previous copy.
     * Returns the size of the installed file in bytes.
     */
    @Throws(IOException::class)
    fun import(context: Context, uri: Uri): Long {
        val target = dllFile()
        val dir = target.parentFile
        if (dir == null || (!dir.isDirectory && !dir.mkdirs())) {
            throw IOException("Could not create ${dir?.absolutePath ?: "the lossless folder"}")
        }
        val temp = File(dir, "$DLL_FILE.tmp")
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
            temp.length()
        } ?: throw IOException("Could not read the selected file")
        if (bytes < MIN_DLL_SIZE) {
            temp.delete()
            throw IOException("Selected file is too small to be Lossless.dll")
        }
        // A Windows PE file starts with the "MZ" signature; anything else is almost
        // certainly the wrong file, so refuse it before replacing a good copy.
        temp.inputStream().use { input ->
            val header = ByteArray(2)
            if (input.read(header) != 2 || header[0] != 'M'.code.toByte() || header[1] != 'Z'.code.toByte()) {
                temp.delete()
                throw IOException("Selected file is not a Windows DLL")
            }
        }
        if (target.exists() && !target.delete()) {
            temp.delete()
            throw IOException("Could not replace the existing Lossless.dll")
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            throw IOException("Could not move the imported file into place")
        }
        return target.length()
    }
}
