package com.deeper1deep.instantreplay.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RecState(
    val recording: Boolean = false,
    val startedAtMs: Long = 0L,
    val bufferedSeconds: Int = 0,
    /** Looping position inside the current buffer cycle (display only). */
    val cycleSeconds: Int = 0,
    val saving: Boolean = false,
    val message: String? = null,
    val audioActive: Boolean = false,
    val blackScreenHint: Boolean = false,
)

/** Process-wide recorder status shared between the service and the UI. */
object RecorderState {
    private val _state = MutableStateFlow(RecState())
    val state: StateFlow<RecState> = _state.asStateFlow()

    fun update(block: (RecState) -> RecState) {
        _state.value = block(_state.value)
    }

    fun reset() {
        _state.value = RecState()
    }
}
