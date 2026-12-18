package com.vincenthzr.locationspoofer.viewmodel

import com.vincenthzr.locationspoofer.ui.BuildConfig
import android.content.Context
import java.util.Locale
import androidx.lifecycle.viewModelScope
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.data.model.RoutePoint
import com.vincenthzr.locationspoofer.utils.AltitudeModel
import com.vincenthzr.locationspoofer.data.model.RoutePlanStage
import com.vincenthzr.locationspoofer.data.model.AppMapType
import com.vincenthzr.locationspoofer.data.model.MapEngine
import com.vincenthzr.locationspoofer.data.model.RootSolution
import com.vincenthzr.locationspoofer.data.model.RunModePreference
import com.vincenthzr.locationspoofer.vendor.VendorScheme
import com.vincenthzr.locationspoofer.data.model.SearchMode
import com.vincenthzr.locationspoofer.data.state.SpoofingState
import com.vincenthzr.locationspoofer.ui.screen.AppPoiItem
import com.vincenthzr.locationspoofer.ui.screen.spoofing.SpoofingIntent
import com.vincenthzr.locationspoofer.utils.XposedModuleStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.vincenthzr.locationspoofer.viewmodel.MainViewModel.ClusterData

// MainViewModel 的设置、语言、Root 方案、搜索、API Key 与坐标系相关扩展函数

// 初始化
@OptIn(kotlinx.coroutines.FlowPreview::class)
internal fun MainViewModel.initialize() {
    // 配置写入失败（多为 Root 权限被收回或系统目录不可写）时提示一次，10 秒内不重复
    viewModelScope.launch {
        var lastShown = 0L
        locationRepository.configWriteFailures.collect {
            val now = System.currentTimeMillis()
            if (now - lastShown < 10_000L) return@collect
            lastShown = now
            android.widget.Toast.makeText(context, R.string.config_write_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    viewModelScope.launch(Dispatchers.IO) {
        mergeLegacyRecords()
        val root = locationRepository.recoverAfterBoot(context)
        // 进程重启后恢复的模拟是定点状态，让运动控制器（悬浮摇杆）接上这个位置
        motionController.syncFromSpoofingStateIfIdle()

        // 模拟中恢复模拟坐标；否则（开启了"停留在上次位置"时）恢复上次选定的位置，不再自动跳到真实位置（issue #68）
        val restoredPosition = when {
            settingsRepository.isSpoofingActive -> settingsRepository.lastSpoofedLat to settingsRepository.lastSpoofedLng
            settingsRepository.keepLastMapPosition -> settingsRepository.getLastMapPosition()
            else -> null
        }

        // 初始化时同步取一次运行模式权限状态，避免 isInitializing=false 后因状态未加载而误闪引导页
        val appCtx = context.applicationContext
        val shizukuState = com.vincenthzr.locationspoofer.utils.ShizukuBridge.state(appCtx)
        val mockAllowed = com.vincenthzr.locationspoofer.utils.MockLocationSupport.isMockLocationAllowed(appCtx)

        _uiState.update {
            it.copy(
                isInitializing = false,
                hasRootAccess = root,
                isLSPosedActive = XposedModuleStatus.isModuleActive.value,
                runModePreference = settingsRepository.runModePreference,
                isSpoofingActive = settingsRepository.isSpoofingActive,
                isShizukuInstalled = shizukuState.installed,
                isShizukuAvailable = shizukuState.binderAlive,
                isShizukuPermissionGranted = shizukuState.permissionGranted,
                isMockLocationAllowed = mockAllowed,
                latitudeInput = restoredPosition?.first ?: it.latitudeInput,
                longitudeInput = restoredPosition?.second ?: it.longitudeInput,
                routePlanStage = RoutePlanStage.IDLE,
                amapApiKey = settingsRepository.getAmapApiKey(),
                baiduApiKey = settingsRepository.getBaiduApiKey(),
                googleApiKey = settingsRepository.getGoogleApiKey(),
                appSha1 = getAppSignatureSHA1()
            ).synchronizeRuntimeMode()
        }
        persistIdleRuntimeMode()
        if (restoredPosition == null) {
            fetchCurrentLocation(context)
        }
        withContext(Dispatchers.Main) { evaluateMockCapabilities() }
    }

    // Shizuku 连接 / 断开 / 授权结果变化时刷新免root模式状态（回调在主线程）
    com.vincenthzr.locationspoofer.utils.ShizukuBridge.startObserving {
        refreshRuntimeModeState()
    }
    refreshRuntimeModeState()

    observeMotionController()

    // 监听完整环境数据，同一坐标追加设备时记录数量不变，也必须刷新模拟能力。
    viewModelScope.launch {
        combine(environmentLocations, collectionRoutes) { locations, routes -> locations to routes }.collect { (locations, routes) ->
            _uiState.update { it.copy(environmentRecordCount = locations.count { point -> point.location.collectionRouteId == null } + routes.size) }
            evaluateMockCapabilities()
        }
    }

    // 持续记录当前选定的位置，供下次打开时恢复；路线模拟时位置每 100ms 变一次，按 2 秒采样落盘
    viewModelScope.launch {
        _uiState
            .map { it.latitudeInput to it.longitudeInput }
            .distinctUntilChanged()
            .sample(2_000)
            .collect { (lat, lng) ->
                if (lat.toDoubleOrNull() != null && lng.toDoubleOrNull() != null) {
                    settingsRepository.setLastMapPosition(lat, lng)
                }
            }
    }

    viewModelScope.launch {
        XposedModuleStatus.isModuleActive.collect {
            val active = XposedModuleStatus.isModuleActive.value
            val hookedApps = if (active) lsposedManager.getHookedApps(context) else emptyList()
            _uiState.update { current ->
                current.copy(
                    isLSPosedActive = XposedModuleStatus.isModuleActive.value,
                    hookedApps = hookedApps
                ).synchronizeRuntimeMode()
            }
            persistIdleRuntimeMode()
        }
    }

    viewModelScope.launch {
        locationRepository.getSavedRoutes().collect { entities ->
            val routes = entities.map { entity ->
                val points = mutableListOf<RoutePoint>()
                try {
                    val arr = org.json.JSONArray(entity.pointsJson)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        points.add(RoutePoint(obj.getDouble("lat"), obj.getDouble("lng")))
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                // 带上主键与时间：编辑覆盖、按 id 删除、按时间排序都依赖它们
                com.vincenthzr.locationspoofer.data.model.SavedRoute(
                    name = entity.name,
                    points = points,
                    id = entity.id,
                    timestamp = entity.timestamp
                )
            }
            _uiState.update { it.copy(savedRoutes = routes) }
        }
    }
}

private suspend fun MainViewModel.mergeLegacyRecords() {
    val allComplete = environmentDao.getAllCompleteLocations().filter { it.location.collectionRouteId == null }
    if (allComplete.isEmpty()) return

    // 按近似坐标分组（四舍五入到4位小数，约11米）
    val grouped = allComplete.groupBy {
        Pair(
            String.format(java.util.Locale.US, "%.4f", it.location.lat),
            String.format(java.util.Locale.US, "%.4f", it.location.lng)
        )
    }.filter { it.value.size > 1 }

    for ((_, group) in grouped) {
        // 选取时间戳最新的记录作为主记录
        val primary = group.maxByOrNull { it.location.timestamp } ?: continue
        val others = group.filter { it.location.id != primary.location.id }

        for (other in others) {
            // 迁移已连接 Wi-Fi
            other.connectedWifi?.let {
                environmentDao.insertConnectedWifi(it.copy(locationId = primary.location.id))
            }
            // 迁移周围 Wi-Fi 列表
            other.wifis.forEach { lw ->
                environmentDao.insertLocationWifi(lw.locationWifi.copy(locationId = primary.location.id))
            }
            // 迁移周边蓝牙列表
            other.bluetooths.forEach { lb ->
                environmentDao.insertLocationBluetooth(lb.locationBluetooth.copy(locationId = primary.location.id))
            }
            // 迁移基站列表
            other.cells.forEach { lc ->
                environmentDao.insertLocationCell(lc.locationCell.copy(locationId = primary.location.id))
            }

            // 删除旧的独立记录
            environmentDao.deleteLocation(other.location.id)
        }
    }
}

internal fun MainViewModel.updateLanguage(langCode: String) {
    settingsRepository.setLanguage(langCode)
    _uiState.update { it.copy(currentLanguage = langCode) }
}

internal fun MainViewModel.setMapType(type: AppMapType) {
    settingsRepository.setMapType(type.name)
    _uiState.update { it.copy(mapType = type) }
}

internal fun MainViewModel.setMapEngine(engine: MapEngine) {
    settingsRepository.setMapEngine(engine.name)
    _uiState.update { it.copy(mapEngine = engine) }
}

internal fun MainViewModel.setRootSolution(solution: RootSolution) {
    settingsRepository.setRootSolution(solution.name)
    _uiState.update { it.copy(rootSolution = solution) }
}

/**
 * 设置手动选择的厂商适配方案。system_server 里的 [com.vincenthzr.locationspoofer.xposed.hooks.vendor.VendorRegistry]
 * 只在进程启动、Hook 安装的那一刻读取这个值（见 `VendorRegistry.applyManualOverride`），
 * 所以切换方案后需要重启设备才能真正生效，UI 侧应提示用户这一点。
 */
internal fun MainViewModel.setVendorScheme(scheme: VendorScheme) {
    settingsRepository.setVendorOverride(scheme.id)
    _uiState.update { it.copy(vendorScheme = scheme) }
    // 常驻设置项在每次写配置时都会刷新；已经写过配置时立即同步一次，重启后系统进程就能读到
    viewModelScope.launch { locationRepository.patchConfig { } }
}

internal fun MainViewModel.setDebugDumpSystemServices(enabled: Boolean) {
    settingsRepository.debugDumpSystemServices = enabled
    _uiState.update { it.copy(debugDumpSystemServices = enabled) }
    viewModelScope.launch { locationRepository.patchConfig { } }
}

internal fun MainViewModel.testRootSetup() {
    viewModelScope.launch(Dispatchers.IO) {
        _uiState.update { it.copy(isTestingRootSetup = true) }
        val result = locationRepository.testRootSetup()
        _uiState.update { it.copy(isTestingRootSetup = false, rootSetupTestResult = result) }
    }
}

internal fun MainViewModel.dismissRootSetupTestResult() {
    _uiState.update { it.copy(rootSetupTestResult = null) }
}

/** 从 LSPosed 作用域与系统级 Hook 目标应用拉取当前生效的目标 App 列表，触发"确认重启应用"弹窗 */

internal fun MainViewModel.requestRestartHookedApps() {
    if (!BuildConfig.GLOBAL_SCHEME) {
        _uiState.update { it.copy(hookedAppsToRestart = lsposedManager.getHookedApps(context)) }
        return
    }
    val targetPackages = mutableSetOf<String>()
    targetPackages.addAll(lsposedManager.getHookedApps(context).map { it.packageName })
    targetPackages.addAll(settingsRepository.getSystemHookPackages())

    val exempt = setOf(
        context.packageName,
        "android",
        "system",
        "system_server",
        "com.android.systemui",
        "com.android.phone",
        "com.android.bluetooth",
        "com.android.server.telecom",
        "com.xiaomi.metoknlp",
        "com.google.android.gms"
    )
    val pm = context.packageManager
    val apps = targetPackages.filter { it.isNotBlank() && !exempt.contains(it) }.mapNotNull { pkg ->
        try {
            val info = pm.getApplicationInfo(pkg, 0)
            val label = pm.getApplicationLabel(info).toString()
            val isSystem = (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            com.vincenthzr.locationspoofer.data.model.AppInfoItem(pkg, label, isSystem)
        } catch (_: Exception) {
            com.vincenthzr.locationspoofer.data.model.AppInfoItem(pkg, pkg, false)
        }
    }.sortedBy { it.appName }

    _uiState.update { it.copy(hookedAppsToRestart = apps) }
}

internal fun MainViewModel.dismissRestartHookedAppsDialog() {
    _uiState.update { it.copy(hookedAppsToRestart = null) }
}

/**
 * 用户确认后检查 Root 授权，再强制停止目标 App，
 * 让它们下次启动时加载当前模块并订阅框架配置。
 */

internal fun MainViewModel.confirmRestartHookedApps(onDone: (Int) -> Unit = {}) {
    val apps = _uiState.value.hookedAppsToRestart ?: return
    _uiState.update { it.copy(isRestartingHookedApps = true, hookedAppsToRestart = null) }
    viewModelScope.launch(Dispatchers.IO) {
        locationRepository.checkRootAccess()
        locationRepository.forceStopApps(apps.map { it.packageName })
        _uiState.update { it.copy(isRestartingHookedApps = false) }
        withContext(Dispatchers.Main) { onDone(apps.size) }
    }
}

internal fun MainViewModel.setSearchMode(mode: SearchMode) {
    _uiState.update { it.copy(searchMode = mode) }
}

internal suspend fun MainViewModel.performLocalSearch(): List<AppPoiItem> {
    val allRecords = environmentDao.getAllCompleteLocations()
    if (allRecords.isEmpty()) {
        return emptyList()
    }

    // 简单的聚类逻辑：按大约 150 米的距离进行分组
    val clusters = mutableListOf<ClusterData>()

    for (record in allRecords) {
        val loc = record.location
        val hasW = record.wifis.isNotEmpty()
        val hasB = record.bluetooths.isNotEmpty()
        val hasC = record.cells.isNotEmpty()

        var foundCluster = false
        for (i in clusters.indices) {
            val cluster = clusters[i]
            val dLat = Math.toRadians(cluster.center.lat - loc.lat)
            val dLng = Math.toRadians(cluster.center.lng - loc.lng)
            val a = kotlin.math.sin(dLat / 2).let { it * it } +
                    kotlin.math.cos(Math.toRadians(loc.lat)) *
                    kotlin.math.cos(Math.toRadians(cluster.center.lat)) *
                    kotlin.math.sin(dLng / 2).let { it * it }
            val distance =
                2 * 6378137.0 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))

            if (distance <= 150.0) { // 150 米聚类半径
                cluster.count += 1
                cluster.hasWifi = cluster.hasWifi || hasW
                cluster.hasBluetooth = cluster.hasBluetooth || hasB
                cluster.hasCell = cluster.hasCell || hasC
                foundCluster = true
                break
            }
        }
        if (!foundCluster) {
            clusters.add(ClusterData(loc, 1, hasW, hasB, hasC))
        }
    }

    clusters.sortByDescending { it.count }

    return clusters.map { cluster ->
        val tags = mutableListOf<String>()
        if (cluster.hasWifi) tags.add("Wi-Fi")
        if (cluster.hasBluetooth) tags.add(context.getString(R.string.tag_bluetooth))
        if (cluster.hasCell) tags.add(context.getString(R.string.tag_cell))

        val tagStr = if (tags.isNotEmpty()) " [${tags.joinToString(", ")}]" else ""

        val baseTitle = when {
            cluster.center.remark.isNotEmpty() -> cluster.center.remark
            cluster.center.placeName.isNotEmpty() -> cluster.center.placeName
            else -> context.getString(R.string.local_collected_hotspot)
        }

        val recordsSnippet = context.getString(R.string.contains_records_format, cluster.count)
        com.vincenthzr.locationspoofer.ui.screen.AppPoiItem(
            title = "$baseTitle$tagStr",
            snippet = "$recordsSnippet (${
                String.format(
                    "%.4f",
                    cluster.center.lat
                )
            }, ${String.format("%.4f", cluster.center.lng)})",
            lat = cluster.center.lat,
            lng = cluster.center.lng
        )
    }
}

internal fun MainViewModel.selectLanguage(languageCode: String) {
    settingsRepository.setLanguage(languageCode)
    settingsRepository.setLanguageSet(true)
    _uiState.update { it.copy(isLanguageSet = true, currentLanguage = languageCode) }
}

fun MainViewModel.getSavedLanguage(): String = settingsRepository.getLanguage()

internal fun MainViewModel.setAltitude(altitude: String) {
    settingsRepository.altitude = altitude
    _uiState.update { it.copy(altitudeInput = altitude) }
}

internal fun MainViewModel.setAltitudeVariation(meters: Int) {
    val value = meters.coerceIn(0, AltitudeModel.MAX_VARIATION_M)
    settingsRepository.altitudeVariationM = value
    _uiState.update { it.copy(altitudeVariationM = value) }
}

internal fun MainViewModel.setSatelliteCount(count: String) {
    settingsRepository.satelliteCount = count
    _uiState.update { it.copy(satelliteCountInput = count) }
}

internal fun MainViewModel.isDomesticEnvironment(): Boolean = true

internal fun MainViewModel.normalizeCellArrayForStorage(cellsArray: org.json.JSONArray): org.json.JSONArray {
    val formattedCells = org.json.JSONArray()
    for (i in 0 until cellsArray.length()) {
        val cell = cellsArray.optJSONObject(i) ?: continue
        val area = cellArea(cell)
        val identity = cellIdentity(cell)
        if (area <= 0 || identity <= 0) {
            continue
        }

        val type = normalizeCellType(cell.optString("type", cell.optString("radio", "LTE")))
        val cellObj = org.json.JSONObject().apply {
            put("type", type)
            put("radio", cell.optString("radio", type))
            put("mcc", positiveCellInt(cell, "mcc", default = 460))
            put("mnc", positiveCellInt(cell, "mnc", "net", default = 0))
            put("tac", area)
            put("lac", area)
            put("ci", identity)
            put("cid", identity)
            put("cellid", identity)
            put(
                "pci",
                positiveCellInt(cell, "pci", default = (identity % 504).coerceIn(0, 503))
            )
            put("dbm", cellSignalDbm(cell, i))
            put("isRegistered", cell.optBoolean("isRegistered", i == 0))
        }
        formattedCells.put(cellObj)
    }
    return formattedCells
}

internal fun MainViewModel.normalizeCellType(rawType: String): String {
    return when (rawType.uppercase(java.util.Locale.US)) {
        "GSM" -> "GSM"
        "UMTS", "WCDMA" -> "WCDMA"
        "NR", "NR5G", "5G" -> "NR"
        else -> "LTE"
    }
}

internal fun MainViewModel.cellArea(cell: org.json.JSONObject): Int =
    positiveCellInt(cell, "tac", "lac", "area", default = 0)

internal fun MainViewModel.cellIdentity(cell: org.json.JSONObject): Int =
    positiveCellInt(cell, "ci", "cid", "cellid", "cell", default = 0)

internal fun MainViewModel.positiveCellInt(cell: org.json.JSONObject, vararg keys: String, default: Int): Int {
    for (key in keys) {
        if (!cell.has(key) || cell.isNull(key)) continue
        val value = cell.optInt(key, Int.MIN_VALUE)
        if (value > 0) return value
        val parsed = cell.optString(key).toIntOrNull()
        if (parsed != null && parsed > 0) return parsed
    }
    return default
}

internal fun MainViewModel.cellSignalDbm(cell: org.json.JSONObject, index: Int): Int {
    val direct = cell.optInt("dbm", Int.MIN_VALUE)
    if (direct in -140..-40) return direct
    val average = cell.optInt("averageSignalStrength", Int.MIN_VALUE)
    if (average in -140..-40) return average
    val signal = cell.optInt("signal", Int.MIN_VALUE)
    if (signal in -140..-40) return signal
    return (-70 - index * 3).coerceAtLeast(-110)
}

// 定点模拟

@android.annotation.SuppressLint("MissingPermission")

internal fun MainViewModel.setAmapApiKey(key: String) {
    settingsRepository.setAmapApiKey(key)
    _uiState.update { it.copy(amapApiKey = key) }
}

internal fun MainViewModel.setBaiduApiKey(key: String) {
    settingsRepository.setBaiduApiKey(key)
    _uiState.update { it.copy(baiduApiKey = key) }
}

internal fun MainViewModel.setGoogleApiKey(key: String) {
    settingsRepository.setGoogleApiKey(key)
    _uiState.update { it.copy(googleApiKey = key) }
}

internal fun MainViewModel.setWigleApiToken(token: String) {
    settingsRepository.setWigleApiToken(token)
    _uiState.update { it.copy(wigleToken = token) }
}

internal fun MainViewModel.setOpencellidApiToken(token: String) {
    settingsRepository.setOpencellidApiToken(token)
    _uiState.update { it.copy(opencellidToken = token) }
}

@Suppress("DEPRECATION")

private fun MainViewModel.getAppSignatureSHA1(): String {
    try {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_SIGNATURES
        )
        val signatures = info.signatures ?: return "Unknown"
        if (signatures.isEmpty()) return "Unknown"
        val cert = signatures[0].toByteArray()
        val md = java.security.MessageDigest.getInstance("SHA1")
        val publicKey = md.digest(cert)
        val hexString = StringBuilder()
        for (b in publicKey) {
            val appendString = Integer.toHexString(0xFF and b.toInt())
            if (appendString.length == 1) hexString.append("0")
            hexString.append(appendString)
            hexString.append(":")
        }
        return hexString.toString().dropLast(1).uppercase()
    } catch (e: Exception) {
        e.printStackTrace()
    }
    return "Unknown"
}

internal fun MainViewModel.setAppCoordinateSystem(pkg: String, sys: String) {
    val currentMap = _uiState.value.appCoordinateSystems.toMutableMap()
    currentMap[pkg] = sys
    settingsRepository.setAppCoordinateSystems(currentMap)
    _uiState.update { it.copy(appCoordinateSystems = currentMap) }

    // 如果模拟处于开启状态，则更新配置
    if (_uiState.value.isSpoofingActive) {
        viewModelScope.launch {
            // 只刷新坐标系映射与常驻设置字段（系统级模拟目标等由 patchConfig 自动刷新），不动位置与路线状态
            locationRepository.patchConfig { it.put("app_coordinate_systems", org.json.JSONObject(currentMap)) }
        }
    }
}

/** 进入"系统级模拟应用"选择页时按需加载全量已安装 App 列表 */
internal fun MainViewModel.loadInstalledAppsForSystemHook() {
    _uiState.update { it.copy(isLoadingInstalledApps = true) }
    viewModelScope.launch(Dispatchers.IO) {
        val apps = lsposedManager.getAllInstalledApps(context)
        _uiState.update { it.copy(installedAppsForSystemHook = apps, isLoadingInstalledApps = false) }
    }
}

internal fun MainViewModel.setSystemHookGlobalMode(enabled: Boolean) {
    settingsRepository.isSystemHookGlobalMode = enabled
    _uiState.update { it.copy(isSystemHookGlobalMode = enabled) }

    refreshSystemHookConfig()
}

internal fun MainViewModel.setForceLocationEnabled(enabled: Boolean) {
    settingsRepository.forceLocationEnabled = enabled
    _uiState.update { it.copy(forceLocationEnabled = enabled) }
    refreshSystemHookConfig()
}

private fun MainViewModel.refreshSystemHookConfig() {
    if (_uiState.value.isSpoofingActive) {
        viewModelScope.launch {
            // 只刷新坐标系映射与常驻设置字段（系统级模拟目标等由 patchConfig 自动刷新），不动位置与路线状态
            locationRepository.patchConfig { it.put("app_coordinate_systems", org.json.JSONObject(_uiState.value.appCoordinateSystems)) }
        }
    }
}

internal fun MainViewModel.selectAllUserAppsForSystemHook() {
    val userAppPkgs = _uiState.value.installedAppsForSystemHook
        .filter { !it.isSystem }
        .map { it.packageName }
        .toSet()
    val newSet = _uiState.value.systemHookPackages + userAppPkgs
    settingsRepository.setSystemHookPackages(newSet)
    _uiState.update { it.copy(systemHookPackages = newSet) }

    if (_uiState.value.isSpoofingActive) {
        viewModelScope.launch {
            // 只刷新坐标系映射与常驻设置字段（系统级模拟目标等由 patchConfig 自动刷新），不动位置与路线状态
            locationRepository.patchConfig { it.put("app_coordinate_systems", org.json.JSONObject(_uiState.value.appCoordinateSystems)) }
        }
    }
}

internal fun MainViewModel.clearAllSystemHookApps() {
    val emptySet = emptySet<String>()
    settingsRepository.setSystemHookPackages(emptySet)
    _uiState.update { it.copy(systemHookPackages = emptySet) }

    if (_uiState.value.isSpoofingActive) {
        viewModelScope.launch {
            // 只刷新坐标系映射与常驻设置字段（系统级模拟目标等由 patchConfig 自动刷新），不动位置与路线状态
            locationRepository.patchConfig { it.put("app_coordinate_systems", org.json.JSONObject(_uiState.value.appCoordinateSystems)) }
        }
    }
}

internal fun MainViewModel.setSystemHookPackageEnabled(pkg: String, enabled: Boolean) {
    val currentSet = _uiState.value.systemHookPackages.toMutableSet()
    if (enabled) currentSet.add(pkg) else currentSet.remove(pkg)
    settingsRepository.setSystemHookPackages(currentSet)
    _uiState.update { it.copy(systemHookPackages = currentSet) }

    // 如果模拟处于开启状态，立即刷新配置文件让新的 system_hook_packages 生效
    if (_uiState.value.isSpoofingActive) {
        viewModelScope.launch {
            // 只刷新坐标系映射与常驻设置字段（系统级模拟目标等由 patchConfig 自动刷新），不动位置与路线状态
            locationRepository.patchConfig { it.put("app_coordinate_systems", org.json.JSONObject(_uiState.value.appCoordinateSystems)) }
        }
    }
}

internal fun MainViewModel.removeAppCoordinateSystem(pkg: String) {
    val currentMap = _uiState.value.appCoordinateSystems.toMutableMap()
    currentMap.remove(pkg)
    settingsRepository.setAppCoordinateSystems(currentMap)
    _uiState.update { it.copy(appCoordinateSystems = currentMap) }

    if (_uiState.value.isSpoofingActive) {
        viewModelScope.launch {
            // 只刷新坐标系映射与常驻设置字段（系统级模拟目标等由 patchConfig 自动刷新），不动位置与路线状态
            locationRepository.patchConfig { it.put("app_coordinate_systems", org.json.JSONObject(currentMap)) }
        }
    }
}

// ================================================================ 运行模式（Root + LSPosed / 系统模拟位置 / Shizuku）

private fun MainViewModel.persistIdleRuntimeMode() {
    val current = _uiState.value
    if (!current.isInitializing && !settingsRepository.isSpoofingActive) {
        settingsRepository.noRootMode = current.isNoRootMode
    }
}

/**
 * 刷新运行模式状态：同步 LSPosed 激活状态、系统模拟位置权限和 Shizuku 授权情况。
 * 供 MainActivity.onResume（从开发者选项 / Shizuku 管理器返回后）与 Shizuku 状态回调调用。
 */
fun MainViewModel.refreshRuntimeModeState() {
    viewModelScope.launch(Dispatchers.IO) {
        val ctx = context.applicationContext
        val shizuku = com.vincenthzr.locationspoofer.utils.ShizukuBridge.state(ctx)
        val mockAllowed = com.vincenthzr.locationspoofer.utils.MockLocationSupport.isMockLocationAllowed(ctx)
        _uiState.update {
            it.copy(
                isShizukuInstalled = shizuku.installed,
                isShizukuAvailable = shizuku.binderAlive,
                isShizukuPermissionGranted = shizuku.permissionGranted,
                isMockLocationAllowed = mockAllowed,
                isLSPosedActive = XposedModuleStatus.isModuleActive.value
            ).synchronizeRuntimeMode()
        }
        persistIdleRuntimeMode()
    }
}

/** 手动选择 Root 入口：仅在 Root 和 LSPosed 权限均已就绪时放行。 */
internal fun MainViewModel.enterRootModeFromGuide() {
    val current = _uiState.value
    if (!current.hasRootAccess || !XposedModuleStatus.isModuleActive.value) {
        refreshRuntimeModeState()
        android.widget.Toast.makeText(context, R.string.lsposed_message, android.widget.Toast.LENGTH_LONG).show()
        return
    }
    if (settingsRepository.isSpoofingActive && settingsRepository.noRootMode) {
        android.widget.Toast.makeText(context, R.string.run_mode_switch_blocked_spoofing, android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    settingsRepository.runModePreference = RunModePreference.ROOT
    settingsRepository.noRootMode = false
    _uiState.update {
        it.copy(
            runModePreference = RunModePreference.ROOT,
            isLSPosedActive = true,
            isGuideBypassed = false
        ).synchronizeRuntimeMode()
    }
}

/**
 * 引导页点“以此模式进入”：先确认免root模式权限已就绪（系统模拟位置权限已授予，或 Shizuku 已授权可自动授予）。
 * 权限未就绪时不允许进入软件，只弹提示；就绪后本次会话按免root模式运行。
 */
fun MainViewModel.enterNoRootModeFromGuide() {
    viewModelScope.launch {
        val appCtx = context.applicationContext
        val ready = withContext(Dispatchers.IO) {
            com.vincenthzr.locationspoofer.utils.NoRootModeSupport.prepareForStart(appCtx)
        }
        val shizukuState = withContext(Dispatchers.IO) {
            com.vincenthzr.locationspoofer.utils.ShizukuBridge.state(appCtx)
        }
        val mockAllowed = withContext(Dispatchers.IO) {
            com.vincenthzr.locationspoofer.utils.MockLocationSupport.isMockLocationAllowed(appCtx)
        }
        _uiState.update {
            it.copy(
                isShizukuInstalled = shizukuState.installed,
                isShizukuAvailable = shizukuState.binderAlive,
                isShizukuPermissionGranted = shizukuState.permissionGranted,
                isMockLocationAllowed = mockAllowed
            )
        }
        if (!ready) {
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.mode_guide_permission_required),
                android.widget.Toast.LENGTH_LONG
            ).show()
            return@launch
        }
        if (!settingsRepository.isSpoofingActive) {
            settingsRepository.noRootMode = true
        }
        _uiState.update { it.copy(isGuideBypassed = true, isNoRootMode = true) }
    }
}

/**
 * 设置页切换运行模式偏好：自动 / 强制 Root / 强制免root。
 * 模拟进行中不允许切换（避免前台服务与当前注入方式不一致）。
 */
internal fun MainViewModel.setRunModePreference(preference: RunModePreference) {
    val state = _uiState.value
    if (state.runModePreference == preference) return
    if (state.isSpoofingActive) {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.run_mode_switch_blocked_spoofing),
            android.widget.Toast.LENGTH_SHORT
        ).show()
        return
    }
    settingsRepository.runModePreference = preference
    _uiState.update {
        it.copy(
            runModePreference = preference,
            isGuideBypassed = false,
            isLSPosedActive = XposedModuleStatus.isModuleActive.value
        ).synchronizeRuntimeMode()
    }
    persistIdleRuntimeMode()
}

internal fun MainViewModel.openLsposedManager() {
    if (!lsposedManager.openManager(context)) {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.mode_guide_lsposed_not_found),
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}

internal fun MainViewModel.requestShizukuPermission() {
    val state = _uiState.value
    if (!state.isShizukuInstalled) {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.shizuku_not_installed),
            android.widget.Toast.LENGTH_LONG
        ).show()
        return
    }
    if (!state.isShizukuAvailable) {
        // 已安装但服务未运行：打开 Shizuku 管理器让用户先激活
        com.vincenthzr.locationspoofer.utils.ShizukuBridge.openManager(context)
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.shizuku_not_running),
            android.widget.Toast.LENGTH_LONG
        ).show()
        return
    }
    if (state.isShizukuPermissionGranted) {
        refreshRuntimeModeState()
        return
    }
    com.vincenthzr.locationspoofer.utils.ShizukuBridge.requestPermission()
}

internal fun MainViewModel.openDeveloperOptions() {
    if (!com.vincenthzr.locationspoofer.utils.MockLocationSupport.openDeveloperOptions(context)) {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.open_developer_options_failed),
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}

internal fun MainViewModel.openShizukuManager() {
    if (!com.vincenthzr.locationspoofer.utils.ShizukuBridge.openManager(context)) {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.shizuku_not_installed),
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}

internal fun MainViewModel.openRepoUrl() {
    try {
        context.startActivity(
            android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(com.vincenthzr.locationspoofer.utils.RepoInfo.URL)
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (t: Throwable) {
        android.widget.Toast.makeText(
            context,
            com.vincenthzr.locationspoofer.utils.RepoInfo.URL,
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

internal fun MainViewModel.dismissMockLocationSetupDialog() {
    _uiState.update { it.copy(showMockLocationSetupDialog = false) }
}

/**
 * 免root模式开始模拟前调用：确保系统模拟位置权限已就绪（Shizuku 已授权时自动 appops 授权）。
 * 未就绪时弹出引导对话框并返回 false，调用方应中止本次开始模拟。
 * Root 模式直接返回 true，不改变原流程。
 */
internal suspend fun MainViewModel.ensureNoRootModeReady(): Boolean {
    if (!_uiState.value.isNoRootMode) return true
    val ready = com.vincenthzr.locationspoofer.utils.NoRootModeSupport.prepareForStart(context)
    refreshRuntimeModeState()
    if (!ready) {
        _uiState.update { it.copy(showMockLocationSetupDialog = true) }
    }
    return ready
}

internal fun MainViewModel.handleSpoofingIntent(intent: SpoofingIntent) {
    when (intent) {
        is SpoofingIntent.SetSaveDialogVisible -> _spoofingUiState.update {
            it.copy(
                showSaveDialog = intent.visible
            )
        }

        is SpoofingIntent.SetSavedLocationsVisible -> _spoofingUiState.update {
            it.copy(
                showSavedLocationsDialog = intent.visible
            )
        }

        is SpoofingIntent.SetMapTypeDialogVisible -> _spoofingUiState.update {
            it.copy(
                showMapTypeDialog = intent.visible
            )
        }

        is SpoofingIntent.SetCustomCoordDialogVisible -> _spoofingUiState.update {
            it.copy(
                showCustomCoordDialog = intent.visible
            )
        }

        is SpoofingIntent.SetStartSpoofingDialogVisible -> {
            if (intent.visible && !_spoofingUiState.value.showStartSpoofingDialog) {
                // 仅在打开弹窗时默认开启有本地数据的模拟项，保留弹窗内的手动取消选择。
                _uiState.update { state ->
                    state.copy(
                        mockWifi = state.canMockWifi || state.mockWifi,
                        mockCell = state.canMockCell || state.mockCell,
                        mockBluetooth = state.canMockBluetooth || state.mockBluetooth
                    )
                }
                val state = _uiState.value
                settingsRepository.mockWifi = state.mockWifi
                settingsRepository.mockCell = state.mockCell
                settingsRepository.mockBluetooth = state.mockBluetooth
            }
            _spoofingUiState.update { it.copy(showStartSpoofingDialog = intent.visible) }
        }

        is SpoofingIntent.SetAppCoordinateScreenVisible -> _spoofingUiState.update {
            it.copy(
                showAppCoordinateScreen = intent.visible
            )
        }

        is SpoofingIntent.SetSheetExpanded -> _spoofingUiState.update {
            it.copy(
                isSheetExpanded = intent.expanded
            )
        }

        is SpoofingIntent.SetSearchActive -> _spoofingUiState.update {
            it.copy(
                isSearchActive = intent.active
            )
        }

        SpoofingIntent.HideSearchResults -> _spoofingUiState.update {
            it.copy(showSearchResults = false)
        }

        is SpoofingIntent.UpdateSearchQuery -> _spoofingUiState.update {
            it.copy(
                searchQuery = intent.query
            )
        }

        is SpoofingIntent.PerformSearch -> {
            // Implement search logic later via another intent or directly here if preferred
        }

        is SpoofingIntent.ClearSearchResults -> _spoofingUiState.update {
            it.copy(
                searchResults = emptyList(),
                showSearchResults = false
            )
        }

        is SpoofingIntent.SetSearchResults -> _spoofingUiState.update {
            val query = intent.query.ifBlank { it.searchQuery }
            it.copy(
                searchResults = intent.results,
                showSearchResults = intent.show,
                cachedSearchQuery = if (intent.results.isNotEmpty()) query else it.cachedSearchQuery,
                cachedSearchAt = if (intent.results.isNotEmpty()) System.currentTimeMillis() else it.cachedSearchAt
            )
        }

        is SpoofingIntent.ConfirmMapPoint -> confirmMapPoint(
            intent.lat,
            intent.lng
        )

        is SpoofingIntent.MapPointMoved -> {
            val now = System.currentTimeMillis()
            if (now - lastMapMoveTime > 500) {
                lastMapMoveTime = now
                confirmMapPoint(intent.lat, intent.lng, isDragging = true)
            } else {
                mapMoveJob?.cancel()
                mapMoveJob = viewModelScope.launch {
                    delay(500 - (now - lastMapMoveTime))
                    lastMapMoveTime = System.currentTimeMillis()
                    confirmMapPoint(intent.lat, intent.lng, isDragging = true)
                }
            }
        }

        is SpoofingIntent.RequestCurrentLocation -> {} // Typically requires Context, will pass to a callback instead
    }
}
