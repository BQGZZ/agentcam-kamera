package fam.agentcam.kamera.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import fam.agentcam.kamera.BuildConfig
import fam.agentcam.kamera.core.settings.KameraMode
import fam.agentcam.kamera.core.settings.RawDenoiseLevel
import fam.agentcam.kamera.ui.components.CameraInfoDialog
import fam.agentcam.kamera.ui.components.LogViewerDialog
import fam.agentcam.kamera.viewmodel.KameraViewModel
import kotlin.math.roundToInt

/**
 * Clean V4 Dual-Layer Settings (0.2.1):
 *  - Hollow offline preset library removed (replaced by top-bar Hardware Profiles & C1/C2).
 *  - Normal tab: transparent 100% Offline badge + 4 zero-jargon daily switches.
 *  - Pro tab: 5 strictly orthogonal sections (UI, Capture, File, On-Device Agent incl. SAF
 *    Depth Model import, Lab incl. offline Log Viewer & Camera Info dialogs).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: KameraViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val cameraState by viewModel.cameraState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showLogViewer by remember { mutableStateOf(false) }
    var showCameraInfo by remember { mutableStateOf(false) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.updateSettings { it.copy(recordGpsLocation = granted) }
    }

    val depthModelPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importLocalDepthModel(uri)
    }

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
            PrimaryTabRow(selectedTabIndex = selectedTab) {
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
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF1B2B1E),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "纯离线模式 • 0 字节外联 • 0 端侧语言模型（L3 BYOK 将于 0.3.0 可选提供）",
                            fontSize = 12.sp,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }

                    SettingSwitchRow(
                        title = "同时保存无损底片（DNG）",
                        subtitle = "DNG 保持线性原片，拍后可在工作室无损重套滤镜与配方",
                        checked = settings.saveDng,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(saveDng = v) } },
                    )
                    SettingSwitchRow(
                        title = "快门声音与触觉反馈",
                        subtitle = "顶部「快捷 → 暗屏静音」开启时自动静音并禁用闪光灯",
                        checked = settings.shutterSoundAndHaptics,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(shutterSoundAndHaptics = v) } },
                    )
                    SettingSwitchRow(
                        title = "照片记录拍摄地点（GPS）",
                        subtitle = "默认关闭；开启后仅写入本地照片 EXIF，不上传任何位置信息",
                        checked = settings.recordGpsLocation,
                        onCheckedChange = { enabled ->
                            if (!enabled) {
                                viewModel.updateSettings { it.copy(recordGpsLocation = false) }
                            } else {
                                val hasFine = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.ACCESS_FINE_LOCATION
                                ) == PackageManager.PERMISSION_GRANTED
                                val hasCoarse = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.ACCESS_COARSE_LOCATION
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasFine || hasCoarse) {
                                    viewModel.updateSettings { it.copy(recordGpsLocation = true) }
                                } else {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION,
                                            Manifest.permission.ACCESS_COARSE_LOCATION,
                                        )
                                    )
                                }
                            }
                        },
                    )
                    SettingSwitchRow(
                        title = "音量键 / 实体快门键拍照",
                        subtitle = "适配努比亚两段实体快门（半按触发一次性智能托管，全按直接拍片）",
                        checked = settings.hardwareShutterAndVolumeKeys,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(hardwareShutterAndVolumeKeys = v) } },
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${BuildConfig.APPLICATION_ID} • v${BuildConfig.VERSION_NAME} • Apache-2.0",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    ProSectionHeader("1. 界面 UI")
                    SettingSwitchRow(
                        title = "三分构图参考线",
                        subtitle = "默认轻量显示",
                        checked = settings.showRuleOfThirdsGrid,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showRuleOfThirdsGrid = v) } },
                    )
                    SettingSwitchRow(
                        title = "水平仪参考",
                        subtitle = "重力传感器实时地平线与水平气泡",
                        checked = settings.showLevelIndicator,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showLevelIndicator = v) } },
                    )
                    SettingSwitchRow(
                        title = "主屏单行基础参数条",
                        subtitle = "显示焦段 / 光圈 / 快门 / ISO / EV",
                        checked = settings.showLiveParameterBar,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showLiveParameterBar = v) } },
                    )
                    SettingSwitchRow(
                        title = "专业模式实时直方图",
                        subtitle = "64 分区亮度直方图辅助防过曝",
                        checked = settings.showProHistogram,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(showProHistogram = v) } },
                    )

                    HorizontalDivider()
                    ProSectionHeader("2. 拍摄参数")
                    SettingSwitchRow(
                        title = "默认进入专业模式",
                        subtitle = "关闭时默认进入极简「瞬拍」模式",
                        checked = settings.defaultMode == KameraMode.PRO,
                        onCheckedChange = { v ->
                            val mode = if (v) KameraMode.PRO else KameraMode.SNAP
                            viewModel.updateSettings { it.copy(defaultMode = mode) }
                        },
                    )
                    SettingSwitchRow(
                        title = "隔 30 分钟重开自动归零回原画",
                        subtitle = "避免上次风格滤镜污染下一次珍贵拍摄",
                        checked = settings.autoResetFilterOnIdle,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(autoResetFilterOnIdle = v) } },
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
                        subtitle = "标准 sRGB 输出与 1 秒明亮社交分身兼容",
                        checked = settings.socialSrgbGuard,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(socialSrgbGuard = v) } },
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("RAW 软解降噪强度", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "基于 DNG NoiseProfile 的双边保边降噪（仅作用于成片 JPG 与工作室软解，DNG 底片保持原样）",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                RawDenoiseLevel.entries.forEach { level ->
                                    val selected = settings.rawDenoiseLevel == level
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                viewModel.updateSettings { it.copy(rawDenoiseLevel = level) }
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            Text(
                                                text = level.labelZh,
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (selected) Color.Black else MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    SettingSwitchRow(
                        title = "超广角畸变与黑角自动矫正",
                        subtitle = "结合 Camera2 Brown-Conrady 畸变参数与四角光学死角裁切保护",
                        checked = settings.ultraWideOpticalFixEnabled,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(ultraWideOpticalFixEnabled = v) } },
                    )

                    HorizontalDivider()
                    ProSectionHeader("4. 端侧智能（L1 + BlazeFace + DA3-Small）")
                    SettingSwitchRow(
                        title = "仅正向无压迫线索",
                        subtitle = "隐藏低分焦虑提示，仅在托管时提供简明调整摘要",
                        checked = settings.positiveCueOnly,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(positiveCueOnly = v) } },
                    )
                    SettingSwitchRow(
                        title = "深度辅助与 Z70U 物理光圈协同",
                        subtitle = if (uiState.isDepthModelReady) {
                            "状态：Depth-Anything-3-Small 已就绪（离线运行）"
                        } else {
                            "状态：未导入模型（正式版请点击下方手动导入 .tflite）"
                        },
                        checked = settings.depthAssistEnabled,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(depthAssistEnabled = v) } },
                    )
                    OutlinedButton(
                        onClick = { depthModelPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (uiState.isDepthModelReady) "导入 / 更换本地深度模型 (.tflite)"
                            else "手动导入本地深度模型 (.tflite)"
                        )
                    }

                    HorizontalDivider()
                    ProSectionHeader("5. 实验室功能")
                    SettingSwitchRow(
                        title = "两段物理快门半按触发一键托管",
                        subtitle = "已有托管或手动微调后再按快门只拍片，绝不覆写手调参数",
                        checked = settings.halfPressAgentTuneEnabled,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(halfPressAgentTuneEnabled = v) } },
                    )
                    SettingSwitchRow(
                        title = "温控自动降档保护",
                        subtitle = "机身升温时自动暂停后台分析循环以抑制发热",
                        checked = settings.thermalThrottleGuard,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(thermalThrottleGuard = v) } },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showLogViewer = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("查看 / 导出运行日志", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { showCameraInfo = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("查看相机硬件能力", fontSize = 12.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = viewModel::resetSettingsToStable,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("一键重置全部设置为稳态默认（保留 C1/C2 与自调配方）")
                    }
                }
            }
        }
    }

    if (showLogViewer) {
        LogViewerDialog(onDismiss = { showLogViewer = false })
    }
    if (showCameraInfo) {
        CameraInfoDialog(
            cameras = cameraState.availableCameras,
            onDismiss = { showCameraInfo = false },
        )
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
