package com.voltstage.game.system

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Display
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.voltstage.game.vpn.VpnStateHolder
import kotlin.math.roundToInt

enum class CapabilityLevel(val label: String) {
    READY("Ready"),
    NEEDS_PERMISSION("Needs Android permission"),
    NEEDS_SHIZUKU("Needs Shizuku"),
    BLOCKED("Unavailable / Blocked")
}

data class FeatureCapability(
    val id: String,
    val title: String,
    val level: CapabilityLevel,
    val summary: String,
    val deviceNote: String
)

data class AccessSnapshot(
    val usageAccessGranted: Boolean,
    val notificationsGranted: Boolean,
    val dndAccessGranted: Boolean,
    val vpnConsentGranted: Boolean,
    val externalVpnActive: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val supportedRefreshRatesHz: List<Float>,
    val maxRefreshRateHz: Float?,
    val currentWindowAnimScale: String?,
    val currentPeakRefreshRate: String?,
    val shizukuSnapshot: ShizukuSnapshot,
    val featureCapabilities: List<FeatureCapability>
) {
    val coreSetupComplete: Boolean
        get() = usageAccessGranted &&
            notificationsGranted &&
            shizukuSnapshot.status == ShizukuStatus.READY
}

object AccessInspector {

    fun inspect(context: Context, shizuku: ShizukuSnapshot): AccessSnapshot {
        val usageAccess = hasUsageAccess(context)
        val notifications = hasNotificationAccess(context)
        val dnd = hasDndAccess(context)
        val vpnConsent = VpnService.prepare(context) == null
        val externalVpn = isExternalVpnActive(context)
        val batteryIgnored = isIgnoringBatteryOptimizations(context)
        val refreshRates = querySupportedRefreshRates(context)
        val maxHz = refreshRates.maxOrNull()
        val windowAnim = readGlobalSetting(context, Settings.Global.WINDOW_ANIMATION_SCALE)
        val peakHz = readSystemSetting(context, "peak_refresh_rate")
        val shizukuReady = shizuku.status == ShizukuStatus.READY

        val capabilities = listOf(
            FeatureCapability(
                id = "detection",
                title = "Auto foreground game detection",
                level = if (usageAccess) CapabilityLevel.READY else CapabilityLevel.NEEDS_PERMISSION,
                summary = if (usageAccess) {
                    if (shizukuReady) "Usage Access + Shizuku process verification active"
                    else "Usage Access ready (process close check requires Shizuku; manual Stop stays available)"
                } else {
                    "Requires Android Usage Access permission"
                },
                deviceNote = "OriginOS 6 battery controls can suspend background polling unless set to High background power consumption."
            ),
            FeatureCapability(
                id = "suspend",
                title = "Suspend non-game background apps",
                level = if (shizukuReady) CapabilityLevel.READY else CapabilityLevel.NEEDS_SHIZUKU,
                summary = if (shizukuReady) "Automatically suspends eligible non-game apps and unsuspends on exit" else "Requires Shizuku",
                deviceNote = "Excludes all library games, protected system apps, keyboards, launcher, dialer, and accessibility services."
            ),
            FeatureCapability(
                id = "force_stop",
                title = "Force-stop non-game background apps",
                level = if (shizukuReady) CapabilityLevel.READY else CapabilityLevel.NEEDS_SHIZUKU,
                summary = if (shizukuReady) "Automatically force-stops eligible non-game user apps on session start" else "Requires Shizuku",
                deviceNote = "One-time stop per session with suspension fallback; protected components are never stopped."
            ),
            FeatureCapability(
                id = "refresh_rate",
                title = "Peak display refresh rate",
                level = when {
                    maxHz == null -> CapabilityLevel.BLOCKED
                    shizukuReady -> CapabilityLevel.READY
                    else -> CapabilityLevel.NEEDS_SHIZUKU
                },
                summary = if (maxHz != null) "Highest display mode: ${maxHz.roundToInt()} Hz" else "No display modes reported",
                deviceNote = "Writes system peak_refresh_rate/min_refresh_rate via Shizuku and verifies read-back. OriginOS 6 per-app frame policy or Ultra Game Mode may override individual games."
            ),
            FeatureCapability(
                id = "animations",
                title = "Reduce or disable system animations",
                level = if (shizukuReady) CapabilityLevel.READY else CapabilityLevel.NEEDS_SHIZUKU,
                summary = if (shizukuReady) "Current window scale: ${windowAnim ?: "default (1.0)"}" else "Requires Shizuku",
                deviceNote = "Saves exact window, transition, and animator scales before changing and restores them after exit."
            ),
            FeatureCapability(
                id = "dnd",
                title = "Do Not Disturb during session",
                level = if (dnd) CapabilityLevel.READY else CapabilityLevel.NEEDS_PERMISSION,
                summary = if (dnd) "Android Do Not Disturb access granted" else "Requires Android Do Not Disturb access",
                deviceNote = "Standard Android API; does not need Shizuku. Restores exact previous DND filter."
            ),
            FeatureCapability(
                id = "vpn",
                title = "Game-only internet (local VPN)",
                level = when {
                    externalVpn -> CapabilityLevel.BLOCKED
                    vpnConsent -> CapabilityLevel.READY
                    else -> CapabilityLevel.NEEDS_PERMISSION
                },
                summary = when {
                    externalVpn -> "Another VPN is active; VoltStage will not override it"
                    vpnConsent -> "On-device local VPN approved (game allowed, other user apps blocked)"
                    else -> "Requires Android VPN connection approval dialog"
                },
                deviceNote = "Runs strictly on-device with no remote server. Android system services and core connectivity keep network access."
            )
        )

        return AccessSnapshot(
            usageAccessGranted = usageAccess,
            notificationsGranted = notifications,
            dndAccessGranted = dnd,
            vpnConsentGranted = vpnConsent,
            externalVpnActive = externalVpn,
            batteryOptimizationIgnored = batteryIgnored,
            supportedRefreshRatesHz = refreshRates,
            maxRefreshRateHz = maxHz,
            currentWindowAnimScale = windowAnim,
            currentPeakRefreshRate = peakHz,
            shizukuSnapshot = shizuku,
            featureCapabilities = capabilities
        )
    }

    @Suppress("DEPRECATION") // unsafeCheckOpNoThrow required for minSdk 29..35 compatibility
    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasNotificationAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            if (perm != PackageManager.PERMISSION_GRANTED) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun hasDndAccess(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return nm.isNotificationPolicyAccessGranted
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isExternalVpnActive(context: Context): Boolean {
        if (VpnStateHolder.state.value.active) return false
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    fun querySupportedRefreshRates(context: Context): List<Float> {
        val dm = context.getSystemService(DisplayManager::class.java) ?: return emptyList()
        val display: Display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return emptyList()
        return display.supportedModes
            .map { it.refreshRate }
            .distinctBy { it.roundToInt() }
            .sorted()
    }

    fun readGlobalSetting(context: Context, key: String): String? = runCatching {
        Settings.Global.getString(context.contentResolver, key)
    }.getOrNull()

    fun readSystemSetting(context: Context, key: String): String? = runCatching {
        Settings.System.getString(context.contentResolver, key)
    }.getOrNull()
}
