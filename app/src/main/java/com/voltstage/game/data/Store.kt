package com.voltstage.game.data

import android.content.Context
import android.content.SharedPreferences
import com.voltstage.game.model.ActionReport
import com.voltstage.game.model.ActionStatus
import com.voltstage.game.model.ActiveSessionState
import com.voltstage.game.model.ProcessState
import com.voltstage.game.model.SavedSystemState
import com.voltstage.game.model.SessionPhase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local-only persistence for automatic monitoring preference and crash-safe active session snapshot.
 */
class VoltStageStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("voltstage_prefs", Context.MODE_PRIVATE)
    private val activeSessionFile = File(context.applicationContext.filesDir, "active_session.json")
    private val lock = Any()

    fun isMonitoringEnabled(): Boolean = prefs.getBoolean(KEY_MONITORING, true)

    fun setMonitoringEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MONITORING, enabled).apply()
    }

    fun readActiveSession(): ActiveSessionState? {
        synchronized(lock) {
            if (!activeSessionFile.exists()) return null
            return runCatching {
                decodeSession(JSONObject(activeSessionFile.readText()))
            }.getOrNull()
        }
    }

    fun writeActiveSession(session: ActiveSessionState?) {
        synchronized(lock) {
            if (session == null) {
                if (activeSessionFile.exists()) activeSessionFile.delete()
                return
            }
            atomicWrite(activeSessionFile, encodeSession(session).toString())
        }
    }

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }

    private fun encodeSession(s: ActiveSessionState): JSONObject = JSONObject().apply {
        put("sessionId", s.sessionId)
        put("gamePackage", s.gamePackage)
        put("gameLabel", s.gameLabel)
        put("startedAtMs", s.startedAtMs)
        put("triggerSource", s.triggerSource)
        put("phase", s.phase.name)
        put("processState", s.processState.name)
        put("gameSeenRunning", s.gameSeenRunning)
        put("savedState", JSONObject().apply {
            putOpt("windowAnimScale", s.savedState.windowAnimScale)
            putOpt("transitionAnimScale", s.savedState.transitionAnimScale)
            putOpt("animatorScale", s.savedState.animatorScale)
            put("animCaptured", s.savedState.animCaptured)
            putOpt("peakRefreshRate", s.savedState.peakRefreshRate)
            putOpt("minRefreshRate", s.savedState.minRefreshRate)
            putOpt("userRefreshRate", s.savedState.userRefreshRate)
            put("refreshCaptured", s.savedState.refreshCaptured)
            if (s.savedState.previousDndFilter != null) {
                put("previousDndFilter", s.savedState.previousDndFilter)
            }
            put("dndCaptured", s.savedState.dndCaptured)
        })
        put("suspendedPackages", JSONArray(s.suspendedPackages))
        put("forceStoppedPackages", JSONArray(s.forceStoppedPackages))
        put("vpnActive", s.vpnActive)
        put("vpnBlockedPackages", JSONArray(s.vpnBlockedPackages))
        put("actions", JSONArray().apply { s.actions.forEach { put(encodeAction(it)) } })
        putOpt("recoveryReason", s.recoveryReason)
    }

    private fun decodeSession(o: JSONObject): ActiveSessionState {
        val ss = o.optJSONObject("savedState") ?: JSONObject()
        return ActiveSessionState(
            sessionId = o.getString("sessionId"),
            gamePackage = o.getString("gamePackage"),
            gameLabel = o.getString("gameLabel"),
            startedAtMs = o.getLong("startedAtMs"),
            triggerSource = o.optString("triggerSource", "Unknown"),
            phase = SessionPhase.entries.firstOrNull { it.name == o.optString("phase") } ?: SessionPhase.ACTIVE,
            processState = ProcessState.entries.firstOrNull { it.name == o.optString("processState") } ?: ProcessState.UNKNOWN,
            gameSeenRunning = o.optBoolean("gameSeenRunning", false),
            savedState = SavedSystemState(
                windowAnimScale = ss.optNullableString("windowAnimScale"),
                transitionAnimScale = ss.optNullableString("transitionAnimScale"),
                animatorScale = ss.optNullableString("animatorScale"),
                animCaptured = ss.optBoolean("animCaptured", false),
                peakRefreshRate = ss.optNullableString("peakRefreshRate"),
                minRefreshRate = ss.optNullableString("minRefreshRate"),
                userRefreshRate = ss.optNullableString("userRefreshRate"),
                refreshCaptured = ss.optBoolean("refreshCaptured", false),
                previousDndFilter = if (ss.has("previousDndFilter")) ss.getInt("previousDndFilter") else null,
                dndCaptured = ss.optBoolean("dndCaptured", false)
            ),
            suspendedPackages = o.optJSONArray("suspendedPackages").toStringList(),
            forceStoppedPackages = o.optJSONArray("forceStoppedPackages").toStringList(),
            vpnActive = o.optBoolean("vpnActive", false),
            vpnBlockedPackages = o.optJSONArray("vpnBlockedPackages").toStringList(),
            actions = o.optJSONArray("actions").toActionList(),
            recoveryReason = o.optNullableString("recoveryReason")
        )
    }

    private fun encodeAction(a: ActionReport): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("title", a.title)
        put("applyStatus", a.applyStatus.name)
        put("applyDetail", a.applyDetail)
        put("restoreStatus", a.restoreStatus.name)
        put("restoreDetail", a.restoreDetail)
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) add(getString(i))
        }
    }

    private fun JSONArray?.toActionList(): List<ActionReport> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) {
                val o = getJSONObject(i)
                add(
                    ActionReport(
                        id = o.getString("id"),
                        title = o.getString("title"),
                        applyStatus = ActionStatus.entries.firstOrNull { it.name == o.optString("applyStatus") }
                            ?: ActionStatus.FAILED,
                        applyDetail = o.optString("applyDetail", ""),
                        restoreStatus = ActionStatus.entries.firstOrNull { it.name == o.optString("restoreStatus") }
                            ?: ActionStatus.NOT_NEEDED,
                        restoreDetail = o.optString("restoreDetail", "")
                    )
                )
            }
        }
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (has(key) && !isNull(key)) getString(key) else null

    companion object {
        private const val KEY_MONITORING = "monitoring_enabled"
    }
}
