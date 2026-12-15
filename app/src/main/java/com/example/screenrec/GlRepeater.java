package com.example.screenrec;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Entrega al codificador fotogramas a ritmo constante: repite el último aunque la pantalla esté quieta
 * (si no, el video en vivo se congelaría) y descarta los que sobran. Todo en la GPU, sin copiar píxeles.
 */
public final class GlRepeater {
    private final HandlerThread thread = new HandlerThread("stream-gl", Process.THREAD_PRIORITY_DISPLAY);
    private final Handler handler;
    private final long periodNs;
    private final int width, height;

    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface target;
    private SurfaceTexture texture;
    private Surface input;
    private int program, texId, aPos, aTex, uMatrix;
    private final float[] matrix = new float[16];
    private final FloatBuffer quad;
    private boolean fresh = false, hasImage = false, running = false;
    private long next = 0;
    private volatile RuntimeException error;

    public GlRepeater(Surface encoder, int width, int height, int fps) {
        this.width = width;
        this.height = height;
        this.periodNs = 1_000_000_000L / fps;
        quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1}).position(0);
        thread.start();
        handler = new Handler(thread.getLooper());
        final Object done = new Object();
        final boolean[] ready = {false};
        handler.post(() -> {
            try {
                setup(encoder);
            } catch (RuntimeException e) {
                error = e;
            }
            synchronized (done) {
                ready[0] = true;
                done.notifyAll();
            }
        });
        synchronized (done) {
            long end = System.currentTimeMillis() + 3000;
            while (!ready[0] && System.currentTimeMillis() < end) {
                try { done.wait(100); } catch (InterruptedException e) { break; }
            }
        }
        if (!ready[0] || error != null) {
            release();
            throw new IllegalStateException("No se pudo preparar la imagen");
        }
    }

    /** Superficie donde debe dibujar la pantalla virtual. */
    public Surface surface() { return input; }

    public void setRunning(boolean run) {
        handler.post(() -> {
            if (running == run) return;
            running = run;
            handler.removeCallbacks(tick);
            if (run) {
                next = System.nanoTime();
                handler.post(tick);
            }
        });
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            draw();
            next += periodNs;
            long now = System.nanoTime();
            if (next < now) next = now + periodNs;
            handler.postDelayed(this, (next - now) / 1_000_000L);
        }
    };

    private void draw() {
        if (fresh) {
            fresh = false;
            hasImage = true;
            texture.updateTexImage();
            texture.getTransformMatrix(matrix);
        }
        GLES20.glViewport(0, 0, width, height);
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (hasImage) {
            GLES20.glUseProgram(program);
            GLES20.glUniformMatrix4fv(uMatrix, 1, false, matrix, 0);
            quad.position(0);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
            quad.position(2);
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glEnableVertexAttribArray(aTex);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        EGLExt.eglPresentationTimeANDROID(display, target, System.nanoTime());
        EGL14.eglSwapBuffers(display, target);
    }

    private void setup(Surface encoder) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw new IllegalStateException("EGL");
        int[] attrs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142 /* EGL_RECORDABLE_ANDROID */, 1, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new IllegalStateException("EGL");
        }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        target = EGL14.eglCreateWindowSurface(display, configs[0], encoder, new int[]{EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, target, target, context)) throw new IllegalStateException("EGL");

        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uMatrix; varying vec2 v;"
                        + "void main() { gl_Position = aPos; v = (uMatrix * aTex).xy; }"));
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\n"
                        + "precision mediump float; varying vec2 v; uniform samplerExternalOES s;"
                        + "void main() { gl_FragColor = texture2D(s, v); }"));
        GLES20.glLinkProgram(program);
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aTex = GLES20.glGetAttribLocation(program, "aTex");
        uMatrix = GLES20.glGetUniformLocation(program, "uMatrix");

        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        texId = ids[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        texture = new SurfaceTexture(texId);
        texture.setDefaultBufferSize(width, height);
        texture.setOnFrameAvailableListener(t -> fresh = true, handler);
        input = new Surface(texture);
    }

    private static int shader(int type, String source) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, source);
        GLES20.glCompileShader(s);
        return s;
    }

    public void release() {
        handler.post(() -> {
            running = false;
            handler.removeCallbacks(tick);
            if (input != null) input.release();
            if (texture != null) texture.release();
            if (display != null) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (target != null) EGL14.eglDestroySurface(display, target);
                if (context != null) EGL14.eglDestroyContext(display, context);
                EGL14.eglReleaseThread();
            }
        });
        thread.quitSafely();
        try { thread.join(1000); } catch (InterruptedException ignored) { }
    }
}
