package com.voltstage.game.system

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.voltstage.game.BuildConfig
import com.voltstage.game.IPrivilegedBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

enum class ShizukuStatus(val label: String) {
    NOT_INSTALLED("Shizuku not installed"),
    STOPPED("Shizuku service stopped"),
    PERMISSION_REQUIRED("Shizuku permission needed"),
    CONNECTING("Connecting to Shizuku"),
    READY("Shizuku ready"),
    DISCONNECTED("Shizuku disconnected")
}

data class ShizukuSnapshot(
    val status: ShizukuStatus = ShizukuStatus.STOPPED,
    val uid: Int? = null,
    val version: Int? = null,
    val detail: String = ""
)

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

class ShizukuBridge(
    private val context: Context,
    private val onReadyCallback: () -> Unit = {},
    private val onDisconnectCallback: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(ShizukuSnapshot())
    val state: StateFlow<ShizukuSnapshot> = _state.asStateFlow()

    @Volatile
    private var bridge: IPrivilegedBridge? = null
    private var bindingInProgress = false
    private val execMutex = Mutex()
    private var initialized = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext, PrivilegedBridgeService::class.java)
        )
            .daemon(false)
            .processNameSuffix("shizuku_bridge")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bindingInProgress = false
            bridge = IPrivilegedBridge.Stub.asInterface(service)
            val uid = runCatching { Shizuku.getUid() }.getOrNull()
            val ver = runCatching { Shizuku.getVersion() }.getOrNull()
            _state.value = ShizukuSnapshot(
                status = ShizukuStatus.READY,
                uid = uid,
                version = ver,
                detail = if (uid == 0) "Running with root UID 0" else "Running with shell UID ${uid ?: 2000}"
            )
            onReadyCallback()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindingInProgress = false
            bridge = null
            refreshStatus(disconnectedReason = "Privileged user service disconnected")
            onDisconnectCallback("Shizuku user service disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        bindingInProgress = false
        bridge = null
        refreshStatus(disconnectedReason = "Shizuku binder died")
        onDisconnectCallback("Shizuku binder stopped")
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_PERMISSION_REQ) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                refreshStatus()
            } else {
                _state.value = ShizukuSnapshot(
                    status = ShizukuStatus.PERMISSION_REQUIRED,
                    detail = "Permission denied in Shizuku dialog"
                )
            }
        }
    }

    fun init() {
        if (initialized) return
        initialized = true
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        refreshStatus()
    }

    fun release() {
        if (!initialized) return
        initialized = false
        runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
        runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        runCatching { Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true) }
        bridge = null
    }

    fun isShizukuAppInstalled(): Boolean = runCatching {
        appContext.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    }.getOrDefault(false)

    fun refreshStatus(disconnectedReason: String? = null) {
        if (!isShizukuAppInstalled()) {
            bridge = null
            _state.value = ShizukuSnapshot(
                status = ShizukuStatus.NOT_INSTALLED,
                detail = "Install Shizuku to enable background suspension, animation, refresh rate, and process checks"
            )
            return
        }

        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            bridge = null
            _state.value = ShizukuSnapshot(
                status = if (disconnectedReason != null) ShizukuStatus.DISCONNECTED else ShizukuStatus.STOPPED,
                detail = disconnectedReason ?: "Start Shizuku via Wireless Debugging or ADB on PC"
            )
            return
        }

        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!granted) {
            bridge = null
            _state.value = ShizukuSnapshot(
                status = ShizukuStatus.PERMISSION_REQUIRED,
                version = runCatching { Shizuku.getVersion() }.getOrNull(),
                detail = "Tap Grant Shizuku Access when ready"
            )
            return
        }

        if (bridge?.asBinder()?.isBinderAlive == true) {
            val uid = runCatching { Shizuku.getUid() }.getOrNull()
            val ver = runCatching { Shizuku.getVersion() }.getOrNull()
            _state.value = ShizukuSnapshot(
                status = ShizukuStatus.READY,
                uid = uid,
                version = ver,
                detail = if (uid == 0) "Running with root UID 0" else "Running with shell UID ${uid ?: 2000}"
            )
            return
        }

        if (!bindingInProgress) {
            bindingInProgress = true
            _state.value = ShizukuSnapshot(
                status = ShizukuStatus.CONNECTING,
                detail = "Binding ModePilot privileged bridge..."
            )
            runCatching {
                Shizuku.bindUserService(userServiceArgs, userServiceConnection)
            }.onFailure { err ->
                bindingInProgress = false
                _state.value = ShizukuSnapshot(
                    status = ShizukuStatus.DISCONNECTED,
                    detail = "Bind failed: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }
    }

    /**
     * Requests Shizuku permission ONLY when explicitly triggered by the user.
     */
    fun requestPermission(): Boolean {
        if (!isShizukuAppInstalled()) return false
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) return false
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            refreshStatus()
            return true
        }
        return runCatching {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQ)
            true
        }.getOrDefault(false)
    }

    fun isReady(): Boolean = _state.value.status == ShizukuStatus.READY &&
        bridge?.asBinder()?.isBinderAlive == true

    suspend fun getCurrentUserId(): Int = withContext(Dispatchers.IO) {
        execMutex.withLock {
            val svc = bridge ?: return@withLock 0
            if (!svc.asBinder().isBinderAlive) return@withLock 0
            return@withLock runCatching { svc.currentUserId }.getOrDefault(0)
        }
    }

    suspend fun suspendPackage(userId: Int, packageName: String): ShellResult =
        execIpc { it.suspendPackage(userId, packageName) }

    suspend fun unsuspendPackage(userId: Int, packageName: String): ShellResult =
        execIpc { it.unsuspendPackage(userId, packageName) }

    suspend fun forceStopPackage(packageName: String): ShellResult =
        execIpc { it.forceStopPackage(packageName) }

    suspend fun putSetting(namespace: String, key: String, value: String): ShellResult =
        execIpc { it.putSetting(namespace, key, value) }

    suspend fun deleteSetting(namespace: String, key: String): ShellResult =
        execIpc { it.deleteSetting(namespace, key) }

    private suspend fun execIpc(call: (IPrivilegedBridge) -> android.os.Bundle): ShellResult =
        withContext(Dispatchers.IO) {
            execMutex.withLock {
                val svc = bridge
                if (svc == null || !svc.asBinder().isBinderAlive) {
                    refreshStatus("Shizuku disconnected")
                    return@withLock ShellResult(-10, "", "Shizuku bridge not connected")
                }
                return@withLock runCatching {
                    val bundle = call(svc)
                    ShellResult(
                        exitCode = bundle.getInt("exitCode", -1),
                        stdout = bundle.getString("stdout").orEmpty(),
                        stderr = bundle.getString("stderr").orEmpty()
                    )
                }.getOrElse { err ->
                    bridge = null
                    refreshStatus("Shizuku IPC failed: ${err.message}")
                    ShellResult(-11, "", err.message ?: "Shizuku IPC error")
                }
            }
        }

    suspend fun isProcessRunning(packageName: String): Boolean? = withContext(Dispatchers.IO) {
        execMutex.withLock {
            val svc = bridge
            if (svc == null || !svc.asBinder().isBinderAlive) {
                refreshStatus("Shizuku disconnected")
                return@withLock null
            }
            return@withLock runCatching {
                svc.isProcessRunning(packageName)
            }.getOrElse {
                bridge = null
                refreshStatus("Shizuku process check failed")
                null
            }
        }
    }

    companion object {
        private const val SHIZUKU_PERMISSION_REQ = 4102
    }
}
