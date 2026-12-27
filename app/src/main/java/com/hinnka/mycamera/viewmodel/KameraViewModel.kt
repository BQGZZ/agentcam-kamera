package com.hinnka.mycamera.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.DngCreator
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hinnka.mycamera.camera.Camera2Controller
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.CapturedPhoto
import com.hinnka.mycamera.camera.PhotoCaptureOptions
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
    val isSaving: Boolean = false,
    val thermalThrottled: Boolean = false,
    val stackedCaptures: List<StackedCaptureItem> = emptyList(),
    val sharedIntakeUris: List<Uri> = emptyList(),
    val canUndoSettings: Boolean = false,
)

/**
 * Clean Milestone 0A ViewModel orchestrating Camera2Controller, LutManager,
 * V4 SettingsRepository, and zero-permission ScopedMediaCaptureStore.
 */
class KameraViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "KameraViewModel"
        private const val IDLE_RESET_THRESHOLD_MS = 10 * 60 * 1000L // 10 min cross-session reset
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
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    init {
        cameraController.initialize()
        cameraController.onPlayShutterSound = {
            val s = settings.value
            val stealth = _uiState.value.nightStealthMode
            if (s.shutterSoundAndHaptics) {
                if (!stealth) shutterSound.play()
                vibration.vibrate()
            }
        }
        cameraController.onPhotoCaptureReady = { photo ->
            handleCapturedPhoto(photo)
        }
        cameraController.onCameraError = { code, message, _ ->
            PLog.e(TAG, "Camera error ($code): $message")
            _uiState.update { it.copy(lastStatusBanner = message) }
        }

        viewModelScope.launch(Dispatchers.IO) {
            lutManager.initialize()
            val luts = lutManager.getAvailableLuts()
            _uiState.update { it.copy(availableLuts = luts) }
        }

        viewModelScope.launch {
            settings.collect { s ->
                cameraController.setUseRaw(s.saveDng)
            }
        }

        registerThermalListener()
        refreshStudioCaptures()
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
        cameraController.openCamera(surfaceTexture)
    }

    fun onViewfinderSurfaceDestroyed() {
        currentSurfaceTexture = null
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
            if (!cameraState.value.isPreviewActive) {
                cameraController.openCamera(st)
            }
        }
    }

    fun onActivityPause() {
        lastPauseTimestampMs = System.currentTimeMillis()
        cameraController.closeCamera()
    }

    fun setMode(mode: KameraMode) {
        _uiState.update { it.copy(mode = mode, directorHalfPressBorrowed = false) }
        cameraController.setUseRaw(settings.value.saveDng || mode == KameraMode.DIRECTOR)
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

    fun switchToCamera(camera: CameraInfo) {
        cameraController.switchToCameraId(camera.cameraId)
    }

    fun switchFrontBack() {
        cameraController.switchCamera()
    }

    fun setZoom(ratio: Float) {
        cameraController.setZoomRatio(ratio)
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
            cameraController.focusOnNormalizedPoint(0.5f, 0.5f, com.hinnka.mycamera.camera.FocusPointSource.MANUAL)
        } else {
            _uiState.update { it.copy(directorHalfPressBorrowed = false) }
        }
    }

    fun capturePhoto() {
        val currentId = cameraController.getCurrentCameraId()
        if (currentId.isBlank()) return
        _uiState.update { it.copy(isSaving = true, lastStatusBanner = null) }
        cameraController.capture(
            cameraId = currentId,
            rawTuningConfiguration = RawTuningConfiguration.bundled(appContext),
            photoCaptureOptions = PhotoCaptureOptions(),
        )
    }

    private fun handleCapturedPhoto(photo: CapturedPhoto) {
        viewModelScope.launch(Dispatchers.IO) {
            val stem = ScopedMediaCaptureStore.newCaptureStem()
            var savedJpg: Uri? = null
            var savedDng: Uri? = null
            try {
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
                                    val dngUri = ScopedMediaCaptureStore.saveDngAtomically(appContext, stem) { out ->
                                        DngCreator(chars, result).use { creator ->
                                            creator.writeImage(out, safeImage.image)
                                        }
                                    }
                                    savedDng = dngUri
                                    // If no JPG companion was produced, develop a clean sRGB preview via Adobe DNG SDK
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
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                PLog.e(TAG, "Failed saving captured photo $stem", t)
            } finally {
                cameraController.onImageRelease()
                val label = buildString {
                    if (savedJpg != null && savedDng != null) append("已保存 JPG + DNG")
                    else if (savedJpg != null) append("已保存 JPG")
                    else if (savedDng != null) append("已保存 DNG")
                    else append("保存失败")
                }
                _uiState.update { it.copy(isSaving = false, lastStatusBanner = label) }
                refreshStudioCaptures()
            }
        }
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
