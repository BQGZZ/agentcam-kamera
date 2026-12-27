package com.hinnka.mycamera.ui.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.hinnka.mycamera.lut.LutConfig
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Layer 1 (Fixed Hardware Viewfinder): Zero-copy GLES 3.0 external-OES preview surface.
 *
 * P0 Red Line #2: strictly zero CPU readback during viewfinder preview.
 * Pre-wired with a single-pass 3D LUT + live soft-attenuation uniform slot for Milestone 0B's
 * LiveColorPipelineHook.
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

    fun setLut(lutConfig: LutConfig?, intensity: Float = 1f) {
        queueEvent {
            renderer.updateLut(lutConfig, intensity)
            requestRender()
        }
    }

    fun setLiveColorHook(softAttenuation: Float, preserveWeirdLight: Boolean) {
        queueEvent {
            renderer.softAttenuation = softAttenuation.coerceIn(0f, 1f)
            renderer.preserveWeirdLight = preserveWeirdLight
            requestRender()
        }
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

        private const val VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPosition;
            layout(location = 1) in vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uScale;
            out vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition * uScale, 0.0, 1.0);
                vec4 tc = uTexMatrix * vec4(aTexCoord, 0.0, 1.0);
                vTexCoord = tc.xy;
            }
        """

        private const val FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 vTexCoord;
            out vec4 fragColor;

            uniform samplerExternalOES uCameraTex;
            uniform highp sampler3D uLutTex;
            uniform int uHasLut;
            uniform float uLutSize;
            uniform float uLutIntensity;
            uniform float uSoftAttenuation;
            uniform int uPreserveWeirdLight;

            void main() {
                vec3 color = texture(uCameraTex, vTexCoord).rgb;
                if (uHasLut == 1 && uLutIntensity > 0.001) {
                    float scale = (uLutSize - 1.0) / uLutSize;
                    float offset = 0.5 / uLutSize;
                    vec3 lutCoord = clamp(color, 0.0, 1.0) * scale + offset;
                    vec3 graded = texture(uLutTex, lutCoord).rgb;
                    float effectiveMix = uLutIntensity * (1.0 - 0.5 * uSoftAttenuation);
                    if (uPreserveWeirdLight == 1) {
                        effectiveMix *= 0.85;
                    }
                    color = mix(color, graded, clamp(effectiveMix, 0.0, 1.0));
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

    @Volatile
    var softAttenuation: Float = 0f

    @Volatile
    var preserveWeirdLight: Boolean = false

    private val frameAvailable = AtomicBoolean(false)
    private var program = 0
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var dummyLutTextureId = 0
    private var hasLut = false
    private var lutSize = 33f
    private var lutIntensity = 0f

    // Cached uniform locations
    private var uTexMatrixLoc = -1
    private var uScaleLoc = -1
    private var uCameraTexLoc = -1
    private var uLutTexLoc = -1
    private var uHasLutLoc = -1
    private var uLutSizeLoc = -1
    private var uLutIntensityLoc = -1
    private var uSoftAttenLoc = -1
    private var uWeirdLightLoc = -1

    @Volatile
    private var surfaceTexture: SurfaceTexture? = null
    private val texMatrix = FloatArray(16).apply { android.opengl.Matrix.setIdentityM(this, 0) }

    private var viewWidth = 1
    private var viewHeight = 1
    private var bufferWidth = 1440
    private var bufferHeight = 1080
    private var loggedDrawError = false

    private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_COORDS)
            position(0)
        }

    fun currentSurfaceTexture(): SurfaceTexture? = surfaceTexture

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

        // Create a valid 1x1x1 RGBA8 3D texture bound to texture unit 1 whenever no LUT is active.
        // Prevents Adreno GLES 3.0 GL_INVALID_OPERATION caused by samplerExternalOES + sampler3D sharing unit 0.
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

        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(bufferWidth, bufferHeight)
            setOnFrameAvailableListener(this@KameraGlRenderer)
        }
        surfaceTexture = st
        onSurfaceTextureReady?.invoke(st)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val st = surfaceTexture ?: return
        if (frameAvailable.compareAndSet(true, false)) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            }
        }
        if (program == 0) return

        GLES30.glUseProgram(program)

        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        // Center-crop preview buffer cleanly to viewport regardless of buffer dimension ordering.
        val isPortraitView = viewHeight >= viewWidth
        val bufShort = minOf(bufferWidth, bufferHeight).toFloat().coerceAtLeast(1f)
        val bufLong = maxOf(bufferWidth, bufferHeight).toFloat().coerceAtLeast(1f)
        val bufAspect = if (isPortraitView) bufShort / bufLong else bufLong / bufShort
        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat().coerceAtLeast(1f)
        val sx = if (bufAspect > viewAspect) bufAspect / viewAspect else 1f
        val sy = if (bufAspect < viewAspect) viewAspect / bufAspect else 1f
        GLES30.glUniform2f(uScaleLoc, sx, sy)

        // Texture unit 0: external OES camera stream
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(uCameraTexLoc, 0)

        // Texture unit 1: 3D LUT (always bound to a valid GL_TEXTURE_3D on unit 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        val activeLutTex = if (hasLut && lutTextureId != 0) lutTextureId else dummyLutTextureId
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, activeLutTex)
        GLES30.glUniform1i(uLutTexLoc, 1)

        if (hasLut && lutTextureId != 0) {
            GLES30.glUniform1i(uHasLutLoc, 1)
            GLES30.glUniform1f(uLutSizeLoc, lutSize)
            GLES30.glUniform1f(uLutIntensityLoc, lutIntensity)
        } else {
            GLES30.glUniform1i(uHasLutLoc, 0)
            GLES30.glUniform1f(uLutSizeLoc, 1f)
            GLES30.glUniform1f(uLutIntensityLoc, 0f)
        }

        GLES30.glUniform1f(uSoftAttenLoc, softAttenuation)
        GLES30.glUniform1i(uWeirdLightLoc, if (preserveWeirdLight) 1 else 0)

        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)

        if (!loggedDrawError) {
            val err = GLES30.glGetError()
            if (err != GLES30.GL_NO_ERROR) {
                loggedDrawError = true
                PLog.e(TAG, "GL draw error: 0x${err.toString(16)}")
            }
        }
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

    fun updateLut(lutConfig: LutConfig?, intensity: Float) {
        if (lutConfig == null || !lutConfig.isValid()) {
            hasLut = false
            lutIntensity = 0f
            return
        }
        if (lutTextureId == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            lutTextureId = ids[0]
        }
        val size = lutConfig.size
        val voxelCount = size * size * size
        val src = lutConfig.toByteBuffer().order(ByteOrder.nativeOrder())
        // Pack into RGBA8 normalized bytes so BOTH uint8 and uint16 LUTs are 100% linearly filterable
        // on all Adreno / Mali / PowerVR GLES 3.0 drivers without integer-sampler mismatches.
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

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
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
        lutSize = size.toFloat()
        lutIntensity = intensity.coerceIn(0f, 1f)
        hasLut = true
    }

    fun release() {
        onSurfaceDestroyed?.invoke()
        surfaceTexture?.release()
        surfaceTexture = null
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (lutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
            lutTextureId = 0
        }
        if (dummyLutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(dummyLutTextureId), 0)
            dummyLutTextureId = 0
        }
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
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
