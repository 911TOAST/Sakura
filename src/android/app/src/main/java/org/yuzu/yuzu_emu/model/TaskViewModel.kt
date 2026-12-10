// SPDX-FileCopyrightText: 2023 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

package org.yuzu.yuzu_emu.model

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class TaskViewModel : ViewModel() {
    val result: StateFlow<Any> get() = _result
    private val _result = MutableStateFlow(Any())

    val isComplete: StateFlow<Boolean> get() = _isComplete
    private val _isComplete = MutableStateFlow(false)

    val isRunning: StateFlow<Boolean> get() = _isRunning
    private val _isRunning = MutableStateFlow(false)

    val cancelled: StateFlow<Boolean> get() = _cancelled
    private val _cancelled = MutableStateFlow(false)

    private val _progress = MutableStateFlow(0.0)
    val progress = _progress.asStateFlow()

    private val _maxProgress = MutableStateFlow(0.0)
    val maxProgress = _maxProgress.asStateFlow()

    private val _message = MutableStateFlow("")
    val message = _message.asStateFlow()

    lateinit var task: suspend (
        progressCallback: (max: Long, progress: Long) -> Boolean,
        messageCallback: (message: String) -> Unit
    ) -> Any

    private var taskJob: Job? = null

    fun clear() {
        taskJob?.cancel()
        taskJob = null
        _result.value = Any()
        _isComplete.value = false
        _isRunning.value = false
        _cancelled.value = false
        _progress.value = 0.0
        _maxProgress.value = 0.0
        _message.value = ""
    }

    fun setCancelled(value: Boolean) {
        _cancelled.value = value
    }

    fun runTask() {
        if (isRunning.value) {
            return
        }
        _isRunning.value = true

        taskJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = task(
                    { max, progress ->
                        _maxProgress.value = max.toDouble()
                        _progress.value = progress.toDouble()
                        return@task cancelled.value
                    },
                    { message ->
                        _message.value = message
                    }
                )
                _result.value = res
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never leave the progress dialog spinning: surface the failure as the result
                // so ProgressDialogFragment can report it instead of hanging forever.
                Log.e("TaskViewModel", "Background task failed", e)
                _result.value = e
            } finally {
                _isComplete.value = true
                _isRunning.value = false
            }
        }
    }
}

enum class TaskState {
    Completed,
    Failed,
    Cancelled
}
