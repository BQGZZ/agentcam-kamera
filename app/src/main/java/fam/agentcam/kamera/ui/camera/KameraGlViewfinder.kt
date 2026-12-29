package fam.agentcam.kamera.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.color.LiveColorPipelineState
import fam.agentcam.kamera.lut.LutConfig
import fam.agentcam.kamera.utils.FlightRecorder
import fam.agentcam.kamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Descriptor for one cell inside the 2x3 live GPU split-grid preview mode. */
data class GridLookCellConfig(
    val lookId: String?,
    val lutConfig: LutConfig? = null,
    val recipe: ColorRecipe? = null,
)

/**
 * Layer 1 (Fixed Hardware Viewfinder): Zero-copy GLES 3.0 external-OES preview surface.
 *
 * Implements Milestone 0B's unified [LiveColorPipelineState] GPU shader:
 *  - Single-pass 3D LUT + intensity + OKLab soft-attenuation + weird-light protection
 *  - Real-time Custom [ColorRecipe] grading (temp/tint/contrast/highlights/shadows/sat/fade/grain)
 *  - Pro-mode real-time Sobel Focus Peaking overlay
 *  - 2x3 live GPU split-grid preview (6 live viewports in a single frame, zero Adreno sampler collision)
 *  - Optional tiny offscreen FBO snapshot (192x144) on demand for L1 histogram/OKLab, L2a BlazeFace, and L2b DA3-Small
 */
class KameraGlViewfinder(context: Context) : GLSurfaceView(context) {

    val renderer: KameraGlRenderer = KameraGlRenderer(
        requestRenderCallback = { requestRender() }
    )

    init {
        setEGLContextClientVersion(3)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setSurfaceTextureCallbacks(
        onSurfaceTextureReady: (SurfaceTexture) -> Unit,
        onSurfaceDestroyed: () -> Unit,
    ) {
        renderer.onSurfaceTextureReady = onSurfaceTextureReady
        renderer.onSurfaceDestroyed = onSurfaceDestroyed
        renderer.currentSurfaceTexture()?.let { existing ->
            onSurfaceTextureReady(existing)
        }
    }

    fun setPreviewBufferSize(width: Int, height: Int) {
        queueEvent {
            renderer.setBufferSize(width, height)
            requestRender()
        }
    }

    /** Sets target display aspect ratio (width/height) for WYSIWYG fit-center preview. */
    fun setPreviewAspectRatio(aspectRatio: Float) {
        queueEvent {
            renderer.updatePreviewAspectRatio(aspectRatio)
            requestRender()
        }
    }

    fun setLut(lutConfig: LutConfig?, intensity: Float = 1f) {
        queueEvent {
            renderer.updateLut(lutConfig, intensity)
            requestRender()
        }
    }

    fun setPipelineState(state: LiveColorPipelineState) {
        queueEvent {
            renderer.updatePipelineState(state)
            requestRender()
        }
    }

    fun setLiveGridMode(enabled: Boolean, cells: List<GridLookCellConfig>) {
        queueEvent {
            renderer.updateLiveGrid(enabled, cells)
            requestRender()
        }
    }

    /**
     * Captures a tiny downscaled Bitmap (192x144) from the raw OES camera stream via an offscreen FBO
     * on the next GL draw tick. Zero impact on Camera2 HAL or preview framerate.
     */
    fun requestAnalysisFrame(callback: (Bitmap) -> Unit) {
        renderer.requestAnalysisFrame(callback)
        requestRender()
    }

    override fun onDetachedFromWindow() {
        queueEvent { renderer.release() }
        super.onDetachedFromWindow()
    }
}

class KameraGlRenderer(
    private val requestRenderCallback: () -> Unit,
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    companion object {
        private const val TAG = "KameraGlRenderer"
        private const val ANALYSIS_W = 144
        private const val ANALYSIS_H = 192

        private const val VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPosition;
            layout(location = 1) in vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uScale;
            out vec2 vTexCoord;
            out vec2 vScreenUv;
            void main() {
                gl_Position = vec4(aPosition * uScale, 0.0, 1.0);
                vec4 tc = uTexMatrix * vec4(aTexCoord, 0.0, 1.0);
                vTexCoord = tc.xy;
                vScreenUv = aTexCoord;
            }
        """

        private const val FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 vTexCoord;
            in vec2 vScreenUv;
            out vec4 fragColor;

            uniform samplerExternalOES uCameraTex;
            uniform highp sampler3D uLutTex;
            uniform int uHasLut;
            uniform float uLutSize;
            uniform float uLutIntensity;
            uniform float uSoftAttenuation;
            uniform int uPreserveWeirdLight;

            // ColorRecipe uniforms
            uniform int uHasRecipe;
            uniform float uTemp;
            uniform float uTint;
            uniform float uContrast;
            uniform float uHighlights;
            uniform float uShadows;
            uniform float uSaturation;
            uniform float uFade;
            uniform float uGrain;

            // Pro Manual Focus Peaking
            uniform int uFocusPeaking;
            uniform vec2 uTexelSize;

            float lumaOf(vec3 c) {
                return dot(c, vec3(0.2126, 0.7152, 0.0722));
            }

            vec3 applyRecipe(vec3 c) {
                vec3 outC = c;
                outC.r = clamp(outC.r + uTemp * 0.11 + uTint * 0.06, 0.0, 1.0);
                outC.g = clamp(outC.g - uTint * 0.08, 0.0, 1.0);
                outC.b = clamp(outC.b - uTemp * 0.11 + uTint * 0.06, 0.0, 1.0);

                float l = lumaOf(outC);
                float shMask = (1.0 - l) * (1.0 - l);
                float hiMask = l * l;
                float delta = uShadows * 0.22 * shMask + uHighlights * 0.22 * hiMask;
                outC = clamp(outC + delta, 0.0, 1.0);

                float cf = 1.0 + uContrast * 0.55;
                outC = clamp((outC - 0.5) * cf + 0.5, 0.0, 1.0);

                float l2 = lumaOf(outC);
                outC = clamp(vec3(l2) + (outC - vec3(l2)) * max(0.0, 1.0 + uSaturation), 0.0, 1.0);

                if (uFade > 0.001) {
                    float lift = uFade * 0.14;
                    outC = clamp(vec3(lift) + outC * (1.0 - lift * 0.65), 0.0, 1.0);
                }
                return outC;
            }

            void main() {
                vec3 color = texture(uCameraTex, vTexCoord).rgb;
                float effectiveMix = clamp(uLutIntensity * (1.0 - 0.5 * uSoftAttenuation), 0.0, 1.0);
                if (uPreserveWeirdLight == 1) {
                    effectiveMix *= 0.85;
                }

                if (uHasLut == 1 && effectiveMix > 0.001) {
                    float scale = (uLutSize - 1.0) / uLutSize;
                    float offset = 0.5 / uLutSize;
                    vec3 lutCoord = clamp(color, 0.0, 1.0) * scale + offset;
                    vec3 graded = texture(uLutTex, lutCoord).rgb;
                    color = mix(color, graded, effectiveMix);
                }

                if (uHasRecipe == 1 && effectiveMix > 0.001) {
                    vec3 rec = applyRecipe(color);
                    color = mix(color, rec, effectiveMix);
                    if (uGrain > 0.005) {
                        float n = fract(sin(dot(vScreenUv * 512.0, vec2(12.9898, 78.233))) * 43758.5453);
                        color = clamp(color + (n - 0.5) * 0.14 * uGrain * effectiveMix, 0.0, 1.0);
                    }
                }

                if (uFocusPeaking == 1) {
                    float tl = lumaOf(texture(uCameraTex, vTexCoord + vec2(-uTexelSize.x, -uTexelSize.y)).rgb);
                    float tr = lumaOf(texture(uCameraTex, vTexCoord + vec2( uTexelSize.x, -uTexelSize.y)).rgb);
                    float bl = lumaOf(texture(uCameraTex, vTexCoord + vec2(-uTexelSize.x,  uTexelSize.y)).rgb);
                    float br = lumaOf(texture(uCameraTex, vTexCoord + vec2( uTexelSize.x,  uTexelSize.y)).rgb);
                    float l  = lumaOf(texture(uCameraTex, vTexCoord + vec2(-uTexelSize.x, 0.0)).rgb);
                    float r  = lumaOf(texture(uCameraTex, vTexCoord + vec2( uTexelSize.x, 0.0)).rgb);
                    float t  = lumaOf(texture(uCameraTex, vTexCoord + vec2(0.0, -uTexelSize.y)).rgb);
                    float b  = lumaOf(texture(uCameraTex, vTexCoord + vec2(0.0,  uTexelSize.y)).rgb);
                    float gx = -tl - 2.0 * l - bl + tr + 2.0 * r + br;
                    float gy = -tl - 2.0 * t - tr + bl + 2.0 * b + br;
                    float edge = sqrt(gx * gx + gy * gy);
                    if (edge > 0.62) {
                        color = mix(color, vec3(1.0, 0.82, 0.18), clamp((edge - 0.62) * 1.8, 0.0, 0.85));
                    }
                }

                fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
            }
        """

        private val QUAD_COORDS = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
        )
    }

    var onSurfaceTextureReady: ((SurfaceTexture) -> Unit)? = null
    var onSurfaceDestroyed: (() -> Unit)? = null

    private val frameAvailable = AtomicBoolean(false)
    private val pendingAnalysisCallback = AtomicReference<((Bitmap) -> Unit)?>(null)

    private var program = 0
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var dummyLutTextureId = 0
    private var hasLut = false
    private var lutSize = 33f

    // Offscreen tiny FBO for non-blocking on-demand L1/L2a/L2b analysis
    private var analysisFbo = 0
    private var analysisTex = 0
    private var analysisPixelBuffer: ByteBuffer? = null
    private var analysisRawBytes: ByteArray? = null
    private var analysisFlippedBytes: ByteArray? = null

    // Cached look configs so EGL context loss / Activity resume re-uploads textures automatically
    private var currentLutConfig: LutConfig? = null
    private var currentGridConfigs: List<GridLookCellConfig> = emptyList()

    // Unified pipeline state
    @Volatile
    private var pipelineState = LiveColorPipelineState()

    // 2x3 Live GPU Split-Grid state (up to 6 cells)
    private data class UploadedGridCell(
        val lutTexId: Int,
        val lutSize: Float,
        val recipe: ColorRecipe?,
    )
    private var liveGridEnabled = false
    private val gridCells = ArrayList<UploadedGridCell>()

    // Uniform locations
    private var uTexMatrixLoc = -1
    private var uScaleLoc = -1
    private var uCameraTexLoc = -1
    private var uLutTexLoc = -1
    private var uHasLutLoc = -1
    private var uLutSizeLoc = -1
    private var uLutIntensityLoc = -1
    private var uSoftAttenLoc = -1
    private var uWeirdLightLoc = -1
    private var uHasRecipeLoc = -1
    private var uTempLoc = -1
    private var uTintLoc = -1
    private var uContrastLoc = -1
    private var uHighlightsLoc = -1
    private var uShadowsLoc = -1
    private var uSaturationLoc = -1
    private var uFadeLoc = -1
    private var uGrainLoc = -1
    private var uFocusPeakingLoc = -1
    private var uTexelSizeLoc = -1

    @Volatile
    private var surfaceTexture: SurfaceTexture? = null
    private val texMatrix = FloatArray(16).apply { android.opengl.Matrix.setIdentityM(this, 0) }

    private var viewWidth = 1
    private var viewHeight = 1
    private var bufferWidth = 1440
    private var bufferHeight = 1080
    private var previewDisplayAspectRatio = 0f // <= 0: fall back to legacy scale until first Compose update
    private var loggedDrawError = false

    private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_COORDS)
            position(0)
        }

    fun currentSurfaceTexture(): SurfaceTexture? = surfaceTexture

    fun requestAnalysisFrame(callback: (Bitmap) -> Unit) {
        pendingAnalysisCallback.set(callback)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        program = compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program != 0) {
            uTexMatrixLoc = GLES30.glGetUniformLocation(program, "uTexMatrix")
            uScaleLoc = GLES30.glGetUniformLocation(program, "uScale")
            uCameraTexLoc = GLES30.glGetUniformLocation(program, "uCameraTex")
            uLutTexLoc = GLES30.glGetUniformLocation(program, "uLutTex")
            uHasLutLoc = GLES30.glGetUniformLocation(program, "uHasLut")
            uLutSizeLoc = GLES30.glGetUniformLocation(program, "uLutSize")
            uLutIntensityLoc = GLES30.glGetUniformLocation(program, "uLutIntensity")
            uSoftAttenLoc = GLES30.glGetUniformLocation(program, "uSoftAttenuation")
            uWeirdLightLoc = GLES30.glGetUniformLocation(program, "uPreserveWeirdLight")
            uHasRecipeLoc = GLES30.glGetUniformLocation(program, "uHasRecipe")
            uTempLoc = GLES30.glGetUniformLocation(program, "uTemp")
            uTintLoc = GLES30.glGetUniformLocation(program, "uTint")
            uContrastLoc = GLES30.glGetUniformLocation(program, "uContrast")
            uHighlightsLoc = GLES30.glGetUniformLocation(program, "uHighlights")
            uShadowsLoc = GLES30.glGetUniformLocation(program, "uShadows")
            uSaturationLoc = GLES30.glGetUniformLocation(program, "uSaturation")
            uFadeLoc = GLES30.glGetUniformLocation(program, "uFade")
            uGrainLoc = GLES30.glGetUniformLocation(program, "uGrain")
            uFocusPeakingLoc = GLES30.glGetUniformLocation(program, "uFocusPeaking")
            uTexelSizeLoc = GLES30.glGetUniformLocation(program, "uTexelSize")
        }

        val tex = IntArray(2)
        GLES30.glGenTextures(2, tex, 0)
        oesTextureId = tex[0]
        dummyLutTextureId = tex[1]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // Valid 1x1x1 RGBA8 3D texture on unit 1 prevents Adreno sampler unit collision
        val dummyPixel = ByteBuffer.allocateDirect(4).apply {
            put(byteArrayOf(0, 0, 0, -1))
            position(0)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, dummyLutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
            1, 1, 1, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, dummyPixel,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)

        // Reset texture handles invalidated when a prior EGL context was torn down
        lutTextureId = 0
        hasLut = false
        gridCells.clear()
        loggedDrawError = false

        initAnalysisFbo()

        currentLutConfig?.let { cached ->
            updateLut(cached, pipelineState.intensity)
        }
        if (liveGridEnabled && currentGridConfigs.isNotEmpty()) {
            updateLiveGrid(true, currentGridConfigs)
        }

        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(bufferWidth, bufferHeight)
            setOnFrameAvailableListener(this@KameraGlRenderer)
        }
        surfaceTexture = st
        onSurfaceTextureReady?.invoke(st)
    }

    private fun initAnalysisFbo() {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        analysisFbo = fbos[0]
        analysisTex = texs[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, analysisTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            ANALYSIS_W, ANALYSIS_H, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, analysisFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, analysisTex, 0,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        val byteCount = ANALYSIS_W * ANALYSIS_H * 4
        analysisPixelBuffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
        analysisRawBytes = ByteArray(byteCount)
        analysisFlippedBytes = ByteArray(byteCount)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        val frameStartNs = if (FlightRecorder.isEnabled) SystemClock.elapsedRealtimeNanos() else 0L
        if (frameAvailable.compareAndSet(true, false)) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            }
        }
        if (program == 0) return

        // Handle optional low-res analysis frame grab (only runs when requested, 0ms when idle)
        val callback = pendingAnalysisCallback.getAndSet(null)
        if (callback != null && analysisFbo != 0) {
            captureLowResAnalysisBitmap(callback)
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(uCameraTexLoc, 0)
        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)

        val state = pipelineState

        if (liveGridEnabled && gridCells.isNotEmpty()) {
            // 2x3 Live GPU Split-Grid Preview: 6 cells rendered directly on GPU at 60fps
            val cols = 2
            val rows = 3
            val cellW = (viewWidth / cols).coerceAtLeast(1)
            val cellH = (viewHeight / rows).coerceAtLeast(1)
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val idx = r * cols + c
                    val cell = gridCells.getOrNull(idx) ?: continue
                    val glY = viewHeight - (r + 1) * cellH
                    GLES30.glViewport(c * cellW, glY, cellW, cellH)
                    drawQuadWithLook(
                        targetW = cellW,
                        targetH = cellH,
                        activeLutTexId = cell.lutTexId,
                        activeLutSize = cell.lutSize,
                        intensity = 1f,
                        recipe = cell.recipe,
                        softAttenuation = 0f,
                        preserveWeirdLight = state.preserveWeirdLight,
                        focusPeaking = false,
                    )
                }
            }
            GLES30.glViewport(0, 0, viewWidth, viewHeight)
        } else {
            GLES30.glViewport(0, 0, viewWidth, viewHeight)
            drawQuadWithLook(
                targetW = viewWidth,
                targetH = viewHeight,
                activeLutTexId = if (hasLut && lutTextureId != 0) lutTextureId else 0,
                activeLutSize = lutSize,
                intensity = state.intensity,
                recipe = state.recipe,
                softAttenuation = state.softAttenuation,
                preserveWeirdLight = state.preserveWeirdLight,
                focusPeaking = state.focusPeakingEnabled,
                fitAspectRatio = previewDisplayAspectRatio.takeIf { it.isFinite() && it > 0f },
            )
        }

        if (!loggedDrawError) {
            val err = GLES30.glGetError()
            if (err != GLES30.GL_NO_ERROR) {
                loggedDrawError = true
                FlightRecorder.recordGlError(err)
                PLog.e(TAG, "GL draw error: 0x${err.toString(16)}")
            }
        }
        if (frameStartNs != 0L) {
            FlightRecorder.recordGlFrame(frameStartNs, SystemClock.elapsedRealtimeNanos() - frameStartNs)
        }
    }

    private fun drawQuadWithLook(
        targetW: Int,
        targetH: Int,
        activeLutTexId: Int,
        activeLutSize: Float,
        intensity: Float,
        recipe: ColorRecipe?,
        softAttenuation: Float,
        preserveWeirdLight: Boolean,
        focusPeaking: Boolean,
        fitAspectRatio: Float? = null,
    ) {
        val explicitAspect = fitAspectRatio?.takeIf { it.isFinite() && it > 0f }
        if (explicitAspect != null) {
            // WYSIWYG fit-center: render full preview stream inside centered target aspect box
            // (same rect as GridOverlay / LevelIndicatorOverlay), leaving black margins outside.
            val fit = ViewfinderAspectFit.fitCenter(targetW.toFloat(), targetH.toFloat(), explicitAspect)
            GLES30.glUniform2f(uScaleLoc, fit.scaleX, fit.scaleY)
        } else {
            // Legacy fill/crop path kept only for 2x3 split-grid cells and offscreen analysis FBOs.
            val isPortraitView = targetH >= targetW
            val bufShort = minOf(bufferWidth, bufferHeight).toFloat().coerceAtLeast(1f)
            val bufLong = maxOf(bufferWidth, bufferHeight).toFloat().coerceAtLeast(1f)
            val bufAspect = if (isPortraitView) bufShort / bufLong else bufLong / bufShort
            val viewAspect = targetW.toFloat() / targetH.toFloat().coerceAtLeast(1f)
            val sx = if (bufAspect > viewAspect) bufAspect / viewAspect else 1f
            val sy = if (bufAspect < viewAspect) viewAspect / bufAspect else 1f
            GLES30.glUniform2f(uScaleLoc, sx, sy)
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        val boundLut = if (activeLutTexId != 0) activeLutTexId else dummyLutTextureId
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, boundLut)
        GLES30.glUniform1i(uLutTexLoc, 1)

        if (activeLutTexId != 0) {
            GLES30.glUniform1i(uHasLutLoc, 1)
            GLES30.glUniform1f(uLutSizeLoc, activeLutSize)
        } else {
            GLES30.glUniform1i(uHasLutLoc, 0)
            GLES30.glUniform1f(uLutSizeLoc, 1f)
        }
        GLES30.glUniform1f(uLutIntensityLoc, intensity.coerceIn(0f, 1f))
        GLES30.glUniform1f(uSoftAttenLoc, softAttenuation.coerceIn(0f, 1f))
        GLES30.glUniform1i(uWeirdLightLoc, if (preserveWeirdLight) 1 else 0)

        val activeRecipe = recipe?.takeIf { !it.isIdentity() }
        if (activeRecipe != null) {
            GLES30.glUniform1i(uHasRecipeLoc, 1)
            GLES30.glUniform1f(uTempLoc, activeRecipe.temperature)
            GLES30.glUniform1f(uTintLoc, activeRecipe.tint)
            GLES30.glUniform1f(uContrastLoc, activeRecipe.contrast)
            GLES30.glUniform1f(uHighlightsLoc, activeRecipe.highlights)
            GLES30.glUniform1f(uShadowsLoc, activeRecipe.shadows)
            GLES30.glUniform1f(uSaturationLoc, activeRecipe.saturation)
            GLES30.glUniform1f(uFadeLoc, activeRecipe.fade)
            GLES30.glUniform1f(uGrainLoc, activeRecipe.grain)
        } else {
            GLES30.glUniform1i(uHasRecipeLoc, 0)
        }

        GLES30.glUniform1i(uFocusPeakingLoc, if (focusPeaking) 1 else 0)
        GLES30.glUniform2f(uTexelSizeLoc, 1f / targetW.coerceAtLeast(1), 1f / targetH.coerceAtLeast(1))

        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun captureLowResAnalysisBitmap(callback: (Bitmap) -> Unit) {
        val buf = analysisPixelBuffer ?: return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, analysisFbo)
        GLES30.glViewport(0, 0, ANALYSIS_W, ANALYSIS_H)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(uCameraTexLoc, 0)
        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        // Render raw ungraded camera image into tiny 192x144 FBO (upright)
        drawQuadWithLook(
            targetW = ANALYSIS_W,
            targetH = ANALYSIS_H,
            activeLutTexId = 0,
            activeLutSize = 1f,
            intensity = 0f,
            recipe = null,
            softAttenuation = 0f,
            preserveWeirdLight = false,
            focusPeaking = false,
        )
        buf.rewind()
        GLES30.glReadPixels(0, 0, ANALYSIS_W, ANALYSIS_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        // Flip vertically (GL bottom-left origin -> Android top-left Bitmap) reusing pre-allocated buffers
        val stride = ANALYSIS_W * 4
        val raw = analysisRawBytes ?: ByteArray(stride * ANALYSIS_H).also { analysisRawBytes = it }
        val flipped = analysisFlippedBytes ?: ByteArray(stride * ANALYSIS_H).also { analysisFlippedBytes = it }
        buf.rewind()
        buf.get(raw)
        for (y in 0 until ANALYSIS_H) {
            System.arraycopy(raw, y * stride, flipped, (ANALYSIS_H - 1 - y) * stride, stride)
        }
        val bmp = Bitmap.createBitmap(ANALYSIS_W, ANALYSIS_H, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(flipped))
        callback(bmp)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        frameAvailable.set(true)
        requestRenderCallback()
    }

    fun setBufferSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        bufferWidth = width
        bufferHeight = height
        surfaceTexture?.setDefaultBufferSize(width, height)
    }

    fun updatePreviewAspectRatio(aspectRatio: Float) {
        if (!aspectRatio.isFinite() || aspectRatio <= 0f) return
        if (previewDisplayAspectRatio == aspectRatio) return
        previewDisplayAspectRatio = aspectRatio
    }

    fun updatePipelineState(state: LiveColorPipelineState) {
        pipelineState = state
    }

    fun updateLut(lutConfig: LutConfig?, intensity: Float) {
        currentLutConfig = lutConfig
        pipelineState = pipelineState.copy(intensity = intensity.coerceIn(0f, 1f))
        if (lutConfig == null || !lutConfig.isValid()) {
            hasLut = false
            return
        }
        if (program == 0) return
        if (lutTextureId == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            lutTextureId = ids[0]
        }
        uploadLutToTexture(lutTextureId, lutConfig)
        lutSize = lutConfig.size.toFloat()
        hasLut = true
    }

    fun updateLiveGrid(enabled: Boolean, cells: List<GridLookCellConfig>) {
        // Release previous grid textures
        for (old in gridCells) {
            if (old.lutTexId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(old.lutTexId), 0)
            }
        }
        gridCells.clear()
        liveGridEnabled = enabled && cells.isNotEmpty()
        currentGridConfigs = if (liveGridEnabled) cells.take(6) else emptyList()
        if (!liveGridEnabled || program == 0) return

        for (cell in currentGridConfigs) {
            val lut = cell.lutConfig
            if (lut != null && lut.isValid()) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                uploadLutToTexture(ids[0], lut)
                gridCells += UploadedGridCell(ids[0], lut.size.toFloat(), cell.recipe)
            } else {
                gridCells += UploadedGridCell(0, 1f, cell.recipe)
            }
        }
    }

    private fun uploadLutToTexture(texId: Int, lutConfig: LutConfig) {
        val size = lutConfig.size
        val voxelCount = size * size * size
        val src = lutConfig.toByteBuffer().order(ByteOrder.nativeOrder())
        val rgba = ByteBuffer.allocateDirect(voxelCount * 4)
        if (lutConfig.configDataType == LutConfig.CONFIG_DATA_TYPE_UINT16) {
            val shortBuf = src.asShortBuffer()
            for (i in 0 until voxelCount) {
                val r = ((shortBuf.get().toInt() and 0xFFFF) ushr 8).toByte()
                val g = ((shortBuf.get().toInt() and 0xFFFF) ushr 8).toByte()
                val b = ((shortBuf.get().toInt() and 0xFFFF) ushr 8).toByte()
                rgba.put(r).put(g).put(b).put((-1).toByte())
            }
        } else {
            for (i in 0 until voxelCount) {
                rgba.put(src.get()).put(src.get()).put(src.get()).put((-1).toByte())
            }
        }
        rgba.position(0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
            size, size, size, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, rgba,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
    }

    fun release() {
        onSurfaceDestroyed?.invoke()
        surfaceTexture?.release()
        surfaceTexture = null
        for (old in gridCells) {
            if (old.lutTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(old.lutTexId), 0)
        }
        gridCells.clear()
        if (oesTextureId != 0) { GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0); oesTextureId = 0 }
        if (lutTextureId != 0) { GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0); lutTextureId = 0 }
        if (dummyLutTextureId != 0) { GLES30.glDeleteTextures(1, intArrayOf(dummyLutTextureId), 0); dummyLutTextureId = 0 }
        if (analysisTex != 0) { GLES30.glDeleteTextures(1, intArrayOf(analysisTex), 0); analysisTex = 0 }
        if (analysisFbo != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(analysisFbo), 0); analysisFbo = 0 }
        if (program != 0) { GLES30.glDeleteProgram(program); program = 0 }
    }

    private fun compileProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            PLog.e(TAG, "GL program link failed: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            PLog.e(TAG, "GL shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}
