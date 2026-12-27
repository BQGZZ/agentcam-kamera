package com.hinnka.mycamera.ui.camera

import android.graphics.SurfaceTexture
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import coil.compose.AsyncImage
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.GridStyle
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.settings.KameraMode
import com.hinnka.mycamera.viewmodel.KameraViewModel
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Two-layer decoupled Camera Screen:
 *  - Layer 1: Fixed zero-copy KameraGlViewfinder + tap-to-focus gesture host.
 *  - Layer 2: Swappable Jetpack Compose UI shell (Snap/Director, 3-toggle quick drawer,
 *             lightweight rule-of-thirds + single-row readout bar, Original/LUT quick strip).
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

    var quickDrawerOpen by remember { mutableStateOf(false) }
    var viewfinderRef by remember { mutableStateOf<KameraGlViewfinder?>(null) }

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
    val backCameras = remember(cameraState.availableCameras) {
        cameraState.availableCameras.filter { it.lensType != LensType.FRONT }
    }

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

                // Single-row basic parameter readout bar (35mm / Shutter / ISO / EV)
                if (settings.showLiveParameterBar) {
                    Spacer(modifier = Modifier.height(8.dp))
                    SingleRowParameterBar(
                        state = cameraState,
                        saveDng = settings.saveDng,
                        thermalThrottled = uiState.thermalThrottled,
                    )
                }

                // Positive / calm status cue (no numeric low-score nagging)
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

            // Bottom area: Multi-lens focal bar + Original/LUT quick strip + Shutter dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.50f))
                    .padding(top = 10.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Multi-camera physical lens pills (e.g. Nubia Z70U 18mm / 35mm / 85mm)
                if (backCameras.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        backCameras.forEach { cam ->
                            val selected = cam.cameraId == cameraState.currentCameraId
                            LensPill(
                                camera = cam,
                                selected = selected,
                                onClick = { viewModel.switchToCamera(cam) },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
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

                    // Shutter button (ready glow when Director / half-press active)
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
                            .background(if (uiState.isSaving) ringColor.copy(alpha = 0.5f) else Color.White)
                            .clickable(enabled = !uiState.isSaving) { viewModel.capturePhoto() },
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
    saveDng: Boolean,
    thermalThrottled: Boolean,
) {
    val focalMm = state.getCurrentCameraInfo()?.focalLength35mmEquivalent?.takeIf { it > 0 }
        ?.let { "${it}mm" } ?: "${String.format(Locale.US, "%.1f", state.zoomRatio)}x"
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
        Text(focalMm, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Text(shutterText, color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        Text("ISO $isoVal", color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        Text(evText, color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        Text(
            text = buildString {
                append(if (saveDng) "DNG+JPG" else "JPG")
                if (thermalThrottled) append(" • 温控")
            },
            color = if (thermalThrottled) Color(0xFFFFC107) else MaterialTheme.colorScheme.primary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun LensPill(
    camera: CameraInfo,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val label = camera.focalLength35mmEquivalent.takeIf { it > 0 }?.let { "${it}mm" }
        ?: "${(camera.intrinsicZoomRatio * 10f).roundToInt() / 10f}x"
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else Color(0xFF262626))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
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
