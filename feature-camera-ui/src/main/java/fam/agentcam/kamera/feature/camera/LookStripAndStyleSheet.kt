package fam.agentcam.kamera.feature.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.color.CuratedLookCatalog
import fam.agentcam.kamera.core.color.LookDescriptor
import kotlin.math.roundToInt

/**
 * Decluttered main camera look strip:
 *  - Original (Khronos PBR Neutral)
 *  - 5 pinned orthogonal looks (each with 3 palette swatch dots)
 *  - "2×3 预览" quick GPU split-grid toggle & "风格库/配方" sheet trigger
 *  - Compact 0-100% intensity slider when a look is active
 */
@Composable
fun MainLookStrip(
    mainLooks: List<LookDescriptor>,
    activeLookId: String?,
    intensity: Float,
    liveGridActive: Boolean,
    onSelectLook: (String?) -> Unit,
    onIntensityChange: (Float) -> Unit,
    onToggleLiveGrid: () -> Unit,
    onOpenStyleSheet: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // Inline 0-100% intensity slider when any non-Original look is selected
        if (activeLookId != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("强度", color = Color.White.copy(alpha = 0.72f), fontSize = 10.sp)
                Slider(
                    value = intensity.coerceIn(0f, 1f),
                    onValueChange = onIntensityChange,
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f).height(26.dp).padding(horizontal = 8.dp),
                )
                Text("${(intensity * 100).roundToInt()}%", color = MaterialTheme.colorScheme.primary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            item(key = CuratedLookCatalog.ORIGINAL_ID) {
                GlanceableLookChip(
                    label = "原画",
                    paletteArgb = CuratedLookCatalog.ORIGINAL_LOOK.paletteArgb,
                    selected = activeLookId == null,
                    onClick = { onSelectLook(null) },
                )
            }
            items(mainLooks, key = { it.id }) { look ->
                GlanceableLookChip(
                    label = look.titleZh,
                    paletteArgb = look.paletteArgb,
                    selected = activeLookId == look.id,
                    onClick = { onSelectLook(look.id) },
                )
            }
            item(key = "live_grid_btn") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (liveGridActive) MaterialTheme.colorScheme.primary else Color(0xFF282828),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(onClick = onToggleLiveGrid),
                ) {
                    Text(
                        text = if (liveGridActive) "退出2×3" else "2×3同屏",
                        color = if (liveGridActive) Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    )
                }
            }
            item(key = "more_style_btn") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF282828),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                        .clickable(onClick = onOpenStyleSheet),
                ) {
                    Text(
                        text = "风格库/配方",
                        color = Color.White,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun GlanceableLookChip(
    label: String,
    paletteArgb: List<Int>,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF242424),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            PaletteThreeDots(paletteArgb)
            Text(
                text = label,
                color = if (selected) Color.Black else Color.White.copy(alpha = 0.92f),
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        }
    }
}

@Composable
fun PaletteThreeDots(paletteArgb: List<Int>) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        paletteArgb.take(3).forEach { argb ->
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(0.4.dp, Color.White.copy(alpha = 0.45f), CircleShape),
            )
        }
    }
}

/**
 * Interactive 2×3 live GPU split-grid overlay drawn directly over the 6-up GLES viewfinder,
 * allowing photographers to compare Original + 5 looks live in one glance and tap any cell to select.
 */
@Composable
fun LiveGridCellLabelsOverlay(
    gridTitles: List<String>,
    gridLookIds: List<String?>,
    activeLookId: String?,
    onPickGridCell: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        for (row in 0 until 3) {
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                for (col in 0 until 2) {
                    val idx = row * 2 + col
                    val title = gridTitles.getOrNull(idx) ?: ""
                    val lookId = gridLookIds.getOrNull(idx)
                    val isSelected = lookId == activeLookId
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .border(
                                width = if (isSelected) 2.dp else 0.5.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.35f),
                            )
                            .clickable { onPickGridCell(lookId) }
                            .padding(8.dp),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        Text(
                            text = title,
                            color = if (isSelected) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primary
                                    else Color.Black.copy(alpha = 0.62f)
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full Style Library & Custom Color Recipe Editor sheet:
 *  - Tab 0: Secondary style library + pin-to-main-strip management
 *  - Tab 1: Lightweight Custom ColorRecipe slider editor + JSON export / import
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StyleLibraryAndRecipeSheet(
    allLooks: List<LookDescriptor>,
    pinnedMainLookIds: List<String>,
    activeLookId: String?,
    editingRecipe: ColorRecipe,
    onDismiss: () -> Unit,
    onSelectLook: (String?) -> Unit,
    onPinLookToMainBar: (String) -> Unit,
    onPreviewRecipe: (ColorRecipe) -> Unit,
    onSaveRecipe: (ColorRecipe) -> Unit,
    onDeleteRecipe: (String) -> Unit,
    onExportRecipeJson: (ColorRecipe) -> Unit,
    onImportRecipeJson: (String) -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    var draft by remember(editingRecipe) { mutableStateOf(editingRecipe) }
    var importJsonText by remember { mutableStateOf("") }
    var showImportBox by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141414),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            PrimaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("风格库与主条固定") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("自调色彩配方") })
            }
            Spacer(modifier = Modifier.height(12.dp))

            if (tab == 0) {
                Text(
                    text = "已过滤 7 个视频 Log 还原与重复项；点卡片立即预览，点「固定」可替换主条 5 槽位。",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 11.sp,
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().height(360.dp),
                ) {
                    items(allLooks, key = { it.id }) { look ->
                        val selected = look.id == activeLookId
                        val isPinned = look.id in pinnedMainLookIds
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color(0xFF202020))
                                .border(
                                    1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(12.dp),
                                )
                                .clickable { onSelectLook(look.id) }
                                .padding(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PaletteThreeDots(look.paletteArgb)
                                Text(
                                    text = look.category.labelZh,
                                    color = Color.White.copy(alpha = 0.55f),
                                    fontSize = 9.sp,
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(look.titleZh, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(look.subtitleZh, color = Color.White.copy(alpha = 0.62f), fontSize = 10.sp, maxLines = 1)
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isPinned) MaterialTheme.colorScheme.primary else Color(0xFF323232),
                                    modifier = Modifier.clickable { onPinLookToMainBar(look.id) },
                                ) {
                                    Text(
                                        text = if (isPinned) "已在主条" else "固定到主条",
                                        color = if (isPinned) Color.Black else Color.White,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                                if (look.isCustomRecipe) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFF4A1F1F),
                                        modifier = Modifier.clickable { onDeleteRecipe(look.id) },
                                    ) {
                                        Text(
                                            text = "删",
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { draft = draft.copy(name = it) },
                        label = { Text("配方名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RecipeSliderRow("冷暖", draft.temperature, -1f..1f) {
                        draft = draft.copy(temperature = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("色调(绿↔品红)", draft.tint, -1f..1f) {
                        draft = draft.copy(tint = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("对比度", draft.contrast, -1f..1f) {
                        draft = draft.copy(contrast = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("高光", draft.highlights, -1f..1f) {
                        draft = draft.copy(highlights = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("阴影", draft.shadows, -1f..1f) {
                        draft = draft.copy(shadows = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("饱和度", draft.saturation, -1f..1f) {
                        draft = draft.copy(saturation = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("胶片褪色", draft.fade, 0f..1f) {
                        draft = draft.copy(fade = it); onPreviewRecipe(draft)
                    }
                    RecipeSliderRow("胶片颗粒", draft.grain, 0f..1f) {
                        draft = draft.copy(grain = it); onPreviewRecipe(draft)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onSaveRecipe(draft.clamped()) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("保存并套用")
                        }
                        OutlinedButton(onClick = { onExportRecipeJson(draft.clamped()) }) {
                            Text("导出JSON")
                        }
                        TextButton(onClick = { showImportBox = !showImportBox }) {
                            Text("导入")
                        }
                    }

                    if (showImportBox) {
                        OutlinedTextField(
                            value = importJsonText,
                            onValueChange = { importJsonText = it },
                            label = { Text("粘贴配方 JSON") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 3,
                        )
                        Button(
                            onClick = {
                                onImportRecipeJson(importJsonText)
                                importJsonText = ""
                                showImportBox = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("确认导入配方")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecipeSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, modifier = Modifier.width(86.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${(value * 100).roundToInt()}",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 11.sp,
            modifier = Modifier.width(34.dp),
        )
    }
}
