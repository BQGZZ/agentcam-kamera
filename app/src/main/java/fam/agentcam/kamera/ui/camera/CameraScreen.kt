package fam.agentcam.kamera.ui.camera

import android.graphics.SurfaceTexture
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import fam.agentcam.kamera.camera.GridStyle
import fam.agentcam.kamera.camera.LensType
import fam.agentcam.kamera.camera.MacroCapturePolicy
import fam.agentcam.kamera.camera.UnifiedFocalAnchor
import fam.agentcam.kamera.camera.UnifiedZoomCoordinator
import fam.agentcam.kamera.core.capture.KameraFlashMode
import fam.agentcam.kamera.core.capture.KameraTimerMode
import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.settings.KameraMode
import fam.agentcam.kamera.feature.camera.AgentTuneBar
import fam.agentcam.kamera.feature.camera.DualModePill
import fam.agentcam.kamera.feature.camera.FaceDetectionOverlay
import fam.agentcam.kamera.feature.camera.HardwareProfileBar
import fam.agentcam.kamera.feature.camera.LiveGridCellLabelsOverlay
import fam.agentcam.kamera.feature.camera.LiveHistogramOverlay
import fam.agentcam.kamera.feature.camera.MainLookStrip
import fam.agentcam.kamera.feature.camera.ProManualDialBar
import fam.agentcam.kamera.feature.camera.QuickDrawerPanel
import fam.agentcam.kamera.feature.camera.SingleRowParameterBar
import fam.agentcam.kamera.feature.camera.StyleLibraryAndRecipeSheet
import fam.agentcam.kamera.viewmodel.KameraViewModel
import kotlin.math.abs

/**
 * Two-layer decoupled Camera Screen (Milestone 0B + 0.2.0):
 *  - Layer 1: Fixed zero-copy KameraGlViewfinder (GLES 3.0 + 2x3 split-grid + focus peaking +
 *             on-demand tiny FBO analysis), LevelIndicatorOverlay, GridOverlay & FaceDetectionOverlay.
 *  - Layer 2: Decoupled Compose UI shell powered by :feature-camera-ui components.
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
    var styleSheetOpen by remember { mutableStateOf(false) }
    var viewfinderRef by remember { mutableStateOf<KameraGlViewfinder?>(null) }
    var macroActive by rememberSaveable { mutableStateOf(false) }
    var macroPeakingOn by rememberSaveable { mutableStateOf(true) }

    val latestZoom by rememberUpdatedState(uiState.unifiedZoomRatio)
    val latestMinZoom by rememberUpdatedState(uiState.unifiedZoomMin)
    val latestMaxZoom by rememberUpdatedState(uiState.unifiedZoomMax)

    DisposableEffect(lifecycleOwner, viewfinderRef) {
        val view = viewfinderRef
        viewModel.bindAnalysisFrameRequester(view?.let { vf -> { cb -> vf.requestAnalysisFrame(cb) } })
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
            viewModel.bindAnalysisFrameRequester(null)
        }
    }

    LaunchedEffect(cameraState.currentPreviewSize) {
        val sz = cameraState.currentPreviewSize
        if (sz.width > 0 && sz.height > 0) {
            viewfinderRef?.setPreviewBufferSize(sz.width, sz.height)
        }
    }

    LaunchedEffect(uiState.activeLutConfig, uiState.lookIntensity) {
        viewfinderRef?.setLut(uiState.activeLutConfig, uiState.lookIntensity)
    }

    LaunchedEffect(uiState.livePipelineState, macroActive, macroPeakingOn, viewfinderRef) {
        viewfinderRef?.setPipelineState(
            uiState.livePipelineState.copy(
                focusPeakingEnabled = MacroCapturePolicy.effectivePeakingEnabled(
                    macroActive = macroActive && !uiState.readout.isFrontCamera,
                    macroPeakingOn = macroPeakingOn,
                    userPeakingEnabled = uiState.livePipelineState.focusPeakingEnabled,
                )
            )
        )
    }

    LaunchedEffect(uiState.readout.isFrontCamera) {
        if (uiState.readout.isFrontCamera) {
            macroActive = false
        }
    }

    LaunchedEffect(uiState.liveGridActive, uiState.liveGridCells) {
        viewfinderRef?.setLiveGridMode(uiState.liveGridActive, uiState.liveGridCells)
    }

    val uiAlpha = if (uiState.nightStealthMode) 0.36f else 1f
    val quickActiveHighlight = quickDrawerOpen ||
        uiState.flashMode != KameraFlashMode.OFF ||
        uiState.timerMode != KameraTimerMode.OFF ||
        uiState.nightStealthMode ||
        uiState.sessionColorLock ||
        uiState.preserveWeirdLight

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // === LAYER 1: FIXED HARDWARE VIEWFINDER & GESTURE HOST ===
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(uiState.liveGridActive, cameraState.getPreviewAspectRatio()) {
                    if (!uiState.liveGridActive) {
                        detectTapGestures { offset ->
                            val box = ViewfinderAspectFit.fitCenter(
                                size.width.toFloat(),
                                size.height.toFloat(),
                                cameraState.getPreviewAspectRatio(),
                            )
                            val (nx, ny) = ViewfinderAspectFit.toNormalizedInBox(offset.x, offset.y, box)
                            viewModel.hardwareGateway.focusOnNormalizedPoint(nx, ny)
                        }
                    }
                }
                .pointerInput(uiState.liveGridActive) {
                    if (!uiState.liveGridActive) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (abs(zoom - 1f) > 0.005f) {
                                macroActive = false
                                val next = (latestZoom * zoom).coerceIn(latestMinZoom, latestMaxZoom)
                                viewModel.setUnifiedZoom(next, immediateSwitch = false)
                            }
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
            update = { view ->
                view.setPreviewAspectRatio(cameraState.getPreviewAspectRatio())
            },
        )

        // Composition Grid + Level Indicator + Calm BlazeFace Box (hidden during 2x3 split-grid)
        if (!uiState.liveGridActive) {
            if (settings.showRuleOfThirdsGrid && !uiState.nightStealthMode) {
                GridOverlay(
                    aspectRatio = cameraState.getPreviewAspectRatio(),
                    style = GridStyle.THIRDS,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (settings.showLevelIndicator && !uiState.nightStealthMode) {
                LevelIndicatorOverlay(
                    aspectRatio = cameraState.getPreviewAspectRatio(),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (!uiState.nightStealthMode && uiState.detectedFaces.isNotEmpty()) {
                FaceDetectionOverlay(
                    faces = uiState.detectedFaces,
                    isFrontCamera = uiState.readout.isFrontCamera,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            // Interactive 2x3 Live GPU Split-Grid selection overlay
            LiveGridCellLabelsOverlay(
                gridTitles = uiState.liveGridTitles,
                gridLookIds = uiState.liveGridLookIds,
                activeLookId = uiState.activeLookId,
                onPickGridCell = { pickedId -> viewModel.selectLook(pickedId) },
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(top = 64.dp, bottom = 148.dp),
            )
        }

        // Centered Self-Timer Countdown Numeral
        if (uiState.countdownRemainingSec > 0) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "${uiState.countdownRemainingSec}",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 92.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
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
            // TOP CLUSTER: Dual Mode | Quick Drawer ("快捷") | Settings | Hardware Profiles | Readout + Histogram
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DualModePill(
                        currentMode = uiState.mode,
                        onSelectMode = viewModel::setMode,
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = if (quickActiveHighlight) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                            } else {
                                Color.Black.copy(alpha = 0.50f)
                            },
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { quickDrawerOpen = !quickDrawerOpen },
                        ) {
                            Text(
                                text = if (quickDrawerOpen) "收起快捷" else "快捷",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }

                        if (!isSecureCamera) {
                            IconButton(
                                onClick = onOpenSettings,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.50f)),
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

                // 1-step Quick Drawer ("快捷"): Flash, Timer, Night Stealth, Session AWB Lock, Weird Light
                QuickDrawerPanel(
                    visible = quickDrawerOpen,
                    flashMode = uiState.flashMode,
                    hasFlashUnit = uiState.readout.hasFlashUnit,
                    timerMode = uiState.timerMode,
                    nightStealthMode = uiState.nightStealthMode,
                    sessionColorLock = uiState.sessionColorLock,
                    preserveWeirdLight = uiState.preserveWeirdLight,
                    onCycleFlash = viewModel::cycleFlashMode,
                    onCycleTimer = viewModel::cycleTimerMode,
                    onToggleNightStealth = viewModel::toggleNightStealth,
                    onToggleSessionColorLock = viewModel::toggleSessionColorLock,
                    onTogglePreserveWeirdLight = viewModel::togglePreserveWeirdLight,
                )

                // Shared Hardware Profile Rail (默认 / 街头35mm / 暗夜低噪 / 人像浅景深 / C1 / C2)
                if (!uiState.liveGridActive) {
                    Spacer(modifier = Modifier.height(7.dp))
                    HardwareProfileBar(
                        profiles = uiState.profiles,
                        activeProfileId = uiState.activeProfileId,
                        onSelectProfile = viewModel::selectHardwareProfile,
                        onSaveUserSlot = viewModel::saveCurrentSetupToProfileSlot,
                    )
                }

                // Single-row live readout + Pro live 64-bin luminance histogram
                if (settings.showLiveParameterBar && !uiState.liveGridActive) {
                    Spacer(modifier = Modifier.height(6.dp))
                    SingleRowParameterBar(
                        readout = uiState.readout,
                        equivalentFocalMm = uiState.equivalentFocalMm,
                        unifiedZoomRatio = uiState.unifiedZoomRatio,
                        saveDng = settings.saveDng,
                        pendingSaveCount = uiState.pendingSaveCount,
                        thermalThrottled = settings.thermalThrottleGuard && uiState.thermalThrottled,
                        weirdLightHint = uiState.weirdLightMoodLabel,
                    )
                }

                if (uiState.mode == KameraMode.PRO &&
                    settings.showProHistogram &&
                    uiState.liveHistogramBins.isNotEmpty() &&
                    !uiState.liveGridActive
                ) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LiveHistogramOverlay(
                        bins = uiState.liveHistogramBins,
                        modifier = Modifier.align(Alignment.End),
                    )
                }

                // Calm auto-fading status cue
                uiState.lastStatusBanner?.let { banner ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = banner,
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.60f))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }

            // BOTTOM CLUSTER: Agent Trigger + Dual-State Revert Pill | Pro 6-Dial Bar | Zoom Rail | Curated Look Strip | Shutter Dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.54f))
                    .padding(top = 8.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!uiState.liveGridActive) {
                    // One-Shot Agent Trigger + Lower-screen Dual-State Revert Anchor (S0↔S1↔S2, 6s collapse)
                    AgentTuneBar(
                        agentState = uiState.agentState,
                        isTuningBusy = uiState.isAgentTuningBusy,
                        depthReady = uiState.isDepthModelReady,
                        onTriggerOneShotTune = { viewModel.triggerOneShotAgentTune(fromPhysicalHalfPress = false) },
                        onTapRevert = viewModel::onTapAgentRevert,
                        onExpandCornerBadge = viewModel::onExpandAgentCornerBadge,
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    // Pro Mode 6-dial manual hardware deck
                    if (uiState.mode == KameraMode.PRO) {
                        ProManualDialBar(
                            readout = uiState.readout,
                            focusPeakingEnabled = MacroCapturePolicy.effectivePeakingEnabled(
                                macroActive = macroActive && !uiState.readout.isFrontCamera,
                                macroPeakingOn = macroPeakingOn,
                                userPeakingEnabled = uiState.focusPeakingEnabled,
                            ),
                            onSetEv = viewModel::setManualEv,
                            onSetIsoAuto = viewModel::setManualIsoAuto,
                            onSetIso = viewModel::setManualIso,
                            onSetShutterAuto = viewModel::setManualShutterAuto,
                            onSetShutterNs = viewModel::setManualShutterNs,
                            onSetWbAuto = viewModel::setManualWbAuto,
                            onSetWbKelvin = viewModel::setManualWbKelvin,
                            onSetApertureAuto = viewModel::setManualApertureAuto,
                            onSetAperture = viewModel::setManualAperture,
                            onSetAutoFocus = viewModel::setManualAutoFocus,
                            onSetFocusDistance = viewModel::setManualFocusDistance,
                            onToggleFocusPeaking = {
                                if (macroActive) macroPeakingOn = !macroPeakingOn else viewModel.toggleFocusPeaking()
                            },
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    val macroCandidates = cameraState.availableCameras.map { cam ->
                        MacroCapturePolicy.LensCandidate(
                            cameraId = cam.cameraId,
                            isBackFacing = cam.lensType != LensType.FRONT,
                            isUltraWide = cam.lensType == LensType.BACK_ULTRA_WIDE,
                            isMacroType = cam.lensType == LensType.BACK_MACRO,
                            intrinsicZoomRatio = cam.intrinsicZoomRatio,
                            minimumFocusDistance = cam.minimumFocusDistance,
                        )
                    }
                    val macroShortcutVisible = MacroCapturePolicy.shouldShowMacroShortcut(
                        macroCandidates,
                        isFrontCamera = uiState.readout.isFrontCamera,
                    )

                    if (macroActive && !uiState.readout.isFrontCamera) {
                        MacroAssistBar(
                            isAutoFocus = cameraState.isAutoFocus,
                            focusDiopters = cameraState.focusDistance,
                            maxFocusDiopters = cameraState.minimumFocusDistance,
                            peakingEnabled = macroPeakingOn,
                            onSetAutoFocus = { viewModel.setManualAutoFocus() },
                            onSetFocusDistance = { d -> viewModel.setManualFocusDistance(d) },
                            onTogglePeaking = { macroPeakingOn = !macroPeakingOn },
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    // Unified continuous zoom anchors + traditional macro shortcut (#59)
                    if (uiState.focalAnchors.isNotEmpty() || macroShortcutVisible) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (macroShortcutVisible) {
                                val macroTarget = MacroCapturePolicy.selectMacroTarget(macroCandidates)
                                UnifiedFocalPill(
                                    anchor = UnifiedFocalAnchor(
                                        unifiedZoom = macroTarget?.unifiedZoom ?: 1f,
                                        label = "微距",
                                        focalLength35mm = null,
                                        isOpticalNative = true,
                                    ),
                                    selected = macroActive,
                                    liveZoomLabel = null,
                                    onClick = {
                                        if (macroActive) {
                                            macroActive = false
                                            val opticalZooms = uiState.focalAnchors
                                                .filter { it.isOpticalNative }
                                                .map { it.unifiedZoom }
                                            val exitZoom = MacroCapturePolicy.selectMacroExitZoom(opticalZooms)
                                            if (exitZoom != null) {
                                                viewModel.setUnifiedZoom(exitZoom, immediateSwitch = true)
                                            }
                                        } else if (macroTarget != null) {
                                            macroPeakingOn = true
                                            macroActive = true
                                            viewModel.setManualAutoFocus()
                                            viewModel.setUnifiedZoom(macroTarget.unifiedZoom, immediateSwitch = true)
                                        }
                                    },
                                )
                            }
                            val activeAnchor = uiState.focalAnchors.minByOrNull {
                                abs(it.unifiedZoom - uiState.unifiedZoomRatio)
                            }
                            uiState.focalAnchors.forEach { anchor ->
                                val isSelected = !macroActive && anchor == activeAnchor &&
                                    abs(anchor.unifiedZoom - uiState.unifiedZoomRatio) < 0.25f
                                UnifiedFocalPill(
                                    anchor = anchor,
                                    selected = isSelected,
                                    liveZoomLabel = if (!macroActive && isSelected && abs(anchor.unifiedZoom - uiState.unifiedZoomRatio) > 0.08f) {
                                        uiState.equivalentFocalMm?.let { "${it}mm" }
                                            ?: UnifiedZoomCoordinator.formatZoomLabel(uiState.unifiedZoomRatio)
                                    } else null,
                                    onClick = {
                                        macroActive = false
                                        viewModel.setUnifiedZoom(anchor.unifiedZoom, immediateSwitch = true)
                                    },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }

                // Curated Main Look Strip (Original + 5 pinned orthogonal looks + 2x3 Live Grid + Style Library/Recipe)
                MainLookStrip(
                    mainLooks = uiState.mainStripLooks,
                    activeLookId = uiState.activeLookId,
                    intensity = uiState.lookIntensity,
                    liveGridActive = uiState.liveGridActive,
                    onSelectLook = { lookId -> viewModel.selectLook(lookId) },
                    onIntensityChange = viewModel::setLookIntensity,
                    onToggleLiveGrid = viewModel::toggleLiveGridPreview,
                    onOpenStyleSheet = { styleSheetOpen = true },
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Shutter Dock: Studio Thumbnail | Shutter | Flip Camera
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val latestCover = uiState.studioSessions.firstOrNull()?.coverUri
                        ?: uiState.stackedCaptures.firstOrNull()?.previewUri?.toString()
                    val latestShotCount = uiState.studioSessions.firstOrNull()?.shotCount ?: 0

                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1F1F1F))
                            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isSecureCamera, onClick = onOpenStudio),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (latestCover != null && !isSecureCamera) {
                            AsyncImage(
                                model = latestCover,
                                contentDescription = "Latest session",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (latestShotCount > 1) {
                                Text(
                                    text = "${latestShotCount}张",
                                    color = Color.White,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .background(Color.Black.copy(alpha = 0.72f))
                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                )
                            }
                        } else {
                            Text("工作室", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                        }
                    }

                    val ringColor = if (uiState.mode == KameraMode.PRO) MaterialTheme.colorScheme.primary else Color.White
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .border(3.dp, ringColor, CircleShape)
                            .padding(6.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    uiState.countdownRemainingSec > 0 -> Color(0xFFE53935)
                                    uiState.isShutterBusy -> ringColor.copy(alpha = 0.45f)
                                    else -> Color.White
                                }
                            )
                            .clickable(enabled = !uiState.isShutterBusy) { viewModel.capturePhoto() },
                    )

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

        // Secondary Style Library & Custom Color Recipe Sheet
        if (styleSheetOpen) {
            StyleLibraryAndRecipeSheet(
                allLooks = uiState.allLooks,
                pinnedMainLookIds = settings.pinnedMainLookIds,
                activeLookId = uiState.activeLookId,
                editingRecipe = uiState.activeRecipe ?: ColorRecipe(
                    id = ColorRecipe.newCustomId(),
                    name = "我的配方",
                ),
                onDismiss = { styleSheetOpen = false },
                onSelectLook = { id -> viewModel.selectLook(id) },
                onPinLookToMainBar = viewModel::pinLookToMainBar,
                onPreviewRecipe = viewModel::previewCustomRecipeDraft,
                onSaveRecipe = { recipe ->
                    viewModel.saveCustomRecipe(recipe)
                    styleSheetOpen = false
                },
                onDeleteRecipe = viewModel::deleteCustomRecipe,
                onExportRecipeJson = viewModel::exportRecipeToClipboard,
                onImportRecipeJson = viewModel::importRecipeJson,
            )
        }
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
