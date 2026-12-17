package com.vincenthzr.locationspoofer.utils

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 免root模式的启动前准备：
 * - 已通过开发者选项选中本应用：直接可用；
 * - 已连接并授权 Shizuku：自动执行 `appops set <pkg> android:mock_location allow`；
 * - 都没有：返回 false，由界面引导用户二选一。
 */
object NoRootModeSupport {

    /** 开始模拟前调用。返回 true 表示系统模拟位置权限已就绪（或无法查询、交给实际启动兜底）。 */
    suspend fun prepareForStart(context: Context): Boolean = withContext(Dispatchers.IO) {
        val check = MockLocationSupport.isMockLocationAllowed(context)
        if (check == true) return@withContext true
        if (ShizukuBridge.state(context).ready) {
            val granted = ShizukuBridge.grantMockLocation(context.packageName)
            val recheck = MockLocationSupport.isMockLocationAllowed(context)
            if (granted || recheck == true) return@withContext true
        }
        // 查询结果未知时不拦启动，由前台服务的 addTestProvider 结果兜底
        check == null
    }

    /**
     * 停止模拟时调用：与 Root 端的 revokeMockLocation 对称，
     * 仅在 Shizuku 可用时把本应用的 mock_location 重置为 default，避免安全中心一直显示"模拟中"。
     * 手动选择模拟位置应用的模式不能也无需由本应用撤销。
     */
    suspend fun onStopped(context: Context) = withContext(Dispatchers.IO) {
        if (ShizukuBridge.state(context).ready) {
            ShizukuBridge.revokeMockLocation(context.packageName)
        }
    }
}
