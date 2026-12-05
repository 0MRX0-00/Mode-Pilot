package com.voltstage.game.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.voltstage.game.MainActivity
import com.voltstage.game.R
import com.voltstage.game.VoltStageApp
import com.voltstage.game.model.ActiveSessionState
import com.voltstage.game.model.ProcessState
import com.voltstage.game.model.SessionPhase
import com.voltstage.game.system.AccessInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class MonitorTelemetry(
    val modeLabel: String = "Standby",
    val intervalMs: Long = 0L,
    val screenInteractive: Boolean = true
)

object MonitorTelemetryHolder {
    private val _state = MutableStateFlow(MonitorTelemetry())
    val state: StateFlow<MonitorTelemetry> = _state.asStateFlow()

    internal fun update(telemetry: MonitorTelemetry) {
        _state.value = telemetry
    }
}

/**
 * Battery-conscious foreground monitor without wake locks:
 * - Idle + screen off: pauses UsageStats polling until screen-on/unlock broadcast.
 * - Idle + screen on: polls incremental usage events every 5s, shortening to 2s for 15s
 *   after unlock or an app transition so game launches are caught quickly.
 * - Active session: checks game process liveness via Shizuku every 4s (15s when screen off)
 *   and restores only after full exit/force-stop.
 */
class MonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null
    private var lastQueriedMs: Long = 0L
    private var lastTransitionBoostUntilMs: Long = 0L
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    lastTransitionBoostUntilMs = System.currentTimeMillis() + TRANSITION_BOOST_WINDOW_MS
                    wakeSignal.trySend(Unit)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    wakeSignal.trySend(Unit)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            registerReceiver(screenReceiver, filter)
            screenReceiverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopLoopAndService()
                return START_NOT_STICKY
            }
            ACTION_STOP_SESSION -> {
                val app = applicationContext as VoltStageApp
                app.coordinator.requestStopFromExternal("Stopped from status notification")
                return START_STICKY
            }
        }

        ensureChannel()
        val app = applicationContext as VoltStageApp
        val notif = buildNotification(app.coordinator.activeSession.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        startMonitorLoop(app)
        return START_STICKY
    }

    private fun startMonitorLoop(app: VoltStageApp) {
        if (loopJob?.isActive == true) return
        val now = System.currentTimeMillis()
        lastQueriedMs = now - 3_000L
        lastTransitionBoostUntilMs = now + TRANSITION_BOOST_WINDOW_MS

        loopJob = scope.launch {
            var lastNotificationKey = ""
            val pm = getSystemService(PowerManager::class.java)

            while (isActive) {
                val coordinator = app.coordinator
                val active = coordinator.activeSession.value
                val monitoringOn = coordinator.monitoringEnabled.value
                val interactive = pm?.isInteractive ?: true

                if (!monitoringOn && active == null) {
                    stopLoopAndService()
                    break
                }

                val nextDelayMs: Long
                val modeLabel: String

                if (active != null && active.phase == SessionPhase.ACTIVE) {
                    coordinator.pollActiveProcessState()
                    nextDelayMs = if (interactive) ACTIVE_CHECK_MS else ACTIVE_SCREEN_OFF_CHECK_MS
                    modeLabel = if (interactive) "Active session check (4s)" else "Active session screen off (15s)"
                } else if (monitoringOn && AccessInspector.hasUsageAccess(this@MonitorService)) {
                    if (!interactive) {
                        nextDelayMs = IDLE_SCREEN_OFF_WAIT_MS
                        modeLabel = "Paused (screen off)"
                    } else {
                        val sawTransition = detectForegroundGame(coordinator)
                        val cur = System.currentTimeMillis()
                        if (sawTransition) {
                            lastTransitionBoostUntilMs = cur + TRANSITION_BOOST_WINDOW_MS
                        }
                        val inBoost = cur < lastTransitionBoostUntilMs
                        nextDelayMs = if (inBoost) IDLE_TRANSITION_MS else IDLE_BASE_MS
                        modeLabel = if (inBoost) "Transition boost (2s)" else "Idle adaptive (5s)"
                    }
                } else {
                    nextDelayMs = IDLE_BASE_MS
                    modeLabel = "Waiting for Usage Access"
                }

                MonitorTelemetryHolder.update(
                    MonitorTelemetry(
                        modeLabel = modeLabel,
                        intervalMs = nextDelayMs,
                        screenInteractive = interactive
                    )
                )

                val updated = coordinator.activeSession.value
                val notifKey = "${updated?.gamePackage}|${updated?.phase}|${updated?.processState}|$monitoringOn"
                if (notifKey != lastNotificationKey) {
                    lastNotificationKey = notifKey
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIFICATION_ID, buildNotification(updated))
                }

                withTimeoutOrNull(nextDelayMs) {
                    wakeSignal.receive()
                }
            }
        }
    }

    /**
     * Queries only incremental usage events since [lastQueriedMs]. Returns true if any app
     * transition occurred so the polling window can shorten briefly without staying tight while idle.
     */
    private suspend fun detectForegroundGame(coordinator: com.voltstage.game.session.SessionCoordinator): Boolean {
        val usm = getSystemService(UsageStatsManager::class.java) ?: return false
        val now = System.currentTimeMillis()
        val begin = (lastQueriedMs - 400L).coerceAtLeast(now - MAX_INCREMENTAL_WINDOW_MS)
        val events = runCatching { usm.queryEvents(begin, now) }.getOrNull() ?: return false
        lastQueriedMs = now

        val event = UsageEvents.Event()
        var latestResumedPkg: String? = null
        var latestTs = 0L
        var sawTransition = false
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                sawTransition = true
                if (event.timeStamp >= latestTs) {
                    latestTs = event.timeStamp
                    latestResumedPkg = event.packageName
                }
            }
        }

        val library = coordinator.libraryPackages.value
        if (latestResumedPkg != null && library.contains(latestResumedPkg)) {
            coordinator.startSession(latestResumedPkg, triggerSource = "Auto-detected in foreground")
        }
        return sawTransition
    }

    private fun stopLoopAndService() {
        loopJob?.cancel()
        loopJob = null
        MonitorTelemetryHolder.update(MonitorTelemetry(modeLabel = "Standby", intervalMs = 0L))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        loopJob?.cancel()
        wakeSignal.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "ModePilot Session Monitor",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Monitors library game launches and active gaming sessions"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(session: ActiveSessionState?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            201,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_modepilot)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)

        if (session == null) {
            builder.setContentTitle("ModePilot · Monitoring")
                .setContentText("Ready for discovered games")
        } else {
            val statusText = when (session.phase) {
                SessionPhase.RECOVERY_REQUIRED -> "Incomplete session needs restore"
                SessionPhase.RESTORING -> "Restoring pre-session state..."
                SessionPhase.ACTIVE -> when (session.processState) {
                    ProcessState.RUNNING -> "Gaming mode active · Process running"
                    ProcessState.UNKNOWN -> "Process state unknown · Tap Stop to restore"
                    ProcessState.NOT_RUNNING -> "Game closed · Finalizing restore"
                }
            }
            val stopIntent = PendingIntent.getService(
                this,
                202,
                Intent(this, MonitorService::class.java).apply { action = ACTION_STOP_SESSION },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.setContentTitle("${session.gameLabel} · Gaming mode active")
                .setContentText(statusText)
                .addAction(0, "Stop session and restore", stopIntent)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "voltstage_monitor"
        private const val NOTIFICATION_ID = 2001
        private const val IDLE_BASE_MS = 5_000L
        private const val IDLE_TRANSITION_MS = 2_000L
        private const val IDLE_SCREEN_OFF_WAIT_MS = 60_000L
        private const val ACTIVE_CHECK_MS = 4_000L
        private const val ACTIVE_SCREEN_OFF_CHECK_MS = 15_000L
        private const val TRANSITION_BOOST_WINDOW_MS = 15_000L
        private const val MAX_INCREMENTAL_WINDOW_MS = 15_000L

        const val ACTION_START = "com.voltstage.game.monitor.START"
        const val ACTION_STOP_SERVICE = "com.voltstage.game.monitor.STOP"
        const val ACTION_STOP_SESSION = "com.voltstage.game.monitor.STOP_SESSION"

        fun syncServiceState(context: Context, shouldRun: Boolean) {
            if (shouldRun) {
                val intent = Intent(context, MonitorService::class.java).apply {
                    action = ACTION_START
                }
                context.startForegroundService(intent)
            } else {
                val intent = Intent(context, MonitorService::class.java).apply {
                    action = ACTION_STOP_SERVICE
                }
                runCatching { context.startService(intent) }
            }
        }
    }
}
