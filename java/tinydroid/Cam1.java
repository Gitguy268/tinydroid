package tinydroid;

import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.view.Surface;
import java.util.*;

/** android.hardware.Camera: its native methods end up here, in static methods of the same name. */
final class Cam1 implements Runnable {
    private static final int SHUTTER = 2, FOCUS = 4, FRAME = 0x10, RAW = 0x80, JPEG = 0x100;
    private static final WeakHashMap<Camera, Cam1> ALL = new WeakHashMap<>();
    private static java.lang.reflect.Method post;
    private final Object weak; private final int id;
    private Map<String, String> set = read(DEFAULTS);
    private Surface to; private boolean own, runs, gone, wants, manual; private int turn, shoot; private final ArrayDeque<byte[]> spare = new ArrayDeque<>();
    private Cam1(Object weak, int id) { this.weak = weak; this.id = id; }

    private static String sizes(int[][] l) { StringBuilder s = new StringBuilder(); for (int[] x : l) s.append(s.length() > 0 ? "," : "").append(x[0]).append('x').append(x[1]); return s.toString(); }
    /** What Camera.Parameters reads. There is no lens to move, no flash and nothing to set. */
    static final String DEFAULTS = "preview-size=640x480;preview-size-values=" + sizes(Lens.SHOWN) + ";picture-size=1920x1080;picture-size-values=" + sizes(Lens.PHOTOS) + ";preview-format=yuv420sp;preview-format-values=yuv420sp,yuv420p;picture-format=jpeg;picture-format-values=jpeg"
        + ";preview-frame-rate=30;preview-frame-rate-values=30;preview-fps-range=15000,30000;preview-fps-range-values=(15000,30000),(30000,30000);focus-mode=fixed;focus-mode-values=fixed;focus-distances=0.95,1.9,Infinity;focal-length=3.5;horizontal-view-angle=60;vertical-view-angle=45"
        + ";jpeg-quality=90;jpeg-thumbnail-quality=90;jpeg-thumbnail-width=0;jpeg-thumbnail-height=0;jpeg-thumbnail-size-values=320x240,0x0;zoom-supported=false;zoom=0;max-zoom=0;zoom-ratios=100;smooth-zoom-supported=false;whitebalance=auto;whitebalance-values=auto;effect=none;effect-values=none"
        + ";antibanding=auto;antibanding-values=auto;scene-mode=auto;scene-mode-values=auto;exposure-compensation=0;max-exposure-compensation=0;min-exposure-compensation=0;exposure-compensation-step=0;max-num-focus-areas=0;max-num-metering-areas=0;max-num-detected-faces-hw=0;max-num-detected-faces-sw=0"
        + ";video-stabilization-supported=false;video-snapshot-supported=true;auto-exposure-lock-supported=false;auto-whitebalance-lock-supported=false;recording-hint=false";
    private static Map<String, String> read(String s) { Map<String, String> m = new LinkedHashMap<>(); for (String x : s.split(";")) { int i = x.indexOf('='); if (i > 0) m.put(x.substring(0, i), x.substring(i + 1)); } return m; }
    private static int[] size(Map<String, String> m, String k) { String v = m.get(k); return v != null && ("," + m.get(k + "-values") + ",").contains("," + v + ",") ? new int[] { Integer.parseInt(v.substring(0, v.indexOf('x'))), Integer.parseInt(v.substring(v.indexOf('x') + 1)) } : null; }
    private int number(String k, int other) { try { return Integer.parseInt(set.get(k)); } catch (NumberFormatException e) { return other; } }

    private static Cam1 of(Camera c) { synchronized (ALL) { Cam1 x = ALL.get(c); if (x == null) throw new RuntimeException("Camera is being used after Camera.release() was called"); return x; } }
    static int getNumberOfCameras() { return Lens.count(); }
    static void _getCameraInfo(int id, Camera.CameraInfo i) {
        if (id < 0 || id >= Lens.count()) throw new RuntimeException("Fail to get camera info");
        Camera.CameraInfo x = Lens.info(id); i.facing = x.facing; i.orientation = x.orientation; i.canDisableShutterSound = x.canDisableShutterSound;
    }
    /** 0, or an error as Linux has them: not allowed, no such camera, somebody has it */
    static int native_setup(Camera c, Object weak, int id, int version, String pkg) {
        if (!Lens.may()) return -13;
        if (id < 0 || id >= Lens.count()) return -19;
        Cam1 x = new Cam1(weak, id); if (!Lens.claim(x)) return -16;
        synchronized (ALL) { ALL.put(c, x); }
        new Thread(x, "camera").start();
        return 0;
    }
    static void native_release(Camera c) { Cam1 x; synchronized (ALL) { x = ALL.remove(c); } if (x == null) return; synchronized (x) { x.gone = true; x.runs = false; x.surface(null, false); x.notifyAll(); } Lens.leave(x); }
    static String native_getParameters(Camera c) { StringBuilder s = new StringBuilder(); Cam1 x = of(c); synchronized (x) { for (Map.Entry<String, String> e : x.set.entrySet()) s.append(s.length() > 0 ? ";" : "").append(e.getKey()).append('=').append(e.getValue()); } return s.toString(); }
    static void native_setParameters(Camera c, String p) {
        Cam1 x = of(c); Map<String, String> m = read(p), d = read(DEFAULTS); for (String k : d.keySet()) if (k.endsWith("-values")) m.put(k, d.get(k));
        if (size(m, "preview-size") == null || size(m, "picture-size") == null || !d.get("focus-mode").equals(m.getOrDefault("focus-mode", "fixed")) || !d.get("preview-format-values").contains(String.valueOf(m.get("preview-format")))) throw new RuntimeException("setParameters failed");
        synchronized (x) { x.set = m; }
    }
    private void surface(Surface s, boolean mine) { if (own && to != null) to.release(); to = s; own = mine; }
    static void setPreviewSurface(Camera c, Surface s) { Cam1 x = of(c); synchronized (x) { x.surface(s, false); } }
    static void setPreviewTexture(Camera c, SurfaceTexture t) { Cam1 x = of(c); synchronized (x) { x.surface(t == null ? null : new Surface(t), true); } }
    static void setDisplayOrientation(Camera c, int degrees) { if (degrees < 0 || degrees > 270 || degrees % 90 != 0) throw new IllegalArgumentException("Invalid orientation"); Cam1 x = of(c); synchronized (x) { x.turn = degrees; } }
    static void startPreview(Camera c) { Cam1 x = of(c); synchronized (x) { x.runs = true; x.notifyAll(); } Lens.run(x, true); }
    static void _stopPreview(Camera c) { Cam1 x; synchronized (ALL) { x = ALL.get(c); } if (x == null) return; synchronized (x) { x.runs = false; x.shoot = 0; } Lens.run(x, false); }
    static boolean previewEnabled(Camera c) { return of(c).runs; }
    static void setHasPreviewCallback(Camera c, boolean on, boolean manual) { Cam1 x = of(c); synchronized (x) { x.wants = on; x.manual = manual; if (!on || !manual) x.spare.clear(); } }
    static void _addCallbackBuffer(Camera c, byte[] b, int kind) { if (kind != FRAME) return; Cam1 x = of(c); synchronized (x) { x.spare.add(b); } }
    static void native_autoFocus(Camera c) { Cam1 x = of(c); if (!x.runs) throw new RuntimeException("autoFocus failed"); x.tell(FOCUS, 1, null); }
    static void native_cancelAutoFocus(Camera c) { }
    static void native_takePicture(Camera c, int kinds) { Cam1 x = of(c); synchronized (x) { if (!x.runs) throw new RuntimeException("takePicture failed"); x.shoot = kinds | JPEG; } }
    static boolean _enableShutterSound(Camera c, boolean on) { return true; }

    private void tell(int what, int arg, byte[] d) {
        try {
            if (post == null) { java.lang.reflect.Method m = Camera.class.getDeclaredMethod("postEventFromNative", Object.class, int.class, int.class, int.class, Object.class); m.setAccessible(true); post = m; }
            post.invoke(null, weak, what, arg, 0, d);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    @Override public void run() {
        while (true) try {
            synchronized (this) { while (!gone && !runs) wait(); if (gone) return; }
            if (!Lens.take()) { Thread.sleep(4); continue; }
            Surface s; int[] n, p; int deg, kinds, turned, quality; boolean yv12; byte[] b = null; boolean call;
            synchronized (this) {
                if (!runs) continue;
                s = to; n = size(set, "preview-size"); p = size(set, "picture-size"); deg = turn; kinds = shoot; turned = number("rotation", 0); quality = number("jpeg-quality", 90); yv12 = "yuv420p".equals(set.get("preview-format"));
                call = wants && (!manual || !spare.isEmpty());
                // (without buffers of its own the app gets one picture, and asks again when it has seen it)
                if (call) if (manual) b = spare.poll(); else { wants = false; b = new byte[n[0] * n[1] * 3 / 2]; }
                // as on every phone: after a photo the preview stands still until the app starts it again
                if (kinds != 0) { shoot = 0; runs = false; }
            }
            if (s != null && s.isValid()) Lens.show(id, s, n[0], n[1], System.nanoTime(), deg);
            if (call) { long f = Lens.view(id, n[0], n[1], false); if (f != 0) try { if (Lens.bytes(f, b, yv12)) tell(FRAME, 0, b); } finally { Codec.free(f); } }
            if (kinds != 0) { if ((kinds & SHUTTER) != 0) tell(SHUTTER, 0, null); byte[] j = Lens.photo(id, p[0], p[1], turned, quality); if ((kinds & RAW) != 0) tell(RAW, 0, null); synchronized (this) { if (gone) return; if (!runs) Lens.run(this, false); } tell(JPEG, 0, j); }
        } catch (InterruptedException e) { } catch (RuntimeException e) { android.util.Log.w("Camera", e); }
    }
}
