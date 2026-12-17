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

package com.vincenthzr.locationspoofer.xposed.utils

import com.vincenthzr.locationspoofer.utils.CampusJitter
import com.vincenthzr.locationspoofer.utils.CoordinateUtils
import com.vincenthzr.locationspoofer.utils.MotionRealism
import com.vincenthzr.locationspoofer.xposed.LocationHooker
import org.json.JSONObject
import kotlin.math.*

/** 抖动种子：进程内固定，保证同一时刻任意 SDK 算出的偏移一致 */
private const val JITTER_SEED = 0x5EED_1A3B_7C20_9F11L

/** 兼容模式抖动：0.3 m 幅度 / 0.6 m 合位移截断 */
private val campusJitter: CampusJitter by lazy { CampusJitter.campus(JITTER_SEED) }

/** 普通模式抖动：2 m 幅度 / 4 m 截断，保持旧版观感 */
private val plainJitter: CampusJitter by lazy { CampusJitter.plain(JITTER_SEED) }

/** 精度起伏：20–80 s 周期，相邻秒变化只有厘米级，不会让 App 觉得信号在跳 */
private val accuracyNoise = MotionRealism.SmoothNoise(JITTER_SEED xor 0x3C6E_F372L, 20.0, 80.0)

/**
 * 坐标系转换工具类 (Coordinate Converter)
 * 
 * 上下文:
 * - WGS-84: 国际标准 GPS 坐标。
 * - GCJ-02 (火星坐标系): 中国国家测绘局制定的强制加密坐标，中国大陆的所有地图(高德、腾讯)均使用此坐标。
 * - BD-09: 百度在 GCJ-02 的基础上再次加密的坐标系。
 * 
 * 作用:
 * 提供各个坐标系之间的精确数学转换。
 */

// 实际数学实现统一收敛到 com.vincenthzr.locationspoofer.utils.CoordinateUtils（唯一 source of truth），
// 这里保留 LocationHooker 扩展函数签名只是为了不改动 Hook 层现有的调用写法。
internal fun LocationHooker.wgs84ToGcj02(wgsLat: Double, wgsLng: Double): Pair<Double, Double> {
    val r = CoordinateUtils.wgs84ToGcj02(wgsLat, wgsLng)
    return Pair(r.lat, r.lng)
}

/**
 * GCJ-02 转 WGS-84（采用高精度反向迭代逼近算法，误差小于 0.5 毫米）
 */
internal fun LocationHooker.gcj02ToWgs84(gcjLat: Double, gcjLng: Double): Pair<Double, Double> {
    val r = CoordinateUtils.gcj02ToWgs84(gcjLat, gcjLng)
    return Pair(r.lat, r.lng)
}

// GCJ-02 转 BD-09 转换(百度坐标系)
internal fun LocationHooker.gcj02ToBd09(gcjLat: Double, gcjLng: Double): Pair<Double, Double> {
    val r = CoordinateUtils.gcj02ToBd09(gcjLat, gcjLng)
    return Pair(r.lat, r.lng)
}

internal fun LocationHooker.bd09ToGcj02(bdLat: Double, bdLng: Double): Pair<Double, Double> {
    val r = CoordinateUtils.bd09ToGcj02(bdLat, bdLng)
    return Pair(r.lat, r.lng)
}

/**
 * BD09ll (经纬度) 转 BD09mc (百度墨卡托米制平面坐标)
 * 百度地图引擎在进行底层瓦片渲染与路径规划时，常使用墨卡托投影米制单位。
 */
fun bd09llToBd09mc(bdLat: Double, bdLng: Double): Pair<Double, Double> {
    val x = bdLng * 20037508.342789244 / 180.0
    val latClamped = bdLat.coerceIn(-85.0511287798, 85.0511287798)
    var y = kotlin.math.ln(kotlin.math.tan((90.0 + latClamped) * Math.PI / 360.0)) / (Math.PI / 180.0)
    y = y * 20037508.342789244 / 180.0
    return Pair(y, x) // Pair(mcLat/Y, mcLng/X)
}

/**
 * 根据应用包名及用户自定义算法配置，动态获取目标坐标
 *
 * @param rawGcjLat 基础 GCJ-02 纬度
 * @param rawGcjLng 基础 GCJ-02 经度
 * @param config 全局配置 JSON
 * @param defaultSystem 当未配置自定义算法时的默认坐标系（如高德/腾讯默认 GCJ-02，百度默认 BD-09）
 */
internal fun LocationHooker.getAppTargetCoordinate(
    rawGcjLat: Double,
    rawGcjLng: Double,
    config: JSONObject?,
    defaultSystem: String = "GCJ-02"
): Pair<Double, Double> {
    if (config == null) return when (defaultSystem) {
        "WGS-84" -> gcj02ToWgs84(rawGcjLat, rawGcjLng)
        "BD-09" -> gcj02ToBd09(rawGcjLat, rawGcjLng)
        else -> Pair(rawGcjLat, rawGcjLng)
    }
    val appSystems = config.optJSONObject("app_coordinate_systems")
    val basePkg = currentPackageName.substringBefore(":")

    // 优先读取用户在“自定义坐标算法”页面针对当前包名的个性化配置
    val userConfigured = if (appSystems?.has(basePkg) == true) {
        appSystems.optString(basePkg, "AUTO")
    } else {
        "AUTO"
    }

    val targetSys = if (userConfigured == "AUTO" || userConfigured.isBlank()) {
        defaultSystem
    } else {
        userConfigured
    }

    return when (targetSys) {
        "WGS-84" -> gcj02ToWgs84(rawGcjLat, rawGcjLng)
        "BD-09" -> gcj02ToBd09(rawGcjLat, rawGcjLng)
        "GCJ-02" -> Pair(rawGcjLat, rawGcjLng)
        else -> when (defaultSystem) {
            "WGS-84" -> gcj02ToWgs84(rawGcjLat, rawGcjLng)
            "BD-09" -> gcj02ToBd09(rawGcjLat, rawGcjLng)
            else -> Pair(rawGcjLat, rawGcjLng)
        }
    }
}

/**
 * 给坐标加 GPS 抖动。
 *
 * 抖动由 [CampusJitter] 以**绝对时间**为自变量算出（种子固定），不再随"被读取的次数"
 * 推进。旧实现是每调用一次就往前推一步的 OU 随机游走：目标 App 高频读取时抖动按
 * 0.2 s/次前进，1 Hz 采样下漂移可以累计到 ±4 m，折算成相邻两点的瞬时速度就是几 m/s
 * 的假尖峰——运动世界会把这些段标成红色。
 *
 * 校园跑兼容模式下幅度降到 0.3 m、截断 0.6 m；普通模式保持 2 m 级观感，只是不再被
 * 读取频率放大。
 *
 * [dtSec] 是目标 App 的采样间隔（秒）。抖动是位置误差，相邻两点的误差差值 ÷ 间隔就是
 * 伪速度，因此偏移量必须随间隔收缩——参考实现 generator.rs:367 取 `(dt / 5s).clamp(0.15, 1.0)`，
 * 这里沿用同一比例。原调用点默认 1.0，行为不变。
 */
internal fun LocationHooker.jitterAt(
    baseLat: Double,
    baseLng: Double,
    now: Long,
    campus: Boolean,
    dtSec: Double = 1.0
): Pair<Double, Double> {
    val enableJitter = lastConfig?.optBoolean("enable_jitter", true) ?: true
    if (!enableJitter) return Pair(baseLat, baseLng)
    val dtScale = (dtSec / 5.0).coerceIn(0.15, 1.0)
    return jitterFor(campus).apply(baseLat, baseLng, now, dtScale)
}

/** 按模式选抖动源；静止等待、GNSS 心跳等调用点也走这里，保证全进程同一套偏移 */
internal fun jitterFor(campus: Boolean): CampusJitter = if (campus) campusJitter else plainJitter

/** 兼容旧调用点：按当前时刻取一次抖动 */
internal fun LocationHooker.getJitteredLocation(
    baseLat: Double,
    baseLng: Double
): Pair<Double, Double> {
    val campus = lastConfig?.optBoolean("campus_mode", true) ?: true
    return jitterAt(baseLat, baseLng, System.currentTimeMillis(), campus)
}

/**
 * 定位精度：真实优良室外环境的 1.5–3.5 m 微弱起伏。
 *
 * 同样改成时间确定性函数，避免"读取越频繁精度跳得越快"——目标 App 用精度过滤
 * 定位点时，突变的精度容易被判为信号不稳。
 */
internal fun LocationHooker.getJitteredAccuracy(now: Long = System.currentTimeMillis()): Float {
    val v = 2.2 + 0.6 * accuracyNoise.value(now / 1000.0)
    return v.coerceIn(1.5, 3.5).toFloat()
}
