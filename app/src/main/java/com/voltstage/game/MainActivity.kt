package com.voltstage.game

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voltstage.game.model.SessionPhase
import com.voltstage.game.service.MonitorTelemetryHolder
import com.voltstage.game.ui.AboutScreen
import com.voltstage.game.ui.HomeScreen
import com.voltstage.game.ui.LibraryScreen
import com.voltstage.game.ui.RecoveryScreen
import com.voltstage.game.ui.SetupScreen
import com.voltstage.game.ui.StatusPill
import com.voltstage.game.ui.Tone
import com.voltstage.game.ui.VoltColors
import com.voltstage.game.ui.VoltStageTheme
import com.voltstage.game.vpn.VpnStateHolder
import kotlinx.coroutines.launch

private enum class MainTab(val label: String) {
    HOME("Home"),
    LIBRARY("Library"),
    SETUP("Setup")
}

private enum class OverlayPage {
    NONE,
    RECOVERY,
    ABOUT
}

class MainActivity : ComponentActivity() {

    private val coordinator by lazy { (application as VoltStageApp).coordinator }

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            coordinator.refreshAccess()
        }

    private val vpnConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            coordinator.refreshAccess()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VoltStageTheme {
                VoltStageRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        coordinator.refreshAccess()
        coordinator.rescanGames()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun VoltStageRoot() {
        val scope = rememberCoroutineScope()
        val access by coordinator.accessSnapshot.collectAsStateWithLifecycle()
        val monitoring by coordinator.monitoringEnabled.collectAsStateWithLifecycle()
        val telemetry by MonitorTelemetryHolder.state.collectAsStateWithLifecycle()
        val discoveredGames by coordinator.discoveredGames.collectAsStateWithLifecycle()
        val activeSession by coordinator.activeSession.collectAsStateWithLifecycle()
        val vpnState by VpnStateHolder.state.collectAsStateWithLifecycle()

        var tab by remember { mutableStateOf(MainTab.HOME) }
        var overlay by remember { mutableStateOf(OverlayPage.NONE) }

        LaunchedEffect(activeSession?.phase) {
            if (activeSession?.phase == SessionPhase.RECOVERY_REQUIRED) {
                overlay = OverlayPage.RECOVERY
            }
        }

        Scaffold(
            containerColor = VoltColors.Canvas,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            "ModePilot",
                            color = VoltColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    actions = {
                        val badgeText = when {
                            activeSession?.phase == SessionPhase.RECOVERY_REQUIRED -> "Recovery needed"
                            activeSession != null -> "Gaming mode active"
                            !access.coreSetupComplete -> "Needs permission"
                            monitoring -> "Monitoring"
                            else -> "Paused"
                        }
                        val badgeTone = when {
                            activeSession?.phase == SessionPhase.RECOVERY_REQUIRED -> Tone.DANGER
                            activeSession != null -> Tone.READY
                            !access.coreSetupComplete -> Tone.WARN
                            monitoring -> Tone.INFO
                            else -> Tone.MUTED
                        }
                        StatusPill(badgeText, badgeTone, modifier = Modifier.padding(end = 12.dp))
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = VoltColors.Canvas)
                )
            },
            bottomBar = {
                if (overlay == OverlayPage.NONE) {
                    NavigationBar(containerColor = VoltColors.SurfaceCard) {
                        MainTab.entries.forEach { item ->
                            NavigationBarItem(
                                selected = tab == item,
                                onClick = { tab = item },
                                icon = { Text(item.label.take(1), fontWeight = FontWeight.Bold) },
                                label = { Text(item.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = VoltColors.Emerald,
                                    selectedTextColor = VoltColors.Emerald,
                                    unselectedIconColor = VoltColors.TextSecondary,
                                    unselectedTextColor = VoltColors.TextSecondary,
                                    indicatorColor = VoltColors.Emerald.copy(alpha = 0.14f)
                                )
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (overlay) {
                    OverlayPage.RECOVERY -> RecoveryScreen(
                        session = activeSession,
                        access = access,
                        onRequestShizuku = { requestShizukuOrOpenApp() },
                        onRefresh = { coordinator.refreshAccess() },
                        onRestoreNow = {
                            scope.launch {
                                coordinator.stopSessionAndRestore("Manual recovery restore")
                                if (coordinator.activeSession.value == null) {
                                    overlay = OverlayPage.NONE
                                }
                            }
                        },
                        onDismissSnapshot = {
                            coordinator.discardRecoverySnapshot()
                            overlay = OverlayPage.NONE
                        },
                        onBack = { overlay = OverlayPage.NONE }
                    )
                    OverlayPage.ABOUT -> AboutScreen(
                        onBack = { overlay = OverlayPage.NONE }
                    )
                    OverlayPage.NONE -> when (tab) {
                        MainTab.HOME -> HomeScreen(
                            access = access,
                            monitoringEnabled = monitoring,
                            telemetry = telemetry,
                            discoveredGamesCount = discoveredGames.size,
                            activeSession = activeSession,
                            vpnState = vpnState,
                            onToggleMonitoring = { enabled ->
                                if (!coordinator.setMonitoringEnabled(enabled)) {
                                    Toast.makeText(this@MainActivity, "Grant Usage Access first", Toast.LENGTH_SHORT).show()
                                    tab = MainTab.SETUP
                                }
                            },
                            onStopSession = {
                                scope.launch {
                                    coordinator.stopSessionAndRestore("Manual Stop session and restore")
                                    if (coordinator.activeSession.value?.phase == SessionPhase.RECOVERY_REQUIRED) {
                                        overlay = OverlayPage.RECOVERY
                                    }
                                }
                            },
                            onOpenRecovery = { overlay = OverlayPage.RECOVERY },
                            onOpenSetup = { tab = MainTab.SETUP }
                        )
                        MainTab.LIBRARY -> LibraryScreen(
                            games = discoveredGames,
                            detectedGamePackage = activeSession?.gamePackage,
                            onRescan = { coordinator.rescanGames() },
                            onLaunchGame = { pkg ->
                                if (!coordinator.launchLibraryGame(pkg)) {
                                    Toast.makeText(this@MainActivity, "Unable to launch $pkg", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                        MainTab.SETUP -> SetupScreen(
                            access = access,
                            onRequestShizuku = { requestShizukuOrOpenApp() },
                            onOpenShizukuApp = { openShizukuApp() },
                            onOpenUsageAccess = { safeStartActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
                            onRequestNotifications = { requestNotificationPermissionOrSettings() },
                            onOpenDndSettings = { safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
                            onRequestVpnConsent = { requestVpnApproval() },
                            onOpenVpnSettings = { safeStartActivity(Intent(Settings.ACTION_VPN_SETTINGS)) },
                            onOpenAppDetails = { openAppDetailsSettings() },
                            onOpenAbout = { overlay = OverlayPage.ABOUT },
                            onRefresh = { coordinator.refreshAccess() }
                        )
                    }
                }
            }
        }
    }

    private fun requestShizukuOrOpenApp() {
        if (!coordinator.shizukuBridge.requestPermission()) {
            openShizukuApp()
        }
    }

    private fun openShizukuApp() {
        val intent = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (intent != null) {
            startActivity(intent)
        } else {
            Toast.makeText(this, "Shizuku is not installed on this phone", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestNotificationPermissionOrSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !coordinator.accessSnapshot.value.notificationsGranted
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            safeStartActivity(intent)
        }
    }

    private fun requestVpnApproval() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnConsentLauncher.launch(prepareIntent)
        } else {
            coordinator.refreshAccess()
            Toast.makeText(this, "Local VPN consent already granted", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        }
        safeStartActivity(intent)
    }

    private fun safeStartActivity(intent: Intent): Boolean {
        return runCatching {
            startActivity(intent)
            true
        }.getOrElse {
            Toast.makeText(this, "Settings screen unavailable on this ROM", Toast.LENGTH_SHORT).show()
            false
        }
    }
}
