package com.vincenthzr.locationspoofer.service

import android.content.Context
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import com.vincenthzr.locationspoofer.utils.CampusJitter
import com.vincenthzr.locationspoofer.utils.CoordinateUtils
import com.vincenthzr.locationspoofer.utils.MotionRealism
import com.vincenthzr.locationspoofer.utils.SpoofMotionConfig
import com.vincenthzr.locationspoofer.utils.SpoofMotionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 免root模式的定位注入：通过 Android 系统的"模拟位置信息应用"机制
 * （addTestProvider + setTestProviderLocation）把模拟坐标写进 GPS / 网络 / 融合 provider。
 *
 * 配置来源与 Xposed 端完全一致（SharedPreferences `framework_config_state` 里的
 * `desired_config` 快照），运动计算复用 core-geo 的 [SpoofMotionEngine]，
 * 抖动 / 精度 / 海拔也使用与 Xposed 侧相同的确定性函数，保证两种模式下轨迹一致。
 *
 * 与 Xposed 模式的已知差异（系统机制决定，无法绕过）：
 * - 系统会把注入的定位标记为 isMock()，且无法抹除；
 * - 无法 Hook 计步 / 传感器、Wi-Fi / 基站 / 蓝牙与 GNSS 卫星状态。
 */
class MockLocationDriver(context: Context) {

    private val appContext = context.applicationContext
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val configPrefs = appContext.getSharedPreferences("framework_config_state", Context.MODE_PRIVATE)

    private val engine = SpoofMotionEngine()

    // 与 Xposed 侧 CoordinateConverter 保持一致：抖动种子相同，轨迹形态一致
    private val campusJitter = CampusJitter.campus(JITTER_SEED)
    private val plainJitter = CampusJitter.plain(JITTER_SEED)
    private val accuracyNoise =
        MotionRealism.SmoothNoise(JITTER_SEED xor 0x3C6E_F372L, 20.0, 80.0)

    private val providers: List<String> = buildList {
        add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    @Volatile
    private var providersReady = false

    @Volatile
    private var lastProviderErrorLogAt = 0L

    /** 启动注入循环；返回系统是否接受至少一个 test provider（false 多为未授予模拟位置权限） */
    fun start(): Boolean {
        if (job?.isActive == true) return providersReady
        providersReady = setupProviders()
        job = scope.launch {
            runLoop()
        }
        return providersReady
    }

    fun stop() {
        job?.cancel()
        job = null
        providersReady = false
        removeProviders()
    }

    private suspend fun runLoop() {
        var lastSetupAttempt = 0L
        while (kotlin.coroutines.coroutineContext.isActive) {
            val now = System.currentTimeMillis()
            try {
                if (!providersReady && now - lastSetupAttempt >= PROVIDER_RETRY_MS) {
                    lastSetupAttempt = now
                    providersReady = setupProviders()
                }
                if (providersReady) {
                    pushCurrentLocation(now)
                }
            } catch (t: Throwable) {
                logProviderError("loop", t)
            }
            delay(PUSH_INTERVAL_MS)
        }
    }

    @Suppress("WrongConstant", "MissingPermission")
    private fun setupProviders(): Boolean {
        var any = false
        for (provider in providers) {
            try {
                locationManager.addTestProvider(
                    provider, false, false, false, false,
                    true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE
                )
                try {
                    locationManager.setTestProviderEnabled(provider, true)
                } catch (t: Throwable) {
                    logProviderError("enable $provider", t)
                }
                any = true
            } catch (t: Throwable) {
                // SecurityException：未在开发者选项选择本应用 / Shizuku 未授权；也可能是该 provider 不允许模拟
                logProviderError("addTestProvider($provider)", t)
            }
        }
        return any
    }

    private fun removeProviders() {
        for (provider in providers) {
            try {
                locationManager.setTestProviderEnabled(provider, false)
            } catch (_: Throwable) {
            }
            try {
                locationManager.removeTestProvider(provider)
            } catch (_: Throwable) {
            }
        }
    }

    private fun pushCurrentLocation(now: Long) {
        val raw = configPrefs.getString("desired_config", null) ?: return
        val json = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            return
        }
        if (!json.optBoolean("active", false)) return

        val config = SpoofMotionConfig.fromJson(json)
        val motion = engine.calculateCurrentPosition(config, now)
        val isStationary = motion.speed <= 0.05f

        // 配置里的 lat/lng 是 GCJ-02（高德坐标系）；标准 android.location.Location 按规范是 WGS-84，
        // 目标 App 会自行转换回 GCJ-02。与 Xposed 给标准 Location 的默认坐标系保持一致。
        val wgs = CoordinateUtils.gcj02ToWgs84(motion.lat, motion.lng)
        val enableJitter = json.optBoolean("enable_jitter", true)
        val (pushLat, pushLng) = if (!enableJitter || isStationary) {
            wgs.lat to wgs.lng
        } else {
            // 与 Xposed 的 1 s 推送一致：抖动幅度按 1s/5s 收缩，避免凭空造出伪速度
            val jitter = if (config.campus) campusJitter else plainJitter
            jitter.apply(wgs.lat, wgs.lng, now, JITTER_DT_SCALE)
        }
        val accuracy = if (isStationary) 2.5f else jitteredAccuracy(now)
        val altitude = engine.realisticAltitude(config, now)
        val satelliteCount = json.optInt("satellite_count", 20)

        for (provider in providers) {
            pushToProvider(provider, pushLat, pushLng, accuracy, altitude, motion.speed, motion.bearing, now, satelliteCount)
        }
    }

    @Suppress("MissingPermission")
    private fun pushToProvider(
        provider: String,
        lat: Double,
        lng: Double,
        accuracy: Float,
        altitude: Double,
        speed: Float,
        bearing: Float,
        now: Long,
        satelliteCount: Int
    ) {
        try {
            val location = Location(provider).apply {
                latitude = lat
                longitude = lng
                this.accuracy = accuracy
                this.altitude = altitude
                this.speed = speed
                this.bearing = bearing
                time = now
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                extras = Bundle().apply {
                    putInt("satellites", satelliteCount)
                    putInt("satellites_in_view", satelliteCount)
                    putInt("satellites_used_in_fix", satelliteCount.coerceAtLeast(12))
                    putInt("satellites_visible", satelliteCount)
                    putBoolean("mockLocation", false)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Android 12+ 的 mock 定位对象需要显式标记为 mock
                    setMock(true)
                }
            }
            locationManager.setTestProviderLocation(provider, location)
        } catch (t: Throwable) {
            logProviderError("setTestProviderLocation($provider)", t)
        }
    }

    private fun jitteredAccuracy(now: Long): Float {
        val v = 2.2 + 0.6 * accuracyNoise.value(now / 1000.0)
        return v.coerceIn(1.5, 3.5).toFloat()
    }

    private fun logProviderError(what: String, t: Throwable) {
        val now = System.currentTimeMillis()
        if (now - lastProviderErrorLogAt < 5000L) return
        lastProviderErrorLogAt = now
        Log.w(TAG, "No-root mock location $what failed: ${t.javaClass.simpleName}: ${t.message}")
    }

    companion object {
        private const val TAG = "LocationSpoofer"
        private const val PUSH_INTERVAL_MS = 1000L
        private const val PROVIDER_RETRY_MS = 5000L
        private const val JITTER_DT_SCALE = 0.2
        private const val JITTER_SEED = 0x5EED_1A3B_7C20_9F11L
    }
}
