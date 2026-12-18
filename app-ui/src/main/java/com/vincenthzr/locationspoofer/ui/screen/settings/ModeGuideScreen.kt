package com.vincenthzr.locationspoofer.ui.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vincenthzr.locationspoofer.data.model.AppState
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.ui.theme.AccentBlue
import com.vincenthzr.locationspoofer.ui.theme.AccentGreen
import com.vincenthzr.locationspoofer.ui.theme.AccentOrange
import com.vincenthzr.locationspoofer.ui.theme.AppColors
import com.vincenthzr.locationspoofer.viewmodel.MainViewModel
import com.vincenthzr.locationspoofer.viewmodel.enterRootModeFromGuide
import com.vincenthzr.locationspoofer.viewmodel.openDeveloperOptions
import com.vincenthzr.locationspoofer.viewmodel.openLsposedManager
import com.vincenthzr.locationspoofer.viewmodel.openShizukuManager
import com.vincenthzr.locationspoofer.viewmodel.refreshRuntimeModeState
import com.vincenthzr.locationspoofer.viewmodel.requestShizukuPermission
import top.yukonga.miuix.kmp.basic.Card as MiuixCard

/**
 * 有 Root 但 LSPosed 未激活时的三模式引导页：
 * 顶部三张卡片分别说明 Root+LSPosed / 免root·系统模拟位置 / 免root·Shizuku 三种模式的
 * 当前状态、开启步骤与跳转按钮；免root两张卡片可直接“以此模式进入”主界面。
 */
@Composable
fun ModeGuideScreen(
    viewModel: MainViewModel,
    uiState: AppState,
    isDark: Boolean = isSystemInDarkTheme(),
    onEnterNoRoot: () -> Unit
) {
    val textSecondary = AppColors.textSecondary(isDark)
    // 免root模式权限是否已就绪：未就绪时不允许进入软件（点“以此模式进入”只会提示去授权）
    val canEnterNoRoot = uiState.isNoRootPermissionReady

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.background(isDark))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 页头
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Extension,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(
                        when {
                            uiState.hasRootAccess && uiState.isLSPosedActive -> R.string.run_mode_title
                            uiState.hasRootAccess -> R.string.lsposed_not_active
                            else -> R.string.mode_guide_title_noroot
                        }
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(
                        when {
                            uiState.hasRootAccess && uiState.isLSPosedActive -> R.string.mode_guide_root_ready
                            uiState.hasRootAccess -> R.string.mode_guide_subtitle
                            else -> R.string.mode_guide_subtitle_noroot
                        }
                    ),
                    color = textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center
                )
            }

            // 卡片 1：Root + LSPosed（设备无 Root 时不展示）
            if (uiState.hasRootAccess) {
                ModeGuideCard(
                    isDark = isDark,
                    icon = Icons.Rounded.Extension,
                    iconTint = AccentBlue,
                    title = stringResource(R.string.run_mode_root),
                    status = stringResource(
                        if (uiState.isLSPosedActive) R.string.lsposed_active
                        else R.string.lsposed_inactive
                    ),
                    statusColor = if (uiState.isLSPosedActive) AccentGreen else AccentOrange,
                    steps = stringResource(R.string.mode_guide_lsposed_steps)
                ) {
                    Button(
                        onClick = { viewModel.openLsposedManager() },
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                    ) {
                        Text(
                            text = stringResource(R.string.mode_guide_open_lsposed_short),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Button(
                        onClick = { viewModel.enterRootModeFromGuide() },
                        enabled = uiState.hasRootAccess && uiState.isLSPosedActive,
                        modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentGreen)
                    ) {
                        Text(
                            text = stringResource(R.string.mode_guide_enter_noroot),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // 卡片 2：免root · 系统模拟位置
            ModeGuideCard(
                isDark = isDark,
                icon = Icons.Rounded.MyLocation,
                iconTint = AccentGreen,
                title = stringResource(R.string.run_mode_mock_title),
                status = when (uiState.isMockLocationAllowed) {
                    true -> stringResource(R.string.run_mode_permission_granted)
                    false -> stringResource(R.string.run_mode_permission_denied)
                    null -> stringResource(R.string.run_mode_permission_unknown)
                },
                statusColor = when (uiState.isMockLocationAllowed) {
                    true -> AccentGreen
                    false -> AccentOrange
                    null -> textSecondary
                },
                steps = stringResource(R.string.mode_guide_mock_steps),
                warning = if (canEnterNoRoot) null else stringResource(R.string.mode_guide_permission_hint)
            ) {
                OutlinedButton(
                    onClick = { viewModel.openDeveloperOptions() },
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.run_mode_open_developer_options),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Button(
                    onClick = onEnterNoRoot,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (canEnterNoRoot) AccentGreen
                        else AccentGreen.copy(alpha = 0.35f)
                    )
                ) {
                    Text(
                        text = stringResource(R.string.mode_guide_enter_noroot),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // 卡片 3：免root · Shizuku 辅助
            ModeGuideCard(
                isDark = isDark,
                icon = Icons.Rounded.Tune,
                iconTint = AccentBlue,
                title = stringResource(R.string.run_mode_shizuku_title),
                status = when {
                    !uiState.isShizukuInstalled -> stringResource(R.string.run_mode_shizuku_not_installed)
                    !uiState.isShizukuAvailable -> stringResource(R.string.run_mode_shizuku_not_running)
                    uiState.isShizukuPermissionGranted -> stringResource(R.string.run_mode_shizuku_granted)
                    else -> stringResource(R.string.run_mode_shizuku_not_granted)
                },
                statusColor = if (uiState.isShizukuAuthorized) AccentGreen else textSecondary,
                steps = stringResource(R.string.mode_guide_shizuku_steps),
                warning = if (canEnterNoRoot) null else stringResource(R.string.mode_guide_permission_hint)
            ) {
                when {
                    uiState.isShizukuInstalled && !uiState.isShizukuAvailable -> {
                        OutlinedButton(
                            onClick = { viewModel.openShizukuManager() },
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.run_mode_open_shizuku),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    !uiState.isShizukuPermissionGranted -> {
                        OutlinedButton(
                            onClick = { viewModel.requestShizukuPermission() },
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.run_mode_request_shizuku),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Button(
                    onClick = onEnterNoRoot,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (canEnterNoRoot) AccentGreen
                        else AccentGreen.copy(alpha = 0.35f)
                    )
                ) {
                    Text(
                        text = stringResource(R.string.mode_guide_enter_noroot),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // 刷新状态
            TextButton(
                onClick = { viewModel.refreshRuntimeModeState() },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text(
                    text = stringResource(R.string.run_mode_refresh),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Text(
                text = stringResource(R.string.run_mode_limitations_body),
                color = textSecondary,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ModeGuideCard(
    isDark: Boolean,
    icon: ImageVector,
    iconTint: Color,
    title: String,
    status: String,
    statusColor: Color,
    steps: String,
    warning: String? = null,
    actions: @Composable RowScope.() -> Unit
) {
    val textSecondary = AppColors.textSecondary(isDark)
    MiuixCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(iconTint.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = status,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor
                )
            }
            Text(
                text = steps,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                color = textSecondary
            )
            if (warning != null) {
                Text(
                    text = warning,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = AccentOrange
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions
            )
        }
    }
}
