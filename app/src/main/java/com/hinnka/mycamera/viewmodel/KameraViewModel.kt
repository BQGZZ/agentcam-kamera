package com.hinnka.mycamera.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.DngCreator
import android.net.Uri
import android.os.PowerManager
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hinnka.mycamera.camera.Camera2Controller
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.CapturedPhoto
import com.hinnka.mycamera.camera.FocusPointSource
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.PhotoCaptureOptions
import com.hinnka.mycamera.camera.RawPreviewStream
import com.hinnka.mycamera.camera.UnifiedFocalAnchor
import com.hinnka.mycamera.camera.UnifiedZoomCoordinator
import com.hinnka.mycamera.camera.UnifiedZoomStrategy
import com.hinnka.mycamera.data.RawTuningConfiguration
import com.hinnka.mycamera.gallery.ScopedMediaCaptureStore
import com.hinnka.mycamera.gallery.StackedCaptureItem
import com.hinnka.mycamera.lut.LutConfig
import com.hinnka.mycamera.lut.LutInfo
import com.hinnka.mycamera.lut.LutManager
import com.hinnka.mycamera.raw.RawDemosaicProcessor
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.settings.KameraMode
import com.hinnka.mycamera.settings.KameraSettings
import com.hinnka.mycamera.settings.KameraSettingsRepository
import com.hinnka.mycamera.settings.OfflineScenePreset
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.ShutterSoundPlayer
import com.hinnka.mycamera.utils.VibrationHelper
import com.hinnka.mycamera.utils.YuvProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class KameraUiState(
    val mode: KameraMode = KameraMode.SNAP,
    val nightStealthMode: Boolean = false,
    val sessionColorLock: Boolean = false,
    val preserveWeirdLight: Boolean = false,
    val directorHalfPressBorrowed: Boolean = false,
    val activeLutId: String? = null,
    val activeLutConfig: LutConfig? = null,
    val availableLuts: List<LutInfo> = emptyList(),
    val lastStatusBanner: String? = null,
    /** Brief hardware shutter-in-flight state (auto-recovers on timeout; never blocks forever). */
    val isShutterBusy: Boolean = false,
    /** Number of captured photos currently being written/developed asynchronously on IO threads. */
    val pendingSaveCount: Int = 0,
    val thermalThrottled: Boolean = false,
    val stackedCaptures: List<StackedCaptureItem> = emptyList(),
    val sharedIntakeUris: List<Uri> = emptyList(),
    val canUndoSettings: Boolean = false,
    /** Unified continuous rear zoom state (normalized to main rear camera = 1.0x). */
    val unifiedZoomRatio: Float = 1.0f,
    val unifiedZoomMin: Float = 1.0f,
    val unifiedZoomMax: Float = 8.0f,
    val focalAnchors: List<UnifiedFocalAnchor> = emptyList(),
    val equivalentFocalMm: Int? = null,
    val zoomStrategy: UnifiedZoomStrategy = UnifiedZoomStrategy.SEAMLESS_AUTO_HANDOFF,
) {
    val isSaving: Boolean get() = pendingSaveCount > 0
}

/**
 * Clean Milestone 0A ViewModel orchestrating Camera2Controller, UnifiedZoomCoordinator,
 * LutManager, V4 SettingsRepository, and zero-permission ScopedMediaCaptureStore.
 */
class KameraViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "KameraViewModel"
        private const val IDLE_RESET_THRESHOLD_MS = 10 * 60 * 1000L // 10 min cross-session reset
        private const val SHUTTER_ACCEPT_TIMEOUT_MS = 1500L
        private const val SHUTTER_COMPLETE_TIMEOUT_MS = 8000L
        private const val SENSOR_HANDOFF_DEBOUNCE_MS = 110L
    }

    private val appContext = application.applicationContext
    val cameraController = Camera2Controller(appContext)
    private val settingsRepository = KameraSettingsRepository(appContext)
    private val lutManager = LutManager(appContext)
    private val shutterSound = ShutterSoundPlayer(appContext)
    private val vibration = VibrationHelper(appContext)

    val cameraState: StateFlow<CameraState> = cameraController.state
    val settings: StateFlow<KameraSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = KameraSettings.STABLE_DEFAULT,
    )

    private val _uiState = MutableStateFlow(KameraUiState())
    val uiState: StateFlow<KameraUiState> = _uiState.asStateFlow()

    private val undoStack = ArrayDeque<KameraSettings>()
    private var lastPauseTimestampMs: Long = 0L
    private var currentSurfaceTexture: SurfaceTexture? = null
    private var cameraOpenRequested: Boolean = false
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var lastAppliedUseRaw: Boolean? = null

    private var shutterAcceptWatchdog: Job? = null
    private var shutterCompleteWatchdog: Job? = null
    private var sensorHandoffJob: Job? = null

    init {
        cameraController.initialize()
        // Always route viewfinder repeating preview directly to our zero-copy GLES OES surface.
        // Never allow legacy RAW preview benchmarking to hijack preview targets or block captureAt().
        cameraController.setRawPreviewStream(RawPreviewStream.YUV)
        val initialUseRaw = settings.value.saveDng
        lastAppliedUseRaw = initialUseRaw
        cameraController.setUseRaw(initialUseRaw, reconfigureCaptureOutputIfNeeded = false)

        cameraController.onPlayShutterSound = {
            val s = settings.value
            val stealth = _uiState.value.nightStealthMode
            if (s.shutterSoundAndHaptics) {
                if (!stealth) shutterSound.play()
                vibration.vibrate()
            }
        }
        cameraController.onPhotoCaptureCompleted = { _, _ ->
            // Hardware exposure is complete — unlock shutter immediately while IO save finishes asynchronously.
            clearShutterBusy()
        }
        cameraController.onPhotoCaptureFailed = { shotId ->
            PLog.e(TAG, "Photo capture failed: shotId=$shotId")
            clearShutterBusy()
            _uiState.update { it.copy(lastStatusBanner = "拍摄未完成，请重试") }
        }
        cameraController.onPhotoCaptureReady = { photo ->
            clearShutterBusy()
            handleCapturedPhoto(photo)
        }
        cameraController.onCameraError = { code, message, _ ->
            PLog.e(TAG, "Camera error ($code): $message")
            clearShutterBusy()
            _uiState.update { it.copy(lastStatusBanner = message) }
        }

        viewModelScope.launch(Dispatchers.IO) {
            lutManager.initialize()
            val luts = lutManager.getAvailableLuts()
            _uiState.update { it.copy(availableLuts = luts) }
        }

        viewModelScope.launch {
            settings.collect { s ->
                val wantRaw = s.saveDng || _uiState.value.mode == KameraMode.DIRECTOR
                if (lastAppliedUseRaw != wantRaw) {
                    lastAppliedUseRaw = wantRaw
                    cameraController.setUseRaw(wantRaw)
                }
            }
        }

        viewModelScope.launch {
            cameraState.collect { camState ->
                refreshUnifiedZoomMetadata(camState)
            }
        }

        registerThermalListener()
        refreshStudioCaptures()
    }

    private fun refreshUnifiedZoomMetadata(camState: CameraState) {
        val cameras = camState.availableCameras
        if (cameras.isEmpty()) return
        val active = camState.getCurrentCameraInfo()
        val isFront = active?.lensType == LensType.FRONT
        if (isFront) {
            _uiState.update {
                it.copy(
                    unifiedZoomMin = active.minZoom,
                    unifiedZoomMax = active.maxZoom.coerceAtMost(4f),
                    focalAnchors = emptyList(),
                    equivalentFocalMm = UnifiedZoomCoordinator.computeEquivalentFocalMm(
                        camState.zoomRatio, cameras, active
                    ),
                )
            }
            return
        }

        val range = UnifiedZoomCoordinator.computeUnifiedRange(cameras)
        val anchors = UnifiedZoomCoordinator.buildFocalAnchors(cameras)
        val main = UnifiedZoomCoordinator.mainRearCamera(cameras)
        val logicalCapable = UnifiedZoomCoordinator.supportsLogicalSingleSession(main, UnifiedZoomCoordinator.rearPhysicalCameras(cameras))
        val preferLogical = !settings.value.saveDng && logicalCapable
        val strategy = if (preferLogical) {
            UnifiedZoomStrategy.LOGICAL_SINGLE_SESSION
        } else {
            UnifiedZoomStrategy.SEAMLESS_AUTO_HANDOFF
        }
        val currentUnified = _uiState.value.unifiedZoomRatio.coerceIn(range.start, range.endInclusive)
        val eqMm = UnifiedZoomCoordinator.computeEquivalentFocalMm(currentUnified, cameras, active)
        _uiState.update {
            it.copy(
                unifiedZoomMin = range.start,
                unifiedZoomMax = range.endInclusive,
                focalAnchors = anchors,
                equivalentFocalMm = eqMm,
                zoomStrategy = strategy,
            )
        }
    }

    private fun registerThermalListener() {
        val pm = appContext.getSystemService(PowerManager::class.java) ?: return
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            val throttled = status >= PowerManager.THERMAL_STATUS_MODERATE
            _uiState.update { it.copy(thermalThrottled = throttled) }
            if (throttled && settings.value.thermalThrottleGuard) {
                PLog.w(TAG, "Thermal status=$status -> throttling heavy preview tasks")
            }
        }
        thermalListener = listener
        runCatching { pm.addThermalStatusListener(listener) }
    }

    fun onViewfinderSurfaceTextureReady(surfaceTexture: SurfaceTexture) {
        currentSurfaceTexture = surfaceTexture
        cameraOpenRequested = true
        cameraController.setRawPreviewStream(RawPreviewStream.YUV)
        cameraController.openCamera(surfaceTexture)
    }

    fun onViewfinderSurfaceDestroyed() {
        currentSurfaceTexture = null
        cameraOpenRequested = false
        clearShutterBusy()
        cameraController.closeCamera()
    }

    fun onActivityResume() {
        val now = System.currentTimeMillis()
        if (lastPauseTimestampMs > 0L &&
            settings.value.autoResetFilterOnIdle &&
            (now - lastPauseTimestampMs) > IDLE_RESET_THRESHOLD_MS
        ) {
            // Axiom #1: cross-session idle returns safely to Original (no-filter)
            selectLut(null)
            _uiState.update {
                it.copy(
                    sessionColorLock = false,
                    nightStealthMode = false,
                    preserveWeirdLight = false,
                )
            }
        }
        currentSurfaceTexture?.let { st ->
            if (!cameraOpenRequested && !cameraState.value.isPreviewActive) {
                cameraOpenRequested = true
                cameraController.setRawPreviewStream(RawPreviewStream.YUV)
                cameraController.openCamera(st)
            }
        }
    }

    fun onActivityPause() {
        lastPauseTimestampMs = System.currentTimeMillis()
        cameraOpenRequested = false
        clearShutterBusy()
        cameraController.closeCamera()
    }

    fun setMode(mode: KameraMode) {
        _uiState.update { it.copy(mode = mode, directorHalfPressBorrowed = false) }
        val wantRaw = settings.value.saveDng || mode == KameraMode.DIRECTOR
        if (lastAppliedUseRaw != wantRaw) {
            lastAppliedUseRaw = wantRaw
            cameraController.setUseRaw(wantRaw)
        }
    }

    fun toggleNightStealth() {
        _uiState.update { it.copy(nightStealthMode = !it.nightStealthMode) }
    }

    fun toggleSessionColorLock() {
        _uiState.update { it.copy(sessionColorLock = !it.sessionColorLock) }
    }

    fun togglePreserveWeirdLight() {
        _uiState.update { it.copy(preserveWeirdLight = !it.preserveWeirdLight) }
    }

    fun selectLut(lutId: String?) {
        if (lutId == null) {
            _uiState.update { it.copy(activeLutId = null, activeLutConfig = null) }
            cameraController.setLutEnabled(false)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val config = lutManager.loadLut(lutId)
            _uiState.update { it.copy(activeLutId = if (config != null) lutId else null, activeLutConfig = config) }
            cameraController.setLutEnabled(config != null)
        }
    }

    /**
     * Unified continuous zoom API used by both pinch-to-zoom gestures and focal-length anchor taps.
     * Uses single-session Camera2 LOGICAL_MULTI_CAMERA when available/eligible, or performs seamless
     * automatic background sensor handoff without exposing disconnected "camera ID" switching.
     */
    fun setUnifiedZoom(requestedUnifiedZoom: Float, immediateSwitch: Boolean = false) {
        val state = cameraState.value
        val active = state.getCurrentCameraInfo()
        if (active?.lensType == LensType.FRONT) {
            val clamped = requestedUnifiedZoom.coerceIn(active.minZoom, active.maxZoom.coerceAtMost(4f))
            _uiState.update {
                it.copy(
                    unifiedZoomRatio = clamped,
                    equivalentFocalMm = UnifiedZoomCoordinator.computeEquivalentFocalMm(clamped, state.availableCameras, active),
                )
            }
            cameraController.setZoomRatio(clamped)
            return
        }

        val resolution = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = requestedUnifiedZoom,
            cameras = state.availableCameras,
            currentCamera = active,
            preferSingleLogicalSession = !settings.value.saveDng,
        ) ?: return

        val eqMm = UnifiedZoomCoordinator.computeEquivalentFocalMm(
            resolution.unifiedZoomRatio,
            state.availableCameras,
            resolution.targetCamera,
        )
        _uiState.update {
            it.copy(
                unifiedZoomRatio = resolution.unifiedZoomRatio,
                equivalentFocalMm = eqMm,
                zoomStrategy = resolution.strategy,
            )
        }

        if (!resolution.requiresCameraSwitch) {
            sensorHandoffJob?.cancel()
            cameraController.setZoomRatio(resolution.localZoomRatio)
            return
        }

        // Seamless automatic physical-sensor handoff (debounced during rapid pinch gestures)
        val st = currentSurfaceTexture ?: return
        sensorHandoffJob?.cancel()
        val performHandoff = {
            cameraController.switchToCameraId(resolution.targetCamera.cameraId)
            cameraController.setZoomRatio(resolution.localZoomRatio)
            cameraController.openCamera(st)
        }
        if (immediateSwitch) {
            performHandoff()
        } else {
            // While waiting for the 110ms pinch debounce, keep smooth digital zoom on the active sensor
            val activeIntrinsic = active?.intrinsicZoomRatio?.coerceAtLeast(0.1f) ?: 1f
            val interimLocal = (resolution.unifiedZoomRatio / activeIntrinsic)
                .coerceIn(active?.minZoom ?: 1f, active?.maxZoom ?: 4f)
            cameraController.setZoomRatio(interimLocal)
            sensorHandoffJob = viewModelScope.launch {
                delay(SENSOR_HANDOFF_DEBOUNCE_MS)
                performHandoff()
            }
        }
    }

    fun switchFrontBack() {
        sensorHandoffJob?.cancel()
        cameraController.switchCamera()
        _uiState.update { it.copy(unifiedZoomRatio = 1.0f) }
        currentSurfaceTexture?.let { st ->
            cameraController.openCamera(st)
        }
    }

    fun focusAt(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        cameraController.focusOnPoint(x, y, viewWidth, viewHeight)
    }

    /** Nubia Z70U physical two-stage shutter half-press (KEYCODE_FOCUS). */
    fun onPhysicalHalfPress(pressed: Boolean) {
        if (!settings.value.hardwareShutterAndVolumeKeys) return
        if (pressed) {
            val canBorrowDirector = _uiState.value.mode == KameraMode.SNAP &&
                settings.value.nubiaHalfPressDirectorBorrow
            _uiState.update { it.copy(directorHalfPressBorrowed = canBorrowDirector) }
            cameraController.focusOnNormalizedPoint(0.5f, 0.5f, FocusPointSource.MANUAL)
        } else {
            _uiState.update { it.copy(directorHalfPressBorrowed = false) }
        }
    }

    fun capturePhoto() {
        if (_uiState.value.isShutterBusy) return
        val currentId = cameraController.getCurrentCameraId()
        if (currentId.isBlank()) {
            _uiState.update { it.copy(lastStatusBanner = "相机尚未就绪") }
            return
        }

        _uiState.update { it.copy(isShutterBusy = true, lastStatusBanner = null) }

        // Safety watchdog #1: if Camera2Controller rejects or ignores the shutter request silently,
        // never allow the shutter button to freeze.
        shutterAcceptWatchdog?.cancel()
        shutterAcceptWatchdog = viewModelScope.launch {
            delay(SHUTTER_ACCEPT_TIMEOUT_MS)
            if (_uiState.value.isShutterBusy) {
                PLog.w(TAG, "Shutter capture was not accepted within ${SHUTTER_ACCEPT_TIMEOUT_MS}ms; unlocking UI")
                clearShutterBusy()
                _uiState.update { it.copy(lastStatusBanner = "相机正在对焦或切镜，请再试一次") }
            }
        }

        // Safety watchdog #2: hard ceiling in case HAL never fires onCaptureSequenceCompleted.
        shutterCompleteWatchdog?.cancel()
        shutterCompleteWatchdog = viewModelScope.launch {
            delay(SHUTTER_COMPLETE_TIMEOUT_MS)
            if (_uiState.value.isShutterBusy) {
                PLog.w(TAG, "Shutter capture timed out after ${SHUTTER_COMPLETE_TIMEOUT_MS}ms; unlocking UI")
                clearShutterBusy()
                _uiState.update { it.copy(lastStatusBanner = "快门超时，已自动恢复") }
            }
        }

        cameraController.capture(
            cameraId = currentId,
            rawTuningConfiguration = RawTuningConfiguration.bundled(appContext),
            photoCaptureOptions = PhotoCaptureOptions(),
            onAccepted = { shotId ->
                PLog.d(TAG, "Capture accepted: shotId=$shotId")
                shutterAcceptWatchdog?.cancel()
                shutterAcceptWatchdog = null
            },
        )
    }

    private fun clearShutterBusy() {
        shutterAcceptWatchdog?.cancel()
        shutterAcceptWatchdog = null
        shutterCompleteWatchdog?.cancel()
        shutterCompleteWatchdog = null
        _uiState.update { if (it.isShutterBusy) it.copy(isShutterBusy = false) else it }
    }

    private fun handleCapturedPhoto(photo: CapturedPhoto) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(pendingSaveCount = it.pendingSaveCount + 1) }
            val stem = ScopedMediaCaptureStore.newCaptureStem()
            var savedJpg: Uri? = null
            var savedDng: Uri? = null
            try {
                // Phase 1: Immediately persist raw/jpeg frames and CLOSE every SafeImage promptly
                // so Camera2 ImageReader buffers return to the HAL without stalling preview/shutter.
                for (frame in photo.frames) {
                    frame.image.use { safeImage ->
                        when (safeImage.format) {
                            ImageFormat.JPEG -> {
                                val buffer = safeImage.planes.firstOrNull()?.buffer ?: return@use
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                savedJpg = ScopedMediaCaptureStore.saveJpegBytesAtomically(
                                    context = appContext,
                                    stem = stem,
                                    jpegBytes = bytes,
                                )
                            }
                            ImageFormat.YUV_420_888 -> {
                                val bmp = YuvProcessor.processAndToBitmap(
                                    image = safeImage.image,
                                    aspectRatio = null,
                                    rotation = frame.captureInfo.orientation,
                                )
                                savedJpg = ScopedMediaCaptureStore.saveBitmapAsSrgbJpegAtomically(
                                    context = appContext,
                                    stem = stem,
                                    bitmap = bmp,
                                    quality = settings.value.jpgQuality,
                                )
                                bmp.recycle()
                            }
                            ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12 -> {
                                val chars = frame.characteristics
                                val result = frame.captureResult
                                if (chars != null && result != null) {
                                    val exifOrientation = exifOrientationFromDegrees(frame.captureInfo.orientation)
                                    savedDng = ScopedMediaCaptureStore.saveDngAtomically(appContext, stem) { out ->
                                        DngCreator(chars, result).use { creator ->
                                            creator.setOrientation(exifOrientation)
                                            if (safeImage.isPackedRaw) {
                                                // Packed RAW10/RAW12 must be unpacked to 16-bit RAW_SENSOR for DngCreator
                                                val unpackedPlane = safeImage.planes.first()
                                                val dup = unpackedPlane.buffer.duplicate().apply { rewind() }
                                                creator.writeByteBuffer(
                                                    out,
                                                    Size(safeImage.width, safeImage.height),
                                                    dup,
                                                    0L,
                                                )
                                            } else {
                                                creator.writeImage(out, safeImage.image)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Phase 2: All ImageReader leases are now released! If capture produced DNG only,
                // asynchronously develop the companion PBR Neutral sRGB JPG via Adobe DNG SDK.
                val dngUri = savedDng
                if (savedJpg == null && dngUri != null) {
                    val staged = ScopedMediaCaptureStore.stageDngToCache(appContext, dngUri)
                    if (staged != null) {
                        try {
                            val bmp = RawDemosaicProcessor.getInstance()
                                .developDngToBitmap(staged.absolutePath, RawRenderingEngine.PbrNeutral, 2048)
                            if (bmp != null) {
                                savedJpg = ScopedMediaCaptureStore.saveBitmapAsSrgbJpegAtomically(
                                    context = appContext,
                                    stem = stem,
                                    bitmap = bmp,
                                    quality = settings.value.jpgQuality,
                                )
                                bmp.recycle()
                            }
                        } finally {
                            staged.delete()
                        }
                    }
                }
            } catch (t: Throwable) {
                PLog.e(TAG, "Failed saving captured photo $stem", t)
            } finally {
                // Note: SafeImage.close() already invokes cameraController.onImageRelease().
                val label = buildString {
                    if (savedJpg != null && savedDng != null) append("已保存 JPG + DNG")
                    else if (savedJpg != null) append("已保存 JPG")
                    else if (savedDng != null) append("已保存 DNG")
                    else append("保存失败")
                }
                _uiState.update {
                    it.copy(
                        pendingSaveCount = (it.pendingSaveCount - 1).coerceAtLeast(0),
                        lastStatusBanner = label,
                    )
                }
                refreshStudioCaptures()
            }
        }
    }

    private fun exifOrientationFromDegrees(degrees: Int): Int = when (((degrees % 360) + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    fun refreshStudioCaptures() {
        viewModelScope.launch {
            val items = ScopedMediaCaptureStore.listOwnStackedCaptures(appContext)
            _uiState.update { it.copy(stackedCaptures = items) }
        }
    }

    fun addSharedIntakeUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _uiState.update { state ->
            state.copy(sharedIntakeUris = (uris + state.sharedIntakeUris).distinct())
        }
    }

    suspend fun developDngUriToBitmap(dngUri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val staged = ScopedMediaCaptureStore.stageDngToCache(appContext, dngUri) ?: return@withContext null
        try {
            RawDemosaicProcessor.getInstance()
                .developDngToBitmap(staged.absolutePath, RawRenderingEngine.PbrNeutral, 2048)
        } finally {
            staged.delete()
        }
    }

    suspend fun loadPreviewBitmap(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    fun applyOfflineScenePreset(preset: OfflineScenePreset) {
        updateSettings { current ->
            current.copy(
                activeScenePreset = preset,
                defaultMode = preset.defaultMode,
                saveDng = preset.saveDng,
            )
        }
        _uiState.update {
            it.copy(
                mode = preset.defaultMode,
                preserveWeirdLight = preset.preserveWeirdLight,
                nightStealthMode = preset.nightStealth,
            )
        }
    }

    fun updateSettings(transform: (KameraSettings) -> KameraSettings) {
        val previous = settings.value
        undoStack.addLast(previous)
        while (undoStack.size > 16) undoStack.removeFirst()
        _uiState.update { it.copy(canUndoSettings = undoStack.isNotEmpty()) }
        viewModelScope.launch {
            settingsRepository.update(transform)
        }
    }

    fun undoLastSettingChange() {
        val previous = undoStack.removeLastOrNull() ?: return
        _uiState.update { it.copy(canUndoSettings = undoStack.isNotEmpty()) }
        viewModelScope.launch {
            settingsRepository.update { previous }
        }
    }

    fun resetSettingsToStable() {
        val previous = settings.value
        undoStack.addLast(previous)
        _uiState.update { it.copy(canUndoSettings = undoStack.isNotEmpty()) }
        viewModelScope.launch {
            settingsRepository.resetToStableDefaults()
        }
    }

    override fun onCleared() {
        shutterAcceptWatchdog?.cancel()
        shutterCompleteWatchdog?.cancel()
        sensorHandoffJob?.cancel()
        thermalListener?.let { listener ->
            runCatching {
                appContext.getSystemService(PowerManager::class.java)?.removeThermalStatusListener(listener)
            }
        }
        shutterSound.release()
        cameraController.release()
        super.onCleared()
    }
}
