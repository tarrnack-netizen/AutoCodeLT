package com.autocodelt.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class RunState {
    IDLE,
    RUNNING,
    PAUSED,
    STOPPED_FAILED,    // LT showed "فشل"
    STOPPED_UNKNOWN,   // unrecognised message / window problem: user must look
    STOPPED_ERROR,     // setup problem (field not found, no permission...)
    STOPPED_USER,
    COMPLETED
}

data class EngineStatus(
    val state: RunState = RunState.IDLE,
    val batchId: Long = 0,
    val message: String = "",
    val currentCode: String = "",
    /** Increments on every published status, lets the UI detect "new" terminal events. */
    val seq: Long = 0
) {
    val isTerminal: Boolean
        get() = state == RunState.STOPPED_FAILED || state == RunState.STOPPED_UNKNOWN ||
                state == RunState.STOPPED_ERROR || state == RunState.STOPPED_USER ||
                state == RunState.COMPLETED
}

/** Process-wide channel between the accessibility service/engine and the UI. */
object EngineBus {
    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status

    @Synchronized
    fun publish(state: RunState, batchId: Long, message: String = "", currentCode: String = "") {
        _status.value = EngineStatus(state, batchId, message, currentCode, _status.value.seq + 1)
    }
}
