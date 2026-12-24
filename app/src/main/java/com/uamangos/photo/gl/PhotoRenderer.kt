package com.uamangos.photo.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import android.view.Surface
import com.uamangos.photo.camera.CameraController
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OpenGL ES 3.0 рендерер превью фронтальной камеры.
 *
 *  - Рисует OES-текстуру SurfaceTexture (кадры CameraX Preview) на квад с
 *    центр-кропом и зеркалированием фронтальной камеры.
 *  - Фрагментный шейдер выполняет сглаживание кожи (яркость/сила из
 *    [ScreenEffects.smoothing]).
 *  - При включённой AR-маске ([ScreenEffects.maskEnabled]) рисует очки
 *    (2D-полигоны) по координатам точек глаз (иррациональные центры 468/473
 *    либо центры глаз 33/133/362/263) и носа (переносица 168, кончик 1).
 *  - По нажатию кнопки съёмки читает кадровый буфер (glReadPixels) вместе
 *    со всеми эффектами и передаёт Bitmap в [CameraController.onPhotoCaptured].
 */
class PhotoRenderer(private val controller: CameraController) :
    GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    /** Ссылка на GLSurfaceView для requestRender(). */
    @Volatile
    var view: GLSurfaceView? = null

    private var cameraProgram = 0
    private var maskProgram = 0
    private var oesTextureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null

    @Volatile
    private var frameAvailable = false
    private val stMatrix = FloatArray(16)
    private val captureRequested = AtomicBoolean(false)

    private var viewWidth = 1
    private var viewHeight = 1

    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uTexMatrixLoc = 0
    private var uTextureLoc = 0
    private var uTexelSizeLoc = 0
    private var uSmoothingLoc = 0
    private var maskPositionLoc = 0
    private var maskColorLoc = 0

    private val cameraBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(6 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val fillAcc = Accumulator(2048)
    private val frameAcc = Accumulator(4096)

    init {
        Matrix.setIdentityM(stMatrix, 0)
    }

    fun requestCapture() {
        captureRequested.set(true)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Log.i(TAG, "onSurfaceCreated")
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        cameraProgram = createProgram(CAMERA_VERTEX_SHADER, CAMERA_FRAGMENT_SHADER)
        maskProgram = createProgram(MASK_VERTEX_SHADER, MASK_FRAGMENT_SHADER)

        aPositionLoc = GLES30.glGetAttribLocation(cameraProgram, "aPosition")
        aTexCoordLoc = GLES30.glGetAttribLocation(cameraProgram, "aTexCoord")
        uTexMatrixLoc = GLES30.glGetUniformLocation(cameraProgram, "uTexMatrix")
        uTextureLoc = GLES30.glGetUniformLocation(cameraProgram, "uTexture")
        uTexelSizeLoc = GLES30.glGetUniformLocation(cameraProgram, "uTexelSize")
        uSmoothingLoc = GLES30.glGetUniformLocation(cameraProgram, "uSmoothing")
        maskPositionLoc = GLES30.glGetAttribLocation(maskProgram, "aPosition")
        maskColorLoc = GLES30.glGetUniformLocation(maskProgram, "uColor")

        releaseCameraSurface()

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        oesTextureId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        val st = SurfaceTexture(oesTextureId)
        st.setOnFrameAvailableListener(this)
        surfaceTexture = st
        val surface = Surface(st)
        cameraSurface = surface
        controller.onCameraSurfaceReady(surface)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = max(1, width)
        viewHeight = max(1, height)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onFrameAvailable(st: SurfaceTexture?) {
        frameAvailable = true
        view?.requestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val st = surfaceTexture
        if (st != null && oesTextureId != 0) {
            if (frameAvailable) {
                frameAvailable = false
                try {
                    st.updateTexImage()
                    st.getTransformMatrix(stMatrix)
                } catch (t: Throwable) {
                    Log.w(TAG, "updateTexImage failed", t)
                }
            }
            drawCameraFrame()
            drawMask()
        }

        if (captureRequested.compareAndSet(true, false)) {
            val bitmap = readPixels()
            if (bitmap != null) {
                controller.onPhotoCaptured(bitmap)
            }
        }
    }

    private fun releaseCameraSurface() {
        cameraSurface?.release()
        cameraSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
    }

    // ---------------------------------------------------------------- camera

    private fun drawCameraFrame() {
        val aspectImg = controller.frameAspect.coerceIn(0.1f, 10f)
        val aspectView = viewWidth.toFloat() / viewHeight.toFloat()
        val k = max(1f, aspectView / aspectImg)
        val xmax = aspectImg * k / aspectView
        val ymax = k

        // Квад с зеркалированием по X (фронтальная камера) и UV-координатами
        // исходного (не зеркального) изображения. Текстура преобразуется stMatrix.
        val quad = floatArrayOf(
            xmax, ymax, 0f, 1f,    // TL (mirrored)
            xmax, -ymax, 0f, 0f,   // BL (mirrored)
            -xmax, -ymax, 1f, 0f,  // BR (mirrored)
            xmax, ymax, 0f, 1f,    // TL
            -xmax, -ymax, 1f, 0f,  // BR
            -xmax, ymax, 1f, 1f,   // TR (mirrored)
        )
        cameraBuffer.position(0)
        cameraBuffer.put(quad)
        cameraBuffer.position(0)

        GLES30.glUseProgram(cameraProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(uTextureLoc, 0)
        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)
        GLES30.glUniform2f(uTexelSizeLoc, 1f / 640f, 1f / 480f)
        GLES30.glUniform1f(uSmoothingLoc, controller.effects.smoothing.coerceIn(0f, 1f))

        GLES30.glEnableVertexAttribArray(aPositionLoc)
        GLES30.glEnableVertexAttribArray(aTexCoordLoc)
        cameraBuffer.position(0)
        GLES30.glVertexAttribPointer(aPositionLoc, 2, GLES30.GL_FLOAT, false, 16, cameraBuffer)
        cameraBuffer.position(2)
        GLES30.glVertexAttribPointer(aTexCoordLoc, 2, GLES30.GL_FLOAT, false, 16, cameraBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(aPositionLoc)
        GLES30.glDisableVertexAttribArray(aTexCoordLoc)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        GLES30.glUseProgram(0)
    }

    // ------------------------------------------------------------------ mask

    private fun drawMask() {
        if (!controller.effects.maskEnabled) return
        val landmarks = controller.latestLandmarks ?: return
        val pointCount = landmarks.size / 3
        if (pointCount < 468) return

        val aspectImg = controller.frameAspect.coerceIn(0.1f, 10f)
        val aspectView = viewWidth.toFloat() / viewHeight.toFloat()

        fun px(i: Int) = landmarks[i * 3] * aspectImg
        fun py(i: Int) = landmarks[i * 3 + 1]

        val eye1x: Float
        val eye1y: Float
        val eye2x: Float
        val eye2y: Float
        if (pointCount >= 478) {
            // Центры радужек: 468 (левый), 473 (правый).
            eye1x = px(468); eye1y = py(468)
            eye2x = px(473); eye2y = py(473)
        } else {
            eye1x = (px(33) + px(133)) * 0.5f
            eye1y = (py(33) + py(133)) * 0.5f
            eye2x = (px(362) + px(263)) * 0.5f
            eye2y = (py(362) + py(263)) * 0.5f
        }

        // Переносица (168) и кончик носа (1).
        val bridgeX = if (pointCount > 168) px(168) else (eye1x + eye2x) * 0.5f
        val bridgeY = if (pointCount > 168) py(168) else (eye1y + eye2y) * 0.5f
        val noseTipX = if (pointCount > 1) px(1) else bridgeX
        val noseTipY = if (pointCount > 1) py(1) else bridgeY + 0.1f

        val dx = eye2x - eye1x
        val dy = eye2y - eye1y
        val d = sqrt(dx * dx + dy * dy)
        if (d < 1e-4f) return
        val ex = dx / d
        val ey = dy / d
        // Перпендикуляр, направленный вниз по изображению (положительный Y).
        var qx = -ey
        var qy = ex
        if (qy < 0f) {
            qx = -qx
            qy = -qy
        }

        val midX = (eye1x + eye2x) * 0.5f
        val midY = (eye1y + eye2y) * 0.5f

        // Полуоси линз зависят от расстояния между глазами и длины носа.
        val noseLen = sqrt(
            (noseTipX - midX) * (noseTipX - midX) + (noseTipY - midY) * (noseTipY - midY),
        )
        val rx = d * 0.34f
        val ry = (noseLen * 0.55f).coerceIn(d * 0.20f, d * 0.36f)
        val thickness = d * 0.075f

        // Смещение перемычки по координате переносицы (168).
        val bridgeOffset = (((bridgeX - midX) * qx + (bridgeY - midY) * qy)).coerceIn(-0.35f * d, 0.35f * d)

        fillAcc.reset()
        frameAcc.reset()

        // Линзы: полупрозрачная заливка + рамка.
        addLens(eye1x, eye1y, rx, ry, ex, ey, qx, qy, thickness, aspectImg, aspectView)
        addLens(eye2x, eye2y, rx, ry, ex, ey, qx, qy, thickness, aspectImg, aspectView)

        // Перемычка (дуга очков) у переносицы.
        addBridge(midX, midY, bridgeOffset, d, ex, ey, qx, qy, aspectImg, aspectView)

        // Дужки, уходящие к вискам от внешних краёв линз.
        val outwardEye1 = if (eye1x < eye2x) -1f else 1f
        addTemple(eye1x, eye1y, outwardEye1, rx, d, ex, ey, qx, qy, aspectImg, aspectView)
        addTemple(eye2x, eye2y, -outwardEye1, rx, d, ex, ey, qx, qy, aspectImg, aspectView)

        drawAccumulator(fillAcc, 0.25f, 0.78f, 1.0f, 0.30f)
        drawAccumulator(frameAcc, 0.04f, 0.05f, 0.09f, 0.90f)
    }

    private fun addLens(
        cx: Float, cy: Float,
        rx: Float, ry: Float,
        ex: Float, ey: Float,
        qx: Float, qy: Float,
        thickness: Float,
        aspectImg: Float,
        aspectView: Float,
    ) {
        val segments = 28
        val centerClip = toClip(cx, cy, aspectImg, aspectView)
        var prevOuter = pointOnEllipse(cx, cy, rx, ry, 0f, ex, ey, qx, qy)
        var prevInner = pointOnEllipse(
            cx, cy, max(0.01f, rx - thickness), max(0.01f, ry - thickness), 0f, ex, ey, qx, qy,
        )
        var prevOuterClip = toClip(prevOuter[0], prevOuter[1], aspectImg, aspectView)
        var prevInnerClip = toClip(prevInner[0], prevInner[1], aspectImg, aspectView)

        for (i in 1..segments) {
            val angle = (Math.PI * 2.0 * i / segments).toFloat()
            val outer = pointOnEllipse(cx, cy, rx, ry, angle, ex, ey, qx, qy)
            val inner = pointOnEllipse(
                cx, cy, max(0.01f, rx - thickness), max(0.01f, ry - thickness), angle, ex, ey, qx, qy,
            )
            val outerClip = toClip(outer[0], outer[1], aspectImg, aspectView)
            val innerClip = toClip(inner[0], inner[1], aspectImg, aspectView)

            // Заливка линзы (треугольник от центра).
            fillAcc.triangle(centerClip[0], centerClip[1], prevOuterClip[0], prevOuterClip[1], outerClip[0], outerClip[1])

            // Рамка линзы (квад между внешним и внутренним эллипсами).
            frameAcc.quad(
                prevOuterClip[0], prevOuterClip[1],
                prevInnerClip[0], prevInnerClip[1],
                innerClip[0], innerClip[1],
                outerClip[0], outerClip[1],
            )

            prevOuterClip = outerClip
            prevInnerClip = innerClip
        }
    }

    private fun pointOnEllipse(
        cx: Float, cy: Float,
        rx: Float, ry: Float,
        angle: Float,
        ex: Float, ey: Float,
        qx: Float, qy: Float,
    ): FloatArray {
        val a = cos(angle) * rx
        val b = sin(angle) * ry
        return floatArrayOf(cx + ex * a + qx * b, cy + ey * a + qy * b)
    }

    private fun addBridge(
        midX: Float, midY: Float, offset: Float,
        d: Float, ex: Float, ey: Float,
        qx: Float, qy: Float,
        aspectImg: Float, aspectView: Float,
    ) {
        val halfLen = 0.15f * d
        val halfThick = 0.04f * d
        val c0 = toClip(midX - ex * halfLen + qx * (offset - halfThick), midY - ey * halfLen + qy * (offset - halfThick), aspectImg, aspectView)
        val c1 = toClip(midX + ex * halfLen + qx * (offset - halfThick), midY + ey * halfLen + qy * (offset - halfThick), aspectImg, aspectView)
        val c2 = toClip(midX + ex * halfLen + qx * (offset + halfThick), midY + ey * halfLen + qy * (offset + halfThick), aspectImg, aspectView)
        val c3 = toClip(midX - ex * halfLen + qx * (offset + halfThick), midY - ey * halfLen + qy * (offset + halfThick), aspectImg, aspectView)
        frameAcc.quad(c0[0], c0[1], c1[0], c1[1], c2[0], c2[1], c3[0], c3[1])
    }

    private fun addTemple(
        eyeX: Float, eyeY: Float, outward: Float,
        rx: Float, d: Float,
        ex: Float, ey: Float,
        qx: Float, qy: Float,
        aspectImg: Float, aspectView: Float,
    ) {
        val start = rx * 0.92f
        val end = rx + 0.55f * d
        val halfThick = 0.035f * d
        val c0 = toClip(eyeX + ex * outward * start + qx * (0f - halfThick), eyeY + ey * outward * start + qy * (0f - halfThick), aspectImg, aspectView)
        val c1 = toClip(eyeX + ex * outward * end + qx * (0f - halfThick), eyeY + ey * outward * end + qy * (0f - halfThick), aspectImg, aspectView)
        val c2 = toClip(eyeX + ex * outward * end + qx * (0f + halfThick), eyeY + ey * outward * end + qy * (0f + halfThick), aspectImg, aspectView)
        val c3 = toClip(eyeX + ex * outward * start + qx * (0f + halfThick), eyeY + ey * outward * start + qy * (0f + halfThick), aspectImg, aspectView)
        frameAcc.quad(c0[0], c0[1], c1[0], c1[1], c2[0], c2[1], c3[0], c3[1])
    }

    /**
     * Перевод метрических координат (mx в [0, aspectImg], my в [0, 1],
     * начало сверху) в NDC-координаты экрана с зеркалированием фронтальной
     * камеры и центр-кропом (тем же, что для квада превью).
     */
    private fun toClip(mx: Float, my: Float, aspectImg: Float, aspectView: Float): FloatArray {
        val nx = mx / aspectImg                 // 0..1 по ширине кадра
        val nxMirrored = 1f - nx                // зеркало фронтальной камеры
        val k = max(1f, aspectView / aspectImg)
        val xNdc = 2f * (nxMirrored - 0.5f) * aspectImg * k / aspectView
        val yNdc = 2f * (0.5f - my) * k
        return floatArrayOf(xNdc, yNdc)
    }

    private fun drawAccumulator(acc: Accumulator, r: Float, g: Float, b: Float, a: Float) {
        if (acc.count == 0) return
        acc.buffer.position(0)
        acc.buffer.put(acc.data, 0, acc.count)
        acc.buffer.position(0)

        GLES30.glUseProgram(maskProgram)
        GLES30.glUniform4f(maskColorLoc, r, g, b, a)
        GLES30.glEnableVertexAttribArray(maskPositionLoc)
        GLES30.glVertexAttribPointer(maskPositionLoc, 2, GLES30.GL_FLOAT, false, 0, acc.buffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, acc.count / 2)
        GLES30.glDisableVertexAttribArray(maskPositionLoc)
        GLES30.glUseProgram(0)
    }

    // --------------------------------------------------------------- capture

    private fun readPixels(): Bitmap? {
        val w = viewWidth
        val h = viewHeight
        if (w <= 0 || h <= 0) return null
        val buffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        buffer.position(0)
        val bytes = ByteArray(w * h * 4)
        buffer.get(bytes)

        val pixels = IntArray(w * h)
        var out = 0
        for (y in 0 until h) {
            val srcRow = (h - 1 - y) * w * 4 // переворот по Y (GL снизу вверх)
            for (x in 0 until w) {
                val o = srcRow + x * 4
                val r = bytes[o].toInt() and 0xFF
                val g = bytes[o + 1].toInt() and 0xFF
                val b = bytes[o + 2].toInt() and 0xFF
                pixels[out++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        return bitmap
    }

    // ---------------------------------------------------------------- shaders

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES30.glGetProgramInfoLog(program)}")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}")
        }
        return shader
    }

    private class Accumulator(capacityFloats: Int) {
        val data = FloatArray(capacityFloats)
        var count = 0
        val buffer: FloatBuffer =
            ByteBuffer.allocateDirect(capacityFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun reset() {
            count = 0
        }

        fun triangle(
            x1: Float, y1: Float,
            x2: Float, y2: Float,
            x3: Float, y3: Float,
        ) {
            if (count + 6 > data.size) return
            data[count++] = x1; data[count++] = y1
            data[count++] = x2; data[count++] = y2
            data[count++] = x3; data[count++] = y3
        }

        fun quad(
            x1: Float, y1: Float,
            x2: Float, y2: Float,
            x3: Float, y3: Float,
            x4: Float, y4: Float,
        ) {
            triangle(x1, y1, x2, y2, x3, y3)
            triangle(x1, y1, x3, y3, x4, y4)
        }
    }

    companion object {
        private const val TAG = "PhotoRenderer"

        private const val CAMERA_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTexMatrix;
out vec2 vTexCoord;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
}
"""

        private const val CAMERA_FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTexture;
uniform vec2 uTexelSize;
uniform float uSmoothing;
in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    vec3 center = texture(uTexture, vTexCoord).rgb;
    float s = clamp(uSmoothing, 0.0, 1.0);
    if (s <= 0.01) {
        fragColor = vec4(center, 1.0);
        return;
    }
    vec2 stepSize = uTexelSize * mix(1.0, 4.0, s);
    vec3 acc = center * 4.0;
    float wsum = 4.0;
    acc += texture(uTexture, vTexCoord + vec2(stepSize.x, 0.0)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(-stepSize.x, 0.0)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(0.0, stepSize.y)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(0.0, -stepSize.y)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(stepSize.x, stepSize.y)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(-stepSize.x, stepSize.y)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(stepSize.x, -stepSize.y)).rgb; wsum += 1.0;
    acc += texture(uTexture, vTexCoord + vec2(-stepSize.x, -stepSize.y)).rgb; wsum += 1.0;
    vec3 blurred = acc / wsum;
    vec3 color = mix(center, blurred, s * 0.9);
    fragColor = vec4(color, 1.0);
}
"""

        private const val MASK_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPosition;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

        private const val MASK_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 fragColor;
void main() {
    fragColor = uColor;
}
"""
    }
}
