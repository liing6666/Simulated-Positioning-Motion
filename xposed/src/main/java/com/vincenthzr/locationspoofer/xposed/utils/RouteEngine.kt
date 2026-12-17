package com.vincenthzr.locationspoofer.xposed.utils

import com.vincenthzr.locationspoofer.utils.MotionRealism
import com.vincenthzr.locationspoofer.utils.SpoofMotionConfig
import com.vincenthzr.locationspoofer.utils.SpoofMotionEngine
import org.json.JSONObject

data class SpoofedMotion(
    val lat: Double,
    val lng: Double,
    val bearing: Float,
    val speed: Float
)

/**
 * 根据配置和当前时间推导模拟位置：路线模式沿路线插值，摇杆模式按方向和速度推算，其余返回配置里的固定坐标。
 *
 * 核心计算（路线几何、速度模型、海拔）已抽到 core-geo 的 [SpoofMotionEngine]，
 * 与 App 进程、免root模式前台服务共用同一份实现，保证任意进程对同一时刻算出逐位相同的结果。
 * 这里只保留 Xposed 侧面向 [JSONObject] 配置快照的适配层。
 */
object RouteEngine {

    private val engine = SpoofMotionEngine()

    /** 校园跑兼容模式开关；旧版 App 写的配置里没有该字段时默认开启 */
    fun isCampus(config: JSONObject): Boolean = config.optBoolean("campus_mode", true)

    fun calculateCurrentPosition(config: JSONObject, now: Long = System.currentTimeMillis()): SpoofedMotion {
        val motion = engine.calculateCurrentPosition(SpoofMotionConfig.fromJson(config), now)
        return SpoofedMotion(motion.lat, motion.lng, motion.bearing, motion.speed)
    }

    /**
     * 当前位置的海拔：基准海拔 ± 变化范围内随地形起伏，叠加随机强度对应的缓慢漂移（见 [AltitudeModel]），
     * 各进程对同一时刻给出一致的值。旧版配置没有变化范围字段时，按随机强度的漂移幅度处理。
     */
    fun realisticAltitude(config: JSONObject, now: Long = System.currentTimeMillis()): Double =
        engine.realisticAltitude(SpoofMotionConfig.fromJson(config), now)

    /** 配置里缺少真实度字段（旧版 App 写的配置）时按"关闭 + 不浮动"处理，行为与旧版一致 */
    fun realismSession(config: JSONObject, startTimestamp: Long = config.optLong("start_timestamp", 0L)): MotionRealism.Session {
        val parsed = SpoofMotionConfig.fromJson(config)
        val cfg = if (startTimestamp != parsed.startTimestamp) parsed.copy(startTimestamp = startTimestamp) else parsed
        return engine.realismSession(cfg, startTimestamp)
    }
}
