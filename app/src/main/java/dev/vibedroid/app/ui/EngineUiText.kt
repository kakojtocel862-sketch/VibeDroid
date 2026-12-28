package dev.vibedroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.EngineError
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.model.EngineStatus

@Composable
fun enginePhaseText(phase: EnginePhase): String = stringResource(
    when (phase) {
        EnginePhase.STOPPED -> R.string.engine_phase_stopped
        EnginePhase.PREPARING -> R.string.engine_phase_preparing
        EnginePhase.STARTING_ROUTER -> R.string.engine_phase_starting_router
        EnginePhase.STARTING_OPENCODE -> R.string.engine_phase_starting_opencode
        EnginePhase.RUNNING -> R.string.engine_phase_running
        EnginePhase.ERROR -> R.string.engine_phase_error
        EnginePhase.STOPPING -> R.string.engine_phase_stopping
    }
)

@Composable
fun engineErrorText(status: EngineStatus): String {
    val baseRes = when (status.error) {
        EngineError.ROOTFS_MISSING -> R.string.error_engine_rootfs_missing
        EngineError.NATIVE_LIBS_MISSING -> R.string.error_engine_libs_missing
        EngineError.OPENCODE_ENTRY_MISSING -> R.string.error_engine_entry_missing
        EngineError.ROUTER_FAILED -> R.string.error_engine_router_failed
        EngineError.OPENCODE_FAILED -> R.string.error_engine_opencode_failed
        EngineError.START_TIMEOUT -> R.string.error_engine_start_timeout
        EngineError.UNKNOWN, null -> R.string.error_unknown
    }
    val base = stringResource(baseRes)
    val detail = status.errorDetail.trim()
    val showDetail = detail.isNotEmpty() && (status.error == EngineError.UNKNOWN ||
        status.error == EngineError.ROUTER_FAILED ||
        status.error == EngineError.OPENCODE_FAILED ||
        status.error == EngineError.START_TIMEOUT)
    return if (showDetail) {
        stringResource(
            R.string.error_with_reason,
            stringResource(R.string.common_colon_pair, base, detail),
        )
    } else {
        base
    }
}
