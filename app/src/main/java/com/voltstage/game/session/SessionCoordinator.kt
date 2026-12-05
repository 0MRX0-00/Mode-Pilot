package com.voltstage.game.session

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.provider.Settings
import com.voltstage.game.BuildConfig
import com.voltstage.game.data.VoltStageStore
import com.voltstage.game.model.ActionReport
import com.voltstage.game.model.ActionStatus
import com.voltstage.game.model.ActiveSessionState
import com.voltstage.game.model.DiscoveredGame
import com.voltstage.game.model.ProcessState
import com.voltstage.game.model.SavedSystemState
import com.voltstage.game.model.SessionPhase
import com.voltstage.game.service.MonitorService
import com.voltstage.game.system.AccessInspector
import com.voltstage.game.system.AccessSnapshot
import com.voltstage.game.system.ShizukuBridge
import com.voltstage.game.system.ShizukuSnapshot
import com.voltstage.game.system.SystemAppsGuard
import com.voltstage.game.vpn.GameOnlyVpnService
import com.voltstage.game.vpn.VpnStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.math.roundToInt

class SessionCoordinator(private val context: Context) {

    private val appContext = context.applicationContext
    private val store = VoltStageStore(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessionMutex = Mutex()
    private var consecutiveDeadChecks = 0

    val shizukuBridge = ShizukuBridge(
        context = appContext,
        onReadyCallback = {
            log("INFO", "Shizuku", "Shizuku bridge connected")
            refreshAccess()
            scope.launch { tryAutoReconcileIfWaitingForShizuku() }
        },
        onDisconnectCallback = { reason ->
            log("WARN", "Shizuku", reason)
            refreshAccess()
            scope.launch { markProcessUnknownIfActive() }
        }
    )

    private val _discoveredGames = MutableStateFlow<List<DiscoveredGame>>(emptyList())
    val discoveredGames: StateFlow<List<DiscoveredGame>> = _discoveredGames.asStateFlow()

    private val _libraryPackages = MutableStateFlow<Set<String>>(emptySet())
    val libraryPackages: StateFlow<Set<String>> = _libraryPackages.asStateFlow()

    private val _monitoringEnabled = MutableStateFlow(store.isMonitoringEnabled())
    val monitoringEnabled: StateFlow<Boolean> = _monitoringEnabled.asStateFlow()

    private val _activeSession = MutableStateFlow(store.readActiveSession())
    val activeSession: StateFlow<ActiveSessionState?> = _activeSession.asStateFlow()

    private val _accessSnapshot = MutableStateFlow(
        AccessInspector.inspect(appContext, shizukuBridge.state.value)
    )
    val accessSnapshot: StateFlow<AccessSnapshot> = _accessSnapshot.asStateFlow()

    val shizukuState: StateFlow<ShizukuSnapshot> = shizukuBridge.state

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_PACKAGE_ADDED ||
                action == Intent.ACTION_PACKAGE_REMOVED ||
                action == Intent.ACTION_PACKAGE_REPLACED
            ) {
                rescanGames()
            }
        }
    }

    fun init() {
        shizukuBridge.init()
        registerPackageWatcher()
        rescanGames()
        reconcileInterruptedSessionAsync()
        syncMonitorService()
    }

    private fun registerPackageWatcher() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        runCatching { appContext.registerReceiver(packageChangeReceiver, filter) }
    }

    fun refreshAccess() {
        shizukuBridge.refreshStatus()
        _accessSnapshot.value = AccessInspector.inspect(appContext, shizukuBridge.state.value)
        syncMonitorService()
    }

    fun rescanGames() {
        scope.launch(Dispatchers.IO) {
            val games = SystemAppsGuard.discoverInstalledGames(appContext)
            _discoveredGames.value = games
            _libraryPackages.value = games.map { it.packageName }.toSet()
            log("INFO", "Library", "Auto-discovered ${games.size} installed game(s)")
        }
    }

    fun setMonitoringEnabled(enabled: Boolean): Boolean {
        if (enabled && !AccessInspector.hasUsageAccess(appContext)) {
            log("WARN", "Monitor", "Cannot enable auto-monitoring without Usage Access")
            refreshAccess()
            return false
        }
        store.setMonitoringEnabled(enabled)
        _monitoringEnabled.value = enabled
        log("INFO", "Monitor", if (enabled) "Automatic monitoring enabled" else "Automatic monitoring paused")
        syncMonitorService()
        return true
    }

    fun syncMonitorService() {
        val needMonitor = (_monitoringEnabled.value && AccessInspector.hasUsageAccess(appContext)) ||
            (_activeSession.value?.phase == SessionPhase.ACTIVE)
        runCatching { MonitorService.syncServiceState(appContext, needMonitor) }
            .onFailure { err -> log("WARN", "Monitor", "Monitor service sync skipped: ${err.message}") }
    }

    fun launchLibraryGame(packageName: String): Boolean {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(launchIntent)
        scope.launch {
            val trigger = if (_monitoringEnabled.value && AccessInspector.hasUsageAccess(appContext)) {
                "Launched from library"
            } else {
                "Launched from library (Usage Access needed for launcher auto-detect)"
            }
            startSession(packageName, trigger)
        }
        return true
    }

    fun reconcileInterruptedSessionAsync() {
        scope.launch {
            sessionMutex.withLock {
                val existing = _activeSession.value ?: store.readActiveSession() ?: return@withLock
                log("WARN", "Recovery", "Found incomplete session for ${existing.gameLabel} (${existing.phase})")
                reconcileLocked(existing, reason = "Recovered after app restart or device reboot")
            }
        }
    }

    private suspend fun tryAutoReconcileIfWaitingForShizuku() {
        sessionMutex.withLock {
            val existing = _activeSession.value ?: return@withLock
            if (existing.phase == SessionPhase.RECOVERY_REQUIRED && shizukuBridge.isReady()) {
                log("INFO", "Recovery", "Shizuku connected; restoring pending state for ${existing.gameLabel}")
                reconcileLocked(existing, reason = "Recovered once Shizuku became available")
            }
        }
    }

    suspend fun startSession(gamePackage: String, triggerSource: String) {
        sessionMutex.withLock {
            if (_activeSession.value != null) return@withLock

            consecutiveDeadChecks = 0
            val label = SystemAppsGuard.resolveAppLabel(appContext, gamePackage)
            val currentDnd = if (AccessInspector.hasDndAccess(appContext)) {
                appContext.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            } else null

            val saved = SavedSystemState(
                windowAnimScale = AccessInspector.readGlobalSetting(appContext, Settings.Global.WINDOW_ANIMATION_SCALE),
                transitionAnimScale = AccessInspector.readGlobalSetting(appContext, Settings.Global.TRANSITION_ANIMATION_SCALE),
                animatorScale = AccessInspector.readGlobalSetting(appContext, Settings.Global.ANIMATOR_DURATION_SCALE),
                animCaptured = true,
                peakRefreshRate = AccessInspector.readSystemSetting(appContext, "peak_refresh_rate"),
                minRefreshRate = AccessInspector.readSystemSetting(appContext, "min_refresh_rate"),
                userRefreshRate = AccessInspector.readSystemSetting(appContext, "user_refresh_rate"),
                refreshCaptured = true,
                previousDndFilter = currentDnd,
                dndCaptured = currentDnd != null
            )

            // Persist pre-session snapshot BEFORE modifying any device state.
            var session = ActiveSessionState(
                sessionId = UUID.randomUUID().toString().take(8),
                gamePackage = gamePackage,
                gameLabel = label,
                startedAtMs = System.currentTimeMillis(),
                triggerSource = triggerSource,
                phase = SessionPhase.ACTIVE,
                processState = if (shizukuBridge.isReady()) ProcessState.RUNNING else ProcessState.UNKNOWN,
                gameSeenRunning = false,
                savedState = saved
            )
            persistSession(session)
            log("INFO", "Session", "Started gaming session for $label ($triggerSource)")

            val reports = mutableListOf<ActionReport>()
            val shizukuReady = shizukuBridge.isReady()
            val userId = if (shizukuReady) queryCurrentUserId() else 0
            val librarySet = _libraryPackages.value

            // 1. Automatically suspend & force-stop eligible non-game user apps
            val eligibleNonGameApps = SystemAppsGuard.getEligibleNonGameUserPackages(
                appContext,
                activeGamePackage = gamePackage,
                libraryGamePackages = librarySet
            )

            val suspendedList = mutableListOf<String>()
            val forceStoppedList = mutableListOf<String>()

            if (!shizukuReady) {
                reports += ActionReport(
                    "suspend",
                    "Suspend non-game background apps",
                    ActionStatus.SKIPPED_NO_SHIZUKU,
                    "Shizuku not connected"
                )
                reports += ActionReport(
                    "force_stop",
                    "Force-stop non-game background apps",
                    ActionStatus.SKIPPED_NO_SHIZUKU,
                    "Shizuku not connected"
                )
            } else {
                var suspendFailed = 0
                for (pkg in eligibleNonGameApps) {
                    val res = shizukuBridge.suspendPackage(userId, pkg)
                    if (res.isSuccess && !res.stdout.contains("Exception", ignoreCase = true)) {
                        suspendedList += pkg
                    } else {
                        suspendFailed++
                    }
                }
                session = session.copy(suspendedPackages = suspendedList)
                persistSession(session)

                reports += if (eligibleNonGameApps.isEmpty()) {
                    ActionReport(
                        "suspend",
                        "Suspend non-game background apps",
                        ActionStatus.APPLIED,
                        "0 eligible non-game user apps to suspend"
                    )
                } else if (suspendedList.isNotEmpty()) {
                    val note = if (suspendFailed > 0) " ($suspendFailed skipped by OS)" else ""
                    ActionReport(
                        id = "suspend",
                        title = "Suspend non-game background apps",
                        applyStatus = ActionStatus.APPLIED,
                        applyDetail = "Suspended ${suspendedList.size}/${eligibleNonGameApps.size} non-game apps$note",
                        restoreStatus = ActionStatus.PENDING_RESTORE
                    )
                } else {
                    ActionReport(
                        id = "suspend",
                        title = "Suspend non-game background apps",
                        applyStatus = ActionStatus.FAILED,
                        applyDetail = "pm suspend rejected for ${eligibleNonGameApps.size} candidate apps"
                    )
                }

                var forceStopFailed = 0
                for (pkg in eligibleNonGameApps) {
                    val res = shizukuBridge.forceStopPackage(pkg)
                    if (res.isSuccess) forceStoppedList += pkg else forceStopFailed++
                }
                session = session.copy(forceStoppedPackages = forceStoppedList)
                persistSession(session)

                reports += if (eligibleNonGameApps.isEmpty()) {
                    ActionReport(
                        "force_stop",
                        "Force-stop non-game background apps",
                        ActionStatus.ONE_TIME_APPLIED,
                        "0 eligible non-game user apps",
                        restoreStatus = ActionStatus.NOT_NEEDED
                    )
                } else if (forceStoppedList.isNotEmpty()) {
                    val note = if (forceStopFailed > 0) " ($forceStopFailed skipped; suspension fallback active)" else ""
                    ActionReport(
                        id = "force_stop",
                        title = "Force-stop non-game background apps",
                        applyStatus = ActionStatus.ONE_TIME_APPLIED,
                        applyDetail = "Force-stopped ${forceStoppedList.size}/${eligibleNonGameApps.size} non-game apps$note",
                        restoreStatus = ActionStatus.NOT_NEEDED,
                        restoreDetail = "One-time stop (Android reopens apps on demand)"
                    )
                } else {
                    ActionReport(
                        id = "force_stop",
                        title = "Force-stop non-game background apps",
                        applyStatus = ActionStatus.FAILED,
                        applyDetail = "am force-stop blocked; using suspension fallback (${suspendedList.size} suspended)"
                    )
                }
            }

            // 2. Highest supported display refresh rate
            val maxHz = AccessInspector.querySupportedRefreshRates(appContext).maxOrNull()
            if (maxHz == null) {
                reports += ActionReport("refresh_rate", "Display refresh rate", ActionStatus.SKIPPED_UNSUPPORTED, "No display modes found")
            } else if (!shizukuReady) {
                reports += ActionReport("refresh_rate", "Display refresh rate", ActionStatus.SKIPPED_NO_SHIZUKU, "Shizuku not connected")
            } else {
                val targetStr = formatHz(maxHz)
                val r1 = shizukuBridge.putSetting("system", "peak_refresh_rate", targetStr)
                val r2 = shizukuBridge.putSetting("system", "min_refresh_rate", targetStr)
                val readBackPeak = AccessInspector.readSystemSetting(appContext, "peak_refresh_rate")
                val readBackMin = AccessInspector.readSystemSetting(appContext, "min_refresh_rate")
                if (r1.isSuccess && r2.isSuccess && readBackPeak != null) {
                    reports += ActionReport(
                        id = "refresh_rate",
                        title = "Display refresh rate",
                        applyStatus = ActionStatus.APPLIED,
                        applyDetail = "Set ${maxHz.roundToInt()} Hz (peak=$readBackPeak, min=$readBackMin)",
                        restoreStatus = ActionStatus.PENDING_RESTORE
                    )
                } else {
                    reports += ActionReport(
                        id = "refresh_rate",
                        title = "Display refresh rate",
                        applyStatus = ActionStatus.FAILED,
                        applyDetail = r1.stderr.ifBlank { r2.stderr }.ifBlank { "Unable to update refresh rate settings" }
                    )
                }
            }

            // 3. Reduce system animations (0.5x)
            if (!shizukuReady) {
                reports += ActionReport("animations", "Reduce system animations", ActionStatus.SKIPPED_NO_SHIZUKU, "Shizuku not connected")
            } else {
                val w = shizukuBridge.putSetting("global", "window_animation_scale", REDUCED_ANIM_SCALE)
                val t = shizukuBridge.putSetting("global", "transition_animation_scale", REDUCED_ANIM_SCALE)
                val a = shizukuBridge.putSetting("global", "animator_duration_scale", REDUCED_ANIM_SCALE)
                val verified = AccessInspector.readGlobalSetting(appContext, Settings.Global.WINDOW_ANIMATION_SCALE)
                if (w.isSuccess && t.isSuccess && a.isSuccess) {
                    reports += ActionReport(
                        id = "animations",
                        title = "Reduce system animations",
                        applyStatus = ActionStatus.APPLIED,
                        applyDetail = "Set animation scales to ${REDUCED_ANIM_SCALE}x (verified window=$verified)",
                        restoreStatus = ActionStatus.PENDING_RESTORE
                    )
                } else {
                    reports += ActionReport(
                        id = "animations",
                        title = "Reduce system animations",
                        applyStatus = ActionStatus.FAILED,
                        applyDetail = w.stderr.ifBlank { t.stderr }.ifBlank { a.stderr }.ifBlank { "Failed to update animation scales" }
                    )
                }
            }

            // 4. Do Not Disturb
            if (!AccessInspector.hasDndAccess(appContext)) {
                reports += ActionReport("dnd", "Do Not Disturb", ActionStatus.SKIPPED_NO_PERMISSION, "DND access not granted")
            } else {
                val nm = appContext.getSystemService(NotificationManager::class.java)
                val ok = runCatching {
                    nm?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    true
                }.getOrDefault(false)
                reports += if (ok) {
                    ActionReport(
                        id = "dnd",
                        title = "Do Not Disturb",
                        applyStatus = ActionStatus.APPLIED,
                        applyDetail = "Enabled Priority only",
                        restoreStatus = ActionStatus.PENDING_RESTORE
                    )
                } else {
                    ActionReport("dnd", "Do Not Disturb", ActionStatus.FAILED, "NotificationManager rejected filter update")
                }
            }

            // 5. Game-only internet (local VPN)
            if (VpnService.prepare(appContext) != null) {
                reports += ActionReport("vpn", "Game-only internet (local VPN)", ActionStatus.SKIPPED_NO_PERMISSION, "Android VPN approval required")
            } else if (AccessInspector.isExternalVpnActive(appContext)) {
                reports += ActionReport("vpn", "Game-only internet (local VPN)", ActionStatus.SKIPPED_EXTERNAL_VPN, "Another VPN is active; skipped so existing tunnel is not broken")
            } else {
                val blockedPkgs = SystemAppsGuard.getVpnUserBlockedPackages(appContext, gamePackage)
                if (blockedPkgs.isEmpty()) {
                    reports += ActionReport("vpn", "Game-only internet (local VPN)", ActionStatus.SKIPPED_UNSUPPORTED, "No other user-installed apps to block")
                } else {
                    GameOnlyVpnService.start(appContext, gamePackage, blockedPkgs)
                    var vpnState = VpnStateHolder.state.value
                    var waited = 0
                    while (!vpnState.active && vpnState.lastError == null && waited < 1500) {
                        delay(150)
                        waited += 150
                        vpnState = VpnStateHolder.state.value
                    }
                    if (vpnState.active) {
                        session = session.copy(vpnActive = true, vpnBlockedPackages = vpnState.blockedPackages)
                        persistSession(session)
                        reports += ActionReport(
                            id = "vpn",
                            title = "Game-only internet (local VPN)",
                            applyStatus = ActionStatus.APPLIED,
                            applyDetail = "Allowed $label; blocking ${vpnState.blockedPackages.size} user apps (system services keep network)",
                            restoreStatus = ActionStatus.PENDING_RESTORE
                        )
                    } else {
                        GameOnlyVpnService.stop(appContext)
                        reports += ActionReport(
                            id = "vpn",
                            title = "Game-only internet (local VPN)",
                            applyStatus = ActionStatus.FAILED,
                            applyDetail = vpnState.lastError ?: "Local VPN failed to start; normal internet preserved"
                        )
                    }
                }
            }

            session = session.copy(actions = reports)
            persistSession(session)
            refreshAccess()
            syncMonitorService()
        }
    }

    suspend fun pollActiveProcessState() {
        sessionMutex.withLock {
            val session = _activeSession.value ?: return@withLock
            if (session.phase != SessionPhase.ACTIVE) return@withLock

            if (session.vpnActive && !VpnStateHolder.state.value.active) {
                val updatedActions = session.actions.map { r ->
                    if (r.id == "vpn" && r.applyStatus == ActionStatus.APPLIED && r.restoreStatus == ActionStatus.PENDING_RESTORE) {
                        r.copy(restoreStatus = ActionStatus.RESTORED, restoreDetail = "Stopped via Android VPN settings / notification")
                    } else r
                }
                persistSession(session.copy(vpnActive = false, actions = updatedActions))
            }

            val current = _activeSession.value ?: return@withLock
            if (!shizukuBridge.isReady()) {
                if (current.processState != ProcessState.UNKNOWN) {
                    persistSession(current.copy(processState = ProcessState.UNKNOWN))
                }
                return@withLock
            }

            val alive = shizukuBridge.isProcessRunning(current.gamePackage)
            if (alive == null) {
                persistSession(current.copy(processState = ProcessState.UNKNOWN))
                return@withLock
            }

            if (alive) {
                consecutiveDeadChecks = 0
                if (!current.gameSeenRunning || current.processState != ProcessState.RUNNING) {
                    persistSession(current.copy(gameSeenRunning = true, processState = ProcessState.RUNNING))
                }
            } else {
                val ageMs = System.currentTimeMillis() - current.startedAtMs
                if (current.gameSeenRunning || ageMs > 10_000L) {
                    consecutiveDeadChecks++
                    if (consecutiveDeadChecks >= 2) {
                        log("INFO", "Session", "Detected ${current.gameLabel} process exited; restoring phone state")
                        reconcileLocked(
                            current.copy(processState = ProcessState.NOT_RUNNING),
                            reason = "Game closed or force-stopped"
                        )
                    }
                }
            }
        }
    }

    fun requestStopFromExternal(reason: String) {
        scope.launch {
            stopSessionAndRestore(reason)
        }
    }

    fun onVpnRevokedExternally() {
        scope.launch {
            sessionMutex.withLock {
                val session = _activeSession.value ?: return@withLock
                if (!session.vpnActive) return@withLock
                val updated = session.actions.map { r ->
                    if (r.id == "vpn" && r.applyStatus == ActionStatus.APPLIED) {
                        r.copy(restoreStatus = ActionStatus.RESTORED, restoreDetail = "VPN stopped externally")
                    } else r
                }
                persistSession(session.copy(vpnActive = false, actions = updated))
                log("WARN", "VPN", "Local VPN was stopped externally")
            }
        }
    }

    suspend fun stopSessionAndRestore(reason: String = "Manual Stop session and restore") {
        sessionMutex.withLock {
            val session = _activeSession.value ?: return@withLock
            reconcileLocked(session, reason)
        }
    }

    fun discardRecoverySnapshot() {
        scope.launch {
            sessionMutex.withLock {
                val session = _activeSession.value ?: return@withLock
                GameOnlyVpnService.stop(appContext)
                persistSession(null)
                log("WARN", "Recovery", "User dismissed incomplete recovery snapshot for ${session.gameLabel}")
                refreshAccess()
                syncMonitorService()
            }
        }
    }

    private suspend fun reconcileLocked(initial: ActiveSessionState, reason: String) {
        var session = initial.copy(phase = SessionPhase.RESTORING)
        persistSession(session)

        val updatedReports = session.actions.toMutableList()
        fun updateReport(id: String, status: ActionStatus, detail: String) {
            val idx = updatedReports.indexOfFirst { it.id == id }
            if (idx >= 0) {
                updatedReports[idx] = updatedReports[idx].copy(restoreStatus = status, restoreDetail = detail)
            }
        }

        if (session.vpnActive || VpnStateHolder.state.value.active) {
            GameOnlyVpnService.stop(appContext)
            session = session.copy(vpnActive = false)
            updateReport("vpn", ActionStatus.RESTORED, "Local VPN stopped; normal internet restored")
        }

        val prevDnd = session.savedState.previousDndFilter
        if (session.savedState.dndCaptured && prevDnd != null) {
            val dndReport = updatedReports.firstOrNull { it.id == "dnd" }
            if (dndReport?.applyStatus == ActionStatus.APPLIED && dndReport.restoreStatus != ActionStatus.RESTORED) {
                if (AccessInspector.hasDndAccess(appContext)) {
                    val ok = runCatching {
                        appContext.getSystemService(NotificationManager::class.java)?.setInterruptionFilter(prevDnd)
                        true
                    }.getOrDefault(false)
                    if (ok) {
                        updateReport("dnd", ActionStatus.RESTORED, "Restored previous interruption filter ($prevDnd)")
                    } else {
                        updateReport("dnd", ActionStatus.FAILED, "Could not restore Do Not Disturb filter")
                    }
                } else {
                    updateReport("dnd", ActionStatus.SKIPPED_NO_PERMISSION, "DND access revoked before restore")
                }
            }
        }

        val shizukuReady = shizukuBridge.isReady()
        val remainingSuspended = mutableListOf<String>()

        if (session.suspendedPackages.isNotEmpty()) {
            if (!shizukuReady) {
                remainingSuspended.addAll(session.suspendedPackages)
                updateReport("suspend", ActionStatus.PENDING_RESTORE, "Waiting for Shizuku to unsuspend ${session.suspendedPackages.size} app(s)")
            } else {
                val userId = queryCurrentUserId()
                var restoredCount = 0
                for (pkg in session.suspendedPackages) {
                    val res = shizukuBridge.unsuspendPackage(userId, pkg)
                    if (res.isSuccess && !res.stdout.contains("Exception", ignoreCase = true)) {
                        restoredCount++
                    } else {
                        remainingSuspended += pkg
                    }
                }
                if (remainingSuspended.isEmpty()) {
                    updateReport("suspend", ActionStatus.RESTORED, "Unsuspended all $restoredCount app(s)")
                } else {
                    updateReport("suspend", ActionStatus.FAILED, "Unsuspended $restoredCount; failed for ${remainingSuspended.size} app(s)")
                }
            }
        }

        val animAction = updatedReports.firstOrNull { it.id == "animations" }
        var animPendingShizuku = false
        if (animAction?.applyStatus == ActionStatus.APPLIED && animAction.restoreStatus != ActionStatus.RESTORED) {
            if (!shizukuReady) {
                animPendingShizuku = true
                updateReport("animations", ActionStatus.PENDING_RESTORE, "Waiting for Shizuku to restore animation scales")
            } else {
                val ss = session.savedState
                val okW = restoreSetting("global", Settings.Global.WINDOW_ANIMATION_SCALE, ss.windowAnimScale)
                val okT = restoreSetting("global", Settings.Global.TRANSITION_ANIMATION_SCALE, ss.transitionAnimScale)
                val okA = restoreSetting("global", Settings.Global.ANIMATOR_DURATION_SCALE, ss.animatorScale)
                if (okW && okT && okA) {
                    updateReport("animations", ActionStatus.RESTORED, "Restored pre-session animation scales (${ss.windowAnimScale ?: "default"})")
                } else {
                    updateReport("animations", ActionStatus.FAILED, "Failed to restore one or more animation scales")
                }
            }
        }

        val refreshAction = updatedReports.firstOrNull { it.id == "refresh_rate" }
        var refreshPendingShizuku = false
        if (refreshAction?.applyStatus == ActionStatus.APPLIED && refreshAction.restoreStatus != ActionStatus.RESTORED) {
            if (!shizukuReady) {
                refreshPendingShizuku = true
                updateReport("refresh_rate", ActionStatus.PENDING_RESTORE, "Waiting for Shizuku to restore refresh rate keys")
            } else {
                val ss = session.savedState
                val okPeak = restoreSetting("system", "peak_refresh_rate", ss.peakRefreshRate)
                val okMin = restoreSetting("system", "min_refresh_rate", ss.minRefreshRate)
                if (okPeak && okMin) {
                    updateReport(
                        "refresh_rate",
                        ActionStatus.RESTORED,
                        "Restored peak=${ss.peakRefreshRate ?: "unset"}, min=${ss.minRefreshRate ?: "unset"}"
                    )
                } else {
                    updateReport("refresh_rate", ActionStatus.FAILED, "Failed to restore system refresh rate keys")
                }
            }
        }

        session = session.copy(
            suspendedPackages = remainingSuspended,
            actions = updatedReports
        )

        val stillPendingShizuku = remainingSuspended.isNotEmpty() || animPendingShizuku || refreshPendingShizuku
        if (stillPendingShizuku) {
            val recoverySession = session.copy(
                phase = SessionPhase.RECOVERY_REQUIRED,
                recoveryReason = "Shizuku was unavailable during restore. Connect/grant Shizuku and tap Restore Now."
            )
            persistSession(recoverySession)
            log("WARN", "Recovery", "Restore incomplete for ${session.gameLabel}; waiting for Shizuku")
            refreshAccess()
            syncMonitorService()
            return
        }

        val hadFailure = updatedReports.any {
            it.restoreStatus == ActionStatus.FAILED || it.restoreStatus == ActionStatus.SKIPPED_NO_PERMISSION
        }
        persistSession(null)
        log(if (hadFailure) "WARN" else "INFO", "Session", "Ended ${session.gameLabel}: $reason")
        refreshAccess()
        syncMonitorService()
    }

    private suspend fun queryCurrentUserId(): Int = shizukuBridge.getCurrentUserId()

    private suspend fun restoreSetting(namespace: String, key: String, previousValue: String?): Boolean {
        val res = if (previousValue == null) {
            shizukuBridge.deleteSetting(namespace, key)
        } else {
            shizukuBridge.putSetting(namespace, key, previousValue)
        }
        return res.isSuccess
    }

    private suspend fun markProcessUnknownIfActive() {
        sessionMutex.withLock {
            val current = _activeSession.value ?: return@withLock
            if (current.phase == SessionPhase.ACTIVE && current.processState != ProcessState.UNKNOWN) {
                persistSession(current.copy(processState = ProcessState.UNKNOWN))
            }
        }
    }

    private fun persistSession(session: ActiveSessionState?) {
        store.writeActiveSession(session)
        _activeSession.value = session
    }

    private fun log(level: String, category: String, message: String) {
        if (BuildConfig.DEBUG) {
            android.util.Log.d("ModePilot/$category", "[$level] $message")
        }
    }

    private fun formatHz(hz: Float): String {
        val rounded = hz.roundToInt()
        return if (kotlin.math.abs(hz - rounded) < 0.05f) "$rounded.0" else hz.toString()
    }

    companion object {
        private const val REDUCED_ANIM_SCALE = "0.5"
    }
}
