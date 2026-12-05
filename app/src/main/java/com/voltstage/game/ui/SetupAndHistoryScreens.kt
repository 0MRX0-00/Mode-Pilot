package com.voltstage.game.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.voltstage.game.BuildConfig
import com.voltstage.game.R
import com.voltstage.game.system.AccessSnapshot
import com.voltstage.game.system.ShizukuStatus

@Composable
fun SetupScreen(
    access: AccessSnapshot,
    onRequestShizuku: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onOpenUsageAccess: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenDndSettings: () -> Unit,
    onRequestVpnConsent: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenAbout: () -> Unit,
    onRefresh: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader("Setup Checklist", "Required once; automatic mode runs afterwards")
                TextButton(onClick = onRefresh) {
                    Text("Refresh", color = VoltColors.Cyan)
                }
            }
        }

        if (access.coreSetupComplete) {
            item {
                StageCard(borderColor = VoltColors.Emerald) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Core setup complete",
                            color = VoltColors.Emerald,
                            fontWeight = FontWeight.Bold
                        )
                        StatusPill("Ready", Tone.READY)
                    }
                    Text(
                        "Automatic detection, app management, refresh rate, and animations are armed.",
                        color = VoltColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 1. Shizuku
        item {
            val shizuku = access.shizukuSnapshot
            val tone = when (shizuku.status) {
                ShizukuStatus.READY -> Tone.READY
                ShizukuStatus.CONNECTING -> Tone.INFO
                ShizukuStatus.PERMISSION_REQUIRED, ShizukuStatus.STOPPED -> Tone.WARN
                ShizukuStatus.NOT_INSTALLED, ShizukuStatus.DISCONNECTED -> Tone.DANGER
            }
            SetupItemCard(
                title = "1. Shizuku (No Root)",
                statusText = if (shizuku.status == ShizukuStatus.READY) "Ready" else shizuku.status.label,
                tone = tone,
                whyNeeded = "Suspends/stops background apps, applies refresh rate and animation scales, and detects game exit.",
                primaryLabel = when (shizuku.status) {
                    ShizukuStatus.PERMISSION_REQUIRED -> "Grant Shizuku"
                    ShizukuStatus.READY -> "Connected"
                    else -> "Open Shizuku"
                },
                primaryEnabled = shizuku.status != ShizukuStatus.READY,
                onPrimaryClick = {
                    if (shizuku.status == ShizukuStatus.PERMISSION_REQUIRED) onRequestShizuku()
                    else onOpenShizukuApp()
                }
            )
        }

        // 2. Usage Access
        item {
            SetupItemCard(
                title = "2. Usage Access",
                statusText = if (access.usageAccessGranted) "Ready" else "Required",
                tone = if (access.usageAccessGranted) Tone.READY else Tone.WARN,
                whyNeeded = "Detects when a discovered game enters the foreground.",
                primaryLabel = if (access.usageAccessGranted) "Usage Settings" else "Grant Usage Access",
                onPrimaryClick = onOpenUsageAccess
            )
        }

        // 3. Notifications
        item {
            SetupItemCard(
                title = "3. Notifications",
                statusText = if (access.notificationsGranted) "Ready" else "Required",
                tone = if (access.notificationsGranted) Tone.READY else Tone.WARN,
                whyNeeded = "Displays active session status and the Stop & restore action.",
                primaryLabel = if (access.notificationsGranted) "Notification Settings" else "Grant Notifications",
                onPrimaryClick = onRequestNotifications
            )
        }

        // 4. Do Not Disturb Access
        item {
            SetupItemCard(
                title = "4. Do Not Disturb Access",
                statusText = if (access.dndAccessGranted) "Ready" else "Optional",
                tone = if (access.dndAccessGranted) Tone.READY else Tone.MUTED,
                whyNeeded = "Enables Priority DND during games and restores your previous state.",
                primaryLabel = "DND Settings",
                onPrimaryClick = onOpenDndSettings
            )
        }

        // 5. Local VPN Consent
        item {
            SetupItemCard(
                title = "5. Local VPN (Game-Only Internet)",
                statusText = when {
                    access.externalVpnActive -> "Other VPN"
                    access.vpnConsentGranted -> "Ready"
                    else -> "Optional"
                },
                tone = when {
                    access.externalVpnActive -> Tone.DANGER
                    access.vpnConsentGranted -> Tone.READY
                    else -> Tone.MUTED
                },
                whyNeeded = "On-device VPN (no remote server) blocking other user apps during sessions; system services stay online.",
                primaryLabel = if (access.vpnConsentGranted) "Android VPN Settings" else "Approve Local VPN",
                onPrimaryClick = if (access.vpnConsentGranted) onOpenVpnSettings else onRequestVpnConsent
            )
        }

        // 6. Optional OriginOS 6 Background Note
        item {
            StageCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "OriginOS 6 Battery & Background",
                        color = VoltColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    StatusPill(
                        if (access.batteryOptimizationIgnored) "Unrestricted" else "Standard",
                        if (access.batteryOptimizationIgnored) Tone.READY else Tone.INFO
                    )
                }
                Text(
                    "ModePilot uses adaptive polling (5s idle, paused when screen off) without forcing unrestricted battery use. " +
                        "If OriginOS kills monitoring during heavy games, open App Info → Battery to allow High background power consumption (may raise idle battery use).",
                    color = VoltColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onOpenAppDetails, modifier = Modifier.fillMaxWidth()) {
                    Text("Open App Battery Info")
                }
            }
        }

        item {
            OutlinedButton(onClick = onOpenAbout, modifier = Modifier.fillMaxWidth()) {
                Text("About ModePilot & Privacy")
            }
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader("About ModePilot", "Version ${BuildConfig.VERSION_NAME}")
                TextButton(onClick = onBack) {
                    Text("Back", color = VoltColors.Cyan)
                }
            }
        }

        item {
            StageCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                        contentDescription = "ModePilot logo",
                        modifier = Modifier.size(56.dp)
                    )
                    Column {
                        Text("ModePilot", color = VoltColors.TextPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text("Automatic Android Gaming Companion", color = VoltColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        item {
            StageCard {
                Text("Privacy & Local Behavior", color = VoltColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                Text(
                    "• Runs 100% locally on your phone with no account, ads, analytics, or network permission.\n" +
                        "• Game-Only Internet uses Android's local VpnService on-device with no remote VPN server.\n" +
                        "• Android system services retain connectivity so calls and OS services keep working.",
                    color = VoltColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        item {
            StageCard {
                Text("License & Third-Party Notices", color = VoltColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                Text(
                    "Project code is licensed under Apache License 2.0.\n" +
                        "Includes open-source components under Apache License 2.0:\n" +
                        "• AndroidX & Jetpack Compose (AOSP)\n" +
                        "• Kotlin Standard Library & Coroutines (JetBrains)\n" +
                        "• Shizuku API & Provider (RikkaApps)",
                    color = VoltColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun SetupItemCard(
    title: String,
    statusText: String,
    tone: Tone,
    whyNeeded: String,
    primaryLabel: String,
    primaryEnabled: Boolean = true,
    onPrimaryClick: () -> Unit
) {
    StageCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, color = VoltColors.TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            StatusPill(statusText, tone)
        }
        Text(whyNeeded, color = VoltColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(
            onClick = onPrimaryClick,
            enabled = primaryEnabled,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(primaryLabel)
        }
    }
}
