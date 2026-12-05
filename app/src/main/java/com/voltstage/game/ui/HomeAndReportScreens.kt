package com.voltstage.game.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voltstage.game.model.ActionStatus
import com.voltstage.game.model.ActiveSessionState
import com.voltstage.game.model.ProcessState
import com.voltstage.game.model.SessionPhase
import com.voltstage.game.service.MonitorTelemetry
import com.voltstage.game.system.AccessSnapshot
import com.voltstage.game.system.ShizukuStatus
import com.voltstage.game.vpn.LocalVpnState
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    access: AccessSnapshot,
    monitoringEnabled: Boolean,
    telemetry: MonitorTelemetry,
    discoveredGamesCount: Int,
    activeSession: ActiveSessionState?,
    vpnState: LocalVpnState,
    onToggleMonitoring: (Boolean) -> Unit,
    onStopSession: () -> Unit,
    onOpenRecovery: () -> Unit,
    onOpenSetup: () -> Unit
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(activeSession?.sessionId) {
        while (activeSession != null) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (activeSession?.phase == SessionPhase.RECOVERY_REQUIRED) {
            item {
                StageCard(borderColor = VoltColors.Coral) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Incomplete Session",
                            color = VoltColors.Coral,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        StatusPill("Recovery needed", Tone.DANGER)
                    }
                    Text(
                        activeSession.recoveryReason ?: "${activeSession.gameLabel} did not finish restoring.",
                        color = VoltColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = onOpenRecovery,
                        colors = ButtonDefaults.buttonColors(containerColor = VoltColors.Coral),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Stop session and restore", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Primary Status / Active Session Hero
        item {
            StageCard(
                borderColor = when {
                    activeSession != null -> VoltColors.Emerald
                    access.coreSetupComplete && monitoringEnabled -> VoltColors.Cyan
                    !access.coreSetupComplete -> VoltColors.Amber
                    else -> VoltColors.Border
                }
            ) {
                if (activeSession == null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = when {
                                    !access.coreSetupComplete -> "Needs permission"
                                    monitoringEnabled -> "Ready"
                                    else -> "Monitoring paused"
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = VoltColors.TextPrimary
                            )
                            Text(
                                text = when {
                                    !access.usageAccessGranted -> "Grant Usage Access to detect games automatically"
                                    access.shizukuSnapshot.status != ShizukuStatus.READY -> "Connect Shizuku for app management and exit checks"
                                    !access.notificationsGranted -> "Allow notifications for active session controls"
                                    monitoringEnabled -> "$discoveredGamesCount games · ${telemetry.modeLabel}"
                                    else -> "$discoveredGamesCount games · Paused"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = VoltColors.TextSecondary
                            )
                        }
                        if (access.usageAccessGranted) {
                            Switch(
                                checked = monitoringEnabled,
                                onCheckedChange = onToggleMonitoring,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = VoltColors.Canvas,
                                    checkedTrackColor = VoltColors.Emerald
                                )
                            )
                        }
                    }

                    if (!access.coreSetupComplete) {
                        Button(
                            onClick = onOpenSetup,
                            colors = ButtonDefaults.buttonColors(containerColor = VoltColors.Cyan),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open Setup", color = VoltColors.Canvas, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                "Gaming mode active",
                                style = MaterialTheme.typography.labelMedium,
                                color = VoltColors.Emerald,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                activeSession.gameLabel,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = VoltColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${formatDuration(nowMs - activeSession.startedAtMs)} · ${activeSession.triggerSource}",
                                style = MaterialTheme.typography.bodySmall,
                                color = VoltColors.TextSecondary
                            )
                        }
                        val procTone = when (activeSession.processState) {
                            ProcessState.RUNNING -> Tone.READY
                            ProcessState.UNKNOWN -> Tone.WARN
                            ProcessState.NOT_RUNNING -> Tone.INFO
                        }
                        StatusPill(activeSession.processState.label, procTone)
                    }

                    val highlights = activeSession.compactSummaryChips()
                    if (highlights.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            highlights.forEach { label ->
                                StatusPill(label, Tone.INFO)
                            }
                        }
                    }

                    val issueCount = activeSession.actions.count { !it.applyStatus.isSuccessOrDone }
                    if (activeSession.processState == ProcessState.UNKNOWN) {
                        Text(
                            "Process state unknown (no Shizuku). Tap below after closing.",
                            color = VoltColors.Amber,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else if (issueCount > 0) {
                        Text(
                            "$issueCount action(s) unavailable or skipped — tap View details.",
                            color = VoltColors.Amber,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    Button(
                        onClick = onStopSession,
                        colors = ButtonDefaults.buttonColors(containerColor = VoltColors.Coral),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Stop session and restore", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Compact 3-tile Readiness Strip
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReadinessTile(
                    label = "Usage",
                    status = if (access.usageAccessGranted) "Ready" else "Needed",
                    tone = if (access.usageAccessGranted) Tone.READY else Tone.WARN,
                    onClick = onOpenSetup,
                    modifier = Modifier.weight(1f)
                )
                val shizuku = access.shizukuSnapshot
                ReadinessTile(
                    label = "Shizuku",
                    status = when (shizuku.status) {
                        ShizukuStatus.READY -> "Ready"
                        ShizukuStatus.CONNECTING -> "Syncing"
                        ShizukuStatus.PERMISSION_REQUIRED -> "Needed"
                        ShizukuStatus.STOPPED -> "Stopped"
                        ShizukuStatus.NOT_INSTALLED -> "Missing"
                        ShizukuStatus.DISCONNECTED -> "Offline"
                    },
                    tone = when (shizuku.status) {
                        ShizukuStatus.READY -> Tone.READY
                        ShizukuStatus.CONNECTING -> Tone.INFO
                        ShizukuStatus.PERMISSION_REQUIRED, ShizukuStatus.STOPPED -> Tone.WARN
                        ShizukuStatus.NOT_INSTALLED, ShizukuStatus.DISCONNECTED -> Tone.DANGER
                    },
                    onClick = onOpenSetup,
                    modifier = Modifier.weight(1f)
                )
                ReadinessTile(
                    label = "Network",
                    status = when {
                        vpnState.active -> "Game-only"
                        access.externalVpnActive -> "Other VPN"
                        access.vpnConsentGranted -> "Ready"
                        else -> "Consent"
                    },
                    tone = when {
                        vpnState.active -> Tone.READY
                        access.externalVpnActive -> Tone.DANGER
                        access.vpnConsentGranted -> Tone.INFO
                        else -> Tone.WARN
                    },
                    onClick = onOpenSetup,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ReadinessTile(
    label: String,
    status: String,
    tone: Tone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    StageCard(
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = VoltColors.TextSecondary,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false
        )
        StatusPill(status, tone)
    }
}

@Composable
fun RecoveryScreen(
    session: ActiveSessionState?,
    access: AccessSnapshot,
    onRequestShizuku: () -> Unit,
    onRefresh: () -> Unit,
    onRestoreNow: () -> Unit,
    onDismissSnapshot: () -> Unit,
    onBack: () -> Unit
) {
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
                SectionHeader("Session Recovery", "Reconcile interrupted system changes")
                TextButton(onClick = onBack) {
                    Text("Close", color = VoltColors.Cyan)
                }
            }
        }

        if (session == null) {
            item {
                StageCard(borderColor = VoltColors.Emerald) {
                    Text("All clear", color = VoltColors.Emerald, fontWeight = FontWeight.Bold)
                    Text("No incomplete session snapshot needs recovery.", color = VoltColors.TextSecondary)
                }
            }
        } else {
            item {
                StageCard(borderColor = VoltColors.Coral) {
                    Text(
                        "${session.gameLabel} (${session.gamePackage})",
                        color = VoltColors.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        session.recoveryReason ?: "Saved snapshot found from an interrupted session.",
                        color = VoltColors.Amber,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        buildString {
                            append("Pending items:\n")
                            append("• Suspended apps to unsuspend: ${session.suspendedPackages.size}\n")
                            append("• Saved animation scales: ${if (session.savedState.animCaptured) "Captured" else "None"}\n")
                            append("• Saved refresh rate: ${if (session.savedState.refreshCaptured) "Captured" else "None"}\n")
                            append("• Saved DND state: ${if (session.savedState.dndCaptured) "Captured" else "None"}")
                        },
                        color = VoltColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (session.hasPendingPrivilegedRestore() && access.shizukuSnapshot.status != ShizukuStatus.READY) {
                item {
                    StageCard(borderColor = VoltColors.Amber) {
                        Text(
                            "Shizuku: ${access.shizukuSnapshot.status.label}",
                            color = VoltColors.Amber,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Shizuku is needed to unsuspend apps and restore animation/refresh rate settings.",
                            color = VoltColors.TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onRequestShizuku, modifier = Modifier.weight(1f)) {
                                Text("Grant Shizuku")
                            }
                            OutlinedButton(onClick = onRefresh, modifier = Modifier.weight(1f)) {
                                Text("Re-check")
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = onRestoreNow,
                    colors = ButtonDefaults.buttonColors(containerColor = VoltColors.Emerald),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Stop session and restore", color = VoltColors.Canvas, fontWeight = FontWeight.Bold)
                }
            }

            item {
                OutlinedButton(
                    onClick = onDismissSnapshot,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Discard Snapshot Without Full Restore", color = VoltColors.Coral)
                }
            }
        }
    }
}
