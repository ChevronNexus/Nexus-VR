package com.nexusvr.mobile.renderer

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Surface
import com.nexusvr.mobile.controller.ControllerState
import com.nexusvr.mobile.device.NexusConfig
import com.nexusvr.mobile.tracking.TrackingEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/**
 * OpenGL ES 3.0 Stereoscopic Side-by-Side (SBS) VR Renderer.
 * Displays live zero-copy PC VR / Desktop SBS video via SurfaceTexture (GL_TEXTURE_EXTERNAL_OES)
 * when streaming, and falls back to the 3D Spatial Calibration Room when offline or standby,
 * always applying real-time radial barrel distortion & AMOLED lens masking.
 */
class VRStereoRenderer(
    private val trackingEngine: TrackingEngine,
    private val configProvider: () -> NexusConfig,
    private val onFpsMeasured: (Int) -> Unit,
    private val onVideoSurfaceReady: (Surface) -> Unit = {},
    private val onVideoSurfaceReleased: () -> Unit = {},
    private val controllerStateProvider: () -> ControllerState? = { null },
    @Volatile var forceLocalTestEnvironment: Boolean = false
) : GLSurfaceView.Renderer {

    private var sceneProgram = 0
    private var distortionProgram = 0
    private var distortionExternalProgram = 0

    // Zero-copy External Video SurfaceTexture (PC Stream)
    private var externalVideoTexId = 0
    private var videoSurfaceTexture: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private val newVideoFrameAvailable = AtomicBoolean(false)
    private var lastVideoFrameMs = 0L
    private val videoTexMatrix = FloatArray(16)
    private val identityMatrix = FloatArray(16)

    // Offscreen Eye FBO
    private var eyeFboId = 0
    private var eyeColorTexId = 0
    private var eyeDepthRbId = 0
    private var eyeTexSize = 1024

    // Geometry buffers
    private lateinit var gridBuffer: FloatBuffer
    private var gridVertexCount = 0

    private lateinit var cubeBuffer: FloatBuffer
    private var cubeVertexCount = 0

    private lateinit var beaconBuffer: FloatBuffer
    private var beaconVertexCount = 0

    private lateinit var quadBuffer: FloatBuffer

    // Matrices
    private val projMatrix = FloatArray(16)
    private val headRotMatrix = FloatArray(16)
    private val eyeTranslateMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private var screenWidth = 1920
    private var screenHeight = 1080
    private var animAngle = 0f
    private var playerX = 0f
    private var playerZ = 0f
    private var lastStepNs = 0L

    private var frameCounter = 0
    private var lastFpsTimeMs = System.currentTimeMillis()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        Matrix.setIdentityM(identityMatrix, 0)

        sceneProgram = ShaderUtils.createProgram(SCENE_VERTEX_SHADER, SCENE_FRAGMENT_SHADER)
        distortionProgram = ShaderUtils.createProgram(DISTORT_VERTEX_SHADER, DISTORT_FRAGMENT_SHADER)
        distortionExternalProgram = ShaderUtils.createProgram(DISTORT_VERTEX_SHADER, DISTORT_EXTERNAL_FRAGMENT_SHADER)

        buildGeometry()
        setupEyeFbo()
        setupExternalVideoTexture()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenWidth = width.coerceAtLeast(1)
        screenHeight = height.coerceAtLeast(1)
        val eyeAspect = (screenWidth * 0.5f) / screenHeight.toFloat()
        Matrix.perspectiveM(projMatrix, 0, 92f, eyeAspect, 0.1f, 80f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val cfg = configProvider()
        animAngle = (animAngle + 0.8f) % 360f

        trackingEngine.getGlViewRotationMatrix(headRotMatrix)

        val nowNs = System.nanoTime()
        val dtSec = if (lastStepNs > 0L) ((nowNs - lastStepNs) / 1_000_000_000f).coerceIn(0f, 0.05f) else 0.011f
        lastStepNs = nowNs

        val ctrl = controllerStateProvider()
        if (ctrl != null && ctrl.controllersEnabled) {
            val sx = ctrl.effectiveLeftStickX
            val sy = ctrl.effectiveLeftStickY
            if (kotlin.math.abs(sx) > 0.1f || kotlin.math.abs(sy) > 0.1f) {
                // Move along head XZ plane from analog stick
                val rightX = headRotMatrix[0]
                val rightZ = headRotMatrix[8]
                val fwdX = -headRotMatrix[2]
                val fwdZ = -headRotMatrix[10]
                val speed = 2.6f * dtSec
                playerX = (playerX + (rightX * sx + fwdX * (-sy)) * speed).coerceIn(-10f, 10f)
                playerZ = (playerZ + (rightZ * sx + fwdZ * (-sy)) * speed).coerceIn(-10f, 10f)
            }
        }

        val halfIpdMeters = (cfg.ipdMm / 1000f) * 0.5f

        // Clear physical screen (AMOLED true black outside lens circles)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, screenWidth, screenHeight)
        if (cfg.trueBlackAmoledMode) {
            GLES30.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
        } else {
            GLES30.glClearColor(0.03f, 0.04f, 0.07f, 1.0f)
        }
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val halfW = screenWidth / 2

        if (newVideoFrameAvailable.compareAndSet(true, false)) {
            videoSurfaceTexture?.let { st ->
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(videoTexMatrix)
                    lastVideoFrameMs = SystemClock.elapsedRealtime()
                }
            }
        }
        val showLiveVideo = !forceLocalTestEnvironment &&
            lastVideoFrameMs > 0L &&
            (SystemClock.elapsedRealtime() - lastVideoFrameMs) < 4500L

        if (showLiveVideo && externalVideoTexId != 0) {
            // Zero-copy SBS PC Stream: Left half U in [0.0..0.5], Right half U in [0.5..1.0]
            drawDistortedEye(
                vx = 0, vy = 0, vw = halfW, vh = screenHeight, cfg = cfg,
                program = distortionExternalProgram, texTarget = GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                texId = externalVideoTexId, uvOffsetX = 0.0f, uvScaleX = 0.5f, texMatrix = videoTexMatrix
            )
            drawDistortedEye(
                vx = halfW, vy = 0, vw = screenWidth - halfW, vh = screenHeight, cfg = cfg,
                program = distortionExternalProgram, texTarget = GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                texId = externalVideoTexId, uvOffsetX = 0.5f, uvScaleX = 0.5f, texMatrix = videoTexMatrix
            )
        } else {
            val desiredEyeTex = (1024f * cfg.vrRenderScale.factor).toInt().coerceIn(512, 1536)
            if (desiredEyeTex != eyeTexSize) {
                eyeTexSize = desiredEyeTex
                resizeEyeFbo()
            }
            // Local 3D Calibration Room FBO fallback
            renderEyeToFbo(eyeOffsetX = halfIpdMeters, cfg = cfg)
            drawDistortedEye(
                vx = 0, vy = 0, vw = halfW, vh = screenHeight, cfg = cfg,
                program = distortionProgram, texTarget = GLES30.GL_TEXTURE_2D,
                texId = eyeColorTexId, uvOffsetX = 0.0f, uvScaleX = 1.0f, texMatrix = identityMatrix
            )

            renderEyeToFbo(eyeOffsetX = -halfIpdMeters, cfg = cfg)
            drawDistortedEye(
                vx = halfW, vy = 0, vw = screenWidth - halfW, vh = screenHeight, cfg = cfg,
                program = distortionProgram, texTarget = GLES30.GL_TEXTURE_2D,
                texId = eyeColorTexId, uvOffsetX = 0.0f, uvScaleX = 1.0f, texMatrix = identityMatrix
            )
        }

        // FPS Counter
        frameCounter++
        val now = System.currentTimeMillis()
        if (now - lastFpsTimeMs >= 1000L) {
            val fps = ((frameCounter * 1000f) / (now - lastFpsTimeMs)).toInt()
            onFpsMeasured(fps)
            frameCounter = 0
            lastFpsTimeMs = now
        }
    }

    private fun renderEyeToFbo(eyeOffsetX: Float, cfg: NexusConfig) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, eyeFboId)
        GLES30.glViewport(0, 0, eyeTexSize, eyeTexSize)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)

        if (cfg.trueBlackAmoledMode) {
            GLES30.glClearColor(0.01f, 0.02f, 0.05f, 1.0f)
        } else {
            GLES30.glClearColor(0.05f, 0.08f, 0.14f, 1.0f)
        }
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        // View = EyeOffset * HeadRotation * PlayerTranslation(-playerX, 0, -playerZ)
        Matrix.setIdentityM(eyeTranslateMatrix, 0)
        Matrix.translateM(eyeTranslateMatrix, 0, eyeOffsetX, 0f, 0f)
        Matrix.multiplyMM(viewMatrix, 0, eyeTranslateMatrix, 0, headRotMatrix, 0)
        Matrix.translateM(viewMatrix, 0, -playerX, 0f, -playerZ)

        GLES30.glUseProgram(sceneProgram)
        val posLoc = GLES30.glGetAttribLocation(sceneProgram, "aPosition")
        val colLoc = GLES30.glGetAttribLocation(sceneProgram, "aColor")
        val mvpLoc = GLES30.glGetUniformLocation(sceneProgram, "uMvpMatrix")

        // 1. Floor & Ceiling Spatial Grid
        Matrix.setIdentityM(modelMatrix, 0)
        drawBuffer(gridBuffer, gridVertexCount, GLES30.GL_LINES, posLoc, colLoc, mvpLoc)

        // 2. Center Calibration Rotating Polyhedron (3m ahead)
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, 0.1f, -3.2f)
        Matrix.rotateM(modelMatrix, 0, animAngle, 0.4f, 1.0f, 0.2f)
        drawBuffer(cubeBuffer, cubeVertexCount, GLES30.GL_LINES, posLoc, colLoc, mvpLoc)

        // 3. Cardinal Directional Reference Pillars (North, East, South, West)
        val radius = 5.5f
        for (i in 0 until 8) {
            val angleRad = (i * 45.0) * Math.PI / 180.0
            val px = (sin(angleRad) * radius).toFloat()
            val pz = (-cos(angleRad) * radius).toFloat()
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, px, -0.4f, pz)
            drawBuffer(beaconBuffer, beaconVertexCount, GLES30.GL_LINES, posLoc, colLoc, mvpLoc)
        }
    }

    private fun drawBuffer(
        buffer: FloatBuffer,
        vertexCount: Int,
        drawMode: Int,
        posLoc: Int,
        colLoc: Int,
        mvpLoc: Int
    ) {
        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvMatrix, 0)
        GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)

        val strideBytes = 6 * 4 // xyz + rgb
        buffer.position(0)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 3, GLES30.GL_FLOAT, false, strideBytes, buffer)

        buffer.position(3)
        GLES30.glEnableVertexAttribArray(colLoc)
        GLES30.glVertexAttribPointer(colLoc, 3, GLES30.GL_FLOAT, false, strideBytes, buffer)

        GLES30.glDrawArrays(drawMode, 0, vertexCount)

        GLES30.glDisableVertexAttribArray(posLoc)
        GLES30.glDisableVertexAttribArray(colLoc)
    }

    private fun drawDistortedEye(
        vx: Int, vy: Int, vw: Int, vh: Int, cfg: NexusConfig,
        program: Int, texTarget: Int, texId: Int,
        uvOffsetX: Float, uvScaleX: Float, texMatrix: FloatArray
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(vx, vy, vw, vh)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(texTarget, texId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uEyeTexture"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uK1"), cfg.distortionK1)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uK2"), cfg.distortionK2)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uScale"), cfg.viewportScale)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uUvOffsetX"), uvOffsetX)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uUvScaleX"), uvScaleX)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uTexMatrix"), 1, false, texMatrix, 0)

        val posLoc = GLES30.glGetAttribLocation(program, "aPosition")
        val uvLoc = GLES30.glGetAttribLocation(program, "aTexCoord")

        val stride = 4 * 4
        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 2, GLES30.GL_FLOAT, false, stride, quadBuffer)

        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(uvLoc)
        GLES30.glVertexAttribPointer(uvLoc, 2, GLES30.GL_FLOAT, false, stride, quadBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(posLoc)
        GLES30.glDisableVertexAttribArray(uvLoc)
    }

    private fun setupExternalVideoTexture() {
        releaseVideoSurface()
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        externalVideoTexId = tex[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalVideoTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(externalVideoTexId).apply {
            setOnFrameAvailableListener { newVideoFrameAvailable.set(true) }
        }
        val surf = Surface(st)
        videoSurfaceTexture = st
        videoSurface = surf
        onVideoSurfaceReady(surf)
    }

    fun releaseVideoSurface() {
        onVideoSurfaceReleased()
        videoSurface?.let { runCatching { it.release() } }
        videoSurface = null
        videoSurfaceTexture?.let { runCatching { it.release() } }
        videoSurfaceTexture = null
        lastVideoFrameMs = 0L
    }

    private fun resizeEyeFbo() {
        if (eyeFboId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(eyeFboId), 0)
        if (eyeColorTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(eyeColorTexId), 0)
        if (eyeDepthRbId != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(eyeDepthRbId), 0)
        eyeFboId = 0; eyeColorTexId = 0; eyeDepthRbId = 0
        setupEyeFbo()
    }

    private fun setupEyeFbo() {
        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        eyeFboId = fbos[0]

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        eyeColorTexId = textures[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeColorTexId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            eyeTexSize, eyeTexSize, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val rbs = IntArray(1)
        GLES30.glGenRenderbuffers(1, rbs, 0)
        eyeDepthRbId = rbs[0]
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, eyeDepthRbId)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, eyeTexSize, eyeTexSize)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, eyeFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, eyeColorTexId, 0
        )
        GLES30.glFramebufferRenderbuffer(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_RENDERBUFFER, eyeDepthRbId
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun buildGeometry() {
        // Floor grid (-12m .. +12m at y = -1.6m)
        val gridVerts = mutableListOf<Float>()
        val floorY = -1.6f
        for (i in -12..12) {
            val pos = i.toFloat()
            val isAxis = (i == 0)
            val r = if (isAxis) 0.1f else 0.08f
            val g = if (isAxis) 0.85f else 0.42f
            val b = if (isAxis) 1.0f else 0.65f
            // Z-parallel line
            gridVerts.addAll(listOf(pos, floorY, -12f, r, g, b, pos, floorY, 12f, r, g, b))
            // X-parallel line
            gridVerts.addAll(listOf(-12f, floorY, pos, r, g, b, 12f, floorY, pos, r, g, b))
        }
        // Subtle horizon ring at y = 0
        val segs = 48
        val ringR = 7.0f
        for (s in 0 until segs) {
            val a1 = (2.0 * Math.PI * s) / segs
            val a2 = (2.0 * Math.PI * (s + 1)) / segs
            gridVerts.addAll(
                listOf(
                    (cos(a1) * ringR).toFloat(), 0f, (sin(a1) * ringR).toFloat(), 0.25f, 0.35f, 0.7f,
                    (cos(a2) * ringR).toFloat(), 0f, (sin(a2) * ringR).toFloat(), 0.25f, 0.35f, 0.7f
                )
            )
        }
        gridVertexCount = gridVerts.size / 6
        gridBuffer = toFloatBuffer(gridVerts.toFloatArray())

        // Rotating front calibration cube (size 1.1m)
        cubeBuffer = toFloatBuffer(buildWireCube(0.55f, 0.0f, 0.92f, 1.0f))
        cubeVertexCount = 24

        // Tall vertical spatial beacon pillars
        beaconBuffer = toFloatBuffer(buildWirePillar(0.18f, 1.1f, 0.55f, 0.42f, 0.98f))
        beaconVertexCount = 24

        // Full-eye distortion quad (x, y, u, v)
        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
        quadBuffer = toFloatBuffer(quad)
    }

    private fun buildWireCube(h: Float, r: Float, g: Float, b: Float): FloatArray {
        return buildWireBox(h, h, h, r, g, b)
    }

    private fun buildWirePillar(hw: Float, hh: Float, r: Float, g: Float, b: Float): FloatArray {
        return buildWireBox(hw, hh, hw, r, g, b)
    }

    private fun buildWireBox(hx: Float, hy: Float, hz: Float, r: Float, g: Float, b: Float): FloatArray {
        val edges = listOf(
            // Bottom face
            floatArrayOf(-hx, -hy, -hz), floatArrayOf(hx, -hy, -hz),
            floatArrayOf(hx, -hy, -hz), floatArrayOf(hx, -hy, hz),
            floatArrayOf(hx, -hy, hz), floatArrayOf(-hx, -hy, hz),
            floatArrayOf(-hx, -hy, hz), floatArrayOf(-hx, -hy, -hz),
            // Top face
            floatArrayOf(-hx, hy, -hz), floatArrayOf(hx, hy, -hz),
            floatArrayOf(hx, hy, -hz), floatArrayOf(hx, hy, hz),
            floatArrayOf(hx, hy, hz), floatArrayOf(-hx, hy, hz),
            floatArrayOf(-hx, hy, hz), floatArrayOf(-hx, hy, -hz),
            // Vertical pillars
            floatArrayOf(-hx, -hy, -hz), floatArrayOf(-hx, hy, -hz),
            floatArrayOf(hx, -hy, -hz), floatArrayOf(hx, hy, -hz),
            floatArrayOf(hx, -hy, hz), floatArrayOf(hx, hy, hz),
            floatArrayOf(-hx, -hy, hz), floatArrayOf(-hx, hy, hz)
        )
        val out = FloatArray(edges.size * 6)
        edges.forEachIndexed { idx, v ->
            val base = idx * 6
            out[base] = v[0]
            out[base + 1] = v[1]
            out[base + 2] = v[2]
            out[base + 3] = r
            out[base + 4] = g
            out[base + 5] = b
        }
        return out
    }

    private fun toFloatBuffer(data: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
    }

    companion object {
        private const val SCENE_VERTEX_SHADER = """#version 300 es
            uniform mat4 uMvpMatrix;
            in vec3 aPosition;
            in vec3 aColor;
            out vec3 vColor;
            void main() {
                vColor = aColor;
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
            }
        """

        private const val SCENE_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            in vec3 vColor;
            out vec4 fragColor;
            void main() {
                fragColor = vec4(vColor, 1.0);
            }
        """

        private const val DISTORT_VERTEX_SHADER = """#version 300 es
            in vec2 aPosition;
            in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                vTexCoord = aTexCoord;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        private const val DISTORT_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uEyeTexture;
            uniform float uK1;
            uniform float uK2;
            uniform float uScale;
            uniform float uUvOffsetX;
            uniform float uUvScaleX;
            uniform mat4 uTexMatrix;
            in vec2 vTexCoord;
            out vec4 fragColor;

            void main() {
                vec2 centered = (vTexCoord - 0.5) * 2.0;
                float r2 = dot(centered, centered);
                float distortion = 1.0 + uK1 * r2 + uK2 * r2 * r2;
                vec2 distorted = (centered * distortion) / max(uScale, 0.25);
                vec2 uv = distorted * 0.5 + 0.5;

                // Circular lens vignette mask
                if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0 || r2 > 1.05) {
                    fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                    return;
                }

                float vignette = smoothstep(1.05, 0.85, r2);
                vec2 eyeUv = vec2(uUvOffsetX + uv.x * uUvScaleX, uv.y);
                vec2 tc = (uTexMatrix * vec4(eyeUv, 0.0, 1.0)).xy;
                vec4 texel = texture(uEyeTexture, tc);
                fragColor = vec4(texel.rgb * vignette, 1.0);
            }
        """

        private const val DISTORT_EXTERNAL_FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform samplerExternalOES uEyeTexture;
            uniform float uK1;
            uniform float uK2;
            uniform float uScale;
            uniform float uUvOffsetX;
            uniform float uUvScaleX;
            uniform mat4 uTexMatrix;
            in vec2 vTexCoord;
            out vec4 fragColor;

            void main() {
                vec2 centered = (vTexCoord - 0.5) * 2.0;
                float r2 = dot(centered, centered);
                float distortion = 1.0 + uK1 * r2 + uK2 * r2 * r2;
                vec2 distorted = (centered * distortion) / max(uScale, 0.25);
                vec2 uv = distorted * 0.5 + 0.5;

                // Circular lens vignette mask
                if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0 || r2 > 1.05) {
                    fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                    return;
                }

                float vignette = smoothstep(1.05, 0.85, r2);
                vec2 eyeUv = vec2(uUvOffsetX + uv.x * uUvScaleX, uv.y);
                vec2 tc = (uTexMatrix * vec4(eyeUv, 0.0, 1.0)).xy;
                vec4 texel = texture(uEyeTexture, tc);
                fragColor = vec4(texel.rgb * vignette, 1.0);
            }
        """
    }
}
