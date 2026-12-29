package fam.agentcam.kamera.viewmodel

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Size
import fam.agentcam.kamera.utils.FlightRecorder
import fam.agentcam.kamera.utils.FlightRecorderCore
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fam.agentcam.kamera.camera.Camera2Controller
import fam.agentcam.kamera.camera.Camera2HardwareGateway
import fam.agentcam.kamera.camera.CameraState
import fam.agentcam.kamera.camera.CapturedPhoto
import fam.agentcam.kamera.camera.LensType
import fam.agentcam.kamera.camera.PhotoCaptureOptions
import fam.agentcam.kamera.camera.RawPreviewStream
import fam.agentcam.kamera.camera.UnifiedFocalAnchor
import fam.agentcam.kamera.camera.UnifiedZoomCoordinator
import fam.agentcam.kamera.camera.UnifiedZoomStrategy
import fam.agentcam.kamera.core.agent.AgentCameraSnapshot
import fam.agentcam.kamera.core.agent.AgentStateTransition
import fam.agentcam.kamera.core.agent.AgentTuneStateMachine
import fam.agentcam.kamera.core.agent.AgentTuneUiState
import fam.agentcam.kamera.core.agent.AmbientLightAnalyzer
import fam.agentcam.kamera.core.agent.DepthApertureAdvisor
import fam.agentcam.kamera.core.agent.DetectedFaceBox
import fam.agentcam.kamera.core.agent.FaceFrameQualityScorer
import fam.agentcam.kamera.core.agent.MotionSafeShutterAdvisor
import fam.agentcam.kamera.core.capture.AgentStudioDatabase
import fam.agentcam.kamera.core.capture.CaptureEntity
import fam.agentcam.kamera.core.capture.CaptureExifMetadata
import fam.agentcam.kamera.core.capture.CapturePersistService
import fam.agentcam.kamera.core.capture.EditVersionEntity
import fam.agentcam.kamera.core.capture.EditVersionKind
import fam.agentcam.kamera.core.capture.HardwareCameraReadout
import fam.agentcam.kamera.core.capture.KameraFlashMode
import fam.agentcam.kamera.core.capture.KameraTimerMode
import fam.agentcam.kamera.core.capture.ReliableCapturePipeline
import fam.agentcam.kamera.core.capture.ScopedMediaCaptureStore
import fam.agentcam.kamera.core.capture.SessionEntity
import fam.agentcam.kamera.core.capture.StackedCaptureItem
import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.color.CuratedLookCatalog
import fam.agentcam.kamera.core.color.LiveColorPipelineProcessor
import fam.agentcam.kamera.core.color.LiveColorPipelineState
import fam.agentcam.kamera.core.color.LookDescriptor
import fam.agentcam.kamera.core.color.TrilinearLutTable
import fam.agentcam.kamera.core.plugin.PluginPackParser
import fam.agentcam.kamera.core.settings.HardwareProfile
import fam.agentcam.kamera.core.settings.HardwareProfileSlot
import fam.agentcam.kamera.core.settings.KameraMode
import fam.agentcam.kamera.core.settings.KameraSettings
import fam.agentcam.kamera.core.settings.KameraSettingsRepository
import fam.agentcam.kamera.data.RawTuningConfiguration
import fam.agentcam.kamera.lut.LutConfig
import fam.agentcam.kamera.lut.LutManager
import fam.agentcam.kamera.ml.BlazeFaceDetector
import fam.agentcam.kamera.ml.DepthModel
import fam.agentcam.kamera.ml.DepthModelDownloadState
import fam.agentcam.kamera.ml.DepthModelManager
import fam.agentcam.kamera.ml.DepthOutputType
import fam.agentcam.kamera.ml.SharedDepthEstimator
import fam.agentcam.kamera.raw.OpticalLensGeometry
import fam.agentcam.kamera.raw.RawDemosaicProcessor
import fam.agentcam.kamera.raw.RawRenderingEngine
import fam.agentcam.kamera.ui.camera.GridLookCellConfig
import fam.agentcam.kamera.utils.LocationManager
import fam.agentcam.kamera.utils.PLog
import fam.agentcam.kamera.utils.ShutterSoundPlayer
import fam.agentcam.kamera.utils.VibrationHelper
import fam.agentcam.kamera.utils.YuvProcessor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

data class KameraUiState(
    val mode: KameraMode = KameraMode.SNAP,
    val readout: HardwareCameraReadout = HardwareCameraReadout(),
    // Quick drawer ("快捷") 5 states
    val flashMode: KameraFlashMode = KameraFlashMode.OFF,
    val timerMode: KameraTimerMode = KameraTimerMode.OFF,
    val countdownRemainingSec: Int = 0,
    val nightStealthMode: Boolean = false,
    val sessionColorLock: Boolean = false,
    val preserveWeirdLight: Boolean = false,
    // Hardware profiles (shared across Snap & Pro; never bind LUT)
    val profiles: List<HardwareProfile> = HardwareProfile.BUILT_INS,
    val activeProfileId: String = HardwareProfileSlot.DEFAULT.id,
    // Curated Look & Color Recipe state
    val allLooks: List<LookDescriptor> = emptyList(),
    val mainStripLooks: List<LookDescriptor> = emptyList(),
    val activeLookId: String? = null,
    val activeLutConfig: LutConfig? = null,
    val activeRecipe: ColorRecipe? = null,
    val lookIntensity: Float = 1f,
    val livePipelineState: LiveColorPipelineState = LiveColorPipelineState(),
    val liveGridActive: Boolean = false,
    val liveGridCells: List<GridLookCellConfig> = emptyList(),
    val liveGridTitles: List<String> = emptyList(),
    val liveGridLookIds: List<String?> = emptyList(),
    val focusPeakingEnabled: Boolean = false,
    // On-device Intelligence (L1 + L2a + L2b) & One-Shot Agent State Machine
    val agentState: AgentTuneUiState = AgentTuneUiState(),
    val isAgentTuningBusy: Boolean = false,
    val liveHistogramBins: FloatArray = FloatArray(0),
    val detectedFaces: List<DetectedFaceBox> = emptyList(),
    val weirdLightMoodLabel: String? = null,
    val isDepthModelReady: Boolean = false,
    val importedDepthModels: List<DepthModel.Imported> = emptyList(),
    // Capture & Studio state
    val lastStatusBanner: String? = null,
    val isShutterBusy: Boolean = false,
    val pendingSaveCount: Int = 0,
    val thermalThrottled: Boolean = false,
    val studioSessions: List<SessionEntity> = emptyList(),
    val stackedCaptures: List<StackedCaptureItem> = emptyList(),
    val sharedIntakeUris: List<Uri> = emptyList(),
    val canUndoSettings: Boolean = false,
    // Unified continuous rear zoom state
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
 * Milestone 0B + 0.2.0 ViewModel orchestrating:
 *  - Camera2HardwareGateway & UnifiedZoomCoordinator
 *  - LiveColorPipelineHook, CuratedLookCatalog, 2x3 Live GPU Grid & Custom ColorRecipes
 *  - L1 (Gyro safe shutter, OKLab ambient/weird light, 64-bin histogram, real AWB lock)
 *  - L2a (BlazeFace live eye AF + Studio sharpest open-eye ranking)
 *  - L2b (Depth-Anything-3-Small debug-bundled / release-SAF + Z70U 35mm variable aperture)
 *  - AgentTuneStateMachine (One-Shot Full-Capability Auto-Tune + Dual-State Reversible Anchor S0↔S1↔S2)
 *  - ReliableCapturePipeline (Staging + shortService + WorkManager + MediaStore IS_PENDING + agent_studio.db)
 */
class KameraViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "KameraViewModel"
        private const val SHUTTER_ACCEPT_TIMEOUT_MS = 1500L
        private const val SHUTTER_COMPLETE_TIMEOUT_MS = 8000L
        private const val SENSOR_HANDOFF_DEBOUNCE_MS = 110L
        private const val LIVE_ANALYSIS_INTERVAL_MS = 500L
    }

    private val appContext = application.applicationContext
    val cameraController = Camera2Controller(appContext)
    val hardwareGateway = Camera2HardwareGateway(cameraController)

    private val settingsRepository = KameraSettingsRepository(appContext)
    private val lutManager = LutManager(appContext)
    private val capturePipeline = ReliableCapturePipeline(appContext)
    private val studioDao = AgentStudioDatabase.getInstance(appContext).studioDao()
    private val locationManager = LocationManager(appContext)
    private val shutterSound = ShutterSoundPlayer(appContext)
    private val vibration = VibrationHelper(appContext)

    // Dedicated single thread for BlazeFace TFLite interpreter (not thread-safe)
    private val blazeFaceDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KameraBlazeFace").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private var blazeFaceDetector: BlazeFaceDetector? = null

    val cameraState: StateFlow<CameraState> = cameraController.state
    val settings: StateFlow<KameraSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = KameraSettings.STABLE_DEFAULT,
    )

    private val _uiState = MutableStateFlow(KameraUiState())
    val uiState: StateFlow<KameraUiState> = _uiState.asStateFlow()

    private val undoStack = ArrayDeque<KameraSettings>()
    private var currentSurfaceTexture: SurfaceTexture? = null
    private var analysisFrameRequester: (((Bitmap) -> Unit) -> Unit)? = null
    private var cameraOpenRequested: Boolean = false
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var lastAppliedUseRaw: Boolean? = null
    private var lastAppliedUwOpticalFix: Boolean? = null
    private var coldStartLookRestored = false
    private val lutsInitialized = MutableStateFlow(false)
    private var pendingProfileAfterSwitch: Pair<String, HardwareProfile>? = null

    private var shutterAcceptWatchdog: Job? = null
    private var shutterCompleteWatchdog: Job? = null
    private var sensorHandoffJob: Job? = null
    private var timerCountdownJob: Job? = null
    private var agentCollapseJob: Job? = null
    private var liveAnalysisJob: Job? = null
    private var bannerClearJob: Job? = null

    // Live gyroscope readings for L1 MotionSafeShutterAdvisor
    @Volatile private var gyroX = 0f
    @Volatile private var gyroY = 0f
    @Volatile private var gyroZ = 0f
    private var gyroRegistered = false
    private val gyroListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type == Sensor.TYPE_GYROSCOPE && event.values.size >= 3) {
                gyroX = event.values[0]
                gyroY = event.values[1]
                gyroZ = event.values[2]
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    init {
        hardwareGateway.initialize()
        val initialUseRaw = settings.value.saveDng
        lastAppliedUseRaw = initialUseRaw
        hardwareGateway.setUseRaw(initialUseRaw, reconfigureIfNeeded = false)
        val initialUwFix = settings.value.ultraWideOpticalFixEnabled
        lastAppliedUwOpticalFix = initialUwFix
        cameraController.setUltraWideOpticalFixEnabled(initialUwFix)

        cameraController.onPlayShutterSound = {
            val s = settings.value
            val stealth = _uiState.value.nightStealthMode
            if (s.shutterSoundAndHaptics) {
                if (!stealth) shutterSound.play()
                vibration.vibrate()
            }
        }
        cameraController.onPhotoCaptureCompleted = { _, _ -> clearShutterBusy() }
        cameraController.onPhotoCaptureFailed = { shotId ->
            PLog.e(TAG, "Photo capture failed: shotId=$shotId")
            FlightRecorder.onCaptureFailed(shotId, "controller_capture_failed")
            clearShutterBusy()
            showBanner("拍摄未完成，请重试")
        }
        cameraController.onPhotoCaptureReady = { photo ->
            FlightRecorder.onShotDelivered(
                shotId = photo.id,
                isZslHit = photo.rawZslAnchorTimestampNs != null,
                frameCount = photo.frames.size,
            )
            clearShutterBusy()
            handleCapturedPhoto(photo)
        }
        cameraController.onCameraError = { code, message, _ ->
            PLog.e(TAG, "Camera error ($code): $message")
            FlightRecorder.onCameraError(cameraController.getCurrentCameraId(), code, message)
            clearShutterBusy()
            showBanner(message)
        }

        // Load curated LUT catalog + unpack Debug DA3-Small model if bundled
        viewModelScope.launch(Dispatchers.IO) {
            lutManager.initialize()
            rebuildLookCatalog(settings.value)
            lutsInitialized.value = true
            val debugInstalled = DepthModelManager.ensureBundledDebugModelInstalled(appContext)
            if (debugInstalled) {
                PLog.i(TAG, "Debug bundled Depth-Anything-3-Small ready")
            }
        }

        // Observe depth model availability (built-in debug OR imported release SAF model)
        viewModelScope.launch {
            DepthModelManager.observe(appContext).collect { st ->
                val ready = st is DepthModelDownloadState.Ready || _uiState.value.importedDepthModels.isNotEmpty()
                _uiState.update { it.copy(isDepthModelReady = ready) }
            }
        }
        viewModelScope.launch {
            DepthModelManager.observeImported(appContext).collect { imported ->
                val ready = DepthModelManager.isInstalled(appContext) || imported.isNotEmpty()
                _uiState.update { it.copy(importedDepthModels = imported, isDepthModelReady = ready) }
            }
        }

        // Observe Studio sessions from standalone Room v1 agent_studio.db
        viewModelScope.launch {
            studioDao.observeSessions().collect { sessions ->
                _uiState.update { it.copy(studioSessions = sessions) }
            }
        }

        // Observe V4 Settings (wait for real DataStore emission + LUT init before cold-start restore)
        viewModelScope.launch {
            settingsRepository.settings
                .combine(lutsInitialized) { s, ready -> s to ready }
                .collect { (s, ready) ->
                    val wantRaw = s.saveDng
                    if (lastAppliedUseRaw != wantRaw) {
                        lastAppliedUseRaw = wantRaw
                        hardwareGateway.setUseRaw(wantRaw)
                    }
                    val wantUwFix = s.ultraWideOpticalFixEnabled
                    if (lastAppliedUwOpticalFix != wantUwFix) {
                        lastAppliedUwOpticalFix = wantUwFix
                        cameraController.setUltraWideOpticalFixEnabled(wantUwFix)
                    }
                    val profiles = HardwareProfile.allProfiles(s.customC1, s.customC2)
                    _uiState.update {
                        it.copy(
                            profiles = profiles,
                            activeProfileId = s.activeProfileId,
                        )
                    }
                    rebuildLookCatalog(s)
                    syncGpsUpdates(s.recordGpsLocation)

                    if (ready && !coldStartLookRestored) {
                        coldStartLookRestored = true
                        applyColdStartIdleRule(s)
                    }
                }
        }

        // Observe Camera2 state -> immutable HardwareCameraReadout + UnifiedZoom + pending profile
        viewModelScope.launch {
            cameraState.collect { camState ->
                val readout = hardwareGateway.toReadout(camState)
                _uiState.update { it.copy(readout = readout) }
                refreshUnifiedZoomMetadata(camState)
                val pending = pendingProfileAfterSwitch
                if (pending != null &&
                    camState.currentCameraId == pending.first &&
                    camState.isPreviewActive
                ) {
                    pendingProfileAfterSwitch = null
                    hardwareGateway.applyHardwareProfileBounds(pending.second)
                }
            }
        }

        registerThermalListener()
        refreshStudioCaptures()
    }

    private fun applyColdStartIdleRule(s: KameraSettings) {
        val now = System.currentTimeMillis()
        val elapsed = if (s.lastSessionPauseMs > 0L) now - s.lastSessionPauseMs else 0L
        if (s.autoResetFilterOnIdle && s.lastSessionPauseMs > 0L && elapsed >= KameraSettings.IDLE_RESET_THRESHOLD_MS) {
            selectLook(null)
            _uiState.update { it.copy(mode = s.defaultMode) }
        } else {
            _uiState.update { it.copy(mode = s.defaultMode) }
            if (s.lastActiveLookId != null) {
                selectLook(s.lastActiveLookId, s.lastActiveLookIntensity / 100f)
            }
        }
    }

    private fun rebuildLookCatalog(s: KameraSettings) {
        val builtInPairs = lutManager.getAvailableLuts().map { it.id to it.getName() }
        val customRecipes = ColorRecipe.listFromJson(s.customRecipesJson)
        val catalog = CuratedLookCatalog.buildCatalog(builtInPairs, customRecipes)
        val main5 = CuratedLookCatalog.resolveMainStripLooks(catalog, s.pinnedMainLookIds, 5)
        _uiState.update { it.copy(allLooks = catalog, mainStripLooks = main5) }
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
        val strategy = if (!settings.value.saveDng && logicalCapable) {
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
        }
        thermalListener = listener
        runCatching { pm.addThermalStatusListener(listener) }
    }

    private fun registerGyro(enable: Boolean) {
        val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        if (enable && !gyroRegistered) {
            val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
            gyroRegistered = sm.registerListener(gyroListener, gyro, SensorManager.SENSOR_DELAY_UI)
        } else if (!enable && gyroRegistered) {
            sm.unregisterListener(gyroListener)
            gyroRegistered = false
        }
    }

    private fun syncGpsUpdates(enabled: Boolean) {
        if (enabled) {
            locationManager.startUpdates()
            locationManager.getCurrentLocation()?.let { loc ->
                hardwareGateway.setLocation(loc.latitude, loc.longitude)
            }
        } else {
            locationManager.stopUpdates()
            hardwareGateway.setLocation(null, null)
        }
    }

    fun bindAnalysisFrameRequester(requester: (((Bitmap) -> Unit) -> Unit)?) {
        analysisFrameRequester = requester
    }

    fun onViewfinderSurfaceTextureReady(surfaceTexture: SurfaceTexture) {
        currentSurfaceTexture = surfaceTexture
        cameraOpenRequested = true
        hardwareGateway.openCamera(surfaceTexture)
        startPeriodicLiveAnalysisLoop()
    }

    fun onViewfinderSurfaceDestroyed() {
        currentSurfaceTexture = null
        cameraOpenRequested = false
        stopPeriodicLiveAnalysisLoop()
        clearShutterBusy()
        hardwareGateway.closeCamera()
    }

    fun onActivityResume() {
        registerGyro(true)
        if (settings.value.recordGpsLocation) syncGpsUpdates(true)
        val s = settings.value
        val now = System.currentTimeMillis()
        if (s.autoResetFilterOnIdle &&
            s.lastSessionPauseMs > 0L &&
            (now - s.lastSessionPauseMs) >= KameraSettings.IDLE_RESET_THRESHOLD_MS
        ) {
            selectLook(null)
            setSessionColorLock(false)
            _uiState.update {
                it.copy(
                    nightStealthMode = false,
                    preserveWeirdLight = false,
                    agentState = AgentTuneStateMachine.onReset(),
                )
            }
            pushLivePipelineState()
        }
        currentSurfaceTexture?.let { st ->
            if (!cameraOpenRequested && !cameraState.value.isPreviewActive) {
                cameraOpenRequested = true
                hardwareGateway.openCamera(st)
            }
        }
        startPeriodicLiveAnalysisLoop()
    }

    fun onActivityPause() {
        registerGyro(false)
        locationManager.stopUpdates()
        stopPeriodicLiveAnalysisLoop()
        cancelTimerCountdown()
        cameraOpenRequested = false
        clearShutterBusy()
        hardwareGateway.closeCamera()
        val pausedAt = System.currentTimeMillis()
        val lookId = _uiState.value.activeLookId
        val lookInt = (_uiState.value.lookIntensity * 100f).roundToInt().coerceIn(0, 100)
        viewModelScope.launch {
            settingsRepository.update {
                it.copy(
                    lastSessionPauseMs = pausedAt,
                    lastActiveLookId = lookId,
                    lastActiveLookIntensity = lookInt,
                )
            }
        }
    }

    /**
     * Low-heat throttled background analysis loop (~2Hz):
     * - Only runs when preview is active and not thermally throttled.
     * - Updates Pro-mode 64-bin luminance histogram, OKLab weird-light badge, and subtle BlazeFace box.
     */
    private fun startPeriodicLiveAnalysisLoop() {
        if (liveAnalysisJob?.isActive == true) return
        liveAnalysisJob = viewModelScope.launch(Dispatchers.Default) {
            while (true) {
                delay(LIVE_ANALYSIS_INTERVAL_MS)
                val ui = _uiState.value
                val thermalPaused = settings.value.thermalThrottleGuard && ui.thermalThrottled
                if (!ui.readout.isPreviewActive || thermalPaused || ui.liveGridActive) continue
                val needHistogram = ui.mode == KameraMode.PRO && settings.value.showProHistogram
                val frame = grabLowResFrame(320L) ?: continue
                try {
                    val pixels = IntArray(frame.width * frame.height)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    val scene = AmbientLightAnalyzer.analyzeRgbaSamples(pixels, ui.readout.exposureCompStep)
                    val faces = detectFacesOnBitmap(frame)
                    _uiState.update { cur ->
                        cur.copy(
                            liveHistogramBins = if (needHistogram) scene.histogramBins else FloatArray(0),
                            detectedFaces = faces,
                            weirdLightMoodLabel = if (scene.ambientFingerprint.isWeirdLight) {
                                scene.ambientFingerprint.mood.labelZh
                            } else null,
                            livePipelineState = cur.livePipelineState.copy(
                                softAttenuation = if (cur.preserveWeirdLight) {
                                    scene.ambientFingerprint.suggestedSoftAttenuation
                                } else {
                                    scene.ambientFingerprint.suggestedSoftAttenuation * 0.5f
                                }
                            ),
                        )
                    }
                } catch (t: Throwable) {
                    PLog.w(TAG, "Live analysis tick skipped", t)
                } finally {
                    frame.recycle()
                }
            }
        }
    }

    private fun stopPeriodicLiveAnalysisLoop() {
        liveAnalysisJob?.cancel()
        liveAnalysisJob = null
    }

    private suspend fun grabLowResFrame(timeoutMs: Long): Bitmap? {
        val req = analysisFrameRequester ?: return null
        val deferred = CompletableDeferred<Bitmap>()
        req { bmp ->
            if (!deferred.complete(bmp)) bmp.recycle()
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private suspend fun detectFacesOnBitmap(bitmap: Bitmap): List<DetectedFaceBox> =
        withContext(blazeFaceDispatcher) {
            runCatching {
                val detector = blazeFaceDetector ?: BlazeFaceDetector(appContext, minScore = 0.55f).also {
                    blazeFaceDetector = it
                }
                detector.detect(bitmap).map { d ->
                    DetectedFaceBox(
                        left = d.box.left,
                        top = d.box.top,
                        right = d.box.right,
                        bottom = d.box.bottom,
                        confidence = d.score,
                        rightEyeX = d.keypoints.getOrNull(0),
                        rightEyeY = d.keypoints.getOrNull(1),
                        leftEyeX = d.keypoints.getOrNull(2),
                        leftEyeY = d.keypoints.getOrNull(3),
                    )
                }
            }.getOrDefault(emptyList())
        }

    // ==================== MODES, QUICK DRAWER ("快捷") & HARDWARE PROFILES ====================

    fun setMode(mode: KameraMode) {
        val prev = _uiState.value.mode
        if (prev != mode) {
            FlightRecorder.recordUiAction(
                action = "mode_switch",
                mode = mode.name,
                cameraId = cameraState.value.currentCameraId,
                fromValue = prev.name,
                toValue = mode.name,
            )
        }
        _uiState.update {
            it.copy(
                mode = mode,
                focusPeakingEnabled = if (mode == KameraMode.SNAP) false else it.focusPeakingEnabled,
            )
        }
        pushLivePipelineState()
    }

    fun cycleFlashMode() {
        if (_uiState.value.nightStealthMode) {
            showBanner("暗屏静音已开启，已自动禁用闪光灯")
            return
        }
        if (!_uiState.value.readout.hasFlashUnit) return
        val next = _uiState.value.flashMode.next()
        hardwareGateway.setFlashMode(next)
        _uiState.update { it.copy(flashMode = next) }
        showBanner("闪光灯：${next.labelZh}")
    }

    fun cycleTimerMode() {
        cancelTimerCountdown()
        val next = _uiState.value.timerMode.next()
        _uiState.update { it.copy(timerMode = next) }
        showBanner("定时自拍：${next.labelZh}")
    }

    fun toggleNightStealth() {
        val next = !_uiState.value.nightStealthMode
        if (next && _uiState.value.flashMode != KameraFlashMode.OFF) {
            hardwareGateway.setFlashMode(KameraFlashMode.OFF)
        }
        _uiState.update {
            it.copy(
                nightStealthMode = next,
                flashMode = if (next) KameraFlashMode.OFF else it.flashMode,
            )
        }
        showBanner(if (next) "已开启暗屏静音（自动禁闪）" else "已关闭暗屏静音")
    }

    fun toggleSessionColorLock() {
        setSessionColorLock(!_uiState.value.sessionColorLock)
    }

    private fun setSessionColorLock(locked: Boolean) {
        hardwareGateway.setPhotoAwbLock(locked)
        _uiState.update { it.copy(sessionColorLock = locked) }
        showBanner(if (locked) "已锁定当前白平衡（连拍锁色）" else "已恢复自动白平衡")
    }

    fun togglePreserveWeirdLight() {
        val next = !_uiState.value.preserveWeirdLight
        _uiState.update { it.copy(preserveWeirdLight = next) }
        pushLivePipelineState()
        notifyUserManualTweak()
    }

    /**
     * Applies a top-bar HardwareProfile (默认 / 街头35mm / 暗夜低噪 / 人像浅景深 / C1 / C2).
     * Strictly binds focal length & exposure bounds ONLY — never modifies LUT/recipes.
     */
    fun selectHardwareProfile(profile: HardwareProfile) {
        if (profile.isUserSlot && !profile.isPopulated) {
            saveCurrentSetupToProfileSlot(profile)
            return
        }
        var switchingToCameraId: String? = null
        profile.targetUnifiedZoom?.let { targetZoom ->
            val st = cameraState.value
            val active = st.getCurrentCameraInfo()
            if (active?.lensType != LensType.FRONT) {
                val res = UnifiedZoomCoordinator.resolveTarget(
                    requestedUnifiedZoom = targetZoom,
                    cameras = st.availableCameras,
                    currentCamera = active,
                    preferSingleLogicalSession = !settings.value.saveDng,
                )
                if (res != null && res.requiresCameraSwitch) {
                    switchingToCameraId = res.targetCamera.cameraId
                }
            }
            setUnifiedZoom(targetZoom, immediateSwitch = true)
        }
        val targetId = switchingToCameraId
        if (targetId != null) {
            pendingProfileAfterSwitch = targetId to profile
        } else {
            pendingProfileAfterSwitch = null
            hardwareGateway.applyHardwareProfileBounds(profile)
        }
        _uiState.update { it.copy(activeProfileId = profile.id) }
        viewModelScope.launch {
            settingsRepository.update { it.copy(activeProfileId = profile.id) }
        }
        showBanner("档位：${profile.labelZh}（滤镜保持独立）")
    }

    fun saveCurrentSetupToProfileSlot(slotProfile: HardwareProfile) {
        val slot = HardwareProfileSlot.entries.firstOrNull { it.id == slotProfile.id && it.isUserWritable } ?: return
        val r = _uiState.value.readout
        val saved = HardwareProfile(
            id = slot.id,
            labelZh = slot.labelZh,
            subtitleZh = buildString {
                append(_uiState.value.equivalentFocalMm?.let { "${it}mm" } ?: "%.1fx".format(_uiState.value.unifiedZoomRatio))
                if (r.currentAperture > 0f) append(" · f/${"%.2f".format(r.currentAperture).trimEnd('0').trimEnd('.')}")
                if (!r.isIsoAuto) append(" · ISO${r.iso}")
            },
            isUserSlot = true,
            isPopulated = true,
            targetUnifiedZoom = _uiState.value.unifiedZoomRatio,
            targetAperture = if (!r.isApertureAuto && r.currentAperture > 0f) r.currentAperture else null,
            shutterFloorNs = null,
            exposureBiasEv = r.exposureCompensation * r.exposureCompStep,
            manualIso = if (!r.isIsoAuto) r.iso else null,
            manualShutterNs = if (!r.isShutterAuto && r.shutterSpeedNs > 0L) r.shutterSpeedNs else null,
            manualWbKelvin = if (!r.isAwbAuto) r.awbKelvin else null,
        )
        viewModelScope.launch {
            settingsRepository.update { cur ->
                when (slot) {
                    HardwareProfileSlot.C1 -> cur.copy(customC1 = saved, activeProfileId = slot.id)
                    HardwareProfileSlot.C2 -> cur.copy(customC2 = saved, activeProfileId = slot.id)
                    else -> cur
                }
            }
        }
        showBanner("已保存当前硬件参数到 ${slot.labelZh}")
    }

    // ==================== PRO 6-DIAL MANUAL HARDWARE CONTROLS ====================

    fun setManualEv(steps: Int) {
        FlightRecorder.recordUiAction(
            action = "manual_ev",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = steps.toString(),
            coalesceWindowMs = FlightRecorderCore.SLIDER_COALESCE_WINDOW_MS,
        )
        hardwareGateway.setExposureCompensation(steps)
        notifyUserManualTweak()
    }

    fun setManualIsoAuto() {
        FlightRecorder.recordUiAction("manual_iso", _uiState.value.mode.name, cameraState.value.currentCameraId, toValue = "AUTO")
        hardwareGateway.setIsoAuto(true)
        notifyUserManualTweak()
    }

    fun setManualIso(iso: Int) {
        FlightRecorder.recordUiAction(
            action = "manual_iso",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = iso.toString(),
            coalesceWindowMs = FlightRecorderCore.SLIDER_COALESCE_WINDOW_MS,
        )
        hardwareGateway.setIso(iso)
        notifyUserManualTweak()
    }

    fun setManualShutterAuto() {
        FlightRecorder.recordUiAction("manual_shutter", _uiState.value.mode.name, cameraState.value.currentCameraId, toValue = "AUTO")
        hardwareGateway.setShutterSpeedAuto(true)
        notifyUserManualTweak()
    }

    fun setManualShutterNs(ns: Long) {
        FlightRecorder.recordUiAction(
            action = "manual_shutter",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = "${ns}ns",
            coalesceWindowMs = FlightRecorderCore.SLIDER_COALESCE_WINDOW_MS,
        )
        hardwareGateway.setShutterSpeed(ns)
        notifyUserManualTweak()
    }

    fun setManualWbAuto() {
        FlightRecorder.recordUiAction("manual_wb", _uiState.value.mode.name, cameraState.value.currentCameraId, toValue = "AUTO")
        hardwareGateway.setAwbAuto()
        notifyUserManualTweak()
    }

    fun setManualWbKelvin(kelvin: Int) {
        FlightRecorder.recordUiAction(
            action = "manual_wb",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = "${kelvin}K",
            coalesceWindowMs = FlightRecorderCore.SLIDER_COALESCE_WINDOW_MS,
        )
        hardwareGateway.setAwbKelvin(kelvin)
        notifyUserManualTweak()
    }

    fun setManualApertureAuto() {
        FlightRecorder.recordUiAction("manual_aperture", _uiState.value.mode.name, cameraState.value.currentCameraId, toValue = "AUTO")
        hardwareGateway.setPhysicalApertureAuto(true)
        notifyUserManualTweak()
    }

    fun setManualAperture(aperture: Float) {
        FlightRecorder.recordUiAction(
            action = "manual_aperture",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = "f/${"%.2f".format(aperture)}",
        )
        hardwareGateway.setPhysicalAperture(aperture)
        notifyUserManualTweak()
    }

    fun setManualAutoFocus() {
        FlightRecorder.recordUiAction("manual_focus", _uiState.value.mode.name, cameraState.value.currentCameraId, toValue = "AF")
        hardwareGateway.setAutoFocus(true)
        notifyUserManualTweak()
    }

    fun setManualFocusDistance(distance: Float) {
        FlightRecorder.recordUiAction(
            action = "manual_focus",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = "${"%.2f".format(distance)}D",
            coalesceWindowMs = FlightRecorderCore.SLIDER_COALESCE_WINDOW_MS,
        )
        hardwareGateway.setFocusDistance(distance)
        notifyUserManualTweak()
    }

    fun toggleFocusPeaking() {
        val next = !_uiState.value.focusPeakingEnabled
        FlightRecorder.recordUiAction(
            action = "toggle_peaking",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            toValue = next.toString(),
        )
        _uiState.update { it.copy(focusPeakingEnabled = next) }
        pushLivePipelineState()
    }

    // ==================== ONE-SHOT AGENT AUTO-TUNE & DUAL-STATE REVERT (S0↔S1↔S2) ====================

    /** Nubia Z70U physical two-stage shutter half-press (KEYCODE_FOCUS). */
    fun onPhysicalHalfPress(pressed: Boolean) {
        if (!settings.value.hardwareShutterAndVolumeKeys || !pressed) return
        if (!settings.value.halfPressAgentTuneEnabled) {
            hardwareGateway.focusOnNormalizedPoint(0.5f, 0.5f)
            return
        }
        // Check hardware-physics anti-overwrite guard FIRST:
        // If S1 or S2 is already active, pressing the two-stage shutter to capture ONLY focuses,
        // never overwriting the user's manual tweaks!
        val phase = _uiState.value.agentState.phase
        if (phase == fam.agentcam.kamera.core.agent.AgentTunePhase.TUNED_CLEAN ||
            phase == fam.agentcam.kamera.core.agent.AgentTunePhase.USER_MODIFIED
        ) {
            hardwareGateway.focusOnNormalizedPoint(0.5f, 0.5f)
            return
        }
        triggerOneShotAgentTune(fromPhysicalHalfPress = true)
    }

    /** Manual One-Shot Full-Capability Auto-Tune (L1 + L2a BlazeFace + L2b DA3-Small + Z70U Aperture). */
    fun triggerOneShotAgentTune(fromPhysicalHalfPress: Boolean = false) {
        if (_uiState.value.isAgentTuningBusy) return
        val currentAgent = _uiState.value.agentState
        if (fromPhysicalHalfPress &&
            (currentAgent.phase == fam.agentcam.kamera.core.agent.AgentTunePhase.TUNED_CLEAN ||
                currentAgent.phase == fam.agentcam.kamera.core.agent.AgentTunePhase.USER_MODIFIED)
        ) {
            return
        }

        val r = _uiState.value.readout
        val baselineS0 = AgentCameraSnapshot(
            exposureCompensationSteps = r.exposureCompensation,
            isIsoAuto = r.isIsoAuto,
            iso = r.iso,
            isShutterAuto = r.isShutterAuto,
            shutterSpeedNs = r.shutterSpeedNs,
            minShutterFloorNs = 0L,
            isApertureAuto = r.isApertureAuto,
            physicalAperture = if (r.currentAperture > 0f) r.currentAperture else null,
            preserveWeirdLight = _uiState.value.preserveWeirdLight,
            awbKelvin = if (!r.isAwbAuto) r.awbKelvin else null,
        )

        _uiState.update { it.copy(isAgentTuningBusy = true) }
        viewModelScope.launch(Dispatchers.Default) {
            val frame = grabLowResFrame(550L)
            try {
                val cues = mutableListOf<String>()
                var targetEv = baselineS0.exposureCompensationSteps
                var targetMinShutter = 0L
                var targetAperture = baselineS0.physicalAperture
                var targetApertureAuto = baselineS0.isApertureAuto
                var targetFocusX: Float? = null
                var targetFocusY: Float? = null
                var targetWeirdLight = baselineS0.preserveWeirdLight

                // 1. L1 Motion-Safe Shutter Reflex (gyro + equivalent focal length)
                val focalMm = _uiState.value.equivalentFocalMm ?: 35
                val shutterAdvice = MotionSafeShutterAdvisor.evaluate(
                    gyroX = gyroX,
                    gyroY = gyroY,
                    gyroZ = gyroZ,
                    equivalentFocalMm = focalMm,
                    currentShutterNs = r.shutterSpeedNs,
                )
                val positiveOnly = settings.value.positiveCueOnly
                targetMinShutter = shutterAdvice.safeMinShutterNs
                if (shutterAdvice.blurRiskDetected) {
                    cues += if (positiveOnly) shutterAdvice.labelZh else "快门偏慢·已提速 (${shutterAdvice.labelZh})"
                }

                // 2. L1 OKLab Ambient / Highlight Protect + L2a BlazeFace + L2b DA3-Small Depth
                if (frame != null) {
                    val pixels = IntArray(frame.width * frame.height)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    val scene = AmbientLightAnalyzer.analyzeRgbaSamples(pixels, r.exposureCompStep)
                    if (scene.suggestedEvDeltaSteps != 0) {
                        targetEv = (baselineS0.exposureCompensationSteps + scene.suggestedEvDeltaSteps)
                            .coerceIn(r.exposureCompMin, r.exposureCompMax)
                        val evDisp = targetEv * r.exposureCompStep
                        cues += String.format(java.util.Locale.US, "曝光%+.1fEV", evDisp)
                    }
                    if (scene.ambientFingerprint.isWeirdLight) {
                        targetWeirdLight = true
                        cues += if (positiveOnly) {
                            "保留${scene.ambientFingerprint.mood.labelZh}"
                        } else {
                            "检测到偏色氛围光·${scene.ambientFingerprint.mood.labelZh}"
                        }
                    }

                    // L2a BlazeFace priority eye AF+AE
                    val faces = detectFacesOnBitmap(frame)
                    val primaryFace = FaceFrameQualityScorer.pickPrimaryFace(faces)
                    if (primaryFace != null) {
                        val (fx, fy) = primaryFace.eyeFocusPoint()
                        targetFocusX = fx
                        targetFocusY = fy
                        cues += "眼部对焦"
                    }

                    // L2b DA3-Small -> Nubia Z70U 35mm physical variable aperture synergy
                    if (settings.value.depthAssistEnabled && _uiState.value.isDepthModelReady) {
                        val activeModel = resolveInstalledDepthModel()
                        val depthMap = activeModel?.let { SharedDepthEstimator.estimateDepth(appContext, frame, it) }
                        if (depthMap != null) {
                            val depthAdvice = DepthApertureAdvisor.advise(
                                depthGrid = depthMap.values,
                                width = depthMap.width,
                                height = depthMap.height,
                                availableApertures = r.availableApertures,
                                faces = faces,
                                meanLuma = scene.meanLuma,
                            )
                            if (depthAdvice.recommendedAperture != null && r.availableApertures.size > 1) {
                                targetAperture = depthAdvice.recommendedAperture
                                targetApertureAuto = false
                                cues += depthAdvice.reasonZh
                            }
                        }
                    }
                }

                val tunedS1 = baselineS0.copy(
                    exposureCompensationSteps = targetEv,
                    minShutterFloorNs = targetMinShutter,
                    isApertureAuto = targetApertureAuto,
                    physicalAperture = targetAperture,
                    focusPointX = targetFocusX,
                    focusPointY = targetFocusY,
                    preserveWeirdLight = targetWeirdLight,
                )

                val summary = cues.take(2).joinToString(" · ").ifEmpty { "已完成智能平衡" }
                val now = System.currentTimeMillis()
                val transition = AgentTuneStateMachine.onManualTuneTriggered(
                    current = _uiState.value.agentState,
                    liveBaseline = baselineS0,
                    computedTuned = tunedS1,
                    summaryCue = summary,
                    nowMs = now,
                    fromPhysicalHalfPress = fromPhysicalHalfPress,
                )
                withContext(Dispatchers.Main) {
                    applyAgentTransition(transition)
                    _uiState.update { it.copy(isAgentTuningBusy = false) }
                }
            } catch (t: Throwable) {
                PLog.e(TAG, "One-shot agent tune failed", t)
                _uiState.update { it.copy(isAgentTuningBusy = false) }
            } finally {
                frame?.recycle()
            }
        }
    }

    private suspend fun resolveInstalledDepthModel(): DepthModel.Estimator? {
        if (DepthModelManager.isInstalled(appContext, DepthModel.DEPTH_ANYTHING_V3)) {
            return DepthModel.DEPTH_ANYTHING_V3
        }
        return _uiState.value.importedDepthModels.firstOrNull {
            DepthModelManager.isInstalled(appContext, it)
        }
    }

    private fun notifyUserManualTweak() {
        val current = _uiState.value.agentState
        if (!current.isVisible) return
        val transition = AgentTuneStateMachine.onUserManuallyTweaked(current, System.currentTimeMillis())
        applyAgentTransition(transition)
    }

    fun onTapAgentRevert() {
        val transition = AgentTuneStateMachine.onRevertButtonTapped(_uiState.value.agentState, System.currentTimeMillis())
        applyAgentTransition(transition)
    }

    fun onExpandAgentCornerBadge() {
        val next = AgentTuneStateMachine.onExpandFromCornerBadge(_uiState.value.agentState, System.currentTimeMillis())
        _uiState.update { it.copy(agentState = next) }
        scheduleAgentCollapseTimer()
    }

    private fun applyAgentTransition(transition: AgentStateTransition) {
        when (transition) {
            is AgentStateTransition.ApplySnapshot -> {
                applySnapshotToHardware(transition.snapshotToApply)
                _uiState.update {
                    it.copy(
                        agentState = transition.nextState,
                        preserveWeirdLight = transition.snapshotToApply.preserveWeirdLight,
                    )
                }
                pushLivePipelineState()
                scheduleAgentCollapseTimer()
            }
            is AgentStateTransition.UpdateUiOnly -> {
                _uiState.update { it.copy(agentState = transition.nextState) }
                if (transition.nextState.isVisible) scheduleAgentCollapseTimer()
            }
            is AgentStateTransition.NoOpGuard -> Unit
        }
    }

    private fun applySnapshotToHardware(snap: AgentCameraSnapshot) {
        hardwareGateway.setExposureCompensation(snap.exposureCompensationSteps)
        hardwareGateway.setMinShutterSpeedFloorNs(snap.minShutterFloorNs)
        if (snap.isIsoAuto) hardwareGateway.setIsoAuto(true) else hardwareGateway.setIso(snap.iso)
        if (snap.isShutterAuto) hardwareGateway.setShutterSpeedAuto(true) else hardwareGateway.setShutterSpeed(snap.shutterSpeedNs)
        if (snap.awbKelvin != null) hardwareGateway.setAwbKelvin(snap.awbKelvin!!) else hardwareGateway.setAwbAuto()

        val stops = _uiState.value.readout.availableApertures
        if (stops.size > 1) {
            val f = snap.physicalAperture
            if (!snap.isApertureAuto && f != null) {
                hardwareGateway.setPhysicalAperture(f)
            } else {
                hardwareGateway.setPhysicalApertureAuto(true)
            }
        }
        val fx = snap.focusPointX
        val fy = snap.focusPointY
        if (fx != null && fy != null) {
            hardwareGateway.focusOnNormalizedPoint(fx, fy)
        }
    }

    private fun scheduleAgentCollapseTimer() {
        agentCollapseJob?.cancel()
        agentCollapseJob = viewModelScope.launch {
            delay(AgentTuneStateMachine.COLLAPSE_TIMEOUT_MS)
            val collapsed = AgentTuneStateMachine.onInactivityTick(_uiState.value.agentState, System.currentTimeMillis())
            _uiState.update { it.copy(agentState = collapsed) }
        }
    }

    // ==================== CURATED LOOKS, 2x3 LIVE GPU GRID & CUSTOM COLOR RECIPES ====================

    fun selectLook(lookId: String?, intensity: Float = _uiState.value.lookIntensity) {
        val clampedIntensity = intensity.coerceIn(0f, 1f)
        FlightRecorder.recordUiAction(
            action = "select_look",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
            fromValue = _uiState.value.activeLookId ?: "original",
            toValue = lookId ?: "original",
            detail = "int=${"%.2f".format(clampedIntensity)}",
        )
        if (lookId == null || lookId == CuratedLookCatalog.ORIGINAL_ID) {
            _uiState.update {
                it.copy(
                    activeLookId = null,
                    activeLutConfig = null,
                    activeRecipe = null,
                    lookIntensity = clampedIntensity,
                    liveGridActive = false,
                )
            }
            cameraController.setLutEnabled(false)
            pushLivePipelineState()
            return
        }

        val descriptor = _uiState.value.allLooks.firstOrNull { it.id == lookId }
        if (descriptor?.isCustomRecipe == true && descriptor.recipe != null) {
            val recipe = descriptor.recipe!!
            viewModelScope.launch(Dispatchers.IO) {
                val baseLut = recipe.baseLutId?.let { lutManager.loadLut(it) }
                _uiState.update {
                    it.copy(
                        activeLookId = lookId,
                        activeLutConfig = baseLut,
                        activeRecipe = recipe,
                        lookIntensity = clampedIntensity,
                        liveGridActive = false,
                    )
                }
                cameraController.setLutEnabled(baseLut != null)
                pushLivePipelineState()
            }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val config = lutManager.loadLut(lookId)
            _uiState.update {
                it.copy(
                    activeLookId = if (config != null) lookId else null,
                    activeLutConfig = config,
                    activeRecipe = null,
                    lookIntensity = clampedIntensity,
                    liveGridActive = false,
                )
            }
            cameraController.setLutEnabled(config != null)
            pushLivePipelineState()
        }
    }

    fun setLookIntensity(intensity: Float) {
        _uiState.update { it.copy(lookIntensity = intensity.coerceIn(0f, 1f)) }
        pushLivePipelineState()
    }

    fun toggleLiveGridPreview() {
        val next = !_uiState.value.liveGridActive
        if (!next) {
            _uiState.update { it.copy(liveGridActive = false, liveGridCells = emptyList()) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val main5 = _uiState.value.mainStripLooks.take(5)
            val cells = ArrayList<GridLookCellConfig>(6)
            val titles = ArrayList<String>(6)
            val ids = ArrayList<String?>(6)

            // Cell 0: Original (Khronos PBR Neutral)
            cells += GridLookCellConfig(lookId = null, lutConfig = null, recipe = null)
            titles += "原画"
            ids += null

            for (look in main5) {
                if (look.isCustomRecipe && look.recipe != null) {
                    val baseLut = look.recipe!!.baseLutId?.let { lutManager.loadLut(it) }
                    cells += GridLookCellConfig(look.id, baseLut, look.recipe)
                } else {
                    val lut = lutManager.loadLut(look.id)
                    cells += GridLookCellConfig(look.id, lut, null)
                }
                titles += look.titleZh
                ids += look.id
            }
            _uiState.update {
                it.copy(
                    liveGridActive = true,
                    liveGridCells = cells,
                    liveGridTitles = titles,
                    liveGridLookIds = ids,
                )
            }
        }
    }

    fun pinLookToMainBar(lookId: String) {
        viewModelScope.launch {
            settingsRepository.update { cur ->
                val list = cur.pinnedMainLookIds.toMutableList()
                if (lookId in list) {
                    list.remove(lookId)
                    list.add(0, lookId)
                } else {
                    if (list.size >= 5) list.removeAt(list.lastIndex)
                    list.add(0, lookId)
                }
                cur.copy(pinnedMainLookIds = list.take(5))
            }
            showBanner("已固定到主滤镜条")
        }
    }

    fun previewCustomRecipeDraft(recipe: ColorRecipe) {
        _uiState.update {
            it.copy(
                activeLookId = recipe.id,
                activeLutConfig = null,
                activeRecipe = recipe.clamped(),
            )
        }
        pushLivePipelineState()
    }

    fun saveCustomRecipe(recipe: ColorRecipe) {
        val clean = recipe.copy(
            id = if (recipe.id.isBlank() || recipe.id == ColorRecipe.IDENTITY.id) ColorRecipe.newCustomId() else recipe.id
        ).clamped()
        viewModelScope.launch {
            settingsRepository.update { cur ->
                val existing = ColorRecipe.listFromJson(cur.customRecipesJson).toMutableList()
                existing.removeAll { it.id == clean.id }
                existing.add(0, clean)
                cur.copy(customRecipesJson = ColorRecipe.listToJson(existing))
            }
            delay(50)
            selectLook(clean.id, 1f)
            showBanner("已保存自调配方：${clean.name}")
        }
    }

    fun deleteCustomRecipe(recipeId: String) {
        viewModelScope.launch {
            settingsRepository.update { cur ->
                val remaining = ColorRecipe.listFromJson(cur.customRecipesJson).filterNot { it.id == recipeId }
                val pinned = cur.pinnedMainLookIds.filterNot { it == recipeId }
                cur.copy(
                    customRecipesJson = ColorRecipe.listToJson(remaining),
                    pinnedMainLookIds = pinned.ifEmpty { KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS },
                )
            }
            if (_uiState.value.activeLookId == recipeId) selectLook(null)
            showBanner("已删除自定义配方")
        }
    }

    fun exportRecipeToClipboard(recipe: ColorRecipe) {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Kamera ColorRecipe", recipe.toJson()))
        showBanner("已复制配方 JSON 到剪贴板")
    }

    fun importRecipeJson(jsonText: String) {
        val parsed = PluginPackParser.parseRecipeJson(jsonText)
        if (parsed.isEmpty()) {
            showBanner("无法识别的配方 JSON 格式")
            return
        }
        viewModelScope.launch {
            settingsRepository.update { cur ->
                val existing = ColorRecipe.listFromJson(cur.customRecipesJson).toMutableList()
                for (r in parsed) {
                    existing.removeAll { it.id == r.id }
                    existing.add(0, r)
                }
                cur.copy(customRecipesJson = ColorRecipe.listToJson(existing))
            }
            delay(50)
            selectLook(parsed.first().id, 1f)
            showBanner("已导入 ${parsed.size} 套自调配方")
        }
    }

    fun importCubeLutBytes(displayName: String, cubeBytes: ByteArray) {
        viewModelScope.launch(Dispatchers.IO) {
            val imported = lutManager.importCustomCube(displayName, cubeBytes)
            if (imported == null) {
                showBanner("无法识别的 .cube LUT 文件")
                return@launch
            }
            rebuildLookCatalog(settings.value)
            withContext(Dispatchers.Main) {
                selectLook(imported.id, 1f)
                showBanner("已导入 LUT：${imported.getName()}")
            }
        }
    }

    fun importPluginPackZip(zipBytes: ByteArray) {
        viewModelScope.launch(Dispatchers.IO) {
            val pack = runCatching {
                PluginPackParser.parseZipStream(zipBytes.inputStream())
            }.onFailure { err ->
                PLog.w(TAG, "Failed parsing .agentcam.zip plugin pack", err)
            }.getOrNull()
            if (pack == null) {
                showBanner("插件包解析失败或超出安全限制")
                return@launch
            }

            var importedLuts = 0
            var firstLutId: String? = null
            for ((fileName, bytes) in pack.cubeLutFiles) {
                val info = lutManager.importCustomCube(fileName, bytes)
                if (info != null) {
                    importedLuts++
                    if (firstLutId == null) firstLutId = info.id
                }
            }
            if (importedLuts > 0) rebuildLookCatalog(settings.value)

            if (pack.recipes.isNotEmpty() || pack.hardwareProfiles.isNotEmpty()) {
                settingsRepository.update { cur ->
                    val existing = ColorRecipe.listFromJson(cur.customRecipesJson).toMutableList()
                    for (r in pack.recipes) {
                        existing.removeAll { it.id == r.id }
                        existing.add(0, r)
                    }
                    var nextC1 = cur.customC1
                    var nextC2 = cur.customC2
                    for (prof in pack.hardwareProfiles) {
                        val slot = when {
                            nextC1 == null -> HardwareProfileSlot.C1
                            nextC2 == null -> HardwareProfileSlot.C2
                            else -> null
                        } ?: break
                        val saved = prof.copy(id = slot.id, labelZh = slot.labelZh, isUserSlot = true, isPopulated = true)
                        if (slot == HardwareProfileSlot.C1) nextC1 = saved else nextC2 = saved
                    }
                    cur.copy(
                        customRecipesJson = ColorRecipe.listToJson(existing),
                        customC1 = nextC1,
                        customC2 = nextC2,
                    )
                }
            }

            val title = pack.manifest.title.ifBlank { pack.manifest.packId.ifBlank { "插件包" } }
            val selectId = pack.recipes.firstOrNull()?.id ?: firstLutId
            if (selectId != null) {
                delay(50)
                withContext(Dispatchers.Main) { selectLook(selectId, 1f) }
            }
            showBanner("已导入「$title」：${pack.recipes.size} 配方 / $importedLuts LUT")
        }
    }

    private fun pushLivePipelineState() {
        _uiState.update { cur ->
            cur.copy(
                livePipelineState = LiveColorPipelineState(
                    activeLookId = cur.activeLookId,
                    intensity = cur.lookIntensity,
                    recipe = cur.activeRecipe,
                    softAttenuation = cur.livePipelineState.softAttenuation,
                    preserveWeirdLight = cur.preserveWeirdLight,
                    focusPeakingEnabled = cur.focusPeakingEnabled && cur.mode == KameraMode.PRO,
                )
            )
        }
    }

    // ==================== UNIFIED ZOOM & FOCUS ====================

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
            hardwareGateway.setZoomRatio(clamped)
            return
        }

        val resolution = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = requestedUnifiedZoom,
            cameras = state.availableCameras,
            currentCamera = active,
            preferSingleLogicalSession = !settings.value.saveDng,
            bypassHysteresis = immediateSwitch,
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
            FlightRecorder.recordUiAction(
                action = "zoom_change",
                mode = _uiState.value.mode.name,
                cameraId = active?.cameraId,
                toValue = "${"%.2f".format(resolution.unifiedZoomRatio)}",
                detail = "local=${"%.2f".format(resolution.localZoomRatio)} eq=${eqMm}mm",
                coalesceWindowMs = FlightRecorderCore.SLIDER_COALESCE_WINDOW_MS,
            )
            sensorHandoffJob?.cancel()
            hardwareGateway.setZoomRatio(resolution.localZoomRatio)
            return
        }

        val st = currentSurfaceTexture ?: return
        sensorHandoffJob?.cancel()
        val performHandoff = {
            FlightRecorder.recordUiAction(
                action = "lens_handoff",
                mode = _uiState.value.mode.name,
                cameraId = active?.cameraId,
                fromValue = active?.cameraId,
                toValue = resolution.targetCamera.cameraId,
                detail = "z=${"%.2f".format(resolution.unifiedZoomRatio)} imm=$immediateSwitch",
            )
            hardwareGateway.switchToCameraId(resolution.targetCamera.cameraId)
            hardwareGateway.setZoomRatio(resolution.localZoomRatio)
            hardwareGateway.openCamera(st)
        }
        if (immediateSwitch) {
            performHandoff()
        } else {
            val activeIntrinsic = active?.intrinsicZoomRatio?.coerceAtLeast(0.1f) ?: 1f
            val interimLocal = (resolution.unifiedZoomRatio / activeIntrinsic)
                .coerceIn(active?.minZoom ?: 1f, active?.maxZoom ?: 4f)
            hardwareGateway.setZoomRatio(interimLocal)
            sensorHandoffJob = viewModelScope.launch {
                delay(SENSOR_HANDOFF_DEBOUNCE_MS)
                performHandoff()
            }
        }
    }

    fun switchFrontBack() {
        FlightRecorder.recordUiAction(
            action = "switch_front_back",
            mode = _uiState.value.mode.name,
            cameraId = cameraState.value.currentCameraId,
        )
        sensorHandoffJob?.cancel()
        hardwareGateway.switchFrontBack()
        _uiState.update { it.copy(unifiedZoomRatio = 1.0f, agentState = AgentTuneStateMachine.onReset()) }
        currentSurfaceTexture?.let { st -> hardwareGateway.openCamera(st) }
    }

    fun focusAt(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        hardwareGateway.focusOnPoint(x, y, viewWidth, viewHeight)
        notifyUserManualTweak()
    }

    // ==================== CAPTURE, TIMER & RELIABLE CAPTURE PIPELINE ====================

    fun capturePhoto() {
        if (_uiState.value.countdownRemainingSec > 0) {
            cancelTimerCountdown()
            showBanner("已取消定时拍摄")
            return
        }
        if (_uiState.value.isShutterBusy) return
        val timerSec = _uiState.value.timerMode.seconds
        if (timerSec > 0) {
            timerCountdownJob = viewModelScope.launch {
                for (rem in timerSec downTo 1) {
                    _uiState.update { it.copy(countdownRemainingSec = rem) }
                    vibration.vibrate()
                    delay(1000L)
                }
                _uiState.update { it.copy(countdownRemainingSec = 0) }
                executeImmediateCapture()
            }
        } else {
            executeImmediateCapture()
        }
    }

    private fun cancelTimerCountdown() {
        timerCountdownJob?.cancel()
        timerCountdownJob = null
        _uiState.update { if (it.countdownRemainingSec > 0) it.copy(countdownRemainingSec = 0) else it }
    }

    private fun executeImmediateCapture() {
        if (_uiState.value.isShutterBusy) return
        val currentId = cameraController.getCurrentCameraId()
        if (currentId.isBlank()) {
            showBanner("相机尚未就绪")
            return
        }
        if (settings.value.recordGpsLocation) {
            locationManager.getCurrentLocation()?.let { loc ->
                hardwareGateway.setLocation(loc.latitude, loc.longitude)
            }
        }

        _uiState.update { it.copy(isShutterBusy = true, lastStatusBanner = null) }
        val snapUi = _uiState.value
        val snapCam = cameraState.value
        FlightRecorder.onShutterTap(
            mode = snapUi.mode.name,
            saveDng = settings.value.saveDng,
            activeLookId = snapUi.activeLookId,
            zoomRatio = snapUi.unifiedZoomRatio,
            minShutterFloorNs = snapCam.rawMinShutterSpeedNs,
        )
        FlightRecorder.recordUiAction(
            action = "shutter_tap",
            mode = snapUi.mode.name,
            cameraId = currentId,
            toValue = snapUi.activeLookId ?: "original",
            detail = "saveDng=${settings.value.saveDng} z=${"%.2f".format(snapUi.unifiedZoomRatio)}",
        )

        shutterAcceptWatchdog?.cancel()
        shutterAcceptWatchdog = viewModelScope.launch {
            delay(SHUTTER_ACCEPT_TIMEOUT_MS)
            if (_uiState.value.isShutterBusy) {
                PLog.w(TAG, "Shutter capture was not accepted within ${SHUTTER_ACCEPT_TIMEOUT_MS}ms; unlocking UI")
                FlightRecorder.onCaptureTimeout("ACCEPT", SHUTTER_ACCEPT_TIMEOUT_MS)
                clearShutterBusy()
                showBanner("相机正在对焦或切镜，请再试一次")
            }
        }
        shutterCompleteWatchdog?.cancel()
        shutterCompleteWatchdog = viewModelScope.launch {
            delay(SHUTTER_COMPLETE_TIMEOUT_MS)
            if (_uiState.value.isShutterBusy) {
                PLog.w(TAG, "Shutter capture timed out after ${SHUTTER_COMPLETE_TIMEOUT_MS}ms; unlocking UI")
                FlightRecorder.onCaptureTimeout("COMPLETE", SHUTTER_COMPLETE_TIMEOUT_MS)
                clearShutterBusy()
                showBanner("快门超时，已自动恢复")
            }
        }

        cameraController.capture(
            cameraId = currentId,
            rawTuningConfiguration = RawTuningConfiguration.bundled(appContext),
            photoCaptureOptions = PhotoCaptureOptions(),
            onAccepted = { shotId ->
                PLog.d(TAG, "Capture accepted: shotId=$shotId")
                FlightRecorder.onCaptureAccepted(shotId)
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
        // Snapshot color pipeline & readout at shutter moment for WYSIWYG baking & Studio DB metadata
        val uiSnap = _uiState.value
        val colorSnap = uiSnap.livePipelineState
        val lutSnap = uiSnap.activeLutConfig?.let(::toTrilinearLutTable)
        val jpgQuality = settings.value.jpgQuality
        val captureLocation = if (settings.value.recordGpsLocation) locationManager.getCurrentLocation() else null
        val capturedAtMs = System.currentTimeMillis()

        // Reset Agent one-shot state cleanly for the next shot
        agentCollapseJob?.cancel()
        _uiState.update { it.copy(agentState = AgentTuneStateMachine.onCaptureCompleted()) }

        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(pendingSaveCount = it.pendingSaveCount + 1) }
            CapturePersistService.acquireKeepAlive(appContext)
            val stem = ScopedMediaCaptureStore.newCaptureStem(capturedAtMs)
            val stagingDir = capturePipeline.stagingDirFor(stem)
            var stagedJpgFile: File? = null
            var stagedDngFile: File? = null
            var capturedOpticalGeometry: OpticalLensGeometry? = null
            var captureExifMeta: CaptureExifMetadata? = null
            var savedJpgUri: Uri? = null
            var savedDngUri: Uri? = null
            var companionBitmap: Bitmap? = null
            val tStageStart = SystemClock.elapsedRealtime()
            var tStagingMs: Long? = null
            var tDngPublishMs: Long? = null
            var tDevelopMs: Long? = null
            var tQualityScoreMs: Long? = null
            var tBakeMs: Long? = null
            var tJpgPublishMs: Long? = null
            var tFinalizeMs: Long? = null
            var extraBurstFrames = 0
            var needsBakeFlag: Boolean? = null
            var outputW: Int? = null
            var outputH: Int? = null
            var stagedJpgBytes: Long? = null
            var stagedDngBytes: Long? = null
            var pipelineErrorClass: String? = null

            try {
                // Phase 1: Stage raw/jpg frames immediately & release every Camera2 SafeImage buffer fast!
                // ALG-02 pre-merge guard: prevent multi-frame bursts from silently overwriting $stem.jpg/.dng.
                val stagingGuard = fam.agentcam.kamera.camera.MultiFrameStagingGuard(stem)
                for (frame in photo.frames) {
                    frame.image.use { safeImage ->
                        when (safeImage.format) {
                            ImageFormat.JPEG -> {
                                val buffer = safeImage.planes.firstOrNull()?.buffer ?: return@use
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                val slot = stagingGuard.nextJpgSlot()
                                val rawJpgFile = File(stagingDir, slot.fileName)
                                FileOutputStream(rawJpgFile).use { out ->
                                    out.write(bytes)
                                    out.fd.sync()
                                }
                                if (slot.isPrimary) {
                                    stagedJpgFile = rawJpgFile
                                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    companionBitmap = decoded?.let { bmp ->
                                        val orient = runCatching {
                                            ExifInterface(bytes.inputStream()).getAttributeInt(
                                                ExifInterface.TAG_ORIENTATION,
                                                ExifInterface.ORIENTATION_NORMAL,
                                            )
                                        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                                        rotateBitmapByExif(bmp, orient)
                                    }
                                    captureExifMeta = buildCaptureExifMetadata(frame.captureResult, uiSnap, capturedAtMs, captureLocation)
                                }
                            }
                            ImageFormat.YUV_420_888 -> {
                                val slot = stagingGuard.nextJpgSlot()
                                val bmp = YuvProcessor.processAndToBitmap(
                                    image = safeImage.image,
                                    aspectRatio = null,
                                    rotation = frame.captureInfo.orientation,
                                )
                                // Zero-drop crash safety: persist ungraded JPG to staging BEFORE bake/publish
                                val rawYuvJpg = File(stagingDir, slot.fileName)
                                runCatching {
                                    FileOutputStream(rawYuvJpg).use { out ->
                                        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                                        out.fd.sync()
                                    }
                                    if (slot.isPrimary) {
                                        stagedJpgFile = rawYuvJpg
                                    }
                                }
                                if (slot.isPrimary) {
                                    companionBitmap = bmp
                                    captureExifMeta = buildCaptureExifMetadata(frame.captureResult, uiSnap, capturedAtMs, captureLocation)
                                } else {
                                    bmp.recycle()
                                }
                            }
                            ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12 -> {
                                val chars = frame.characteristics
                                val result = frame.captureResult
                                if (chars != null && result != null) {
                                    val slot = stagingGuard.nextDngSlot()
                                    if (slot.isPrimary) {
                                        val activeCam = cameraState.value.getCurrentCameraInfo()
                                        val isUltraWide = (activeCam?.lensType == LensType.BACK_ULTRA_WIDE) ||
                                            (uiSnap.equivalentFocalMm != null && uiSnap.equivalentFocalMm <= 24)
                                        OpticalLensGeometry.fromCamera2(chars, result, isUltraWide = isUltraWide)?.let { geom ->
                                            capturedOpticalGeometry = geom
                                            OpticalLensGeometry.saveSidecar(appContext, stem, geom)
                                            PLog.i(
                                                TAG,
                                                "RAW optical meta [$stem]: pre=${geom.preCorrectionWidth}x${geom.preCorrectionHeight} " +
                                                    "active=[${geom.activeLeft},${geom.activeTop},${geom.activeRight},${geom.activeBottom}] " +
                                                    "uw=${geom.isUltraWide} hasDist=${geom.hasNonZeroDistortion()} hasInset=${geom.hasActiveCropInset()}"
                                            )
                                        }
                                        captureExifMeta = buildCaptureExifMetadata(result, uiSnap, capturedAtMs, captureLocation)
                                    }
                                    val dngFile = File(stagingDir, slot.fileName)
                                    val exifOrientation = exifOrientationFromDegrees(frame.captureInfo.orientation)
                                    FileOutputStream(dngFile).use { out ->
                                        DngCreator(chars, result).use { creator ->
                                            creator.setOrientation(exifOrientation)
                                            captureLocation?.let { creator.setLocation(it) }
                                            if (safeImage.isPackedRaw) {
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
                                        out.fd.sync()
                                    }
                                    if (slot.isPrimary) {
                                        stagedDngFile = dngFile
                                    }
                                }
                            }
                        }
                    }
                }
                val extraFrames = stagingGuard.extraBurstFrameCount()
                extraBurstFrames = extraFrames
                stagedJpgBytes = stagedJpgFile?.takeIf { it.exists() }?.length()
                stagedDngBytes = stagedDngFile?.takeIf { it.exists() }?.length()
                tStagingMs = SystemClock.elapsedRealtime() - tStageStart
                if (extraFrames > 0) {
                    PLog.w(
                        TAG,
                        "ALG-02 guard [$stem]: preserved $extraFrames extra burst frame(s) under indexed staging names; primary frame used until 0.3.0 Bayer merge."
                    )
                }

                // Commit STAGED row to agent_studio.db BEFORE heavy DNG develop/grading (zero-drop crash safety!)
                capturePipeline.recordStagedCapture(
                    stem = stem,
                    capturedAtMs = capturedAtMs,
                    stagedJpgFile = stagedJpgFile,
                    stagedDngFile = stagedDngFile,
                    activeLookId = colorSnap.activeLookId,
                    lookIntensity = colorSnap.intensity,
                    recipeJson = colorSnap.recipe?.toJson(),
                    focalMm = uiSnap.equivalentFocalMm,
                    aperture = uiSnap.readout.currentAperture.takeIf { it > 0f },
                    iso = uiSnap.readout.iso,
                    shutterNs = uiSnap.readout.shutterSpeedNs.takeIf { it > 0L },
                )

                // Phase 2: Publish untouched linear DNG atomically to MediaStore & persist URI immediately
                stagedDngFile?.let { dngFile ->
                    val tDngStart = SystemClock.elapsedRealtime()
                    savedDngUri = ScopedMediaCaptureStore.publishStagedFileAtomically(
                        context = appContext,
                        stagedFile = dngFile,
                        displayName = "$stem.dng",
                        mimeType = "image/x-adobe-dng",
                    )
                    savedDngUri?.let { uri -> capturePipeline.recordPublishedDngUri(stem, uri) }
                    tDngPublishMs = SystemClock.elapsedRealtime() - tDngStart
                }

                // Phase 3: Develop companion PBR Neutral bitmap from DNG if needed, bake WYSIWYG LUT/Recipe into JPG
                val dngToDevelop = stagedDngFile
                if (companionBitmap == null && dngToDevelop != null) {
                    val tDevStart = SystemClock.elapsedRealtime()
                    val sNow = settings.value
                    val isUw = capturedOpticalGeometry?.isUltraWide == true
                    companionBitmap = RawDemosaicProcessor.getInstance().developDngToBitmap(
                        filePath = dngToDevelop.absolutePath,
                        engine = RawRenderingEngine.PbrNeutral,
                        maxEdge = 2048,
                        denoiseLevel = sNow.rawDenoiseLevel.levelCode,
                        applyOpticalFix = sNow.ultraWideOpticalFixEnabled,
                        opticalGeometry = capturedOpticalGeometry,
                        allowDeadCornerCrop = sNow.ultraWideOpticalFixEnabled && isUw,
                    )
                    tDevelopMs = SystemClock.elapsedRealtime() - tDevStart
                }

                var sharpness = 0f
                var faceScore = 0f
                var openEye = 0f
                var overallRank = 0f

                val srcBmp = companionBitmap
                val jpgToPublish = stagedJpgFile
                if (srcBmp != null) {
                    outputW = srcBmp.width
                    outputH = srcBmp.height
                    // BlazeFace + Laplacian quality scoring for Studio Session best-frame auto-picking
                    val tQualStart = SystemClock.elapsedRealtime()
                    val quality = scoreCapturedBitmapQuality(srcBmp)
                    tQualityScoreMs = SystemClock.elapsedRealtime() - tQualStart
                    sharpness = quality.sharpnessScore
                    faceScore = quality.faceScore
                    openEye = quality.openEyeScore
                    overallRank = quality.overallRankScore

                    val needsBake = !colorSnap.isNoOpForBake || lutSnap != null
                    needsBakeFlag = needsBake
                    val tBakeStart = SystemClock.elapsedRealtime()
                    val finalBmp = if (needsBake) {
                        LiveColorPipelineProcessor.bakeBitmap(srcBmp, lutSnap, colorSnap)
                    } else {
                        srcBmp
                    }
                    tBakeMs = if (needsBake) SystemClock.elapsedRealtime() - tBakeStart else 0L
                    val tJpgPubStart = SystemClock.elapsedRealtime()
                    savedJpgUri = ScopedMediaCaptureStore.saveBitmapAsSrgbJpegAtomically(
                        context = appContext,
                        stem = stem,
                        bitmap = finalBmp,
                        quality = jpgQuality,
                        location = captureLocation,
                        exifMetadata = captureExifMeta ?: buildCaptureExifMetadata(null, uiSnap, capturedAtMs, captureLocation),
                        enforceSrgb = settings.value.socialSrgbGuard,
                    )
                    tJpgPublishMs = SystemClock.elapsedRealtime() - tJpgPubStart
                    if (finalBmp !== srcBmp) finalBmp.recycle()
                    srcBmp.recycle()
                } else if (jpgToPublish != null) {
                    needsBakeFlag = false
                    val tJpgPubStart = SystemClock.elapsedRealtime()
                    savedJpgUri = ScopedMediaCaptureStore.publishStagedFileAtomically(
                        context = appContext,
                        stagedFile = jpgToPublish,
                        displayName = "$stem.jpg",
                        mimeType = "image/jpeg",
                    )
                    tJpgPublishMs = SystemClock.elapsedRealtime() - tJpgPubStart
                }

                // Phase 4: Finalize DB row, recompute Session best-shot crown, remove staging dir
                val tFinStart = SystemClock.elapsedRealtime()
                capturePipeline.finalizeAndPublish(
                    stem = stem,
                    publishedJpgUri = savedJpgUri,
                    publishedDngUri = savedDngUri,
                    sharpnessScore = sharpness,
                    faceScore = faceScore,
                    openEyeScore = openEye,
                    overallRankScore = overallRank,
                )
                tFinalizeMs = SystemClock.elapsedRealtime() - tFinStart
            } catch (t: Throwable) {
                pipelineErrorClass = t.javaClass.simpleName
                PLog.e(TAG, "Failed saving captured photo $stem", t)
            } finally {
                val outcome = if (pipelineErrorClass != null || (savedJpgUri == null && savedDngUri == null)) {
                    "FAILED"
                } else {
                    "OK"
                }
                FlightRecorder.onShotPipelineCompleted(
                    shotId = photo.id,
                    outcome = outcome,
                    extraBurstFrames = extraBurstFrames,
                    tStagingMs = tStagingMs,
                    tDngPublishMs = tDngPublishMs,
                    tDevelopMs = tDevelopMs,
                    tQualityScoreMs = tQualityScoreMs,
                    tBakeMs = tBakeMs,
                    tJpgPublishMs = tJpgPublishMs,
                    tFinalizeMs = tFinalizeMs,
                    needsBake = needsBakeFlag,
                    outputWidth = outputW,
                    outputHeight = outputH,
                    jpgBytes = stagedJpgBytes,
                    dngBytes = stagedDngBytes,
                    errorClass = pipelineErrorClass,
                )
                CapturePersistService.releaseKeepAlive(appContext)
                val label = buildString {
                    if (savedJpgUri != null && savedDngUri != null) append("已安全落盘 JPG + DNG")
                    else if (savedJpgUri != null) append("已安全落盘 JPG")
                    else if (savedDngUri != null) append("已安全落盘 DNG")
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

    private suspend fun scoreCapturedBitmapQuality(src: Bitmap): fam.agentcam.kamera.core.agent.FrameQualityMetrics {
        val targetW = 240
        val scale = targetW.toFloat() / maxOf(src.width, src.height).coerceAtLeast(1)
        val w = (src.width * scale).roundToInt().coerceAtLeast(32)
        val h = (src.height * scale).roundToInt().coerceAtLeast(32)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        return try {
            val faces = detectFacesOnBitmap(small)
            val pixels = IntArray(w * h)
            small.getPixels(pixels, 0, w, 0, 0, w, h)
            val luma = ByteArray(w * h) { i ->
                val px = pixels[i]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                ((r * 77 + g * 150 + b * 29) ushr 8).coerceIn(0, 255).toByte()
            }
            FaceFrameQualityScorer.scoreFrame(luma, w, h, faces)
        } finally {
            if (small !== src) small.recycle()
        }
    }

    private fun toTrilinearLutTable(lut: LutConfig): TrilinearLutTable? {
        if (!lut.isValid()) return null
        val fb = lut.toFloatBuffer()
        val arr = FloatArray(fb.remaining())
        fb.get(arr)
        return TrilinearLutTable(lut.size, arr)
    }

    private fun exifOrientationFromDegrees(degrees: Int): Int = when (((degrees % 360) + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun rotateBitmapByExif(source: Bitmap, exifOrientation: Int): Bitmap {
        val degrees = when (exifOrientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return source
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return runCatching {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
                if (it !== source) source.recycle()
            }
        }.getOrDefault(source)
    }

    private fun buildCaptureExifMetadata(
        result: CaptureResult?,
        uiSnap: KameraUiState,
        capturedAtMs: Long,
        location: android.location.Location?,
    ): CaptureExifMetadata {
        val focalMm = result?.get(CaptureResult.LENS_FOCAL_LENGTH)
        val fNum = result?.get(CaptureResult.LENS_APERTURE) ?: uiSnap.readout.currentAperture.takeIf { it > 0f }
        val expNs = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: uiSnap.readout.shutterSpeedNs.takeIf { it > 0L }
        val iso = result?.get(CaptureResult.SENSOR_SENSITIVITY) ?: uiSnap.readout.iso.takeIf { it > 0 }
        return CaptureExifMetadata(
            make = Build.MANUFACTURER,
            model = Build.MODEL,
            dateTakenMs = capturedAtMs,
            focalLengthMm = focalMm,
            equivalentFocal35Mm = uiSnap.equivalentFocalMm,
            fNumber = fNum,
            exposureTimeSec = expNs?.let { it / 1_000_000_000.0 },
            iso = iso,
            location = location,
        )
    }

    // ==================== STUDIO ACTIONS ====================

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

    suspend fun loadSessionCaptures(sessionId: String): List<CaptureEntity> = withContext(Dispatchers.IO) {
        studioDao.getSessionCapturesOnce(sessionId)
            .sortedWith(
                compareByDescending<CaptureEntity> { it.isSessionBest }
                    .thenByDescending { it.overallRankScore }
                    .thenByDescending { it.capturedAtMs }
            )
    }

    suspend fun previewStudioRedevelop(
        stem: String,
        dngUri: Uri?,
        jpgUri: Uri?,
        lookId: String?,
        intensity: Float,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val baseBitmap = decodeSourceBitmapForStudio(stem, dngUri, jpgUri, maxEdge = 1600) ?: return@withContext null
        val (lutTable, recipe) = resolveLookAndRecipe(lookId)
        val state = LiveColorPipelineState(
            activeLookId = lookId,
            intensity = intensity.coerceIn(0f, 1f),
            recipe = recipe,
        )
        val baked = LiveColorPipelineProcessor.bakeBitmap(baseBitmap, lutTable, state)
        if (baked !== baseBitmap) baseBitmap.recycle()
        baked
    }

    suspend fun exportStudioRedeveloped(
        stem: String,
        dngUri: Uri?,
        jpgUri: Uri?,
        lookId: String?,
        intensity: Float,
    ): Uri? = withContext(Dispatchers.IO) {
        val baseBitmap = decodeSourceBitmapForStudio(stem, dngUri, jpgUri, maxEdge = 2800) ?: return@withContext null
        val (lutTable, recipe) = resolveLookAndRecipe(lookId)
        val state = LiveColorPipelineState(
            activeLookId = lookId,
            intensity = intensity.coerceIn(0f, 1f),
            recipe = recipe,
        )
        val baked = LiveColorPipelineProcessor.bakeBitmap(baseBitmap, lutTable, state)
        if (baked !== baseBitmap) baseBitmap.recycle()
        val exportStem = "${stem}_edit_${System.currentTimeMillis() % 100000}"
        val sNow = settings.value
        val captureMeta = studioDao.getCaptureByStem(stem)?.let { cap ->
            CaptureExifMetadata(
                make = Build.MANUFACTURER,
                model = Build.MODEL,
                dateTakenMs = cap.capturedAtMs,
                equivalentFocal35Mm = cap.focalMm,
                fNumber = cap.aperture,
                exposureTimeSec = cap.shutterNs?.let { it / 1_000_000_000.0 },
                iso = cap.iso,
            )
        }
        val uri = try {
            ScopedMediaCaptureStore.saveBitmapAsSrgbJpegAtomically(
                context = appContext,
                stem = exportStem,
                bitmap = baked,
                quality = sNow.jpgQuality,
                exifMetadata = captureMeta,
                enforceSrgb = sNow.socialSrgbGuard,
            )
        } finally {
            baked.recycle()
        }
        if (uri != null && studioDao.getCaptureByStem(stem) != null) {
            studioDao.insertEditVersion(
                EditVersionEntity(
                    versionId = UUID.randomUUID().toString(),
                    captureStem = stem,
                    createdAtMs = System.currentTimeMillis(),
                    kind = EditVersionKind.REDEVELOP,
                    lookId = lookId,
                    lookIntensity = intensity,
                    recipeJson = recipe?.toJson(),
                    outputUri = uri.toString(),
                )
            )
        }
        refreshStudioCaptures()
        uri
    }

    suspend fun exportStudioBrightSocialCopy(
        stem: String,
        dngUri: Uri?,
        jpgUri: Uri?,
        overrideUri: Uri?,
    ): Uri? = withContext(Dispatchers.IO) {
        val src = if (overrideUri != null) {
            runCatching {
                appContext.contentResolver.openInputStream(overrideUri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        } else {
            decodeSourceBitmapForStudio(stem, dngUri, jpgUri, maxEdge = 2800)
        } ?: return@withContext null
        val bright = try {
            LiveColorPipelineProcessor.createBrightSocialCopy(src)
        } finally {
            src.recycle()
        }
        val exportStem = "${stem}_social_${System.currentTimeMillis() % 100000}"
        val sNow = settings.value
        val captureMeta = studioDao.getCaptureByStem(stem)?.let { cap ->
            CaptureExifMetadata(
                make = Build.MANUFACTURER,
                model = Build.MODEL,
                dateTakenMs = cap.capturedAtMs,
                equivalentFocal35Mm = cap.focalMm,
                fNumber = cap.aperture,
                exposureTimeSec = cap.shutterNs?.let { it / 1_000_000_000.0 },
                iso = cap.iso,
            )
        }
        val uri = try {
            ScopedMediaCaptureStore.saveBitmapAsSrgbJpegAtomically(
                context = appContext,
                stem = exportStem,
                bitmap = bright,
                quality = sNow.jpgQuality,
                exifMetadata = captureMeta,
                enforceSrgb = sNow.socialSrgbGuard,
            )
        } finally {
            bright.recycle()
        }
        if (uri != null && studioDao.getCaptureByStem(stem) != null) {
            studioDao.insertEditVersion(
                EditVersionEntity(
                    versionId = UUID.randomUUID().toString(),
                    captureStem = stem,
                    createdAtMs = System.currentTimeMillis(),
                    kind = EditVersionKind.BRIGHT_SOCIAL,
                    outputUri = uri.toString(),
                )
            )
        }
        refreshStudioCaptures()
        uri
    }

    private suspend fun decodeSourceBitmapForStudio(stem: String, dngUri: Uri?, jpgUri: Uri?, maxEdge: Int): Bitmap? {
        if (dngUri != null) {
            val staged = ScopedMediaCaptureStore.stageDngToCache(appContext, dngUri)
            if (staged != null) {
                try {
                    val sNow = settings.value
                    val sidecar = OpticalLensGeometry.loadSidecar(appContext, stem)
                    val dev = RawDemosaicProcessor.getInstance().developDngToBitmap(
                        filePath = staged.absolutePath,
                        engine = RawRenderingEngine.PbrNeutral,
                        maxEdge = maxEdge,
                        denoiseLevel = sNow.rawDenoiseLevel.levelCode,
                        applyOpticalFix = sNow.ultraWideOpticalFixEnabled,
                        opticalGeometry = sidecar,
                        allowDeadCornerCrop = sNow.ultraWideOpticalFixEnabled && (sidecar?.isUltraWide == true),
                    )
                    if (dev != null) return dev
                } finally {
                    staged.delete()
                }
            }
        }
        if (jpgUri != null) {
            return runCatching {
                appContext.contentResolver.openInputStream(jpgUri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
        return null
    }

    private fun resolveLookAndRecipe(lookId: String?): Pair<TrilinearLutTable?, ColorRecipe?> {
        if (lookId == null || lookId == CuratedLookCatalog.ORIGINAL_ID) return null to null
        val desc = _uiState.value.allLooks.firstOrNull { it.id == lookId }
        if (desc?.isCustomRecipe == true && desc.recipe != null) {
            val baseLut = desc.recipe!!.baseLutId?.let { lutManager.loadLut(it) }?.let(::toTrilinearLutTable)
            return baseLut to desc.recipe
        }
        val lut = lutManager.loadLut(lookId)?.let(::toTrilinearLutTable)
        return lut to null
    }

    // ==================== SETTINGS & DEPTH MODEL SAF IMPORT ====================

    fun importLocalDepthModel(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                DepthModelManager.importModel(appContext, uri, DepthOutputType.DEPTH)
            }.onSuccess { imported ->
                showBanner("已导入本地深度模型：${imported.displayName}")
            }.onFailure { err ->
                PLog.e(TAG, "Local depth model import failed", err)
                showBanner("深度模型导入失败：${err.message ?: "请检查 .tflite 格式"}")
            }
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

    private fun showBanner(message: String) {
        _uiState.update { it.copy(lastStatusBanner = message) }
        bannerClearJob?.cancel()
        bannerClearJob = viewModelScope.launch {
            delay(3200L)
            _uiState.update { if (it.lastStatusBanner == message) it.copy(lastStatusBanner = null) else it }
        }
    }

    override fun onCleared() {
        registerGyro(false)
        locationManager.stopUpdates()
        stopPeriodicLiveAnalysisLoop()
        cancelTimerCountdown()
        agentCollapseJob?.cancel()
        shutterAcceptWatchdog?.cancel()
        shutterCompleteWatchdog?.cancel()
        sensorHandoffJob?.cancel()
        thermalListener?.let { listener ->
            runCatching {
                appContext.getSystemService(PowerManager::class.java)?.removeThermalStatusListener(listener)
            }
        }
        runCatching { blazeFaceDetector?.close() }
        blazeFaceDispatcher.close()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { SharedDepthEstimator.close() }
        }
        shutterSound.release()
        hardwareGateway.release()
        super.onCleared()
    }
}
