package com.vincenthzr.locationspoofer.utils

import com.vincenthzr.locationspoofer.utils.CoordinateUtils.LatLng
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object GeoMath {
    const val EARTH_RADIUS_M = 6378137.0

    fun distance(a: LatLng, b: LatLng): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }

    /** 从 from 指向 to 的方位角（度，正北为 0，顺时针） */
    fun bearing(from: LatLng, to: LatLng): Float {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLng = Math.toRadians(to.lng - from.lng)
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    /** 从 start 沿 bearing 方向前进 meters 米后的位置 */
    fun destination(start: LatLng, bearingDeg: Double, meters: Double): LatLng {
        val angular = meters / EARTH_RADIUS_M
        val bearingRad = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(start.lat)
        val lng1 = Math.toRadians(start.lng)
        val lat2 = asin(sin(lat1) * cos(angular) + cos(lat1) * sin(angular) * cos(bearingRad))
        val lng2 = lng1 + atan2(sin(bearingRad) * sin(angular) * cos(lat1), cos(angular) - sin(lat1) * sin(lat2))
        return LatLng(Math.toDegrees(lat2), Math.toDegrees(lng2))
    }
}

/**
 * 一条路线上"已行进距离 → 位置"的映射，App 和 Xposed 两端共用，保证两边对同一距离算出同一位置。
 *
 * 基本规则：首尾相距 5 米以内视为闭环，走到终点后从起点继续；否则走到终点后原路折返，来回往复。
 * stopAtDestination 为真时走到终点就停下。
 *
 * 校园跑兼容模式（[campus]）额外做三件模拟程序里全绿轨迹做过的事：
 * 1. **自动闭环**：首尾缺口 ≤ [CampusRules.CLOSE_MAX_GAP_M] 且 ≤ 全长
 *    [CampusRules.CLOSE_MAX_RATIO] 时补一段闭合，避免"跑出去再原路退回来"这种
 *    形态（地图上是完全重合的一条线，也更容易被判异常）；
 * 2. **每圈/每程横向错开**：同一圈里位置沿左法线偏移，幅度由 seed 派生、圈首尾
 *    用 sin² 包络归零，多圈叠在一起时能看出是几圈而不是一条完美重合的线；
 * 3. **折返换边**：开放路线的返程整体换到另一侧，去程与返程并排而不是完全重叠。
 *
 * 偏移只作用于**输出坐标**，不改变 [points]、[totalDistance] 与圈长语义。
 */
class RoutePath(
    points: List<LatLng>,
    /** 校园跑兼容模式；关闭时行为与旧版完全一致 */
    val campus: Boolean = false,
    /** 偏移随机源；默认由路线内容派生，保证 App 与 Xposed 端算出的偏移一致 */
    seed: Long = contentSeed(points)
) {

    data class Position(val lat: Double, val lng: Double, val bearing: Float, val arrived: Boolean)

    /** 原始点位（调用方写配置时用；不含自动闭合补出来的点） */
    val points: List<LatLng> = points

    private val seed: Long = seed

    /** 内部点位表：兼容模式下可能比 [points] 多一个闭合点 */
    private val track: List<LatLng>

    private val cumulative: DoubleArray

    /** 原始首尾缺口（米） */
    private val gapM: Double

    val totalDistance: Double
    val isClosedLoop: Boolean

    /** 由首尾缺口与全长共同判定是否补齐闭合 */
    private val autoClosed: Boolean

    init {
        gapM = if (points.size >= 2) GeoMath.distance(points.first(), points.last()) else 0.0
        val rawTotal = if (points.size >= 2) {
            var acc = 0.0
            for (i in 1 until points.size) acc += GeoMath.distance(points[i - 1], points[i])
            acc
        } else 0.0
        autoClosed = campus && points.size >= 3 && gapM > 5.0 &&
            gapM <= CampusRules.CLOSE_MAX_GAP_M &&
            gapM <= rawTotal * CampusRules.CLOSE_MAX_RATIO
        track = if (autoClosed) points + points.first() else points
        cumulative = DoubleArray(track.size).also { cum ->
            for (i in 1 until track.size) cum[i] = cum[i - 1] + GeoMath.distance(track[i - 1], track[i])
        }
        totalDistance = if (track.isEmpty()) 0.0 else cumulative.last()
        isClosedLoop = track.size >= 2 && GeoMath.distance(track.first(), track.last()) <= 5.0
    }


    /** 每圈的横向/切向偏移参数，由 seed 派生（可复现） */
    private val lapOffsets: List<LapOffset> by lazy {
        if (!campus) emptyList()
        else {
            val rnd = java.util.Random(seed)
            // 先造足够多的圈：校园跑一般 1–10 圈，20 圈足够；超出复用最后一组
            List(MAX_PRECOMPUTED_LAPS) { k ->
                val sign = if (k % 2 == 0) 1.0 else -1.0
                LapOffset(
                    lateral = sign * (0.18 + rnd.nextDouble() * (CampusRules.LAP_LATERAL_MAX_M - 0.18)),
                    along = (rnd.nextDouble() * 2 - 1) * CampusRules.LAP_ALONG_MAX_M,
                    phase = rnd.nextDouble() * Math.PI * 2
                )
            }
        }
    }

    private class LapOffset(val lateral: Double, val along: Double, val phase: Double)

    val isValid: Boolean get() = points.size >= 2 && totalDistance > 0.0

    fun positionAt(distanceTraveled: Double, stopAtDestination: Boolean): Position {
        val traveled = distanceTraveled.coerceAtLeast(0.0)
        return position(traveled, stopAtDestination)
    }

    /**
     * 单圈行进距离：闭环为路线全长，开放路线为一次往返（去 + 回）。
     * 圈数限制按这个单位计算，与 [position] 的取模逻辑一致。
     */
    val lapDistance: Double get() = if (isClosedLoop) totalDistance else totalDistance * 2

    /**
     * 按圈数限制取位置：走满 [loops] 圈后停在那一圈结束处，不再继续。
     *
     * @param loops 圈数，0 或负数表示不限
     */
    fun positionAtWithLaps(distanceTraveled: Double, loops: Int, stopAtDestination: Boolean): Position {
        val traveled = distanceTraveled.coerceAtLeast(0.0)
        if (loops <= 0) return position(traveled, stopAtDestination)
        val limit = lapDistance * loops
        if (traveled < limit) return position(traveled, stopAtDestination)
        // 跑满圈数：停在终点处（闭环回到起点方向，开放路线回到起点）
        val end = position(limit, stopAtDestination = false)
        return end.copy(arrived = true)
    }

    /**
     * 从弧长 s 出发、向前 [CampusRules.CORNER_LOOKAHEAD_M] 范围内允许的最高速度（m/s）。
     *
     * 真人不会入弯瞬间才减速，而是在进弯前一段距离就以有限减速度收速。对前方每一处曲率
     * 限速 `v_corner = sqrt(a_c / κ)` 套可刹停约束 `v² ≤ v_corner² + 2·a·d`，取最小者。
     * 没有弯道（κ≈0）时返回 [Double.POSITIVE_INFINITY]。
     *
     * 只在 [campus] 模式下使用；结果同时被 [RouteProgress] 与两端共用，保证 App、Xposed
     * 对同一时刻算出的速度一致——这座桥修不上的话，App 按制动后的速度走、Xposed 仍报满速，
     * 运动世界就会看到"速度与位移不符"。
     */
    fun cornerSpeedLimit(s: Double): Double {
        if (!campus || cornerLimitByIndex.isEmpty()) return Double.POSITIVE_INFINITY
        val maxS = totalDistance
        if (maxS <= 0.0) return Double.POSITIVE_INFINITY
        var vMax = Double.POSITIVE_INFINITY
        // 从当前位置向前扫：按 CURNER_SAMPLE_M 取样的曲率表，配合可刹停公式
        val startIdx = (s / CampusRules.CORNER_SAMPLE_M).toInt().coerceAtLeast(0)
        val endIdx = ((s + CampusRules.CORNER_LOOKAHEAD_M) / CampusRules.CORNER_SAMPLE_M)
            .toInt().coerceAtMost(cornerLimitByIndex.size - 1)
        for (i in startIdx..endIdx) {
            val d = i * CampusRules.CORNER_SAMPLE_M - s
            if (d < 0.0) continue
            val vc = cornerLimitByIndex[i]
            if (vc.isInfinite()) continue
            val ok = sqrt(vc * vc + 2.0 * CampusRules.BRAKE_ACCEL_MS2 * d)
            if (ok < vMax) vMax = ok
        }
        return vMax
    }

    /**
     * 每 [CampusRules.CORNER_SAMPLE_M] 米取一个样本的弯道限速表（m/s）。
     *
     * 只由路线几何决定，与时间、圈次无关；App 端与 Xposed 端各自从同一批复用点算出来，
     * 结果逐位一致。开放路线（折返）只算去程那一段，返程是镜像，曲率完全相同。
     */
    private val cornerLimitByIndex: DoubleArray by lazy {
        if (!campus || !isValid) return@lazy DoubleArray(0)
        val step = CampusRules.CORNER_SAMPLE_M
        val n = (totalDistance / step).toInt() + 1
        DoubleArray(n) { i ->
            val s = (i * step).coerceAtMost(totalDistance - 1e-6)
            val k = curvatureAt(s)
            if (k <= 1e-9) Double.POSITIVE_INFINITY
            else sqrt(CampusRules.CORNER_ACCEL_MS2 / k)
        }
    }

    /**
     * 弧长 s 处的曲率（1/米）：用前后各 [CampusRules.CURVATURE_WINDOW_M] 米的航向变化率近似。
     *
     * 直接在折线顶点上算曲率会得到无穷大（相邻线段夹角），所以取一段弧上的平均转角，
     * 相当于给折线做轻量平滑：缓弯几乎不触发限速，真正的直角弯才明显收速。
     */
    private fun curvatureAt(s: Double): Double {
        val w = CampusRules.CURVATURE_WINDOW_M
        val total = totalDistance
        if (total <= 2 * w) return 0.0
        val s0 = s - w
        val s1 = s + w
        // 闭环：跨过首尾时按圈绕回；开放路线：夹在两端（端点附近曲率按单侧算）
        val (a, b, arc) = when {
            isClosedLoop -> {
                Triple((s0 + total) % total, (s1 + total) % total, 2 * w)
            }
            else -> {
                val a0 = s0.coerceAtLeast(0.0)
                val b0 = s1.coerceAtMost(total)
                Triple(a0, b0, b0 - a0)
            }
        }
        if (arc <= 1e-6) return 0.0
        // 用纯几何位置算航向，不能走 forwardPosition：后者在兼容模式下会叠加每圈横向偏移，
        // 偏移的包络是位置相关的，会把"s 秒内航向变化"污染成假曲率（直道中段也可能触发限速）。
        val pa = geometricPositionAt(a)
        val pb = geometricPositionAt(b)
        var delta = Math.toRadians((pb.bearing - pa.bearing).toDouble())
        // 航向是方位角，跨 0/360 时要折回 [-π, π]
        while (delta > Math.PI) delta -= 2 * Math.PI
        while (delta < -Math.PI) delta += 2 * Math.PI
        return abs(delta) / arc
    }

    /** 纯几何插值（不含每圈偏移），曲率计算专用 */
    private fun geometricPositionAt(along: Double): Position {
        var seg = 0
        while (seg < track.size - 2 && cumulative[seg + 1] < along) seg++
        val from = track[seg]
        val to = track[seg + 1]
        val segLen = (cumulative[seg + 1] - cumulative[seg]).coerceAtLeast(0.0001)
        val ratio = ((along - cumulative[seg]) / segLen).coerceIn(0.0, 1.0)
        return Position(
            from.lat + (to.lat - from.lat) * ratio,
            from.lng + (to.lng - from.lng) * ratio,
            GeoMath.bearing(from, to),
            arrived = false
        )
    }

    /** 与 [positionAtWithLaps] 相同，但航向由实测位移算出 */
    fun positionAtFollowingMotionWithLaps(
        distanceTraveled: Double,
        loops: Int,
        stopAtDestination: Boolean,
        sampleMeters: Double = 2.0
    ): Position {
        if (loops <= 0) return positionAtFollowingMotion(distanceTraveled, stopAtDestination, sampleMeters)
        val limit = lapDistance * loops
        if (distanceTraveled.coerceAtLeast(0.0) < limit) {
            return positionAtFollowingMotion(distanceTraveled, stopAtDestination, sampleMeters)
        }
        return positionAtWithLaps(distanceTraveled, loops, stopAtDestination)
    }

    /**
     * 与 [positionAt] 相同，但航向由前后两个位置的实测位移算出，始终指向真正在走的方向。
     * 折返点、终点停车（到达后保持最后行进方向）、起点等待（按即将出发的方向）都能正确给出朝向。
     */
    fun positionAtFollowingMotion(distanceTraveled: Double, stopAtDestination: Boolean, sampleMeters: Double = 2.0): Position {
        val traveled = distanceTraveled.coerceAtLeast(0.0)
        val here = position(traveled, stopAtDestination)
        // 终点停车：位置不变，航向保持最后一段的行进方向
        if (here.arrived) return here

        // 先看"下一步往哪走"：起点等待、折返点、闭环回到起点都能得到正确朝向。
        // 采样点一律按不停车计算，否则临近终点（stop_at_destination）时采样会落在到达状态上、拿不到方向；
        // 只有正停着（前后都没位移）时才回退到"刚从哪来"
        val after = position(traveled + sampleMeters, stopAtDestination = false)
        if (GeoMath.distance(here.asLatLng(), after.asLatLng()) > STOP_SAMPLE_M) {
            return here.copy(bearing = normalizeBearing(GeoMath.bearing(here.asLatLng(), after.asLatLng())))
        }
        val before = position((traveled - sampleMeters).coerceAtLeast(0.0), stopAtDestination = false)
        if (GeoMath.distance(before.asLatLng(), here.asLatLng()) > STOP_SAMPLE_M) {
            return here.copy(bearing = normalizeBearing(GeoMath.bearing(before.asLatLng(), here.asLatLng())))
        }
        return here.copy(bearing = 0f)
    }

    /** 浮点误差会让正北产出 359.99999，统一归一到 [0, 360) */
    private fun normalizeBearing(bearing: Float): Float {
        val b = bearing % 360f
        return if (b < 0f) b + 360f else if (b >= 359.999f) 0f else b
    }

    private fun position(traveled: Double, stopAtDestination: Boolean): Position {
        require(isValid) { "route needs at least two distinct points" }

        if (stopAtDestination && traveled >= totalDistance) {
            val last = track.last()
            val base = Position(last.lat, last.lng, GeoMath.bearing(track[track.size - 2], last), arrived = true)
            // 终点也带上偏移，避免起点/终点恰好贴在路线端点上
            return applyOffset(base, traveled, forward = true)
        }

        // 非闭环路线来回往复：折返瞬间即使位置恰好落在端点，航向也已经指向返程方向
        val cycle = totalDistance * 2
        val inCycle = if (isClosedLoop) traveled % totalDistance else traveled % cycle
        if (!isClosedLoop && inCycle > totalDistance) {
            // 返程段按"从终点往回走"的镜像距离插值，位置和航向都取返程方向
            return mirroredPosition(cycle - inCycle, traveled)
        }

        return forwardPosition(inCycle, arrived = false, traveled = traveled)
    }

    /** 返程段：along 是从终点往回走的距离，位置按正向插值，航向取反指向起点 */
    private fun mirroredPosition(along: Double, traveled: Double): Position {
        val forward = forwardPosition(along, arrived = false, traveled = traveled)
        val flipped = forward.copy(bearing = (forward.bearing + 180f) % 360f)
        return if (campus) applyOffset(flipped, traveled, forward = false) else flipped
    }

    private fun forwardPosition(along: Double, arrived: Boolean, traveled: Double = along): Position {
        var seg = 0
        while (seg < track.size - 2 && cumulative[seg + 1] < along) seg++
        val from = track[seg]
        val to = track[seg + 1]
        val segLen = (cumulative[seg + 1] - cumulative[seg]).coerceAtLeast(0.0001)
        val ratio = ((along - cumulative[seg]) / segLen).coerceIn(0.0, 1.0)
        val base = Position(
            from.lat + (to.lat - from.lat) * ratio,
            from.lng + (to.lng - from.lng) * ratio,
            GeoMath.bearing(from, to),
            arrived
        )
        return if (campus) applyOffset(base, traveled, forward = true) else base
    }

    /**
     * 给位置叠加校园跑兼容模式的横向/切向偏移。
     *
     * 包络用 sin²(πu)：u 为**本圈内**（闭环）或**本程内**（开放路线的去程 / 返程）的比例，
     * 两端归零，所以圈与圈、去程与返程的接缝处偏移连续，不会出现跳点；中段偏移完整，
     * 地图上能看出是几条并排的线而不是一条完美重合的线。
     *
     * @param forward 闭环的当前圈，或开放路线的去程为 true；开放路线的返程为 false
     */
    private fun applyOffset(base: Position, traveled: Double, forward: Boolean): Position {
        if (!campus) return base
        val lap = lapDistance
        if (lap <= 1.0) return base
        val lapIndex = floor(traveled / lap).toInt()
        val off = lapOffsets[lapIndex.coerceIn(0, lapOffsets.size - 1)]

        // 圈内（或单程内）比例 u∈[0,1]，折返点两侧都趋近两端，偏移连续归零
        val inCycle = traveled % lap
        val u = when {
            isClosedLoop -> inCycle / totalDistance
            forward -> inCycle / totalDistance
            else -> 1.0 - (inCycle - totalDistance) / totalDistance
        }.coerceIn(0.0, 1.0)
        val env = sin(Math.PI * u).pow(2)
        val wave = 0.12 * sin(2 * Math.PI * 2 * u + off.phase)

        var lateral = (off.lateral + wave) * env
        var along = off.along * env
        if (!isClosedLoop && !forward) {
            // 返程整体换到另一侧：与本程去程相距至少 2×TURNAROUND_SIDE_OFFSET_M
            lateral += 2 * CampusRules.TURNAROUND_SIDE_OFFSET_M * env
            along = -along
        }

        return offsetLatLng(base, lateral, along)
    }

    /** 沿位置处切线的左法线偏移 [lateral] 米、沿切线偏移 [along] 米 */
    private fun offsetLatLng(p: Position, lateral: Double, along: Double): Position {
        if (lateral == 0.0 && along == 0.0) return p
        val brg = Math.toRadians(p.bearing.toDouble())
        val mPerDegLat = CampusJitter.METERS_PER_DEG_LAT
        val mPerDegLng = mPerDegLat * cos(Math.toRadians(p.lat)).coerceAtLeast(0.05)
        // 方位角顺时针：北向分量 cos(b)，东向分量 sin(b)；左法线 = 方向逆时针 90°
        val north = along * cos(brg) + lateral * -sin(brg)
        val east = along * sin(brg) + lateral * cos(brg)
        return p.copy(lat = p.lat + north / mPerDegLat, lng = p.lng + east / mPerDegLng)
    }

    private fun Position.asLatLng() = LatLng(lat, lng)

    companion object {
        /** 两个采样位置差小于该值（米）视为没动 */
        private const val STOP_SAMPLE_M = 0.05

        /** 预生成的圈偏移组数；超出后复用最后一组（长距离绕圈时观感足够） */
        private const val MAX_PRECOMPUTED_LAPS = 20

        /**
         * 由路线内容派生种子：两端（App 与 Xposed）各自从配置里读到同样的点，
         * 必须算出同样的每圈偏移，不能依赖对象身份或时间。
         */
        fun contentSeed(points: List<LatLng>): Long {
            var h = 1125899906842597L
            for (p in points) {
                h = h * 31 + p.lat.toBits()
                h = h * 31 + p.lng.toBits()
            }
            return h
        }
    }
}
