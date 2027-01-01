package eightbitlab.com.blurview

import android.content.Context
import android.graphics.SurfaceTexture
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import android.util.Log
import android.opengl.EGL14 as E
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES30 as GL
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface

internal class StudioGpu(
    app: Context,
    private val output: SurfaceTexture,
    fragment: String,
    private val onReady: (Surface) -> Unit,
    private val onPresented: () -> Unit,
    private val onFailure: (Throwable) -> Unit
) {
    private companion object {
        // Access only on studio-egl. All panes use the same native EGL display.
        private var sharedDisplay = E.EGL_NO_DISPLAY
        private var displayUsers = 0
        private data class Binary(val key: String, val format: Int, val bytes: ByteArray)
        private var compiled: Binary? = null
        val main = Handler(Looper.getMainLooper())
        val worker = Handler(HandlerThread("studio-egl").apply { start() }.looper)

        const val VERTEX = """#version 300 es
            out vec2 uv;
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                uv = p;
                gl_Position = vec4(2.0 * p.x - 1.0, 1.0 - 2.0 * p.y, 0.0, 1.0);
            }
        """
        // FBO 的第零行保存画面顶部。此处 uv.y 为 1，再由生产者矩阵处理翻转和裁剪。
        const val COPY = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform highp samplerExternalOES cameraFrame;
            uniform mat4 transform;
            in vec2 uv;
            out vec4 pixel;
            void main() {
                pixel = texture(cameraFrame, (transform * vec4(uv, 0.0, 1.0)).xy);
            }
        """
    }

    private var display = E.EGL_NO_DISPLAY
    private var context = E.EGL_NO_CONTEXT
    private var window = E.EGL_NO_SURFACE
    private lateinit var config: EGLConfig
    private var input: SurfaceTexture? = null
    private var producer: Surface? = null
    private val textures = IntArray(2)
    private val framebuffer = IntArray(1)
    private val matrix = FloatArray(16)
    private var copyProgram = 0
    private var transform = 0
    private var program = 0
    private var presented = false
    private val locations = mutableMapOf<String, Int>()
    private var w = 0
    private var h = 0
    private var sw = 0
    private var sh = 0
    @Volatile private var closed = false
    @Volatile private var failed = false
    private var pending: Runnable? = null
    private var scheduled = false
    private val render = Runnable {
        scheduled = false
        runGpu { draw() }
    }

    init {
        worker.post { runGpu { initialize(fragment, File(app.cacheDir, "studio-gles.bin")) } }
    }

    fun configure(width: Int, height: Int, sourceWidth: Int, sourceHeight: Int,
                  uniforms: Map<String, FloatArray>) {
        if (closed || failed) return
        pending?.let { worker.removeCallbacks(it) }
        val values = uniforms.mapValues { it.value.copyOf() }
        val update = object : Runnable {
            override fun run() = runGpu {
                if (w != width || h != height) {
                    output.setDefaultBufferSize(width, height)
                    createWindow()
                    w = width
                    h = height
                } else bind()
                if (sw != sourceWidth || sh != sourceHeight) {
                    sw = sourceWidth
                    sh = sourceHeight
                    checkNotNull(input).setDefaultBufferSize(sw, sh)
                    allocateTexture()
                }
                upload(values)
                checkGl()
                main.post {
                    if (!closed && !failed && pending === this) {
                        pending = null
                        onReady(checkNotNull(producer))
                    }
                }
            }
        }
        pending = update
        worker.post(update)
    }

    private fun upload(values: Map<String, FloatArray>) {
        GL.glUseProgram(program)
        for ((name, value) in values) {
            val loc = locations.getOrPut(name) { GL.glGetUniformLocation(program, name) }
            if (loc < 0) continue
            if (value.size == 2) GL.glUniform2fv(loc, 1, value, 0)
            else GL.glUniform4fv(loc, value.size / 4, value, 0)
        }
    }

    // The backdrop is unchanged during magnification. Only project it through
    // the current outline, without re-capturing the view or stretching the corners.
    private var outlineFrame: Runnable? = null

    fun reshape(values: Map<String, FloatArray>) {
        outlineFrame?.let { worker.removeCallbacks(it) }
        val frame = Runnable {
            runGpu {
                bind()
                upload(values)
                if (presented && !scheduled) composite()
            }
        }
        outlineFrame = frame
        worker.post(frame)
    }

    private fun initialize(fragment: String, cache: File) {
        if (displayUsers == 0) {
            val next = E.eglGetDisplay(E.EGL_DEFAULT_DISPLAY)
            egl(next != E.EGL_NO_DISPLAY && E.eglInitialize(next, null, 0, null, 0))
            sharedDisplay = next
        }
        displayUsers++
        display = sharedDisplay
        val attrs = intArrayOf(
            E.EGL_RED_SIZE, 8, E.EGL_GREEN_SIZE, 8, E.EGL_BLUE_SIZE, 8, E.EGL_ALPHA_SIZE, 8,
            E.EGL_SURFACE_TYPE, E.EGL_WINDOW_BIT,
            E.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, E.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        egl(E.eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0))
        config = checkNotNull(configs[0]) { "No RGBA8 GLES3 window config" }
        context = E.eglCreateContext(display, config, E.EGL_NO_CONTEXT,
            intArrayOf(E.EGL_CONTEXT_CLIENT_VERSION, 3, E.EGL_NONE), 0)
        egl(context != E.EGL_NO_CONTEXT)
        createWindow()
        copyProgram = link(COPY)
        transform = GL.glGetUniformLocation(copyProgram, "transform")
        program = studioProgram(fragment, cache)
        GL.glUseProgram(program)
        GL.glUniform1i(GL.glGetUniformLocation(program, "desktopTexture"), 0)
        GL.glGenTextures(2, textures, 0)
        setupTexture(GL_TEXTURE_EXTERNAL_OES, textures[0], GL.GL_LINEAR)
        setupTexture(GL.GL_TEXTURE_2D, textures[1], GL.GL_LINEAR_MIPMAP_LINEAR)
        GL.glGenFramebuffers(1, framebuffer, 0)
        checkGl()
        val source = SurfaceTexture(textures[0])
        input = source
        producer = Surface(source)
        source.setOnFrameAvailableListener({
            if (!closed && !failed && !scheduled) {
                scheduled = true
                worker.post(render)
            }
        }, worker)
    }

    private fun createWindow() {
        if (window != E.EGL_NO_SURFACE) {
            egl(E.eglMakeCurrent(display, E.EGL_NO_SURFACE, E.EGL_NO_SURFACE, E.EGL_NO_CONTEXT))
            egl(E.eglDestroySurface(display, window))
        }
        window = E.eglCreateWindowSurface(display, config, output, intArrayOf(E.EGL_NONE), 0)
        egl(window != E.EGL_NO_SURFACE)
        bind()
    }

    private fun bind() = egl(E.eglMakeCurrent(display, window, window, context))

    private fun setupTexture(target: Int, name: Int, minFilter: Int) {
        GL.glBindTexture(target, name)
        GL.glTexParameteri(target, GL.GL_TEXTURE_MIN_FILTER, minFilter)
        GL.glTexParameteri(target, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
    }

    private fun allocateTexture() {
        GL.glBindTexture(GL.GL_TEXTURE_2D, textures[1])
        GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA8, sw, sh, 0,
            GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, null)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, framebuffer[0])
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0,
            GL.GL_TEXTURE_2D, textures[1], 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
    }

    private fun draw() {
        bind()
        val source = checkNotNull(input)
        source.updateTexImage()
        source.getTransformMatrix(matrix)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, framebuffer[0])
        GL.glViewport(0, 0, sw, sh)
        GL.glUseProgram(copyProgram)
        GL.glUniformMatrix4fv(transform, 1, false, matrix, 0)
        GL.glBindTexture(GL_TEXTURE_EXTERNAL_OES, textures[0])
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
        GL.glBindTexture(GL.GL_TEXTURE_2D, textures[1])
        GL.glGenerateMipmap(GL.GL_TEXTURE_2D)
        composite()
    }

    private fun composite() {
        GL.glViewport(0, 0, w, h)
        GL.glUseProgram(program)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
        checkGl()
        egl(E.eglSwapBuffers(display, window))
        if (!presented) {
            presented = true
            main.post { if (!closed && !failed) onPresented() }
        }
    }

    private fun studioProgram(fragment: String, cache: File): Int {
        val count = IntArray(1)
        GL.glGetIntegerv(GL.GL_NUM_PROGRAM_BINARY_FORMATS, count, 0)
        if (count[0] == 0) return link(fragment)
        val key = GL.glGetString(GL.GL_RENDERER) + GL.glGetString(GL.GL_VERSION) + VERTEX + fragment
        val prior = compiled ?: if (cache.isFile) {
            try {
                cache.inputStream().buffered().let { java.io.DataInputStream(it) }.use {
                    Binary(it.readUTF(), it.readInt(), it.readBytes())
                }
            } catch (error: IOException) {
                Log.w("LumeStudio", "Cannot read driver cache", error)
                null
            }
        } else null
        if (prior != null && prior.key == key) {
            val candidate = GL.glCreateProgram()
            val bytes = ByteBuffer.allocateDirect(prior.bytes.size)
            bytes.put(prior.bytes)
            bytes.rewind()
            GL.glProgramBinary(candidate, prior.format, bytes, prior.bytes.size)
            val status = IntArray(1)
            GL.glGetProgramiv(candidate, GL.GL_LINK_STATUS, status, 0)
            val error = GL.glGetError()
            if (status[0] != 0 && error == GL.GL_NO_ERROR) {
                compiled = prior
                return candidate
            }
            Log.w("LumeStudio", "Driver rejected cached program: $error ${GL.glGetProgramInfoLog(candidate)}")
            GL.glDeleteProgram(candidate)
        }
        val id = link(fragment, true)
        val length = IntArray(1)
        GL.glGetProgramiv(id, GL.GL_PROGRAM_BINARY_LENGTH, length, 0)
        if (length[0] <= 0) return id
        val format = IntArray(1)
        val data = ByteBuffer.allocateDirect(length[0])
        GL.glGetProgramBinary(id, data.capacity(), length, 0, format, 0, data)
        if (length[0] <= 0) return id
        val bytes = ByteArray(length[0])
        data.rewind()
        data.get(bytes)
        compiled = Binary(key, format[0], bytes)
        try {
            cache.outputStream().buffered().let { java.io.DataOutputStream(it) }.use {
                it.writeUTF(key)
                it.writeInt(format[0])
                it.write(bytes)
            }
        } catch (error: IOException) {
            Log.w("LumeStudio", "Cannot persist driver program", error)
        }
        return id
    }

    private fun link(fragment: String, cacheable: Boolean = false): Int {
        val id = GL.glCreateProgram()
        val status = IntArray(1)
        fun attach(type: Int, source: String) {
            val shader = GL.glCreateShader(type)
            GL.glShaderSource(shader, source)
            GL.glCompileShader(shader)
            GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { "Shader compile failed ${GL.glGetShaderInfoLog(shader)}" }
            GL.glAttachShader(id, shader)
            GL.glDeleteShader(shader)
        }
        attach(GL.GL_VERTEX_SHADER, VERTEX)
        attach(GL.GL_FRAGMENT_SHADER, fragment)
        if (cacheable) GL.glProgramParameteri(id, GL.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL.GL_TRUE)
        GL.glLinkProgram(id)
        GL.glGetProgramiv(id, GL.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Shader link failed ${GL.glGetProgramInfoLog(id)}" }
        return id
    }

    private fun egl(ok: Boolean) = check(ok) { "EGL error 0x${E.eglGetError().toString(16)}" }

    private fun checkGl() {
        val error = GL.glGetError()
        check(error == GL.GL_NO_ERROR) { "GL error 0x${error.toString(16)}" }
    }

    private fun runGpu(action: () -> Unit) {
        if (closed || failed) return
        try {
            action()
        } catch (error: Throwable) {
            failed = true
            main.post {
                if (!closed) {
                    release()
                    onFailure(error)
                }
            }
        }
    }

    fun release() {
        if (closed) return
        closed = true
        pending?.let { worker.removeCallbacks(it) }
        pending = null
        worker.post {
            input?.setOnFrameAvailableListener(null)
            producer?.release()
            input?.release()
            if (display != E.EGL_NO_DISPLAY) {
                if (context != E.EGL_NO_CONTEXT && E.eglGetCurrentContext() == context) {
                    E.eglMakeCurrent(display, E.EGL_NO_SURFACE, E.EGL_NO_SURFACE, E.EGL_NO_CONTEXT)
                }
                if (window != E.EGL_NO_SURFACE) E.eglDestroySurface(display, window)
                // 每个实例独占一个上下文，销毁时一并回收纹理、帧缓冲和程序。
                if (context != E.EGL_NO_CONTEXT) E.eglDestroyContext(display, context)
                displayUsers--
                if (displayUsers == 0) {
                    E.eglTerminate(display)
                    sharedDisplay = E.EGL_NO_DISPLAY
                }
                display = E.EGL_NO_DISPLAY
            }
        }
    }
}
