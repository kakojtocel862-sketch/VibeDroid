package dev.vibedroid.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.engine.EngineCommands
import dev.vibedroid.app.engine.EngineStateHolder
import dev.vibedroid.app.engine.LinuxSandboxManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val prefs: AppPreferences,
    private val sandbox: LinuxSandboxManager,
    private val holder: EngineStateHolder,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    /** null while the preference is still loading; true when onboarding is complete. */
    val onboardingDone: StateFlow<Boolean?> = prefs.onboardingDone
        .map { it as Boolean? }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            val done = prefs.onboardingDone.first()
            val autoStart = prefs.autoStart.first()
            val phase = holder.status.value.phase
            if (done && autoStart && sandbox.isRootfsInstalled() && sandbox.areNativeLibsReady() &&
                (phase == EnginePhase.STOPPED || phase == EnginePhase.ERROR)
            ) {
                EngineCommands.start(appContext)
            }
        }
    }
}
