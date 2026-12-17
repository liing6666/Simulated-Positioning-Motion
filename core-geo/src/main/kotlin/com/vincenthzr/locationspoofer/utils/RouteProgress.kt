package com.vincenthzr.locationspoofer.utils

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 路线上的"时间 → 累计行进距离"映射，把速度模型（配速起伏、起步斜坡、坡度）积分成距离。
 *
 * 为什么需要它：速度里一旦引入**坡度**，速度就依赖当前位置、位置又依赖速度的积分，形成反馈环，
 * 不再有闭式解。而 App 端、Xposed 端、system_server 各自独立计算同一时刻的位置，必须得到相同结果。
 *
 * 解法是把时间切成固定长度的小段（[SEGMENT_SEC] 秒），每段内：
 * 1. 取该段**起点**的累计距离算坡度，段内视为不变；
 * 2. 用配速系数在该段中点处的取值，把段内的平均速度当作常数；
 * 3. 累加得到距离。
 *
 * **一致性契约（重要）**：分段表一旦构建，就一次性算满 [PRECOMPUTE_SEC] 秒，
 * 结果只由构造函数参数决定，与"第一次查询发生在第几秒"无关。
 * 任何进程在任意时刻查询，得到的分段表完全相同，因而距离逐位一致。
 * 超出预计算范围后按最后一段速度线性外推（长距离路线也不会卡）。
 *
 * [campus] 为真时启用「校园跑兼容模式」：基准速度与逐时刻瞬时速度都钳在
 * [CampusRules.SPEED_FLOOR_MS]–[CampusRules.SPEED_CEIL_MS] 的有效配速窗口内，
 * 起步按 [CampusRules.WARMUP_FACTOR] 倍热身，接近 [stopDistanceM] 时按固定减速度制动。
 * 这样每一段位移除以时间都落在运动世界的有效配速窗口内，不会被标红。
 */
class RouteProgress(
    private val body: MotionRealism.Session,
    private val baseSpeedMs: Double,
    private val rampSec: Double,
    /** 给定累计距离（米）返回该处的坡度（米/米）；null 表示不考虑坡度 */
    private val gradeAt: ((distanceM: Double) -> Double)?,
    /** 校园跑兼容模式：配速窗口钳制 + 热身 + 制动 + 弯道预判 */
    private val campus: Boolean = false,
    /** 需要平滑停住的总里程（米）；null 表示不限制（一直跑下去 / 由圈数逻辑截停） */
    private val stopDistanceM: Double? = null,
    /**
     * 给定累计距离返回该处及前方前瞻范围内允许的最高速度（m/s），通常是
     * [RoutePath.cornerSpeedLimit] 的部分应用；null 表示不做弯道预判。
     *
     * 必须由**两端用同一条路线**算出：[RouteProgress] 的积分表由它决定，
     * App 端与 Xposed 端参数不同就会让"同一时刻走了多远"出现分歧。
     */
    private val cornerLimitAt: ((distanceM: Double) -> Double)? = null
) {

    /** 兼容模式下实际使用的基准速度（已钳到窗口内） */
    private val effectiveBase: Double = if (campus) CampusRules.clampSpeed(baseSpeedMs) else baseSpeedMs

    private val segmentCount: Int = (PRECOMPUTE_SEC / SEGMENT_SEC).toInt()
    /** 第 i 段的起点时间（秒） */
    private val starts = DoubleArray(segmentCount)
    /** 第 i 段结束时的累计距离 */
    private val cumulative = DoubleArray(segmentCount + 1)

    init {
        cumulative[0] = 0.0
        for (i in 0 until segmentCount) {
            val startT = i * SEGMENT_SEC
            val midT = startT + SEGMENT_SEC / 2.0
            starts[i] = startT
            // 段起点位置已知且与历史无关；不要用"起点里程 + 半段距离"估算中点，
            // 否则结果依赖预计算起点，两个进程会算出不同距离。
            val grade = gradeAt?.invoke(cumulative[i])
            val speed = rawSpeed(midT, grade, cumulative[i])
            cumulative[i + 1] = cumulative[i] + speed * SEGMENT_SEC
            // 停住之后不再前进：分段表后全部保持终点里程，distanceAt 自然截断。
            if (stopDistanceM != null && cumulative[i + 1] >= stopDistanceM) {
                for (j in i + 1 until segmentCount) {
                    starts[j] = j * SEGMENT_SEC
                    cumulative[j + 1] = stopDistanceM
                }
                break
            }
        }
    }

    /** 从起步到 elapsedSec 时刻的累计行进距离（米），不含停车后的滑行 */
    fun distanceAt(elapsedSec: Double): Double {
        if (elapsedSec <= 0.0) return 0.0
        val cap = stopDistanceM
        val lastStart = (segmentCount - 1) * SEGMENT_SEC
        val d = if (elapsedSec >= lastStart + SEGMENT_SEC) {
            // 超出预计算范围：按最后一段速度线性外推，结果仍与查询时刻无关
            val tailSpeed = (cumulative[segmentCount] - cumulative[segmentCount - 1]) / SEGMENT_SEC
            cumulative[segmentCount] + tailSpeed * (elapsedSec - segmentCount * SEGMENT_SEC)
        } else {
            val seg = (elapsedSec / SEGMENT_SEC).toInt().coerceIn(0, segmentCount - 1)
            val frac = ((elapsedSec - starts[seg]) / SEGMENT_SEC).coerceIn(0.0, 1.0)
            cumulative[seg] + (cumulative[seg + 1] - cumulative[seg]) * frac
        }
        return if (cap != null) d.coerceAtMost(cap) else d
    }

    /** 是否已经跑满 [stopDistanceM]（兼容模式制动曲线的终点） */
    fun arrivedAt(elapsedSec: Double): Boolean {
        val cap = stopDistanceM ?: return false
        return distanceAt(elapsedSec) >= cap - 1e-6
    }

    /**
     * 到达终点后经过 [stoppedSec] 秒的滑行距离：速度从停车时刻的 v 按 smoothStep 衰减到 0，
     * 总滑行距离 = v · rampSec / 2。
     */
    fun coastDistance(v: Double, stoppedSec: Double): Double {
        if (rampSec <= 0.0 || stoppedSec <= 0.0) return 0.0
        val p = (stoppedSec / rampSec).coerceIn(0.0, 1.0)
        val area = p - p * p * p + 0.5 * p * p * p * p
        return (v * rampSec * area).coerceAtLeast(0.0)
    }

    /**
     * elapsedSec 时刻的瞬时速度（米/秒），含配速、坡度、斜坡、热身与制动。
     *
     * **这是全链路唯一的速度出口**：位置积分与上报给目标 App 的速度都从这里取，
     * 避免"位置按含斜坡的积分走、速度却按不含斜坡的公式报"造成两者不自洽
     * （起步 4 秒位置几乎不动却报满速、到达瞬间从满速跳到 0）。
     */
    fun speedAt(elapsedSec: Double): Double {
        val t = elapsedSec.coerceAtLeast(0.0)
        val d = distanceAt(t)
        return rawSpeed(t, gradeAt?.invoke(d), d)
    }

    /** 单个时刻的速度（未截断里程），供建表和查询共用 */
    private fun rawSpeed(t: Double, grade: Double?, distanceM: Double): Double {
        if (!campus) {
            return (effectiveBase * body.paceFactor(t, grade) * rampAt(t)).coerceAtLeast(0.0)
        }
        // 兼容模式：热身系数在钳制**之前**乘，保证任何时刻速度都不低于下限
        // （否则起步那一段会出现"位置几乎不动、速度却报满值"的异常形态）；
        // 制动系数在钳制之后乘，允许末段降到 0 平滑停住。
        val warm = warmupFactor(t)
        val v = effectiveBase * body.paceFactor(t, grade) * warm
        // 弯道预判限速：和配速窗口一样属于"上限"，乘在制动系数之前。
        // 真人进弯前就收速，满速切直角弯是最容易被看出破绽的一段。
        val corner = cornerLimitAt?.invoke(distanceM) ?: Double.POSITIVE_INFINITY
        val capped = minOf(CampusRules.clampSpeed(v), corner)
        return (capped * brakeFactor(distanceM)).coerceIn(0.0, CampusRules.SPEED_CEIL_MS)
    }

    /** 起步斜坡的瞬时速度系数：smoothStep(t / rampSec)，从 0 平滑升到 1 */
    private fun rampAt(t: Double): Double {
        if (rampSec <= 0.0) return 1.0
        return smoothStep((t / rampSec).coerceIn(0.0, 1.0))
    }

    /**
     * 兼容模式的热身系数：从 [CampusRules.WARMUP_FACTOR] 平滑升到 1.0。
     * 与 [rampAt] 不同，它不从 0 起步——真实跑者出发时就已经在动，
     * 而"位置不动、速度却报满值"正是运动世界判配速异常的典型形态。
     */
    private fun warmupFactor(t: Double): Double {
        if (!campus) return 1.0
        val k = smoothStep((t / CampusRules.WARMUP_SEC).coerceIn(0.0, 1.0))
        return CampusRules.WARMUP_FACTOR + (1.0 - CampusRules.WARMUP_FACTOR) * k
    }

    /**
     * 制动系数：剩余距离对应的可刹停速度 / 当前基准速度，1.0 表示还没进入制动区。
     * 用 `sqrt(2·a·剩余距离)` 限速，速度连续下降、在终点恰好为 0，
     * 不会出现"满速瞬间停住"的跳变。
     */
    private fun brakeFactor(distanceM: Double): Double {
        if (!campus) return 1.0
        val stop = stopDistanceM ?: return 1.0
        val remaining = stop - distanceM
        if (remaining <= 0.0) return 0.0
        val vAllowed = sqrt(2.0 * CampusRules.BRAKE_ACCEL_MS2 * remaining)
        return (vAllowed / effectiveBase).coerceIn(0.0, 1.0)
    }

    private fun smoothStep(x: Double): Double = x * x * (3 - 2 * x)

    companion object {
        /**
         * 分段长度（秒）。越短越精确，但每段要算几次三角函数。
         * 取 1 秒：起步斜坡只有几秒，5 秒分段会把 smoothStep 曲线台阶化、
         * 单段误差可达 1 米以上；1 秒分段把误差压到厘米级。
         */
        private const val SEGMENT_SEC = 1.0

        /**
         * 预计算时长（秒）。分段表一次性算满，保证"结果与何时首次查询无关"。
         * 2 小时覆盖绝大多数校园跑场景；超出部分按末段速度外推。
         */
        private const val PRECOMPUTE_SEC = 7200.0

        /** 两个进程算出的距离差允许的浮点误差（米） */
        const val CONSISTENCY_TOLERANCE_M = 1e-6

        fun differs(a: Double, b: Double): Boolean = abs(a - b) > CONSISTENCY_TOLERANCE_M
    }
}
