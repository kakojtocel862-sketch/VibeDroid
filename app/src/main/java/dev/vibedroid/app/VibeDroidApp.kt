package dev.vibedroid.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import dev.vibedroid.app.config.OpenCodeConfigManager
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.engine.EngineStateHolder
import dev.vibedroid.app.engine.LinuxSandboxManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class VibeDroidApp : Application() {

    @Inject lateinit var prefs: AppPreferences
    @Inject lateinit var config: OpenCodeConfigManager
    @Inject lateinit var holder: EngineStateHolder
    @Inject lateinit var sandbox: LinuxSandboxManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        holder.updateStatus {
            it.copy(
                rootfsInstalled = sandbox.isRootfsInstalled(),
                basePackagesInstalled = sandbox.isBasePackagesInstalled(),
                nativeReady = sandbox.areNativeLibsReady(),
            )
        }
        // Keep router.json and opencode.json in sync with the key pool and model
        // selection even while the engine is stopped, so manual edits to
        // opencode.json are preserved and merged when the user later saves or starts.
        appScope.launch {
            config.ensureDirectories()
            combine(prefs.providers, prefs.selectedModel) { providers, model ->
                providers to model
            }.collect { (providers, model) ->
                runCatching { config.syncAll(providers, model) }
            }
        }
    }
}
