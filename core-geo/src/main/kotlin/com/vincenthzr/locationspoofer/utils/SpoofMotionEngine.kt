package com.vincenthzr.locationspoofer.utils

import com.vincenthzr.locationspoofer.utils.CoordinateUtils.LatLng
import org.json.JSONObject

/**
 * 某一时刻的模拟运动状态（坐标单位与配置一致，为 GCJ-02）。
 */
data class SpoofMotionPoint(
    val lat: Double,
    val lng: Double,
    val bearing: Float,
    val speed: Float
)

/**
 * 从配置 JSON 解析出的运动模拟参数。
 *
 * 可选字段用 null 表示"配置里没有这个键"，以保留旧版配置的默认值语义：
 * 例如路线模式没有 `speed_m_s` 时按 3.0 m/s，而摇杆模式按 0；海拔变化范围缺省时按
 * 随机强度的漂移幅度处理，坡度计算则按 0 处理。
 */
data class SpoofMotionConfig(
    val baseLat: Double = 0.0,
    val baseLng: Double = 0.0,
    val simMode: String = "",
    val simBearing: Float = 0f,
    val speedMs: Double? = null,
    val startTimestamp: Long = 0L,
    val routePoints: List<LatLng> = emptyList(),
    val isRouteMode: Boolean = false,
    val routeDistanceOffset: Double = 0.0,
    val routeLoops: Int = 0,
    val stopAtDestination: Boolean = false,
    val campus: Boolean = true,
    val realismLevel: Int? = null,
    val speedFluctuationPct: Int? = null,
    val cadenceFluctuationPct: Int? = null,
    val speedRampSec: Double? = null,
    val gradeSensitivity: Int? = null,
    val altitudeVariationM: Double? = null,
    val altitudeBase: Double = 25.0
) {
    companion object {
        /**
         * 解析 App / 框架通道发布的配置快照。
         * 与旧版 RouteEngine 的 `opt*` 读取方式保持一致：缺少 `campus_mode` 时默认开启兼容模式。
         */
        fun fromJson(config: JSONObject, defaultCampus: Boolean = true): SpoofMotionConfig {
            val routeArray = config.optJSONArray("route_points")
            val points: List<LatLng> = if (routeArray == null) {
                emptyList()
            } else {
                ArrayList<LatLng>(routeArray.length()).also { list ->
                    for (i in 0 until routeArray.length()) {
                        val obj = routeArray.optJSONObject(i) ?: continue
                        list += LatLng(obj.optDouble("lat", 0.0), obj.optDouble("lng", 0.0))
                    }
                }
            }
            fun intOrNull(key: String): Int? =
                if (config.has(key) && !config.isNull(key)) config.optInt(key) else null
            fun doubleOrNull(key: String): Double? =
                if (config.has(key) && !config.isNull(key)) config.optDouble(key) else null

            return SpoofMotionConfig(
                baseLat = config.optDouble("lat", 0.0),
                baseLng = config.optDouble("lng", 0.0),
                simMode = config.optString("sim_mode", ""),
                simBearing = config.optDouble("sim_bearing", 0.0).toFloat(),
                speedMs = doubleOrNull("speed_m_s"),
                startTimestamp = config.optLong("start_timestamp", 0L),
                routePoints = points,
                isRouteMode = config.optBoolean("is_route_mode", false),
                routeDistanceOffset = config.optDouble("route_distance_offset", 0.0),
                routeLoops = config.optInt("route_loops", 0),
                stopAtDestination = config.optBoolean("stop_at_destination", false),
                campus = config.optBoolean("campus_mode", defaultCampus),
                realismLevel = intOrNull("realism_level"),
                speedFluctuationPct = intOrNull("speed_fluctuation_pct"),
                cadenceFluctuationPct = intOrNull("cadence_fluctuation_pct"),
                speedRampSec = doubleOrNull("speed_ramp_sec"),
                gradeSensitivity = intOrNull("grade_sensitivity"),
                altitudeVariationM = doubleOrNull("altitude_variation_m"),
                altitudeBase = config.optDouble("altitude", 25.0)
            )
        }
    }
}

/**
 * 根据配置和当前时间推导模拟位置：路线模式沿路线插值，摇杆模式按方向和速度推算，其余返回配置里的固定坐标。
 *
 * 路线几何与速度模型全部来自 core-geo（[RoutePath] / [RouteProgress] / [MotionRealism]），
 * 因此 App 进程、Xposed 模块与免root模式的前台服务对同一时刻算出逐位相同的结果。
 *
 * 同一个实例内部缓存路线解析结果与进度积分表（按路线内容 / 参数做键），
 * 多线程调用时结果一致，最坏情况只是重复构建一次缓存。
 */
class SpoofMotionEngine {

    // 路线解析缓存：按路线内容（而非 JSONArray 实例）做键，配置每秒被重写时不必重建 RoutePath
    private var cachedRouteSeed: Long = 0L
    private var cachedRouteSize: Int = -1
    private var cachedRouteCampus: Boolean = false
    private var cachedPath: RoutePath? = null

    /** 路线进度积分器缓存 */
    private var cachedProgressKey: String? = null
    private var cachedProgress: RouteProgress? = null

    fun routePath(config: SpoofMotionConfig): RoutePath? {
        val path = cachedPath
        if (path != null &&
            cachedRouteSize == config.routePoints.size &&
            cachedRouteCampus == config.campus &&
            cachedRouteSeed == RoutePath.contentSeed(config.routePoints)
        ) {
            return path
        }
        return RoutePath(config.routePoints, config.campus).also {
            cachedPath = it
            cachedRouteSeed = RoutePath.contentSeed(config.routePoints)
            cachedRouteSize = config.routePoints.size
            cachedRouteCampus = config.campus
            // 几何变了（补闭合 / 每圈偏移），进度表里引用的旧 RoutePath 也作废
            cachedProgress = null
            cachedProgressKey = null
        }
    }

    /**
     * 这条路线跑满后停住的里程（米）；null 表示不限制。
     * 与 [RoutePath.positionAtWithLaps] 的到达判定保持同一口径：
     * 有圈数限制时按圈长×圈数，勾了"到达终点后停下"时按单圈长度。
     */
    private fun stopDistanceOf(config: SpoofMotionConfig, path: RoutePath): Double? {
        if (config.routeLoops > 0) return path.lapDistance * config.routeLoops
        if (config.stopAtDestination) return path.totalDistance
        return null
    }

    private fun extrapolateJoystick(config: SpoofMotionConfig, now: Long, base: LatLng, bearing: Float): SpoofMotionPoint {
        val speed = config.speedMs ?: 0.0
        val startTime = config.startTimestamp
        if (speed <= 0.0 || startTime <= 0L) return SpoofMotionPoint(base.lat, base.lng, bearing, 0f)

        val elapsedSec = (now - startTime).coerceIn(0L, JOYSTICK_MAX_EXTRAPOLATION_MS) / 1000.0
        val pos = GeoMath.destination(base, bearing.toDouble(), speed * elapsedSec)
        return SpoofMotionPoint(pos.lat, pos.lng, bearing, speed.toFloat())
    }

    fun calculateCurrentPosition(config: SpoofMotionConfig, now: Long = System.currentTimeMillis()): SpoofMotionPoint {
        val base = LatLng(config.baseLat, config.baseLng)
        val baseBearing = config.simBearing

        if (!config.isRouteMode || config.routePoints.size < 2) {
            // 只有"D 摇杆模式且确实带速度"才做外推；速度为 0 的 JOYSTICK 等同于定点
            val joystickSpeed = config.speedMs ?: 0.0
            if (config.simMode == "JOYSTICK" && joystickSpeed > 0.05) {
                return extrapolateJoystick(config, now, base, baseBearing)
            }
            return SpoofMotionPoint(base.lat, base.lng, baseBearing, 0f)
        }

        val path = routePath(config)
        if (path == null || !path.isValid) return SpoofMotionPoint(base.lat, base.lng, baseBearing, 0f)

        val rawStartTime = config.startTimestamp
        val startTime = if (rawStartTime > 0L) rawStartTime else now
        val elapsedSec = (now - startTime).coerceAtLeast(0L) / 1000.0
        // 暂停后继续时，路线从暂停处的累计距离接着走（start_timestamp 重置为继续的时刻）
        val offset = config.routeDistanceOffset.coerceAtLeast(0.0)
        val progress = progressOf(config, startTime)

        val traveled = offset + progress.distanceAt(elapsedSec)

        // 航向由前后位置的实测位移算出，始终指向真正在走的方向；loops > 0 时走满设定圈数就停住
        val pos = path.positionAtFollowingMotionWithLaps(traveled, config.routeLoops, config.stopAtDestination)
        // 速度与位置同源：都取自同一个速度模型（含热身/坡度/制动）
        val currentSpeed = if (pos.arrived || progress.arrivedAt(elapsedSec)) 0f
        else progress.speedAt(elapsedSec).toFloat()
        return SpoofMotionPoint(pos.lat, pos.lng, pos.bearing, currentSpeed)
    }

    private fun progressOf(config: SpoofMotionConfig, startTime: Long): RouteProgress {
        val path = routePath(config) ?: error("route not started")
        val speed = (config.speedMs ?: 3.0).coerceAtLeast(0.1)
        val campus = config.campus
        val stopDistance = stopDistanceOf(config, path)
        val ramp = config.speedRampSec ?: 0.0
        val gradeSensitivity = config.gradeSensitivity ?: 0
        val variation = config.altitudeVariationM ?: 0.0
        val levelRaw = config.realismLevel ?: -1
        val speedPctRaw = config.speedFluctuationPct ?: -1
        val cadencePctRaw = config.cadenceFluctuationPct ?: -1
        val variationRawForKey = config.altitudeVariationM ?: -1.0
        // 用路线内容做 key：配置每秒被重写，路线没变就不该重建积分表
        val key = "$startTime|${path.points.size}|${path.totalDistance}|$speed|" +
            "$levelRaw|$speedPctRaw|$cadencePctRaw|$ramp|$gradeSensitivity|$variationRawForKey|" +
            "$campus|$stopDistance|${if (campus) CampusRules.CAMPUS_MIN_FLUCTUATION_PCT else 0}"
        cachedProgress?.let { if (cachedProgressKey == key) return it }

        val session = realismSession(config, startTime)
        val drift = MotionRealism.Level.fromId(config.realismLevel ?: MotionRealism.Level.OFF.id).altitudeAmplitudeM
        val gradeAt: ((Double) -> Double)? = if (gradeSensitivity > 0 && variation > 0.0) { d ->
            val p = path.positionAt(d, stopAtDestination = false)
            AltitudeModel.gradeAlong(variation, drift, p.lat, p.lng, p.bearing.toDouble())
        } else null

        // 兼容模式下接上弯道预判：App、Xposed、免root服务必须用同一条路线算，否则位置会分歧
        val cornerAt: ((Double) -> Double)? = if (campus) { d -> path.cornerSpeedLimit(d) } else null

        return RouteProgress(session, speed, ramp, gradeAt, campus, stopDistance, cornerAt).also {
            cachedProgress = it
            cachedProgressKey = key
        }
    }

    /**
     * 当前位置的海拔：基准海拔 ± 变化范围内随地形起伏，叠加随机强度对应的缓慢漂移。
     * 旧版配置没有变化范围字段时，按随机强度的漂移幅度处理。
     */
    fun realisticAltitude(config: SpoofMotionConfig, now: Long = System.currentTimeMillis()): Double {
        val base = config.altitudeBase
        val drift = MotionRealism.Level.fromId(config.realismLevel ?: MotionRealism.Level.OFF.id).altitudeAmplitudeM
        val variation = config.altitudeVariationM ?: drift
        if (variation <= 0.0) return base
        val pos = calculateCurrentPosition(config, now)
        return AltitudeModel.altitude(base, variation, drift, pos.lat, pos.lng, now)
    }

    /** 配置里缺少真实度字段时按"关闭 + 不浮动"处理 */
    fun realismSession(config: SpoofMotionConfig, startTimestamp: Long = config.startTimestamp): MotionRealism.Session {
        val level = config.realismLevel ?: MotionRealism.Level.OFF.id
        val speedPct = config.speedFluctuationPct ?: 0
        // 校园跑兼容模式下给配速起伏一个下限；只抬下限、不封顶
        val floor = if (config.campus) CampusRules.CAMPUS_MIN_FLUCTUATION_PCT else 0
        return MotionRealism.session(
            startTimestamp,
            level,
            maxOf(speedPct, floor),
            config.cadenceFluctuationPct ?: 0,
            config.speedRampSec ?: 0.0,
            config.gradeSensitivity ?: 0
        )
    }

    companion object {
        /**
         * 摇杆模式：App 约每秒写一次"当前位置 + 方向 + 速度"，两次写入之间在这里按方向和速度往前推算，
         * 让目标 App 看到连续移动而不是每秒跳一下。推算时长有上限，防止 App 被杀后位置一直漂走。
         */
        private const val JOYSTICK_MAX_EXTRAPOLATION_MS = 3000L
    }
}
