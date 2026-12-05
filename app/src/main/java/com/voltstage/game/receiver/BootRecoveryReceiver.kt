package com.voltstage.game.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.voltstage.game.VoltStageApp
import com.voltstage.game.service.MonitorService
import com.voltstage.game.system.AccessInspector

/**
 * Reconciles interrupted sessions on reboot/app update and resumes monitoring only when
 * required permissions are present.
 */
class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val app = context.applicationContext as? VoltStageApp ?: return
        app.coordinator.reconcileInterruptedSessionAsync()

        if (app.coordinator.monitoringEnabled.value && AccessInspector.hasUsageAccess(context)) {
            runCatching { MonitorService.syncServiceState(context, shouldRun = true) }
        }
    }
}
