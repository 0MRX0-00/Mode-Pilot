package com.voltstage.game.system

import android.os.Bundle
import com.voltstage.game.IPrivilegedBridge
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Pure validator for privileged operations so no shell metacharacters, arbitrary commands,
 * or non-allowlisted settings keys can ever reach ProcessBuilder.
 */
object PrivilegedCommandValidator {
    // Require standard multi-segment Java/Android package format (rejects "..", leading ".", slashes, metacharacters).
    private val safePkgRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    private val safeNumericRegex = Regex("^[0-9]+(\\.[0-9]+)?$")
    private val allowedNamespaces = setOf("global", "system")
    private val allowedSettingKeys = setOf(
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale",
        "peak_refresh_rate",
        "min_refresh_rate",
        "user_refresh_rate"
    )

    fun isValidPackageName(pkg: String?): Boolean =
        !pkg.isNullOrBlank() && safePkgRegex.matches(pkg.trim())

    fun isValidSettingWrite(namespace: String?, key: String?, value: String?): Boolean =
        namespace in allowedNamespaces &&
            key in allowedSettingKeys &&
            !value.isNullOrBlank() &&
            safeNumericRegex.matches(value.trim())

    fun isValidSettingDelete(namespace: String?, key: String?): Boolean =
        namespace in allowedNamespaces && key in allowedSettingKeys
}

/**
 * Runs inside Shizuku's privileged UserService process (ADB shell UID 2000 or root UID 0).
 * Executes only strictly allowlisted, argument-array commands without invoking `sh -c`.
 */
class PrivilegedBridgeService : IPrivilegedBridge.Stub() {

    override fun getCurrentUserId(): Int {
        val res = execArgs(listOf("am", "get-current-user"))
        return if (res.getInt("exitCode", -1) == 0) {
            res.getString("stdout")?.trim()?.toIntOrNull() ?: 0
        } else {
            0
        }
    }

    override fun suspendPackage(userId: Int, packageName: String?): Bundle {
        if (userId < 0 || !PrivilegedCommandValidator.isValidPackageName(packageName)) {
            return errorBundle("Invalid userId or packageName")
        }
        return execArgs(listOf("pm", "suspend", "--user", userId.toString(), packageName!!.trim()))
    }

    override fun unsuspendPackage(userId: Int, packageName: String?): Bundle {
        if (userId < 0 || !PrivilegedCommandValidator.isValidPackageName(packageName)) {
            return errorBundle("Invalid userId or packageName")
        }
        return execArgs(listOf("pm", "unsuspend", "--user", userId.toString(), packageName!!.trim()))
    }

    override fun forceStopPackage(packageName: String?): Bundle {
        if (!PrivilegedCommandValidator.isValidPackageName(packageName)) {
            return errorBundle("Invalid packageName")
        }
        return execArgs(listOf("am", "force-stop", packageName!!.trim()))
    }

    override fun putSetting(namespace: String?, key: String?, value: String?): Bundle {
        if (!PrivilegedCommandValidator.isValidSettingWrite(namespace, key, value)) {
            return errorBundle("Rejected non-allowlisted setting write")
        }
        return execArgs(listOf("settings", "put", namespace!!, key!!, value!!.trim()))
    }

    override fun deleteSetting(namespace: String?, key: String?): Bundle {
        if (!PrivilegedCommandValidator.isValidSettingDelete(namespace, key)) {
            return errorBundle("Rejected non-allowlisted setting delete")
        }
        return execArgs(listOf("settings", "delete", namespace!!, key!!))
    }

    override fun isProcessRunning(packageName: String?): Boolean {
        if (!PrivilegedCommandValidator.isValidPackageName(packageName)) return false
        val safePkg = packageName!!.trim()

        val pidofRes = execArgs(listOf("pidof", safePkg))
        if (pidofRes.getInt("exitCode", -1) == 0 && !pidofRes.getString("stdout").isNullOrBlank()) {
            return true
        }

        val psRes = execArgs(listOf("ps", "-A", "-o", "NAME="))
        if (psRes.getInt("exitCode", -1) != 0) return false
        val stdout = psRes.getString("stdout").orEmpty()
        return stdout.lineSequence()
            .map { it.trim() }
            .any { name -> name == safePkg || name.startsWith("$safePkg:") }
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun execArgs(args: List<String>): Bundle {
        val outBundle = Bundle()
        return try {
            val process = ProcessBuilder(args).start()
            val finished = process.waitFor(10, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                outBundle.putInt("exitCode", -2)
                outBundle.putString("stdout", "")
                outBundle.putString("stderr", "Command timed out after 10s")
            } else {
                val stdout = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val stderr = process.errorStream.bufferedReader().use { it.readText() }.trim()
                outBundle.putInt("exitCode", process.exitValue())
                outBundle.putString("stdout", stdout)
                outBundle.putString("stderr", stderr)
            }
            outBundle
        } catch (t: Throwable) {
            outBundle.putInt("exitCode", -3)
            outBundle.putString("stdout", "")
            outBundle.putString("stderr", t.message ?: t.javaClass.simpleName)
            outBundle
        }
    }

    private fun errorBundle(message: String): Bundle = Bundle().apply {
        putInt("exitCode", -4)
        putString("stdout", "")
        putString("stderr", message)
    }
}
