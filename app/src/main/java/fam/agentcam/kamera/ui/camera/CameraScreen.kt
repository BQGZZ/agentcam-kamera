package fam.agentcam.kamera.ui.camera

import android.graphics.SurfaceTexture
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import fam.agentcam.kamera.camera.CameraState
import fam.agentcam.kamera.camera.GridStyle
import fam.agentcam.kamera.camera.UnifiedFocalAnchor
import fam.agentcam.kamera.camera.UnifiedZoomCoordinator
import fam.agentcam.kamera.settings.KameraMode
import fam.agentcam.kamera.viewmodel.KameraViewModel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Two-layer decoupled Camera Screen:
 *  - Layer 1: Fixed zero-copy KameraGlViewfinder + tap-to-focus & pinch-to-zoom gesture host.
 *  - Layer 2: Swappable Jetpack Compose UI shell (Snap/Director, 3-toggle quick drawer,
 *             unified continuous focal rail, rule-of-thirds + single-row readout bar, Original/LUT strip).
 */
@Composable
fun CameraScreen(
    viewModel: KameraViewModel,
    isSecureCamera: Boolean,
    onOpenSettings: () -> Unit,
    onOpenStudio: () -> Unit,
) {
    val cameraState by viewModel.cameraState.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    var quickDrawerOpen by remember { mutableStateOf(false) }
    var viewfinderRef by remember { mutableStateOf<KameraGlViewfinder?>(null) }

    val latestZoom by rememberUpdatedState(uiState.unifiedZoomRatio)
    val latestMinZoom by rememberUpdatedState(uiState.unifiedZoomMin)
    val latestMaxZoom by rememberUpdatedState(uiState.unifiedZoomMax)

    DisposableEffect(lifecycleOwner, viewfinderRef) {
        val view = viewfinderRef
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.onResume()
                Lifecycle.Event.ON_PAUSE -> view?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(cameraState.currentPreviewSize) {
        val sz = cameraState.currentPreviewSize
        if (sz.width > 0 && sz.height > 0) {
            viewfinderRef?.setPreviewBufferSize(sz.width, sz.height)
        }
    }

    LaunchedEffect(uiState.activeLutConfig) {
        viewfinderRef?.setLut(uiState.activeLutConfig, if (uiState.activeLutConfig != null) 1f else 0f)
    }

    LaunchedEffect(uiState.preserveWeirdLight, uiState.sessionColorLock) {
        viewfinderRef?.setLiveColorHook(
            softAttenuation = if (uiState.sessionColorLock) 0.15f else 0f,
            preserveWeirdLight = uiState.preserveWeirdLight,
        )
    }

    val uiAlpha = if (uiState.nightStealthMode) 0.38f else 1f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // === LAYER 1: FIXED HARDWARE VIEWFINDER & GESTURE LAYER ===
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        viewModel.focusAt(offset.x, offset.y, size.width, size.height)
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (abs(zoom - 1f) > 0.005f) {
                            val next = (latestZoom * zoom).coerceIn(latestMinZoom, latestMaxZoom)
                            viewModel.setUnifiedZoom(next, immediateSwitch = false)
                        }
                    }
                },
            factory = { ctx ->
                KameraGlViewfinder(ctx).apply {
                    setSurfaceTextureCallbacks(
                        onSurfaceTextureReady = { st: SurfaceTexture ->
                            viewModel.onViewfinderSurfaceTextureReady(st)
                        },
                        onSurfaceDestroyed = {
                            viewModel.onViewfinderSurfaceDestroyed()
                        },
                    )
                    viewfinderRef = this
                }
            },
        )

        // Lightweight rule-of-thirds composition guide
        if (settings.showRuleOfThirdsGrid && !uiState.nightStealthMode) {
            GridOverlay(
                aspectRatio = cameraState.getPreviewAspectRatio(),
                style = GridStyle.THIRDS,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // === LAYER 2: DECOUPLED COMPOSE UI SHELL ===
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .alpha(uiAlpha),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar: Mode pill + 1-step 3-item quick drawer + Settings
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DualModePill(
                        currentMode = uiState.mode,
                        halfPressBorrowed = uiState.directorHalfPressBorrowed,
                        onSelectMode = viewModel::setMode,
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = if (quickDrawerOpen || uiState.nightStealthMode || uiState.sessionColorLock || uiState.preserveWeirdLight) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                            } else {
                                Color.Black.copy(alpha = 0.45f)
                            },
                            modifier = Modifier.clickable { quickDrawerOpen = !quickDrawerOpen },
                        ) {
                            Text(
                                text = if (quickDrawerOpen) "收起临场态" else "临场态",
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }

                        if (!isSecureCamera) {
                            IconButton(
                                onClick = onOpenSettings,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.45f)),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Settings",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                // 1-step Quick Drawer: strictly 3 live-scene toggles
                AnimatedVisibility(visible = quickDrawerOpen) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        LiveToggleChip(
                            label = "暗夜隐身",
                            active = uiState.nightStealthMode,
                            onClick = viewModel::toggleNightStealth,
                        )
                        LiveToggleChip(
                            label = "同场锁色",
                            active = uiState.sessionColorLock,
                            onClick = viewModel::toggleSessionColorLock,
                        )
                        LiveToggleChip(
                            label = "忠于怪光",
                            active = uiState.preserveWeirdLight,
                            onClick = viewModel::togglePreserveWeirdLight,
                        )
                    }
                }

                // Single-row basic parameter readout bar (Focal / Shutter / ISO / EV / Save)
                if (settings.showLiveParameterBar) {
                    Spacer(modifier = Modifier.height(8.dp))
                    SingleRowParameterBar(
                        state = cameraState,
                        equivalentFocalMm = uiState.equivalentFocalMm,
                        unifiedZoomRatio = uiState.unifiedZoomRatio,
                        saveDng = settings.saveDng,
                        pendingSaveCount = uiState.pendingSaveCount,
                        thermalThrottled = uiState.thermalThrottled,
                    )
                }

                // Calm status cue
                uiState.lastStatusBanner?.let { banner ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = banner,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }

            // Bottom area: Unified continuous focal rail + Original/LUT quick strip + Shutter dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.50f))
                    .padding(top = 10.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Unified continuous zoom rail (supports pinch-to-zoom + quick focal anchors)
                if (uiState.focalAnchors.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val activeAnchor = uiState.focalAnchors.minByOrNull {
                            abs(it.unifiedZoom - uiState.unifiedZoomRatio)
                        }
                        uiState.focalAnchors.forEach { anchor ->
                            val isSelected = anchor == activeAnchor &&
                                abs(anchor.unifiedZoom - uiState.unifiedZoomRatio) < 0.25f
                            UnifiedFocalPill(
                                anchor = anchor,
                                selected = isSelected,
                                liveZoomLabel = if (isSelected && abs(anchor.unifiedZoom - uiState.unifiedZoomRatio) > 0.08f) {
                                    uiState.equivalentFocalMm?.let { "${it}mm" }
                                        ?: UnifiedZoomCoordinator.formatZoomLabel(uiState.unifiedZoomRatio)
                                } else {
                                    null
                                },
                                onClick = {
                                    viewModel.setUnifiedZoom(anchor.unifiedZoom, immediateSwitch = true)
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${uiState.zoomStrategy.labelZh} · 双指捏合连续变焦 (${UnifiedZoomCoordinator.formatZoomLabel(uiState.unifiedZoomRatio)})",
                        color = Color.White.copy(alpha = 0.52f),
                        fontSize = 10.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Bottom Original (no-filter) / LUT quick-switch strip
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    item(key = "original") {
                        LookChip(
                            label = "原画（无滤镜）",
                            selected = uiState.activeLutId == null,
                            onClick = { viewModel.selectLut(null) },
                        )
                    }
                    items(uiState.availableLuts, key = { it.id }) { lut ->
                        LookChip(
                            label = lut.getName(),
                            selected = uiState.activeLutId == lut.id,
                            onClick = { viewModel.selectLut(lut.id) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Shutter dock: Studio Thumbnail | Shutter | Flip Camera
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Studio gallery thumbnail (Axiom #2: stacked JPG+DNG single card)
                    val latest = uiState.stackedCaptures.firstOrNull()
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1F1F1F))
                            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isSecureCamera, onClick = onOpenStudio),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (latest?.previewUri != null && !isSecureCamera) {
                            AsyncImage(
                                model = latest.previewUri,
                                contentDescription = "Latest capture",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (latest.hasDng) {
                                Text(
                                    text = "RAW",
                                    color = Color.White,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .background(Color.Black.copy(alpha = 0.7f))
                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                )
                            }
                        } else {
                            Text(
                                text = "工作室",
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 10.sp,
                            )
                        }
                    }

                    // Shutter button: only pulses briefly during hardware capture (never freezes during IO save)
                    val ringColor = if (uiState.mode == KameraMode.DIRECTOR || uiState.directorHalfPressBorrowed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.White
                    }
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .clip(CircleShape)
                            .border(3.dp, ringColor, CircleShape)
                            .padding(6.dp)
                            .clip(CircleShape)
                            .background(if (uiState.isShutterBusy) ringColor.copy(alpha = 0.45f) else Color.White)
                            .clickable(enabled = !uiState.isShutterBusy) { viewModel.capturePhoto() },
                    )

                    // Switch front/rear camera
                    IconButton(
                        onClick = viewModel::switchFrontBack,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF222222)),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Switch camera",
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DualModePill(
    currentMode: KameraMode,
    halfPressBorrowed: Boolean,
    onSelectMode: (KameraMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        KameraMode.entries.forEach { mode ->
            val selected = currentMode == mode || (halfPressBorrowed && mode == KameraMode.DIRECTOR)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    text = mode.labelZh,
                    color = if (selected) Color.Black else Color.White.copy(alpha = 0.8f),
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun LiveToggleChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (active) MaterialTheme.colorScheme.primary else Color(0xFF252525),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (active) Color.Black else Color.White,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun SingleRowParameterBar(
    state: CameraState,
    equivalentFocalMm: Int?,
    unifiedZoomRatio: Float,
    saveDng: Boolean,
    pendingSaveCount: Int,
    thermalThrottled: Boolean,
) {
    val focalText = equivalentFocalMm?.let { "${it}mm" }
        ?: UnifiedZoomCoordinator.formatZoomLabel(unifiedZoomRatio)
    val shutterText = formatShutter(state.shutterSpeed)
    val isoVal = state.iso
    val evText = String.format(Locale.US, "%+.1f EV", state.exposureCompensation * state.getExposureCompensationStep())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.42f))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(focalText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Text(shutterText, color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        Text("ISO $isoVal", color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        Text(evText, color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        Text(
            text = buildString {
                if (pendingSaveCount > 0) {
                    append("存图中($pendingSaveCount)")
                } else {
                    append(if (saveDng) "DNG+JPG" else "JPG")
                }
                if (thermalThrottled) append(" • 温控")
            },
            color = if (thermalThrottled) Color(0xFFFFC107) else MaterialTheme.colorScheme.primary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun UnifiedFocalPill(
    anchor: UnifiedFocalAnchor,
    selected: Boolean,
    liveZoomLabel: String?,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else Color(0xFF262626))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = liveZoomLabel ?: anchor.label,
            color = if (selected) Color.Black else Color.White.copy(alpha = if (anchor.isOpticalNative) 1f else 0.72f),
            fontSize = 11.sp,
            fontWeight = if (selected || anchor.isOpticalNative) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

@Composable
private fun LookChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF222222),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White.copy(alpha = 0.9f),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

private fun formatShutter(ns: Long): String {
    if (ns <= 0L) return "AUTO"
    val seconds = ns / 1_000_000_000.0
    return if (seconds >= 0.5) {
        String.format(Locale.US, "%.1fs", seconds)
    } else {
        "1/${(1.0 / seconds).roundToInt().coerceAtLeast(1)}s"
    }
}
