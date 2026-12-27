package fam.agentcam.kamera.feature.studio

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fam.agentcam.kamera.core.capture.CaptureEntity
import fam.agentcam.kamera.core.capture.SessionEntity
import fam.agentcam.kamera.core.capture.StackedCaptureItem
import fam.agentcam.kamera.core.color.CuratedLookCatalog
import fam.agentcam.kamera.core.color.LookDescriptor
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Decoupled 0.2.0 Post-Capture Studio Screen (:feature-studio):
 *  - Auto-grouped Sessions powered by `agent_studio.db` with BlazeFace best open-eye top pick
 *  - Stacked JPG + DNG single cards (zero gallery permissions) + external ACTION_SEND intake
 *  - Non-destructive DNG re-development with any LUT/ColorRecipe + intensity
 *  - 1-tap "1 秒明亮社交分身" (Bright Social Copy) sRGB export & system share
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(
    sessions: List<SessionEntity>,
    stackedCaptures: List<StackedCaptureItem>,
    sharedIntakeUris: List<Uri>,
    allLooks: List<LookDescriptor>,
    statusMessage: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadSessionCaptures: suspend (String) -> List<CaptureEntity>,
    onPreviewRedevelop: suspend (stem: String, dngUri: Uri?, jpgUri: Uri?, lookId: String?, intensity: Float) -> Bitmap?,
    onExportRedeveloped: suspend (stem: String, dngUri: Uri?, jpgUri: Uri?, lookId: String?, intensity: Float) -> Uri?,
    onExportBrightSocialCopy: suspend (stem: String, dngUri: Uri?, jpgUri: Uri?, overrideUri: Uri?) -> Uri?,
    onShareUri: (Uri) -> Unit,
) {
    val scope = rememberCoroutineScope()

    var activeSession by remember { mutableStateOf<SessionEntity?>(null) }
    var sessionCaptures by remember { mutableStateOf<List<CaptureEntity>>(emptyList()) }
    var selectedCapture by remember { mutableStateOf<CaptureEntity?>(null) }
    var selectedFallbackItem by remember { mutableStateOf<StackedCaptureItem?>(null) }
    var selectedSharedUri by remember { mutableStateOf<Uri?>(null) }

    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var selectedLookId by remember { mutableStateOf<String?>(null) }
    var selectedIntensity by remember { mutableFloatStateOf(1f) }
    var isWorking by remember { mutableStateOf(false) }
    var lastExportedUri by remember { mutableStateOf<Uri?>(null) }
    var localBanner by remember { mutableStateOf<String?>(null) }

    val isInDetail = activeSession != null || selectedFallbackItem != null || selectedSharedUri != null

    val exitDetail = {
        previewJob?.cancel()
        previewJob = null
        activeSession = null
        sessionCaptures = emptyList()
        selectedCapture = null
        selectedFallbackItem = null
        selectedSharedUri = null
        previewBitmap = null
        lastExportedUri = null
        localBanner = null
        isWorking = false
    }

    BackHandler(enabled = isInDetail) {
        exitDetail()
    }

    DisposableEffect(Unit) {
        onDispose {
            previewJob?.cancel()
            previewJob = null
            previewBitmap = null
        }
    }

    LaunchedEffect(Unit) {
        onRefresh()
    }

    LaunchedEffect(activeSession?.sessionId) {
        val session = activeSession ?: return@LaunchedEffect
        previewJob?.cancel()
        previewJob = null
        val list = onLoadSessionCaptures(session.sessionId)
        sessionCaptures = list
        selectedCapture = list.firstOrNull { it.isSessionBest } ?: list.firstOrNull()
        previewBitmap = null
        selectedLookId = selectedCapture?.activeLookId
        selectedIntensity = selectedCapture?.lookIntensity ?: 1f
        lastExportedUri = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            activeSession != null -> "${activeSession!!.title}（${sessionCaptures.size} 张）"
                            selectedFallbackItem != null -> selectedFallbackItem!!.stem
                            selectedSharedUri != null -> "外部分享入库"
                            else -> "后置工作室"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (isInDetail) exitDetail() else onBack()
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color.Black),
        ) {
            when {
                isInDetail -> {
                    val activeStem = selectedCapture?.stem ?: selectedFallbackItem?.stem ?: "SHARED_${System.currentTimeMillis()}"
                    val activeDngUri = selectedCapture?.dngUri?.let(Uri::parse) ?: selectedFallbackItem?.dngUri
                    val activeJpgUri = selectedCapture?.jpgUri?.let(Uri::parse)
                        ?: selectedFallbackItem?.jpgUri
                        ?: selectedSharedUri

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Main preview stage
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                isWorking -> CircularProgressIndicator()
                                previewBitmap != null -> Image(
                                    bitmap = previewBitmap!!.asImageBitmap(),
                                    contentDescription = activeStem,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                activeJpgUri != null -> AsyncImage(
                                    model = activeJpgUri,
                                    contentDescription = activeStem,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                activeDngUri != null -> Text(
                                    text = "点击下方「重套滤镜预览」即可由 DNG 软解显示",
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 12.sp,
                                )
                            }

                            // BlazeFace Best-Frame badge
                            if (selectedCapture?.isSessionBest == true && sessionCaptures.size > 1) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                                ) {
                                    Text(
                                        text = "★ 最佳睁眼清晰首图 (${(selectedCapture!!.overallRankScore * 100).roundToInt()}分)",
                                        color = Color.Black,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }

                        // Session filmstrip (when viewing multi-shot session)
                        if (sessionCaptures.size > 1) {
                            Spacer(modifier = Modifier.height(6.dp))
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                items(sessionCaptures, key = { it.stem }) { cap ->
                                    val isSel = cap.stem == selectedCapture?.stem
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(
                                                if (isSel) 2.dp else 0.5.dp,
                                                if (isSel) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.3f),
                                                RoundedCornerShape(8.dp),
                                            )
                                            .clickable {
                                                previewJob?.cancel()
                                                previewJob = null
                                                selectedCapture = cap
                                                previewBitmap = null
                                                selectedLookId = cap.activeLookId
                                                selectedIntensity = cap.lookIntensity
                                                lastExportedUri = null
                                                isWorking = false
                                            },
                                    ) {
                                        AsyncImage(
                                            model = cap.jpgUri ?: cap.dngUri,
                                            contentDescription = cap.stem,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        if (cap.isSessionBest) {
                                            Text(
                                                text = "★",
                                                color = MaterialTheme.colorScheme.primary,
                                                fontSize = 11.sp,
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .background(Color.Black.copy(alpha = 0.7f))
                                                    .padding(horizontal = 3.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        (localBanner ?: statusMessage)?.let { msg ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(msg, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp)
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Non-destructive LUT / Recipe re-develop selector
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            item(key = CuratedLookCatalog.ORIGINAL_ID) {
                                StudioLookChip(
                                    label = "原画(PBR)",
                                    selected = selectedLookId == null,
                                    onClick = {
                                        selectedLookId = null
                                        previewJob?.cancel()
                                        previewJob = scope.launch {
                                            isWorking = true
                                            try {
                                                val bmp = onPreviewRedevelop(activeStem, activeDngUri, activeJpgUri, null, selectedIntensity)
                                                previewBitmap = bmp
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    },
                                )
                            }
                            items(allLooks, key = { it.id }) { look ->
                                StudioLookChip(
                                    label = look.titleZh,
                                    selected = selectedLookId == look.id,
                                    onClick = {
                                        selectedLookId = look.id
                                        previewJob?.cancel()
                                        previewJob = scope.launch {
                                            isWorking = true
                                            try {
                                                val bmp = onPreviewRedevelop(activeStem, activeDngUri, activeJpgUri, look.id, selectedIntensity)
                                                previewBitmap = bmp
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    },
                                )
                            }
                        }

                        if (selectedLookId != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("强度 ${(selectedIntensity * 100).roundToInt()}%", color = Color.White, fontSize = 11.sp)
                                Slider(
                                    value = selectedIntensity,
                                    onValueChange = { selectedIntensity = it },
                                    onValueChangeFinished = {
                                        previewJob?.cancel()
                                        previewJob = scope.launch {
                                            isWorking = true
                                            try {
                                                val bmp = onPreviewRedevelop(activeStem, activeDngUri, activeJpgUri, selectedLookId, selectedIntensity)
                                                previewBitmap = bmp
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Export & 1-Second Bright Social Copy actions
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isWorking = true
                                        try {
                                            val uri = onExportRedeveloped(activeStem, activeDngUri, activeJpgUri, selectedLookId, selectedIntensity)
                                            lastExportedUri = uri
                                            localBanner = if (uri != null) "已无损导出新版本 JPG（原底片只读）" else "导出失败"
                                        } finally {
                                            isWorking = false
                                        }
                                    }
                                },
                                enabled = !isWorking && (activeDngUri != null || activeJpgUri != null),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (activeDngUri != null) "DNG 无损导出" else "导出调色版", fontSize = 12.sp)
                            }

                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        isWorking = true
                                        try {
                                            val brightUri = onExportBrightSocialCopy(
                                                activeStem,
                                                activeDngUri,
                                                activeJpgUri,
                                                lastExportedUri,
                                            )
                                            if (brightUri != null) {
                                                lastExportedUri = brightUri
                                                localBanner = "已生成「1秒明亮社交分身」sRGB 副本"
                                            } else {
                                                localBanner = "明亮分身生成失败"
                                            }
                                        } finally {
                                            isWorking = false
                                        }
                                    }
                                },
                                enabled = !isWorking && (activeJpgUri != null || activeDngUri != null),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("1秒明亮分身", fontSize = 12.sp)
                            }
                        }

                        val shareTarget = lastExportedUri ?: activeJpgUri
                        if (shareTarget != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = { onShareUri(shareTarget) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (lastExportedUri != null) "分享刚导出的成片" else "分享当前成片", fontSize = 12.sp)
                            }
                        }
                    }
                }

                sessions.isEmpty() && stackedCaptures.isEmpty() && sharedIntakeUris.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("暂无拍摄场次", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "拍摄的 JPG+DNG 将自动按时间/连拍成组，由 BlazeFace 自动置顶最清晰睁眼首图；也可通过系统相册「分享 → Kamera」零权限送入工作室。",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp,
                        )
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(sharedIntakeUris, key = { "shared_$it" }) { uri ->
                            StudioGridCard(
                                imageModel = uri,
                                topBadge = "外部导入",
                                bottomLabel = "系统分享",
                                onClick = { selectedSharedUri = uri },
                            )
                        }

                        if (sessions.isNotEmpty()) {
                            items(sessions, key = { it.sessionId }) { session ->
                                StudioGridCard(
                                    imageModel = session.coverUri,
                                    topBadge = if (session.shotCount > 1) "★ ${session.shotCount} 张成组" else "单张场次",
                                    bottomLabel = session.title,
                                    onClick = { activeSession = session },
                                )
                            }
                        } else {
                            items(stackedCaptures, key = { it.stem }) { item ->
                                StudioGridCard(
                                    imageModel = item.previewUri,
                                    topBadge = if (item.hasDng) "RAW+JPG" else "JPG",
                                    bottomLabel = item.stem,
                                    onClick = { selectedFallbackItem = item },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioGridCard(
    imageModel: Any?,
    topBadge: String,
    bottomLabel: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1A1A1A))
            .clickable(onClick = onClick),
    ) {
        if (imageModel != null) {
            AsyncImage(
                model = imageModel,
                contentDescription = bottomLabel,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Surface(
            color = Color.Black.copy(alpha = 0.72f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
        ) {
            Text(
                text = topBadge,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Text(
            text = bottomLabel,
            color = Color.White,
            fontSize = 10.sp,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.62f))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun StudioLookChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF262626),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
