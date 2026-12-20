package com.ailefilmi.app

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class GlException(msg: String) : RuntimeException(msg)

/** EGL ortamı: kodlayıcının giriş yüzeyine çizilebilen (RECORDABLE) bir GLES2 bağlamı. */
class EglCore {
    val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val config: EGLConfig
    val context: EGLContext

    init {
        if (display == EGL14.EGL_NO_DISPLAY) throw GlException("EGL ekranı yok")
        val v = IntArray(2)
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) throw GlException("eglInitialize başarısız")
        config = choose(true) ?: choose(false) ?: throw GlException("Uygun EGL yapılandırması yok")
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        if (context == EGL14.EGL_NO_CONTEXT) throw GlException("EGL bağlamı oluşturulamadı: 0x${Integer.toHexString(EGL14.eglGetError())}")
    }

    private fun choose(alpha: Boolean): EGLConfig? {
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, if (alpha) 8 else 0,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0) || n[0] < 1) return null
        return configs[0]
    }

    fun windowSurface(surface: Surface): EGLSurface {
        val s = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (s == null || s == EGL14.EGL_NO_SURFACE) throw GlException("Pencere yüzeyi oluşturulamadı: 0x${Integer.toHexString(EGL14.eglGetError())}")
        return s
    }

    fun makeCurrent(s: EGLSurface) {
        if (!EGL14.eglMakeCurrent(display, s, s, context)) throw GlException("eglMakeCurrent başarısız: 0x${Integer.toHexString(EGL14.eglGetError())}")
    }

    fun presentationTime(s: EGLSurface, ns: Long) {
        EGLExt.eglPresentationTimeANDROID(display, s, ns)
    }

    fun swap(s: EGLSurface) {
        if (!EGL14.eglSwapBuffers(display, s)) throw GlException("eglSwapBuffers başarısız: 0x${Integer.toHexString(EGL14.eglGetError())}")
    }

    fun releaseSurface(s: EGLSurface) {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, s)
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }

    companion object {
        const val EGL_RECORDABLE_ANDROID = 0x3142
    }
}

/** Tam ekran dörtgen ve küçük GL yardımcıları. */
object Gl {
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }

    fun check(op: String) {
        val e = GLES20.glGetError()
        if (e != GLES20.GL_NO_ERROR) throw GlException("$op: GL hatası 0x${Integer.toHexString(e)}")
    }

    fun drawQuad(program: Program) {
        val loc = program.attrib("aPos")
        GLES20.glEnableVertexAttribArray(loc)
        GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(loc)
    }

    fun newTexture(target: Int = GLES20.GL_TEXTURE_2D): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(target, t[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    fun externalTexture(): Int = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)

    /** Bitmap'i dokuya yükler (Android bitmap'leri ön-çarpımlıdır). Bitmap'in 0. satırı t=0'dadır. */
    fun upload(bmp: Bitmap): Int {
        val t = newTexture()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        check("texImage2D ${bmp.width}x${bmp.height}")
        return t
    }

    fun deleteTexture(t: Int) {
        if (t != 0) GLES20.glDeleteTextures(1, intArrayOf(t), 0)
    }

    fun maxTextureSize(): Int {
        val v = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, v, 0)
        return v[0]
    }
}

/** Dokuya çizim hedefi. */
class Fbo(val w: Int, val h: Int) {
    val tex = Gl.newTexture()
    val fb: Int

    init {
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val f = IntArray(1)
        GLES20.glGenFramebuffers(1, f, 0)
        fb = f[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        val st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) throw GlException("FBO eksik: 0x${Integer.toHexString(st)} (${w}x$h)")
    }

    fun bind() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb)
        GLES20.glViewport(0, 0, w, h)
    }

    fun release() {
        GLES20.glDeleteFramebuffers(1, intArrayOf(fb), 0)
        Gl.deleteTexture(tex)
    }
}

class Program(vs: String, fs: String, val name: String) {
    val id: Int
    private val uniforms = HashMap<String, Int>()
    private val attribs = HashMap<String, Int>()

    init {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, v)
        GLES20.glAttachShader(id, f)
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(id)
            GLES20.glDeleteProgram(id)
            throw GlException("$name bağlanamadı: $log")
        }
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(s)
            GLES20.glDeleteShader(s)
            throw GlException("$name derlenemedi: $log")
        }
        return s
    }

    fun use() = GLES20.glUseProgram(id)
    fun attrib(n: String) = attribs.getOrPut(n) { GLES20.glGetAttribLocation(id, n) }
    fun u(n: String) = uniforms.getOrPut(n) { GLES20.glGetUniformLocation(id, n) }

    fun set(n: String, v: Float) = GLES20.glUniform1f(u(n), v)
    fun set(n: String, a: Float, b: Float) = GLES20.glUniform2f(u(n), a, b)
    fun set(n: String, a: Float, b: Float, c: Float, d: Float) = GLES20.glUniform4f(u(n), a, b, c, d)
    fun setMat(n: String, m: FloatArray) = GLES20.glUniformMatrix4fv(u(n), 1, false, m, 0)

    fun tex(n: String, unit: Int, texture: Int, target: Int = GLES20.GL_TEXTURE_2D) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform1i(u(n), unit)
    }

    fun release() = GLES20.glDeleteProgram(id)
}
