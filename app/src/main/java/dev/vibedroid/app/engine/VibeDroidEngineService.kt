package dev.vibedroid.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.vibedroid.app.MainActivity
import dev.vibedroid.app.R
import dev.vibedroid.app.config.OpenCodeConfigManager
import dev.vibedroid.app.data.model.EngineError
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.model.EngineStatus
import dev.vibedroid.app.data.prefs.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Foreground data-sync service that owns the engine processes:
 *  - Smart Fallback Proxy (Bun, 127.0.0.1:4097)
 *  - OpenCode server (Bun, 127.0.0.1:4096)
 *
 * It regenerates router.json/opencode.json on every start, streams process output into
 * EngineStateHolder and publishes status through a low-importance notification.
 */
@AndroidEntryPoint
class VibeDroidEngineService : Service() {

    @Inject lateinit var bun: BunEngineManager
    @Inject lateinit var sandbox: LinuxSandboxManager
    @Inject lateinit var config: OpenCodeConfigManager
    @Inject lateinit var prefs: AppPreferences
    @Inject lateinit var holder: EngineStateHolder

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    @Volatile private var startJob: Job? = null
    @Volatile private var routerProcess: Process? = null
    @Volatile private var opencodeProcess: Process? = null
    @Volatile private var shuttingDown = false
    @Volatile private var foregroundStarted = false
    private val logJobs = CopyOnWriteArrayList<Job>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        holder.updateStatus {
            it.copy(
                rootfsInstalled = sandbox.isRootfsInstalled(),
                basePackagesInstalled = sandbox.isBasePackagesInstalled(),
                nativeReady = sandbox.areNativeLibsReady(),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_STOP -> {
                shutdownBlocking()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                stopSelf()
            }
            ACTION_START -> {
                beginForeground()
                launchStart(restart = false)
            }
            ACTION_RESTART -> {
                beginForeground()
                launchStart(restart = true)
            }
        }
        return START_NOT_STICKY
    }

    private fun beginForeground() {
        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        foregroundStarted = true
    }

    private fun launchStart(restart: Boolean) {
        if (startJob?.isActive == true) return
        startJob = scope.launch {
            if (restart) stopEngineInternal()
            startEngine()
        }
    }

    // -----------------------------------------------------------------------
    // Engine lifecycle
    // -----------------------------------------------------------------------

    private suspend fun startEngine() {
        shuttingDown = false
        val rootfsReady = sandbox.isRootfsInstalled()
        val packagesReady = sandbox.isBasePackagesInstalled()
        val nativeReady = sandbox.areNativeLibsReady()
        holder.updateStatus {
            it.copy(
                phase = EnginePhase.PREPARING,
                error = null,
                errorDetail = "",
                routerRunning = false,
                opencodeRunning = false,
                rootfsInstalled = rootfsReady,
                basePackagesInstalled = packagesReady,
                nativeReady = nativeReady,
            )
        }
        updateNotification()

        if (!nativeReady) {
            fail(EngineError.NATIVE_LIBS_MISSING, "missing: " + sandbox.missingNativeLibs().joinToString(", "))
            return
        }
        if (!rootfsReady) {
            fail(EngineError.ROOTFS_MISSING, "alpine-rootfs is not installed")
            return
        }

        try {
            // 1. Generate fresh router.json + opencode.json, copy assets, write wrappers.
            val providers = prefs.providers.first()
            val selectedModel = prefs.selectedModel.first()
            config.syncAll(providers, selectedModel)
            bun.prepareEnvironment()

            // 2. Start the fallback router.
            holder.updateStatus { it.copy(phase = EnginePhase.STARTING_ROUTER) }
            updateNotification()
            val router = bun.startRouter()
            routerProcess = router
            collectLogs(router, "router")
            val routerUp = waitForHttp(AppPreferences.ROUTER_PORT, "/health", 15_000, router)
            if (!router.isAlive) {
                fail(EngineError.ROUTER_FAILED, "router exited during startup")
                return
            }
            holder.updateStatus {
                it.copy(
                    routerRunning = routerUp,
                    routerPid = processPid(router),
                    phase = if (routerUp) EnginePhase.STARTING_OPENCODE else EnginePhase.STARTING_ROUTER,
                )
            }
            updateNotification()
            if (!routerUp) {
                fail(EngineError.ROUTER_FAILED, "router health check timed out")
                return
            }

            // 3. Start opencode serve.
            val entry = bun.resolveOpencodeEntry()
            if (entry == null) {
                fail(EngineError.OPENCODE_ENTRY_MISSING, "assets/opencode entry point not found")
                return
            }
            val opencode = bun.startOpencode(entry)
            opencodeProcess = opencode
            collectLogs(opencode, "opencode")
            val opencodeUp = waitForHttp(AppPreferences.OPENCODE_PORT, "/", 45_000, opencode)
            if (!opencode.isAlive) {
                fail(EngineError.OPENCODE_FAILED, "OpenCode process exited during startup")
                return
            }
            holder.updateStatus {
                it.copy(
                    phase = EnginePhase.RUNNING,
                    routerRunning = routerProcess?.isAlive == true,
                    opencodeRunning = opencode.isAlive,
                    opencodePid = processPid(opencode),
                    error = if (opencodeUp) null else null,
                    errorDetail = if (opencodeUp) "" else "OpenCode is still warming up",
                )
            }
            updateNotification()
        } catch (t: Throwable) {
            if (!shuttingDown) {
                fail(EngineError.UNKNOWN, t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private suspend fun stopEngineInternal() {
        shuttingDown = true
        holder.updateStatus { it.copy(phase = EnginePhase.STOPPING) }
        updateNotification()
        logJobs.forEach { it.cancel() }
        logJobs.clear()
        destroyProcess(opencodeProcess)
        destroyProcess(routerProcess)
        opencodeProcess = null
        routerProcess = null
        holder.setStatus(
            EngineStatus(
                phase = EnginePhase.STOPPED,
                rootfsInstalled = sandbox.isRootfsInstalled(),
                basePackagesInstalled = sandbox.isBasePackagesInstalled(),
                nativeReady = sandbox.areNativeLibsReady(),
            )
        )
        shuttingDown = false
        updateNotification()
    }

    private fun shutdownBlocking() {
        shuttingDown = true
        startJob?.cancel()
        logJobs.forEach { it.cancel() }
        logJobs.clear()
        destroyProcess(opencodeProcess)
        destroyProcess(routerProcess)
        opencodeProcess = null
        routerProcess = null
        holder.setStatus(
            EngineStatus(
                phase = EnginePhase.STOPPED,
                rootfsInstalled = sandbox.isRootfsInstalled(),
                basePackagesInstalled = sandbox.isBasePackagesInstalled(),
                nativeReady = sandbox.areNativeLibsReady(),
            )
        )
    }

    private fun fail(error: EngineError, detail: String) {
        holder.appendLog("[engine] ${error.name}: $detail")
        holder.updateStatus {
            it.copy(
                phase = EnginePhase.ERROR,
                error = error,
                errorDetail = detail,
                routerRunning = routerProcess?.isAlive == true,
                opencodeRunning = opencodeProcess?.isAlive == true,
            )
        }
        updateNotification()
    }

    private fun destroyProcess(process: Process?) {
        if (process == null) return
        runCatching { process.destroy() }
        val exited = runCatching { process.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!exited) {
            runCatching { process.destroyForcibly() }
        }
    }

    private fun processPid(process: Process): Long {
        return runCatching {
            val method = process.javaClass.getMethod("pid")
            (method.invoke(process) as? Long) ?: 0L
        }.getOrDefault(0L)
    }

    private fun collectLogs(process: Process, tag: String) {
        val job = scope.launch(Dispatchers.IO) {
            runCatching {
                process.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        holder.appendLog("[$tag] $line")
                    }
                }
            }
            if (shuttingDown) return@launch
            val where = if (process === opencodeProcess) "opencode" else "router"
            when (where) {
                "router" -> {
                    holder.updateStatus { it.copy(routerRunning = false) }
                    if (holder.status.value.phase == EnginePhase.RUNNING || holder.status.value.phase == EnginePhase.STARTING_OPENCODE) {
                        fail(EngineError.ROUTER_FAILED, "router process exited")
                    }
                }
                else -> {
                    holder.updateStatus { it.copy(opencodeRunning = false) }
                    if (holder.status.value.phase == EnginePhase.RUNNING) {
                        fail(EngineError.OPENCODE_FAILED, "OpenCode process exited")
                    }
                }
            }
        }
        logJobs.add(job)
    }

    private suspend fun waitForHttp(port: Int, path: String, timeoutMs: Long, process: Process?): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && scope.isActive) {
            if (shuttingDown) return false
            if (process != null && !process.isAlive) return false
            val reachable = withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder().url("http://127.0.0.1:$port$path").get().build()
                    okHttp.newCall(request).execute().use { true }
                }.getOrDefault(false)
            }
            if (reachable) return true
            delay(350)
        }
        return false
    }

    // -----------------------------------------------------------------------
    // Notification
    // -----------------------------------------------------------------------

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val phase = holder.status.value.phase
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, VibeDroidEngineService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(notificationTextRes(phase)))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun notificationTextRes(phase: EnginePhase): Int = when (phase) {
        EnginePhase.RUNNING -> R.string.notif_text_running
        EnginePhase.STOPPED, EnginePhase.STOPPING -> R.string.notif_text_stopped
        EnginePhase.ERROR -> R.string.notif_text_error
        else -> R.string.notif_text_starting
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        }
    }

    override fun onDestroy() {
        shutdownBlocking()
        foregroundStarted = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "dev.vibedroid.app.action.START_ENGINE"
        const val ACTION_STOP = "dev.vibedroid.app.action.STOP_ENGINE"
        const val ACTION_RESTART = "dev.vibedroid.app.action.RESTART_ENGINE"
        const val CHANNEL_ID = "vibedroid_engine"
        const val NOTIFICATION_ID = 4096
    }
}

/** Convenience helpers to command the engine service from UI/ViewModels. */
object EngineCommands {
    fun start(context: Context) {
        val intent = Intent(context, VibeDroidEngineService::class.java).setAction(VibeDroidEngineService.ACTION_START)
        ContextCompat.startForegroundService(context, intent)
    }

    fun restart(context: Context) {
        val intent = Intent(context, VibeDroidEngineService::class.java).setAction(VibeDroidEngineService.ACTION_RESTART)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        // stopService triggers onDestroy(), which tears the Bun processes down synchronously.
        context.stopService(Intent(context, VibeDroidEngineService::class.java))
    }
}
