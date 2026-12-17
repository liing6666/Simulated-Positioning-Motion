@file:Suppress(
    "UNUSED_PARAMETER",
    "UNUSED_VARIABLE",
    "UNNECESSARY_NOT_NULL_ASSERTION",
    "DEPRECATION",
    "NAME_SHADOWING",
    "FunctionName",
    "PrivatePropertyName",
    "SpellCheckingInspection",
    "RedundantUnitReturnType",
    "RemoveRedundantQualifierName",
    "OPT_IN_USAGE",
    "unused",
    "UnusedImport"
)

package com.vincenthzr.locationspoofer.xposed.hooks

import com.vincenthzr.locationspoofer.xposed.LocationHooker
import com.vincenthzr.locationspoofer.xposed.utils.*
import com.vincenthzr.locationspoofer.xposed.hooks.*
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.lang.reflect.*
import kotlin.math.*
import io.github.libxposed.api.*

/**
 * 基础定位框架拦截模块 (Base Location Hooker)
 * 
 * 上下文:
 * Android 系统的原生定位服务由 `android.location.LocationManager` 提供，包含 GPS 卫星状态 (GnssStatus)、
 * NMEA 报文 (底层 GPS 硬件输出的数据格式) 以及基础坐标。
 * 
 * 作用:
 * 本模块是位置伪造的核心，直接 Hook Android 原生系统的底层接口，从而对所有的 App 生效。
 * 关键部分解释:
 * 1. hookLocationAPIs: 拦截 LocationManager 的 requestLocationUpdates 等方法，不仅伪造坐标，
 *    还会使用 Ornstein-Uhlenbeck 随机过程增加自然的坐标抖动，并清除 Location 对象的 `isFromMockProvider` 标志，
 *    这是绕过绝大多数检测的关键。
 * 2. hookGnssStatus / createSpoofedGpsSatellites: 伪造卫星数据。如果只伪造坐标但不伪造天上的卫星，
 *    高德/百度SDK会轻易发现异常（坐标在变但搜不到卫星）。这里动态生成了一套信噪比(SNR)和仰角逼真的卫星阵列。
 * 3. NMEA 拦截: NMEA-0183 报文是底层 GPS 芯片吐出的串口数据，高级的地图 SDK 会直接解析 NMEA 而非 Location 对象，
 *    所以我们必须在此处把伪造的经纬度按照 NMEA 格式 (GPGGA, GPRMC 等) 重新编码并注入。
 */


/**
 * 取当前时刻的模拟位置。
 *
 * 同一次逻辑读取会依次调用 `getLatitude / getLongitude / getSpeed / getBearing`，
 * 旧实现每次都从头重算一遍（位置 + 抖动），于是同一份 Location 里纬度来自第 N 毫秒、
 * 经度来自第 N+3 毫秒，坐标会随读取顺序轻微错开。这里按 [SNAPSHOT_BUCKET_MS] 做一个
 * **快照桶**：桶内所有调用（含多个 getter、多个 SDK）复用同一份计算结果，
 * 既保证同一次读取内的经纬度/速度/航向来自同一时刻，也省掉重复的积分计算。
 */
internal fun LocationHooker.getCurrentSpoofedMotion(defaultSystem: String = "GCJ-02"): SpoofedMotion? {
    val config = readConfig() ?: return null
    if (!config.optBoolean("active", false)) return null

    val now = System.currentTimeMillis()
    val bucket = now / SNAPSHOT_BUCKET_MS
    val campus = RouteEngine.isCampus(config)
    val cached = motionSnapshot
    if (cached != null && cached.bucket == bucket && cached.system == defaultSystem && cached.campus == campus) {
        return cached.motion
    }

    val rawMotion = RouteEngine.calculateCurrentPosition(config, now)
    val finalCoords = getAppTargetCoordinate(rawMotion.lat, rawMotion.lng, config, defaultSystem)
    val jittered = jitterAt(finalCoords.first, finalCoords.second, now, campus)
    val motion = SpoofedMotion(jittered.first, jittered.second, rawMotion.bearing, rawMotion.speed)
    motionSnapshot = MotionSnapshot(bucket, defaultSystem, campus, motion)
    return motion
}

private class MotionSnapshot(
    val bucket: Long,
    val system: String,
    val campus: Boolean,
    val motion: SpoofedMotion
)

/** 同一桶内的快照；hook 可能在多个线程被并发调用，用 volatile 保证可见性 */
@Volatile private var motionSnapshot: MotionSnapshot? = null

/**
 * 快照桶长度。取 200 ms：远小于运动世界的 1 Hz 采样间隔（同一秒内的读取都落在
 * 同一个或相邻桶里，位置变化只有毫米级），又足以覆盖一次读取里连续 4–5 个 getter。
 */
private const val SNAPSHOT_BUCKET_MS = 200L

internal fun LocationHooker.hookLocationAPIs(classLoader: ClassLoader, currentPkg: String) {
    hookLocationGetters(classLoader, currentPkg)
    hookLocationProviders(classLoader, currentPkg)

    // 第三方地图SDK深度Hook(高德/腾讯/百度)
    hookAllMapSdks(classLoader)
}
