package io.github.androiddesktop;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Samples the virtual display's external texture at the requested rate.
 * The output is an ordinary TextureView surface, so desktop alpha and RenderEffect still apply.
 *
 * WebView hardware capture: Chromium's software-draw deprecation guidance
 * https://chromium.googlesource.com/chromium/src/+/refs/tags/108.0.5359.153/android_webview/docs/software_draw_deprecated.md
 */
final class DesktopHtmlWallpaperRenderer {
    interface Listener {
        void onInputReady(DesktopHtmlWallpaperRenderer renderer, Surface input, int width, int height);
        void onInputResized(DesktopHtmlWallpaperRenderer renderer, int width, int height, long request);
        void onError(DesktopHtmlWallpaperRenderer renderer, String operation, RuntimeException error);
        void onClosed(DesktopHtmlWallpaperRenderer renderer);
    }

    private static final String TAG = "AndroiddesktopHtmlWallpaper";
    private static final String VERTEX_SHADER =
        "attribute vec4 aPosition; attribute vec4 aTexCoord; uniform mat4 uTexMatrix;"
        + "varying vec2 vTexCoord; void main(){gl_Position=aPosition;"
        + "vTexCoord=(uTexMatrix*aTexCoord).xy;}";
    private static final String FRAGMENT_SHADER =
        "#extension GL_OES_EGL_image_external : require\n"
        + "precision mediump float; varying vec2 vTexCoord;"
        + "uniform samplerExternalOES uTexture;"
        + "void main(){gl_FragColor=texture2D(uTexture,vTexCoord);}";

    private final SurfaceTexture outputTexture;
    private final Listener listener;
    private final HandlerThread thread = new HandlerThread("html-wallpaper-egl");
    private final FloatBuffer vertices;
    private final float[] matrix = new float[16];
    private final int initialWidth;
    private final int initialHeight;
    private Handler handler;
    private volatile boolean closed;
    private boolean failed;
    private Surface outputSurface;
    private Surface inputSurface;
    private SurfaceTexture inputTexture;
    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private EGLConfig eglConfig;
    private int textureId;
    private int program;
    private int positionHandle;
    private int texCoordHandle;
    private int matrixHandle;
    private int samplerHandle;
    private int outputWidth;
    private int outputHeight;
    private int targetFps;
    private boolean active;
    private boolean dirty;
    private boolean scheduled;
    private long nextDrawNs;
    private long lastDrawStartNs;

    DesktopHtmlWallpaperRenderer(
            SurfaceTexture output, int width, int height, int fps, boolean active, Listener listener) {
        this.outputTexture = output;
        this.initialWidth = width;
        this.initialHeight = height;
        this.outputWidth = width;
        this.outputHeight = height;
        this.targetFps = fps;
        this.active = active;
        this.listener = listener;
        float[] data = {
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
        };
        vertices = ByteBuffer.allocateDirect(data.length * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
        vertices.put(data).position(0);
    }

    void start() {
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> {
            if (closed) return;
            try {
                initialize();
                if (!closed) listener.onInputReady(this, inputSurface, initialWidth, initialHeight);
            } catch (RuntimeException error) {
                fail("EGL initialization", error);
            }
        });
    }

    void setTargetFps(int fps) {
        Handler current = handler;
        if (current == null || closed) return;
        current.post(() -> {
            if (closed || failed) return;
            targetFps = fps;
            nextDrawNs = lastDrawStartNs == 0 ? 0 : lastDrawStartNs + intervalNs();
            handler.removeCallbacks(drawTask);
            scheduled = false;
            scheduleIfNeeded();
        });
    }

    void setActive(boolean value) {
        Handler current = handler;
        if (current == null || closed) return;
        current.post(() -> {
            if (closed || failed) return;
            active = value;
            if (!active) {
                handler.removeCallbacks(drawTask);
                scheduled = false;
            } else {
                nextDrawNs = 0;
                scheduleIfNeeded();
            }
        });
    }

    void resize(int width, int height, long request) {
        Handler current = handler;
        if (current == null || closed || width <= 0 || height <= 0) return;
        current.post(() -> {
            if (closed || failed) return;
            try {
                if (outputWidth != width || outputHeight != height) {
                    recreateOutputSurface();
                }
                outputWidth = width;
                outputHeight = height;
                inputTexture.setDefaultBufferSize(width, height);
                listener.onInputResized(this, width, height, request);
            } catch (RuntimeException error) {
                fail("texture resize", error);
            }
        });
    }

    private void initialize() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) throw eglError("eglGetDisplay");
        int[] versions = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, versions, 0, versions, 1)) {
            throw eglError("eglInitialize");
        }
        int[] configAttrs = {
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, configAttrs, 0, configs, 0, 1, count, 0)
                || count[0] == 0) {
            throw eglError("eglChooseConfig");
        }
        eglConfig = configs[0];
        int[] contextAttrs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            contextAttrs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw eglError("eglCreateContext");
        outputSurface = new Surface(outputTexture);
        int[] surfaceAttrs = {EGL14.EGL_NONE};
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, outputSurface,
            surfaceAttrs, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) throw eglError("eglCreateWindowSurface");
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw eglError("eglMakeCurrent");
        }

        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER);
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition");
        texCoordHandle = GLES20.glGetAttribLocation(program, "aTexCoord");
        matrixHandle = GLES20.glGetUniformLocation(program, "uTexMatrix");
        samplerHandle = GLES20.glGetUniformLocation(program, "uTexture");
        if (positionHandle < 0 || texCoordHandle < 0 || matrixHandle < 0 || samplerHandle < 0) {
            throw new IllegalStateException("Shader attribute or uniform missing");
        }
        int[] names = new int[1];
        GLES20.glGenTextures(1, names, 0);
        textureId = names[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        checkGl("create external texture");
        inputTexture = new SurfaceTexture(textureId);
        inputTexture.setDefaultBufferSize(initialWidth, initialHeight);
        inputTexture.setOnFrameAvailableListener(surface -> {
            if (closed || failed) return;
            dirty = true;
            scheduleIfNeeded();
        }, handler);
        inputSurface = new Surface(inputTexture);
    }

    private void recreateOutputSurface() {
        if (!EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT)) throw eglError("eglMakeCurrent detach");
        if (!EGL14.eglDestroySurface(eglDisplay, eglSurface)) throw eglError("eglDestroySurface");
        eglSurface = EGL14.EGL_NO_SURFACE;
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, outputSurface,
            new int[] {EGL14.EGL_NONE}, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) throw eglError("eglCreateWindowSurface resize");
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw eglError("eglMakeCurrent resize");
        }
    }

    private long intervalNs() {
        return 1_000_000_000L / targetFps;
    }

    private void scheduleIfNeeded() {
        if (closed || failed || !active || !dirty || scheduled) return;
        long remaining = Math.max(0L, nextDrawNs - System.nanoTime());
        long delayMs = (remaining + 999_999L) / 1_000_000L;
        scheduled = true;
        handler.postDelayed(drawTask, delayMs);
    }

    private final Runnable drawTask = new Runnable() {
        @Override public void run() {
            scheduled = false;
            if (closed || failed || !active || !dirty) return;
            long startedNs = System.nanoTime();
            if (startedNs < nextDrawNs) {
                scheduleIfNeeded();
                return;
            }
            dirty = false;
            try {
                lastDrawStartNs = startedNs;
                nextDrawNs = startedNs + intervalNs();
                inputTexture.updateTexImage();
                inputTexture.getTransformMatrix(matrix);
                GLES20.glViewport(0, 0, outputWidth, outputHeight);
                GLES20.glDisable(GLES20.GL_BLEND);
                GLES20.glClearColor(0f, 0f, 0f, 0f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glUseProgram(program);
                vertices.position(0);
                GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 16, vertices);
                GLES20.glEnableVertexAttribArray(positionHandle);
                vertices.position(2);
                GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 16, vertices);
                GLES20.glEnableVertexAttribArray(texCoordHandle);
                GLES20.glUniformMatrix4fv(matrixHandle, 1, false, matrix, 0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
                GLES20.glUniform1i(samplerHandle, 0);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                checkGl("draw");
                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) throw eglError("eglSwapBuffers");
            } catch (RuntimeException error) {
                fail("frame output", error);
            }
            scheduleIfNeeded();
        }
    };

    private void fail(String operation, RuntimeException error) {
        if (closed || failed) return;
        failed = true;
        listener.onError(this, operation, error);
    }

    private static int createProgram(String vertexSource, String fragmentSource) {
        int vertex = compile(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        int result = GLES20.glCreateProgram();
        GLES20.glAttachShader(result, vertex);
        GLES20.glAttachShader(result, fragment);
        GLES20.glLinkProgram(result);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, linked, 0);
        GLES20.glDeleteShader(vertex);
        GLES20.glDeleteShader(fragment);
        if (linked[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(result);
            GLES20.glDeleteProgram(result);
            throw new IllegalStateException("Shader link failed: " + log);
        }
        return result;
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return shader;
    }

    private static IllegalStateException eglError(String operation) {
        return new IllegalStateException(operation + " EGL error 0x" + Integer.toHexString(EGL14.eglGetError()));
    }

    private static void checkGl(String operation) {
        int error = GLES20.glGetError();
        if (error != GLES20.GL_NO_ERROR) {
            throw new IllegalStateException(operation + " GL error 0x" + Integer.toHexString(error));
        }
    }

    /** Completes asynchronously on the GL thread; caller retains the output texture until onClosed. */
    void close() {
        if (closed) return;
        closed = true;
        Handler current = handler;
        if (current == null) {
            thread.quitSafely();
            listener.onClosed(this);
            return;
        }
        if (!current.post(() -> {
            try {
                releaseOnGlThread();
            } catch (RuntimeException error) {
                Log.e(TAG, "Failed to release HTML wallpaper EGL resources", error);
            } finally {
                listener.onClosed(this);
                thread.quitSafely();
            }
        })) {
            Log.e(TAG, "Could not queue HTML wallpaper EGL cleanup");
            thread.quitSafely();
            listener.onClosed(this);
        }
    }

    private void releaseOnGlThread() {
        handler.removeCallbacks(drawTask);
        if (inputTexture != null) inputTexture.setOnFrameAvailableListener(null);
        if (inputSurface != null) { inputSurface.release(); inputSurface = null; }
        if (inputTexture != null) { inputTexture.release(); inputTexture = null; }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
            if (textureId != 0) GLES20.glDeleteTextures(1, new int[]{textureId}, 0);
            if (program != 0) GLES20.glDeleteProgram(program);
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT);
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface);
            EGL14.eglDestroyContext(eglDisplay, eglContext);
        }
        if (outputSurface != null) { outputSurface.release(); outputSurface = null; }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(eglDisplay);
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglSurface = EGL14.EGL_NO_SURFACE;
    }
}
