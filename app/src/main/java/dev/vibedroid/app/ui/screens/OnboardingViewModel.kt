package dev.vibedroid.app.ui.screens

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.EngineStatus
import dev.vibedroid.app.data.model.InstallState
import dev.vibedroid.app.data.model.InstallStep
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.engine.EngineCommands
import dev.vibedroid.app.engine.EngineStateHolder
import dev.vibedroid.app.engine.LinuxSandboxManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OnboardingUiState(
    val nativeReady: Boolean = false,
    val missingLibs: List<String> = emptyList(),
    val rootfsInstalled: Boolean = false,
    val packagesInstalled: Boolean = false,
    val engine: EngineStatus = EngineStatus(),
    val install: InstallState = InstallState(),
    val logs: List<String> = emptyList(),
    val rootfsError: String? = null,
    val packagesError: String? = null,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sandbox: LinuxSandboxManager,
    private val prefs: AppPreferences,
    private val holder: EngineStateHolder,
) : ViewModel() {

    private data class Errors(val rootfs: String?, val packages: String?)

    private val rootfsError = MutableStateFlow<String?>(null)
    private val packagesError = MutableStateFlow<String?>(null)

    val state: StateFlow<OnboardingUiState> = combine(
        holder.install,
        holder.status,
        holder.logs,
        combine(rootfsError, packagesError, ::Errors),
    ) { install, status, logs, errors ->
        val rootfsReady = sandbox.isRootfsInstalled()
        val packagesReady = sandbox.isBasePackagesInstalled()
        OnboardingUiState(
            nativeReady = status.nativeReady,
            missingLibs = sandbox.missingNativeLibs(),
            rootfsInstalled = rootfsReady,
            packagesInstalled = packagesReady,
            engine = status,
            install = install.copy(
                rootfsReady = rootfsReady || install.rootfsReady,
                packagesReady = packagesReady || install.packagesReady,
            ),
            logs = logs,
            rootfsError = errors.rootfs,
            packagesError = errors.packages,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = OnboardingUiState(
            nativeReady = sandbox.areNativeLibsReady(),
            missingLibs = sandbox.missingNativeLibs(),
            rootfsInstalled = sandbox.isRootfsInstalled(),
            packagesInstalled = sandbox.isBasePackagesInstalled(),
        ),
    )

    init {
        holder.updateStatus {
            it.copy(
                rootfsInstalled = sandbox.isRootfsInstalled(),
                basePackagesInstalled = sandbox.isBasePackagesInstalled(),
                nativeReady = sandbox.areNativeLibsReady(),
            )
        }
    }

    fun installRootfs() {
        if (holder.install.value.running) return
        rootfsError.value = null
        packagesError.value = null
        holder.clearLogs()
        holder.setInstall(
            InstallState(running = true, step = InstallStep.DOWNLOADING, progress = 0, rootfsReady = false, packagesReady = false)
        )
        viewModelScope.launch {
            val result = sandbox.installRootfs { step, percent, detail ->
                holder.updateInstall {
                    it.copy(
                        step = step,
                        progress = percent,
                        detail = detail,
                        running = step != InstallStep.DONE,
                    )
                }
            }
            result.onSuccess {
                holder.updateInstall {
                    it.copy(
                        running = false,
                        step = InstallStep.DONE,
                        progress = 100,
                        detail = "",
                        error = null,
                        rootfsReady = true,
                        packagesReady = sandbox.isBasePackagesInstalled(),
                    )
                }
                holder.updateStatus {
                    it.copy(
                        rootfsInstalled = true,
                        basePackagesInstalled = sandbox.isBasePackagesInstalled(),
                    )
                }
            }.onFailure { throwable ->
                val message = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
                holder.appendLog(message)
                holder.updateInstall { it.copy(running = false, error = message) }
                rootfsError.value = message
            }
        }
    }

    fun installPackages() {
        if (holder.install.value.running) return
        if (!sandbox.isRootfsInstalled()) {
            packagesError.value = context.getString(R.string.error_engine_rootfs_missing)
            return
        }
        packagesError.value = null
        rootfsError.value = null
        holder.updateInstall {
            it.copy(running = true, step = InstallStep.PACKAGES, detail = "", error = null, packagesReady = false)
        }
        viewModelScope.launch {
            val result = sandbox.installBasePackages { line -> holder.appendLog(line) }
            result.onSuccess { exit ->
                if (exit == 0) {
                    holder.updateInstall {
                        it.copy(running = false, step = InstallStep.DONE, packagesReady = true, error = null)
                    }
                    holder.updateStatus { it.copy(basePackagesInstalled = true) }
                } else {
                    val message = context.getString(R.string.engine_terminal_done, exit)
                    holder.updateInstall { it.copy(running = false, error = message) }
                    packagesError.value = message
                }
            }.onFailure { throwable ->
                val message = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
                holder.updateInstall { it.copy(running = false, error = message) }
                packagesError.value = message
            }
        }
    }

    fun startEngine() {
        EngineCommands.start(context)
    }

    fun finish() {
        viewModelScope.launch {
            prefs.setOnboardingDone(true)
        }
    }
}
