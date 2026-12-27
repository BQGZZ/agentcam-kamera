package com.hinnka.mycamera.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.settings.KameraMode
import com.hinnka.mycamera.settings.OfflineScenePreset
import com.hinnka.mycamera.utils.OfflineGate
import com.hinnka.mycamera.viewmodel.KameraViewModel
import kotlin.math.roundToInt

/**
 * V4 Dual-Layer Settings driven by a single [KameraSettings] schema:
 *  - Normal tab (fits in one screen): 1-row collapsible 5-preset Offline Scene Library +
 *    5 zero-jargon switches + transparent OfflineGate status badge + undo stack.
 *  - Pro tab (5 strictly orthogonal sections, max depth 2):
 *    1. UI, 2. Capture, 3. File, 4. Agent, 5. Lab (with one-click reset to stable defaults).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: KameraViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()
    val uiState by viewModel.uiState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var presetsExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (uiState.canUndoSettings) {
                        TextButton(onClick = viewModel::undoLastSettingChange) {
                            Text("撤销")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("普通设置") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("专业设置") },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (selectedTab == 0) {
                    // Transparent anti-black-box badge
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (OfflineGate.isByokEnabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            Color(0xFF1B2B1E)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (OfflineGate.isByokEnabled) {
                                "已启用云端 AI（BYOK）• 网络仅按需放行"
                            } else {
                                "纯离线模式 • 0 字节外联 • 0 端侧语言模型"
                            },
                            fontSize = 12.sp,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }

                    // Top 1-row collapsible 5-preset Offline Scene Library
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { presetsExpanded = !presetsExpanded },
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("拍摄工作流预设（管怎么拍，不改滤镜）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text(
                                        text = "当前：${settings.activeScenePreset.titleZh}（${settings.activeScenePreset.subtitleZh}）",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (presetsExpanded) "收起" else "切换",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 12.sp,
                                )
                            }

                            AnimatedVisibility(visible = presetsExpanded) {
                                Column(
                                    modifier = Modifier.padding(top = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    OfflineScenePreset.entries.forEach { preset ->
                                        val isCurrent = preset == settings.activeScenePreset
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                                    else MaterialTheme.colorScheme.surfaceVariant
                                                )
                                                .clickable {
                                                    viewModel.applyOfflineScenePreset(preset)
                                                    presetsExpanded = false
                                                }
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column {
                                                Text(preset.titleZh, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                                Text(
                                                    preset.subtitleZh,
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            if (isCurrent) {
                                                Text("当前", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 5 zero-jargon switches
                    SettingSwitchRow(
                        title = "同时保存无损底片（DNG）",
                        subtitle = "拍后可在工作室无损二改，默认与 JPG 成对叠放",
                        checked = settings.saveDng,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(saveDng = v) } },
                    )
                    SettingSwitchRow(
                        title = "快门声音与触觉反馈",
                        subtitle = "开启暗夜隐身时自动静音",
                        checked = settings.shutterSoundAndHaptics,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(shutterSoundAndHaptics = v) } },
                    )
                    SettingSwitchRow(
                        title = "照片记录拍摄地点（GPS）",
                        subtitle = "默认关闭，开启后仅在本地写入 EXIF",
                        checked = settings.recordGpsLocation,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(recordGpsLocation = v) } },
                    )
                    SettingSwitchRow(
                        title = "音量键 / 实体快门键拍照",
                        subtitle = "适配努比亚两段实体快门（半按对焦、全按快门）",
                        checked = settings.hardwareShutterAndVolumeKeys,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(hardwareShutterAndVolumeKeys = v) } },
                    )
                    SettingSwitchRow(
                        title = "启用云端 AI（BYOK）",
                        subtitle = "关闭时由 OfflineGate 硬熔断外网请求",
                        checked = settings.cloudAiByokEnabled,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(cloudAiByokEnabled = v) } },
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${BuildConfig.APPLICATION_ID} • v${BuildConfig.VERSION_NAME} • Apache-2.0",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    // Pro Layer: 5 strictly orthogonal sections (max depth 2)
                    ProSectionHeader("1. 界面 UI")
                    SettingSwitchRow(
                        title = "三分构图参考线",
                        subtitle = "默认轻量显示",
                        checked = settings.showRuleOfThirdsGrid,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showRuleOfThirdsGrid = v) } },
                    )
                    SettingSwitchRow(
                        title = "水平仪参考",
                        subtitle = "辅助建筑与风景平直构图",
                        checked = settings.showLevelIndicator,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showLevelIndicator = v) } },
                    )
                    SettingSwitchRow(
                        title = "主屏单行基础参数条",
                        subtitle = "显示 35mm / 快门 / ISO / EV",
                        checked = settings.showLiveParameterBar,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showLiveParameterBar = v) } },
                    )

                    HorizontalDivider()
                    ProSectionHeader("2. 拍摄参数")
                    SettingSwitchRow(
                        title = "默认进入导演精拍模式",
                        subtitle = "关闭时默认进入低热瞬拍（Snap）",
                        checked = settings.defaultMode == KameraMode.DIRECTOR,
                        onCheckedChange = { v ->
                            val mode = if (v) KameraMode.DIRECTOR else KameraMode.SNAP
                            viewModel.updateSettings { it.copy(defaultMode = mode) }
                        },
                    )
                    SettingSwitchRow(
                        title = "跨长间隔自动归零回原画",
                        subtitle = "防止上次猎奇滤镜污染下一次珍贵记忆",
                        checked = settings.autoResetFilterOnIdle,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(autoResetFilterOnIdle = v) } },
                    )
                    SettingSwitchRow(
                        title = "导演模式 RAW 预览（实验）",
                        subtitle = "异常时自动降级回低热 YUV",
                        checked = settings.rawPreviewInDirector,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(rawPreviewInDirector = v) } },
                    )

                    HorizontalDivider()
                    ProSectionHeader("3. 文件参数")
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text("JPG 导出质量：${settings.jpgQuality}%", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Slider(
                            value = settings.jpgQuality.toFloat(),
                            onValueChange = { q -> viewModel.updateSettings { it.copy(jpgQuality = q.roundToInt()) } },
                            valueRange = 80f..100f,
                            steps = 19,
                        )
                    }
                    SettingSwitchRow(
                        title = "社交 sRGB 防偏色护航",
                        subtitle = "标准 sRGB 输出，避免社交平台二次压缩偏色",
                        checked = settings.socialSrgbGuard,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(socialSrgbGuard = v) } },
                    )

                    HorizontalDivider()
                    ProSectionHeader("4. Agent 功能")
                    SettingSwitchRow(
                        title = "仅正向无压迫线索",
                        subtitle = "隐藏数字低分提示，仅在就绪时给出微光反馈",
                        checked = settings.positiveCueOnly,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(positiveCueOnly = v) } },
                    )
                    SettingSwitchRow(
                        title = "导演模式深度辅助（DA3-Small）",
                        subtitle = "采用 Apache-2.0 Depth-Anything-3-Small（按需安装）",
                        checked = settings.depthDirectorAssistEnabled,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(depthDirectorAssistEnabled = v) } },
                    )

                    HorizontalDivider()
                    ProSectionHeader("5. 实验室功能")
                    SettingSwitchRow(
                        title = "努比亚半按实体快门借用导演校准",
                        subtitle = "瞬拍模式下半按快门临时触发对焦与微校准",
                        checked = settings.nubiaHalfPressDirectorBorrow,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(nubiaHalfPressDirectorBorrow = v) } },
                    )
                    SettingSwitchRow(
                        title = "温控自动降档保护",
                        subtitle = "监听 OnThermalStatusChangedListener 抑制发热",
                        checked = settings.thermalThrottleGuard,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(thermalThrottleGuard = v) } },
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = viewModel::resetSettingsToStable,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("一键重置全部设置为稳态默认")
                    }
                }
            }
        }
    }
}

@Composable
private fun ProSectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}
