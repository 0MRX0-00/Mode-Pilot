package com.voltstage.game.model

enum class GameDiscoverySource(val label: String) {
    CATEGORY_GAME("Android Game Category"),
    ENGINE_METADATA("Game Engine Metadata"),
    KNOWN_GAME_PATTERN("Game Store / Package")
}

data class DiscoveredGame(
    val packageName: String,
    val label: String,
    val source: GameDiscoverySource
)

enum class ActionStatus(val label: String, val isSuccessOrDone: Boolean) {
    APPLIED("Applied", true),
    RESTORED("Restored", true),
    ONE_TIME_APPLIED("Stopped (one-time)", true),
    NOT_NEEDED("No restore needed", true),
    SKIPPED_NO_PERMISSION("Needs permission", false),
    SKIPPED_NO_SHIZUKU("Needs Shizuku", false),
    SKIPPED_UNSUPPORTED("Not supported", false),
    SKIPPED_EXTERNAL_VPN("Other VPN active", false),
    FAILED("Failed", false),
    PENDING_RESTORE("Pending restore", false)
}

data class ActionReport(
    val id: String,
    val title: String,
    val applyStatus: ActionStatus,
    val applyDetail: String,
    val restoreStatus: ActionStatus = ActionStatus.NOT_NEEDED,
    val restoreDetail: String = ""
)

enum class ProcessState(val label: String) {
    RUNNING("Running"),
    NOT_RUNNING("Stopped"),
    UNKNOWN("State unknown")
}

enum class SessionPhase {
    ACTIVE,
    RESTORING,
    RECOVERY_REQUIRED
}

data class SavedSystemState(
    val windowAnimScale: String? = null,
    val transitionAnimScale: String? = null,
    val animatorScale: String? = null,
    val animCaptured: Boolean = false,
    val peakRefreshRate: String? = null,
    val minRefreshRate: String? = null,
    val userRefreshRate: String? = null,
    val refreshCaptured: Boolean = false,
    val previousDndFilter: Int? = null,
    val dndCaptured: Boolean = false
)

data class ActiveSessionState(
    val sessionId: String,
    val gamePackage: String,
    val gameLabel: String,
    val startedAtMs: Long,
    val triggerSource: String,
    val phase: SessionPhase = SessionPhase.ACTIVE,
    val processState: ProcessState = ProcessState.UNKNOWN,
    val gameSeenRunning: Boolean = false,
    val savedState: SavedSystemState = SavedSystemState(),
    val suspendedPackages: List<String> = emptyList(),
    val forceStoppedPackages: List<String> = emptyList(),
    val vpnActive: Boolean = false,
    val vpnBlockedPackages: List<String> = emptyList(),
    val actions: List<ActionReport> = emptyList(),
    val recoveryReason: String? = null
) {
    fun hasPendingPrivilegedRestore(): Boolean {
        if (suspendedPackages.isNotEmpty()) return true
        val animChanged = actions.any { it.id == "animations" && it.applyStatus == ActionStatus.APPLIED && it.restoreStatus != ActionStatus.RESTORED }
        val refreshChanged = actions.any { it.id == "refresh_rate" && it.applyStatus == ActionStatus.APPLIED && it.restoreStatus != ActionStatus.RESTORED }
        return animChanged || refreshChanged
    }

    fun compactSummaryChips(): List<String> = buildList {
        actions.forEach { report ->
            when (report.id) {
                "suspend" -> if (report.applyStatus == ActionStatus.APPLIED) add("Apps suspended")
                "force_stop" -> if (report.applyStatus == ActionStatus.ONE_TIME_APPLIED && forceStoppedPackages.isNotEmpty()) add("Background stopped")
                "refresh_rate" -> if (report.applyStatus == ActionStatus.APPLIED) {
                    val hz = Regex("(\\d+)\\s*Hz").find(report.applyDetail)?.groupValues?.getOrNull(1)
                    add(if (hz != null) "$hz Hz applied" else "Peak Hz applied")
                }
                "animations" -> if (report.applyStatus == ActionStatus.APPLIED) add("Animations 0.5x")
                "dnd" -> if (report.applyStatus == ActionStatus.APPLIED) add("DND active")
                "vpn" -> if (report.applyStatus == ActionStatus.APPLIED && vpnActive) add("Game internet enabled")
            }
        }
    }
}
