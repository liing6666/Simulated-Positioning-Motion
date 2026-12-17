package com.vincenthzr.locationspoofer.utils

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * 免root模式依赖 Android 系统的"模拟位置信息应用"机制（AppOps `android:mock_location`）。
 * 用户可在开发者选项中选择本应用，或由 Shizuku 自动执行 `appops set ... allow`。
 */
object MockLocationSupport {

    /** AppOps 操作名；AppOpsManager.OPSTR_MOCK_LOCATION 没有公开常量，但字符串是稳定的 */
    private const val OP_MOCK_LOCATION = "android:mock_location"

    /**
     * 查询本应用是否已被允许提供模拟位置。
     *
     * @return true 已授权；false 未授权；null 当前系统无法查询该 op（按未知处理，不阻止启动）
     */
    fun isMockLocationAllowed(context: Context): Boolean? {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return null
        return try {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(OP_MOCK_LOCATION, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(OP_MOCK_LOCATION, Process.myUid(), context.packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (t: Throwable) {
            // 个别 ROM 不认识该操作名，返回未知，由实际 addTestProvider 结果兜底
            null
        }
    }

    /** 打开开发者选项，让用户在"选择模拟位置信息应用"里选中本应用 */
    fun openDeveloperOptions(context: Context): Boolean {
        val candidates = listOf(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            Settings.ACTION_DEVICE_INFO_SETTINGS
        )
        for (action in candidates) {
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Throwable) {
            }
        }
        return false
    }
}
