package com.vincenthzr.locationspoofer.ui.screen.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vincenthzr.locationspoofer.data.model.AppState
import com.vincenthzr.locationspoofer.data.model.RunModePreference
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.ui.theme.AccentBlue
import com.vincenthzr.locationspoofer.ui.theme.AccentGreen
import com.vincenthzr.locationspoofer.ui.theme.AccentOrange
import com.vincenthzr.locationspoofer.ui.theme.AppColors
import com.vincenthzr.locationspoofer.ui.theme.noRippleClickable
import com.vincenthzr.locationspoofer.viewmodel.MainViewModel
import com.vincenthzr.locationspoofer.viewmodel.openDeveloperOptions
import com.vincenthzr.locationspoofer.viewmodel.openLsposedManager
import com.vincenthzr.locationspoofer.viewmodel.openShizukuManager
import com.vincenthzr.locationspoofer.viewmodel.refreshRuntimeModeState
import com.vincenthzr.locationspoofer.viewmodel.requestShizukuPermission
import com.vincenthzr.locationspoofer.viewmodel.setRunModePreference
import top.yukonga.miuix.kmp.basic.Card as MiuixCard

/**
 * 免root模式设置页：展示当前运行模式（系统模拟位置 / Shizuku 辅助）、
 * 授权状态、引导入口与能力限制说明。Root 模式下不会进入本页。
 */
@Composable
fun RunModeScreen(
    viewModel: MainViewModel,
    uiState: AppState,
    isDark: Boolean = isSystemInDarkTheme(),
    onBack: () -> Unit,
    onNavigateToTargetApps: () -> Unit
) {
    val textSecondary = AppColors.textSecondary(isDark)
    BackHandler(onBack = onBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.background(isDark))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .shadow(elevation = 6.dp, shape = CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(if (isDark) Color(0xFF22272E) else Color.White)
                        .border(
                            width = 1.dp,
                            color = if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFFE5E8EC),
                            shape = CircleShape
                        )
                        .noRippleClickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = if (isDark) Color.White else Color(0xFF1A1D20),
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = stringResource(R.string.run_mode_title),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = stringResource(R.string.run_mode_desc),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 当前运行模式
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.run_mode_current_title),
                            fontSize = 13.sp,
                            color = textSecondary
                        )
                        Text(
                            text = stringResource(
                                when {
                                    !uiState.isNoRootMode -> R.string.run_mode_root
                                    uiState.isShizukuReady -> R.string.run_mode_shizuku_title
                                    else -> R.string.run_mode_mock_title
                                }
                            ),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = AccentBlue
                        )
                        Text(
                            text = stringResource(
                                when {
                                    !uiState.isNoRootMode -> R.string.run_mode_root_desc
                                    uiState.isShizukuReady -> R.string.run_mode_shizuku_desc
                                    else -> R.string.run_mode_mock_desc
                                }
                            ),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = textSecondary
                        )
                    }
                }

                // 运行模式偏好：自动 / 强制 Root / 强制免root
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.run_mode_pref_title),
                            fontSize = 13.sp,
                            color = textSecondary
                        )
                        Text(
                            text = stringResource(R.string.run_mode_pref_desc),
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            color = textSecondary
                        )
                        Spacer(Modifier.height(4.dp))
                        RunModePrefRow(
                            label = stringResource(R.string.run_mode_pref_auto),
                            selected = uiState.runModePreference == RunModePreference.AUTO,
                            onClick = { viewModel.setRunModePreference(RunModePreference.AUTO) }
                        )
                        RunModePrefRow(
                            label = stringResource(R.string.run_mode_pref_root),
                            selected = uiState.runModePreference == RunModePreference.ROOT,
                            onClick = { viewModel.setRunModePreference(RunModePreference.ROOT) }
                        )
                        RunModePrefRow(
                            label = stringResource(R.string.run_mode_pref_noroot),
                            selected = uiState.runModePreference == RunModePreference.NO_ROOT,
                            onClick = { viewModel.setRunModePreference(RunModePreference.NO_ROOT) }
                        )
                    }
                }

                // 授权状态与入口（免root模式）
                if (uiState.isNoRootMode) {
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        RunModeStatusRow(
                            title = stringResource(R.string.run_mode_permission_title),
                            value = when (uiState.isMockLocationAllowed) {
                                true -> stringResource(R.string.run_mode_permission_granted)
                                false -> stringResource(R.string.run_mode_permission_denied)
                                null -> stringResource(R.string.run_mode_permission_unknown)
                            },
                            valueColor = when (uiState.isMockLocationAllowed) {
                                true -> AccentGreen
                                false -> AccentOrange
                                null -> textSecondary
                            }
                        )
                        RunModeStatusRow(
                            title = stringResource(R.string.run_mode_shizuku_status_title),
                            value = when {
                                !uiState.isShizukuInstalled -> stringResource(R.string.run_mode_shizuku_not_installed)
                                !uiState.isShizukuAvailable -> stringResource(R.string.run_mode_shizuku_not_running)
                                uiState.isShizukuPermissionGranted -> stringResource(R.string.run_mode_shizuku_granted)
                                else -> stringResource(R.string.run_mode_shizuku_not_granted)
                            },
                            valueColor = if (uiState.isShizukuReady) AccentGreen else textSecondary
                        )
                        if (!uiState.isShizukuInstalled) {
                            Text(
                                text = stringResource(R.string.run_mode_shizuku_hint),
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                                color = textSecondary
                            )
                        }

                        Spacer(Modifier.height(2.dp))

                        Button(
                            onClick = { viewModel.openDeveloperOptions() },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                        ) {
                            Text(
                                stringResource(R.string.run_mode_open_developer_options),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        when {
                            uiState.isShizukuInstalled && !uiState.isShizukuAvailable -> {
                                OutlinedButton(
                                    onClick = { viewModel.openShizukuManager() },
                                    modifier = Modifier.fillMaxWidth().height(44.dp),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.run_mode_open_shizuku),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            !uiState.isShizukuPermissionGranted -> {
                                OutlinedButton(
                                    onClick = { viewModel.requestShizukuPermission() },
                                    modifier = Modifier.fillMaxWidth().height(44.dp),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.run_mode_request_shizuku),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            else -> {
                                Text(
                                    text = stringResource(R.string.run_mode_granted_hint),
                                    fontSize = 12.sp,
                                    color = AccentGreen
                                )
                            }
                        }

                        TextButton(
                            onClick = { viewModel.refreshRuntimeModeState() },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Text(stringResource(R.string.run_mode_refresh), fontSize = 13.sp)
                        }
                    }
                }
                } else {
                    // Root 模式：展示 LSPosed 状态与开启教程
                    MiuixCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 18.dp,
                        insideMargin = PaddingValues(16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            RunModeStatusRow(
                                title = stringResource(R.string.lsposed_status_title),
                                value = stringResource(
                                    if (uiState.isLSPosedActive) R.string.lsposed_active
                                    else R.string.lsposed_inactive
                                ),
                                valueColor = if (uiState.isLSPosedActive) AccentGreen else AccentOrange
                            )
                            if (!uiState.isLSPosedActive) {
                                Text(
                                    text = stringResource(R.string.mode_guide_lsposed_steps),
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = textSecondary
                                )
                            }
                            Button(
                                onClick = { viewModel.openLsposedManager() },
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                            ) {
                                Text(
                                    stringResource(R.string.mode_guide_open_lsposed),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            TextButton(
                                onClick = { viewModel.refreshRuntimeModeState() },
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                Text(stringResource(R.string.run_mode_refresh), fontSize = 13.sp)
                            }
                        }
                    }
                }

                // Shizuku 强停目标应用入口（仅免root模式）
                if (uiState.isNoRootMode) {
                MiuixCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .noRippleClickable { onNavigateToTargetApps() },
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.run_mode_target_apps_title),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (uiState.systemHookPackages.isEmpty()) {
                                    stringResource(R.string.run_mode_target_apps_none)
                                } else {
                                    stringResource(
                                        R.string.run_mode_target_apps_count,
                                        uiState.systemHookPackages.size
                                    )
                                },
                                fontSize = 12.sp,
                                color = textSecondary
                            )
                        }
                        Icon(
                            Icons.Rounded.ChevronRight,
                            null,
                            tint = textSecondary.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // 能力限制说明
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.run_mode_limitations_title),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.run_mode_limitations_body),
                            fontSize = 12.5.sp,
                            lineHeight = 19.sp,
                            color = textSecondary
                        )
                    }
                }
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun RunModePrefRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .noRippleClickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun RunModeStatusRow(title: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor
        )
    }
}
