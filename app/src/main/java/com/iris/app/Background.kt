package com.iris.app

import android.opengl.GLES11Ext
import android.opengl.GLES20
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Draws the ARCore camera picture behind everything else. */
class Background {
    /** Dims the live camera layer by 50%; detection still receives the original frame. */
    var cameraBrightness = 0.50f
    var textureId = 0
        private set
    private var program = 0
    private val quad = buffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }
    private val uv = buffer()
    private var hasUv = false

    private fun buffer(): FloatBuffer =
        ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun shader(type: Int, code: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, code)
        GLES20.glCompileShader(s)
        return s
    }

    fun create() {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
            "attribute vec4 p; attribute vec2 t; varying vec2 v;" +
            "void main() { gl_Position = p; v = t; }"))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 v; uniform samplerExternalOES s; uniform float b;" +
            "void main() { vec4 c = texture2D(s, v); gl_FragColor = vec4(c.rgb * b, c.a); }"))
        GLES20.glLinkProgram(program)
        hasUv = false
    }

    fun draw(frame: Frame) {
        if (frame.timestamp == 0L) return
        if (!hasUv || frame.hasDisplayGeometryChanged()) {
            quad.position(0); uv.position(0)
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad,
                Coordinates2d.TEXTURE_NORMALIZED, uv)
            hasUv = true
        }
        quad.position(0); uv.position(0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(program)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "b"), cameraBrightness.coerceIn(0.5f, 1f))
        val p = GLES20.glGetAttribLocation(program, "p")
        val t = GLES20.glGetAttribLocation(program, "t")
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glEnableVertexAttribArray(t)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}
