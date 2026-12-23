package com.hackpuntes.fridagate.ui.components

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * OperationLog - Lines shown in a screen's log panel, each with its time.
 * Keeps the last [maxLines], so a long session can't grow it forever.
 */
class OperationLog(private val maxLines: Int = 500) {

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun add(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        // Always a new list: StateFlow only notifies when the object changes
        _lines.update { (it + "[$time] $message").takeLast(maxLines) }
    }

    fun clear() {
        _lines.value = emptyList()
        add("Logs cleared")
    }
}

/**
 * BusyTracker - Tells whether any operation is running.
 *
 * It counts them instead of using a plain Boolean: with a Boolean, the first of two
 * overlapping operations to finish re-enabled the buttons while the other was still running.
 */
class BusyTracker {

    private val running = MutableStateFlow(0)
    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    /** Runs [block] as an operation, whatever way it ends (return, exception, cancellation) */
    suspend fun <T> track(block: suspend () -> T): T {
        running.update { it + 1 }
        _isBusy.value = true
        try {
            return block()
        } finally {
            running.update { it - 1 }
            _isBusy.value = running.value > 0
        }
    }
}
