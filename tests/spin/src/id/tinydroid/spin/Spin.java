package id.tinydroid.spin;

import android.app.Activity;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** What a simple 3D game asks for: every picture is new and fills the screen, with many textured and lit cubes, each drawn by a call of its own. `cubes` says how many. */
public class Spin extends Activity implements GLSurfaceView.Renderer {
    private static final String VS = "#version 300 es\nuniform mat4 m; uniform mat4 r; in vec3 p; in vec3 n; in vec2 t; out vec2 uv; out float l;\n"
        + "void main() { gl_Position = m * vec4(p, 1.0); uv = t; l = 0.35 + 0.65 * max(0.0, dot(mat3(r) * n, normalize(vec3(0.4, 0.7, 0.6)))); }";
    private static final String FS = "#version 300 es\nprecision mediump float; uniform sampler2D s; in vec2 uv; in float l; out vec4 c;\nvoid main() { c = vec4(texture(s, uv).rgb * l, 1.0); }";
    private int cubes, prog, um, ur, frames;
    private long last;
    private final float[] vp = new float[16], model = new float[16], m = new float[16];

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        cubes = Integer.parseInt(getIntent().getStringExtra("cubes") == null ? "400" : getIntent().getStringExtra("cubes"));
        GLSurfaceView v = new GLSurfaceView(this);
        v.setEGLContextClientVersion(3);
        v.setEGLConfigChooser(8, 8, 8, 0, 24, 0);
        v.setRenderer(this);
        setContentView(v);
    }
    private static int shader(int kind, String s) {
        int h = GLES30.glCreateShader(kind);
        GLES30.glShaderSource(h, s); GLES30.glCompileShader(h);
        int[] ok = new int[1]; GLES30.glGetShaderiv(h, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException(GLES30.glGetShaderInfoLog(h));
        return h;
    }
    @Override public void onSurfaceCreated(GL10 gl, EGLConfig c) {
        Log.i("Spin", "drawn by " + GLES30.glGetString(GLES30.GL_RENDERER));
        prog = GLES30.glCreateProgram();
        GLES30.glAttachShader(prog, shader(GLES30.GL_VERTEX_SHADER, VS)); GLES30.glAttachShader(prog, shader(GLES30.GL_FRAGMENT_SHADER, FS));
        GLES30.glBindAttribLocation(prog, 0, "p"); GLES30.glBindAttribLocation(prog, 1, "n"); GLES30.glBindAttribLocation(prog, 2, "t");
        GLES30.glLinkProgram(prog); GLES30.glUseProgram(prog);
        um = GLES30.glGetUniformLocation(prog, "m"); ur = GLES30.glGetUniformLocation(prog, "r");
        float[] v = new float[36 * 8]; int k = 0;
        for (int f = 0; f < 6; f++) {
            int a = f / 2; float s = f % 2 == 0 ? 1 : -1;
            float[][] q = { { -1, -1 }, { 1, -1 }, { 1, 1 }, { -1, -1 }, { 1, 1 }, { -1, 1 } };
            for (float[] p : q) {
                float[] w = new float[3], n = new float[3]; w[a] = s; n[a] = s; w[(a + 1) % 3] = p[0] * s; w[(a + 2) % 3] = p[1];
                for (float x : w) v[k++] = x * 0.5f;
                for (float x : n) v[k++] = x;
                v[k++] = (p[0] + 1) / 2; v[k++] = (p[1] + 1) / 2;
            }
        }
        FloatBuffer b = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(); b.put(v).position(0);
        int[] id = new int[1]; GLES30.glGenBuffers(1, id, 0); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id[0]);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, v.length * 4, b, GLES30.GL_STATIC_DRAW);
        for (int i = 0; i < 3; i++) { GLES30.glEnableVertexAttribArray(i); GLES30.glVertexAttribPointer(i, i == 2 ? 2 : 3, GLES30.GL_FLOAT, false, 32, i * 12); }
        ByteBuffer px = ByteBuffer.allocateDirect(256 * 256 * 4);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) { boolean e = ((x >> 5) + (y >> 5)) % 2 == 0; px.put((byte) (e ? 240 : 40)).put((byte) (e ? 200 : 90)).put((byte) (e ? 80 : 200)).put((byte) 255); }
        px.position(0);
        GLES30.glGenTextures(1, id, 0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0]);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 256, 256, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px);
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR);
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glEnable(GLES30.GL_CULL_FACE);
    }
    @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
        Log.i("Spin", "size " + w + "x" + h);
        GLES30.glViewport(0, 0, w, h);
        float[] p = new float[16], c = new float[16];
        Matrix.perspectiveM(p, 0, 60, (float) w / h, 0.5f, 60); Matrix.setLookAtM(c, 0, 0, 0, 14, 0, 0, 0, 0, 1, 0);
        Matrix.multiplyMM(vp, 0, p, 0, c, 0);
    }
    @Override public void onDrawFrame(GL10 gl) {
        float t = (System.nanoTime() % 100_000_000_000L) / 1e9f;
        GLES30.glClearColor(0.05f, 0.06f, 0.1f, 1); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
        for (int i = 0; i < cubes; i++) {
            float a = i * 2.39996f, d = 0.45f * (float) Math.sqrt(i);
            Matrix.setIdentityM(model, 0);
            Matrix.translateM(model, 0, d * (float) Math.cos(a + t * 0.2f), d * (float) Math.sin(a + t * 0.2f), 3 * (float) Math.sin(i + t));
            Matrix.rotateM(model, 0, (t * 60 + i * 20) % 360, 0.5f, 1, 0.3f);
            Matrix.multiplyMM(m, 0, vp, 0, model, 0);
            GLES30.glUniformMatrix4fv(um, 1, false, m, 0); GLES30.glUniformMatrix4fv(ur, 1, false, model, 0);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 36);
        }
        long now = System.nanoTime();
        if (last == 0) last = now;
        if (++frames % 32 == 0 && now - last > 2_000_000_000L) { Log.i("Spin", String.format("%.1f pictures a second", frames * 1e9 / (now - last))); last = now; frames = 0; }
    }
}
