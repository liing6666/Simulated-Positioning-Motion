package com.vincenthzr.locationspoofer.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vincenthzr.locationspoofer.utils.RepoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class RepoUpdateUiState(
    val isLoading: Boolean = false,
    /** 已格式化成本地时间的仓库最近推送时间（yyyy-MM-dd HH:mm） */
    val updatedAt: String? = null,
    /** GitHub 返回的原始 ISO 时间 */
    val rawUpdatedAt: String? = null,
    /** 仓库 main 分支 gradle.properties 中的 APP_VERSION_NAME（最新版本号） */
    val latestVersion: String? = null,
    val error: String? = null
)

/**
 * 仓库最新更新时间查询（替代原来的"检查更新 / 下载更新"模块）：
 * 本项目不再分发预编译安装包，信息页只展示 GitHub 仓库最近一次推送的时间，点击打开仓库。
 */
class RepoUpdateViewModel(@Suppress("unused") private val context: Context) : ViewModel() {

    private val _uiState = MutableStateFlow(RepoUpdateUiState())
    val uiState: StateFlow<RepoUpdateUiState> = _uiState.asStateFlow()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** 首次进入信息页时拉取一次；已有结果或正在加载时不重复请求 */
    fun refreshIfNeeded() {
        val s = _uiState.value
        if (s.isLoading || (s.updatedAt != null && s.latestVersion != null) || s.error != null) return
        refresh()
    }

    fun refresh() {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(RepoInfo.API)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "LocationSpoofer")
                    .build()
                val pushedAt = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    val json = JSONObject(response.body?.string() ?: "{}")
                    json.optString("pushed_at", "")
                        .ifBlank { json.optString("updated_at", "") }
                }
                if (pushedAt.isBlank()) throw IllegalStateException("empty response")
                // 最新版本号：读取仓库 main 分支 gradle.properties 的 APP_VERSION_NAME；
                // 失败不影响时间显示，保留 null 即可
                val latestVersion = runCatching { fetchLatestVersion() }.getOrNull()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        updatedAt = formatIsoLocal(pushedAt),
                        rawUpdatedAt = pushedAt,
                        latestVersion = latestVersion,
                        error = null
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isLoading = false, error = e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    /** 从仓库 main 分支的 gradle.properties 解析 APP_VERSION_NAME */
    private fun fetchLatestVersion(): String? {
        val request = Request.Builder()
            .url(RepoInfo.RAW_GRADLE_PROPERTIES)
            .header("User-Agent", "LocationSpoofer")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val text = response.body?.string() ?: return null
            val match = Regex("^APP_VERSION_NAME\\s*=\\s*(.+)$", RegexOption.MULTILINE).find(text)
            return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private fun formatIsoLocal(iso: String): String = try {
        val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val date: Date? = parser.parse(iso)
        if (date == null) iso
        else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(date)
    } catch (_: Exception) {
        iso
    }
}
