package com.voltstage.game.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.voltstage.game.MainActivity
import com.voltstage.game.R
import com.voltstage.game.VoltStageApp
import com.voltstage.game.system.PrivilegedCommandValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.FileInputStream
import java.io.IOException

data class LocalVpnState(
    val active: Boolean = false,
    val allowedGamePackage: String? = null,
    val blockedPackages: List<String> = emptyList(),
    val lastError: String? = null
)

object VpnStateHolder {
    private val _state = MutableStateFlow(LocalVpnState())
    val state: StateFlow<LocalVpnState> = _state.asStateFlow()

    internal fun update(newState: LocalVpnState) {
        _state.value = newState
    }
}

/**
 * Local-only on-device VPN using Android VpnService.
 * Routes only other user-installed apps into a local blackhole TUN interface while keeping
 * the active game and Android system services outside the VPN tunnel. No remote server is used.
 */
class GameOnlyVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    @Volatile
    private var running = false
    private var drainThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnInternal(userRequestedRestore = false)
                return START_NOT_STICKY
            }
            ACTION_STOP_AND_RESTORE -> {
                stopVpnInternal(userRequestedRestore = true)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val allowedGame = intent.getStringExtra(EXTRA_ALLOWED_GAME)
                val blocked = intent.getStringArrayListExtra(EXTRA_BLOCKED_PACKAGES) ?: arrayListOf()
                startVpnInternal(allowedGame, blocked)
            }
        }
        return START_NOT_STICKY
    }

    private fun startVpnInternal(allowedGame: String?, blockedCandidates: List<String>) {
        if (!PrivilegedCommandValidator.isValidPackageName(allowedGame)) {
            VpnStateHolder.update(LocalVpnState(active = false, lastError = "Invalid active game package"))
            stopSelf()
            return
        }
        val safeAllowedGame = allowedGame!!.trim()
        if (prepare(this) != null) {
            VpnStateHolder.update(LocalVpnState(active = false, lastError = "Android VPN permission not granted"))
            stopSelf()
            return
        }

        val candidates = blockedCandidates
            .asSequence()
            .map { it.trim() }
            .filter { PrivilegedCommandValidator.isValidPackageName(it) }
            .distinct()
            .filter { it != safeAllowedGame && it != packageName }
            .toList()

        if (candidates.isEmpty()) {
            VpnStateHolder.update(
                LocalVpnState(
                    active = false,
                    allowedGamePackage = safeAllowedGame,
                    blockedPackages = emptyList(),
                    lastError = "No other user-installed apps to block"
                )
            )
            stopSelf()
            return
        }

        ensureChannel()
        val notif = buildNotification(safeAllowedGame, candidates.size)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        teardownTunOnly()

        val builder = Builder()
            .setSession(getString(R.string.vpn_session_name))
            .setMtu(1500)
            .addAddress("10.215.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addAddress("fd00:215::1", 128)
            .addRoute("::", 0)
            .setBlocking(true)

        val actuallyBlocked = mutableListOf<String>()
        for (pkg in candidates) {
            runCatching {
                builder.addAllowedApplication(pkg)
                actuallyBlocked.add(pkg)
            }
        }

        // Guard against addAllowedApplication(0 apps), which would route ALL device traffic into the sink.
        if (actuallyBlocked.isEmpty()) {
            VpnStateHolder.update(
                LocalVpnState(
                    active = false,
                    allowedGamePackage = safeAllowedGame,
                    blockedPackages = emptyList(),
                    lastError = "No valid user apps could be added to local VPN filter"
                )
            )
            stopSelfCleanly()
            return
        }

        val fd = runCatching { builder.establish() }.getOrNull()
        if (fd == null) {
            VpnStateHolder.update(
                LocalVpnState(
                    active = false,
                    allowedGamePackage = safeAllowedGame,
                    blockedPackages = emptyList(),
                    lastError = "Android failed to establish local VPN interface"
                )
            )
            stopSelfCleanly()
            return
        }

        tunInterface = fd
        running = true
        VpnStateHolder.update(
            LocalVpnState(
                active = true,
                allowedGamePackage = safeAllowedGame,
                blockedPackages = actuallyBlocked,
                lastError = null
            )
        )

        // Drain incoming packets from blocked apps so the local TUN queue stays empty.
        drainThread = Thread({
            val buffer = ByteArray(32767)
            try {
                FileInputStream(fd.fileDescriptor).use { input ->
                    while (running && !Thread.currentThread().isInterrupted) {
                        val read = input.read(buffer)
                        if (read < 0) break
                    }
                }
            } catch (_: IOException) {
                // Expected when TUN fd is closed on stop.
            }
        }, "voltstage-vpn-sink").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopVpnInternal(userRequestedRestore: Boolean) {
        teardownTunOnly()
        VpnStateHolder.update(LocalVpnState(active = false))
        stopSelfCleanly()
        if (userRequestedRestore) {
            (applicationContext as? VoltStageApp)?.coordinator
                ?.requestStopFromExternal("Stopped from local VPN notification")
        }
    }

    override fun onRevoke() {
        teardownTunOnly()
        VpnStateHolder.update(
            LocalVpnState(
                active = false,
                lastError = "VPN connection stopped from Android settings or replaced"
            )
        )
        (applicationContext as? VoltStageApp)?.coordinator?.onVpnRevokedExternally()
        stopSelfCleanly()
        super.onRevoke()
    }

    override fun onDestroy() {
        teardownTunOnly()
        if (VpnStateHolder.state.value.active) {
            VpnStateHolder.update(LocalVpnState(active = false))
        }
        super.onDestroy()
    }

    private fun teardownTunOnly() {
        running = false
        drainThread?.interrupt()
        drainThread = null
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun stopSelfCleanly() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Game-Only Local VPN",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows when ModePilot local VPN is blocking other user apps"
                }
            )
        }
    }

    private fun buildNotification(allowedGame: String, blockedCount: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopVpnIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, GameOnlyVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopSessionIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, GameOnlyVpnService::class.java).apply { action = ACTION_STOP_AND_RESTORE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_modepilot)
            .setContentTitle("Game-Only Internet Active (Local VPN)")
            .setContentText("Allowing $allowedGame · Blocking $blockedCount user apps")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop VPN", stopVpnIntent)
            .addAction(0, "Stop Session", stopSessionIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "voltstage_vpn"
        private const val NOTIFICATION_ID = 2002
        const val ACTION_START = "com.voltstage.game.vpn.START"
        const val ACTION_STOP = "com.voltstage.game.vpn.STOP"
        const val ACTION_STOP_AND_RESTORE = "com.voltstage.game.vpn.STOP_AND_RESTORE"
        const val EXTRA_ALLOWED_GAME = "allowed_game"
        const val EXTRA_BLOCKED_PACKAGES = "blocked_packages"

        fun start(context: Context, allowedGame: String, blockedPackages: List<String>) {
            val intent = Intent(context, GameOnlyVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ALLOWED_GAME, allowedGame)
                putStringArrayListExtra(EXTRA_BLOCKED_PACKAGES, ArrayList(blockedPackages))
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, GameOnlyVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
