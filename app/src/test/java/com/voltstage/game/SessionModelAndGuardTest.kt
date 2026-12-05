package com.voltstage.game

import com.voltstage.game.model.ActionReport
import com.voltstage.game.model.ActionStatus
import com.voltstage.game.model.ActiveSessionState
import com.voltstage.game.model.DiscoveredGame
import com.voltstage.game.model.GameDiscoverySource
import com.voltstage.game.model.ProcessState
import com.voltstage.game.system.PrivilegedCommandValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionModelAndGuardTest {

    @Test
    fun `pending privileged restore detects suspended apps and un-restored settings`() {
        val withSuspended = ActiveSessionState(
            sessionId = "s1",
            gamePackage = "com.example.game",
            gameLabel = "Game",
            startedAtMs = 1000L,
            triggerSource = "Test",
            suspendedPackages = listOf("com.example.other")
        )
        assertTrue(withSuspended.hasPendingPrivilegedRestore())

        val withAppliedAnim = ActiveSessionState(
            sessionId = "s2",
            gamePackage = "com.example.game",
            gameLabel = "Game",
            startedAtMs = 1000L,
            triggerSource = "Test",
            actions = listOf(
                ActionReport(
                    id = "animations",
                    title = "Reduce system animations",
                    applyStatus = ActionStatus.APPLIED,
                    applyDetail = "0.5",
                    restoreStatus = ActionStatus.PENDING_RESTORE
                )
            )
        )
        assertTrue(withAppliedAnim.hasPendingPrivilegedRestore())

        val allRestored = withAppliedAnim.copy(
            actions = listOf(
                withAppliedAnim.actions.first().copy(restoreStatus = ActionStatus.RESTORED)
            )
        )
        assertFalse(allRestored.hasPendingPrivilegedRestore())
    }

    @Test
    fun `discovered game and default session process state are well-formed`() {
        val game = DiscoveredGame(
            packageName = "com.example.game",
            label = "Example Game",
            source = GameDiscoverySource.CATEGORY_GAME
        )
        assertEquals("Android Game Category", game.source.label)

        val defaultSession = ActiveSessionState(
            sessionId = "s3",
            gamePackage = game.packageName,
            gameLabel = game.label,
            startedAtMs = 1000L,
            triggerSource = "Auto-detected"
        )
        assertEquals(ProcessState.UNKNOWN, defaultSession.processState)
        assertFalse(defaultSession.gameSeenRunning)
    }

    @Test
    fun `compact summary chips reflect only applied actions`() {
        val session = ActiveSessionState(
            sessionId = "s4",
            gamePackage = "com.example.game",
            gameLabel = "Example Game",
            startedAtMs = 1000L,
            triggerSource = "Auto",
            vpnActive = false,
            actions = listOf(
                ActionReport("suspend", "Suspend", ActionStatus.APPLIED, "Suspended 4 apps"),
                ActionReport("refresh_rate", "Refresh", ActionStatus.APPLIED, "Set 120 Hz (peak=120.0, min=120.0)"),
                ActionReport("vpn", "VPN", ActionStatus.FAILED, "Other VPN active")
            )
        )
        val chips = session.compactSummaryChips()
        assertEquals(listOf("Apps suspended", "120 Hz applied"), chips)
    }

    @Test
    fun `privileged command validator rejects shell injection and non-allowlisted keys`() {
        assertTrue(PrivilegedCommandValidator.isValidPackageName("com.example.game"))
        assertFalse(PrivilegedCommandValidator.isValidPackageName(".."))
        assertFalse(PrivilegedCommandValidator.isValidPackageName(".com.example"))
        assertFalse(PrivilegedCommandValidator.isValidPackageName("com.example..game"))
        assertFalse(PrivilegedCommandValidator.isValidPackageName("com.example.game; id"))
        assertFalse(PrivilegedCommandValidator.isValidPackageName("com.example.game && rm -rf /"))

        assertTrue(PrivilegedCommandValidator.isValidSettingWrite("global", "window_animation_scale", "0.5"))
        assertFalse(PrivilegedCommandValidator.isValidSettingWrite("secure", "enabled_accessibility_services", "0.5"))
        assertFalse(PrivilegedCommandValidator.isValidSettingWrite("global", "window_animation_scale", "0.5; id"))
        assertFalse(PrivilegedCommandValidator.isValidSettingDelete("secure", "adb_enabled"))
    }
}
