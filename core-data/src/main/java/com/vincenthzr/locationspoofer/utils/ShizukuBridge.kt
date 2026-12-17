package com.vincenthzr.locationspoofer.utils

import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.util.Log
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * Shizuku（免root，基于无线调试 / ADB 激活的 shell 权限）桥接。
 *
 * 只做三件对免root模式有用的事：
 * 1. `appops set <本应用> android:mock_location allow/default`（等价于开发者选项里选中本应用）；
 * 2. `am force-stop <目标应用>`（开始模拟时重启目标应用）；
 * 3. 状态查询与权限申请。
 *
 * 所有会阻塞的方法都应在 IO 线程调用。
 */
object ShizukuBridge {

    private const val TAG = "LocationSpoofer"
    const val MANAGER_PACKAGE = "moe.shizuku.manager"
    const val REQUEST_PERMISSION_CODE = 4210
    private val PACKAGE_PATTERN = Regex("^[A-Za-z0-9_.]+$")

    data class State(
        val installed: Boolean = false,
        val binderAlive: Boolean = false,
        val permissionGranted: Boolean = false
    ) {
        /** Shizuku 已连接且本应用已获得授权 */
        val ready: Boolean get() = binderAlive && permissionGranted
    }

    fun state(context: Context): State {
        val installed = isManagerInstalled(context)
        val alive = isBinderAlive()
        val granted = if (alive) isPermissionGranted() else false
        return State(installed = installed, binderAlive = alive, permissionGranted = granted)
    }

    fun isManagerInstalled(context: Context): Boolean = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0) != null
    } catch (t: Throwable) {
        false
    }

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (t: Throwable) {
        false
    }

    fun isPermissionGranted(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        false
    }

    fun requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_PERMISSION_CODE)
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku requestPermission failed", t)
        }
    }

    /** 打开 Shizuku 管理器（已安装时） */
    fun openManager(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(MANAGER_PACKAGE) ?: return false
        return try {
            context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 以 shell 身份执行命令（Shizuku 服务进程 UID 2000）。
     * 通过 Shizuku 的 IShizukuService.newProcess 启动 `sh -c`，等待退出并返回是否成功。
     */
    fun runShell(command: String): Boolean {
        if (!isBinderAlive()) return false
        return try {
            val binder = Shizuku.getBinder() ?: return false
            val service = IShizukuService.Stub.asInterface(binder)
            val process = service.newProcess(arrayOf("sh", "-c", "$command 2>&1"), null, null)
            runCatching { process.outputStream.close() }
            ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).bufferedReader().use { reader ->
                // 必须把输出读完，否则远端进程可能阻塞在写管道上
                while (true) {
                    if (reader.readLine() == null) break
                }
            }
            runCatching { process.errorStream.close() }
            process.waitFor() == 0
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku shell command failed: $command", t)
            false
        }
    }

    fun grantMockLocation(packageName: String): Boolean {
        if (!PACKAGE_PATTERN.matches(packageName)) return false
        return runShell("appops set $packageName android:mock_location allow")
    }

    fun revokeMockLocation(packageName: String): Boolean {
        if (!PACKAGE_PATTERN.matches(packageName)) return false
        return runShell("appops set $packageName android:mock_location default")
    }

    fun forceStop(packageName: String): Boolean {
        if (!PACKAGE_PATTERN.matches(packageName)) return false
        return runShell("am force-stop $packageName")
    }

    // ---- 状态监听：Shizuku 连接 / 断开 / 授权结果变化时通知界面刷新

    @Volatile
    private var stateChangeCallback: (() -> Unit)? = null

    private val receivedListener = Shizuku.OnBinderReceivedListener { stateChangeCallback?.invoke() }
    private val deadListener = Shizuku.OnBinderDeadListener { stateChangeCallback?.invoke() }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        stateChangeCallback?.invoke()
    }

    /** 需在主线程调用；回调也在主线程触发 */
    fun startObserving(onChanged: () -> Unit) {
        stateChangeCallback = onChanged
        try {
            Shizuku.addBinderReceivedListenerSticky(receivedListener)
            Shizuku.addBinderDeadListener(deadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku observing failed", t)
        }
    }

    fun stopObserving() {
        stateChangeCallback = null
        runCatching { Shizuku.removeBinderReceivedListener(receivedListener) }
        runCatching { Shizuku.removeBinderDeadListener(deadListener) }
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
    }
}
