package tinydroid;

import android.graphics.Bitmap;
import android.hardware.Camera;
import android.view.Surface;

/**
 * The camera of this computer, for both ways that apps have to use one (Cam1, Cam2). It is there twice, at the back and in front, because most apps ask for one of the two and give up without
 * it. Its picture is cut and turned as the sensor in a phone would have it: that one lies on its side, and apps count on that.
 */
final class Lens {
    /** Pictures come (true), or nobody wants any */
    private static native void power(boolean on);
    /** Is there a new one? From now on it is the one that `cut` takes from. */
    static native boolean take();
    /** A picture for Codec.show and Codec.picture, which somebody has to free */
    static native long cut(int w, int h, int turn, boolean mirror);
    static native boolean bytes(long f, byte[] to, boolean yv12);
    /** Width, height and format of a surface */
    static native int[] look(Surface s);
    static native void give(Surface s, byte[] file, long ns);

    static final int BACK = 0, FRONT = 1;
    static final int[][] SHOWN = { { 1280, 720 }, { 960, 720 }, { 640, 480 }, { 320, 240 } }, PHOTOS = { { 1920, 1080 }, { 1280, 720 }, { 960, 720 }, { 640, 480 }, { 320, 240 } };
    static int count() { return "1".equals(android.os.SystemProperties.get("tinydroid.camera", "")) ? 2 : 0; }
    static boolean may() { return Pm.granted.contains("android.permission.CAMERA"); }

    private static Object owner; private static boolean runs;
    /** One app has it at a time, and there is one app. */
    static synchronized boolean claim(Object who) { if (owner != null && owner != who) return false; owner = who; return true; }
    static synchronized void run(Object who, boolean on) { if (owner != who || runs == on) return; runs = on; power(on); }
    static synchronized void leave(Object who) { if (owner != who) return; run(who, false); owner = null; }

    /** How far the picture of the sensor has to be turned, clockwise, to be upright on a device that is held as usual */
    static int turned(int id) { int[] d = Sys.display(); boolean wide = (d[4] & 1) != 0 ? d[0] < d[1] : d[0] > d[1]; return wide ? 0 : id == BACK ? 90 : 270; }
    static Camera.CameraInfo info(int id) { Camera.CameraInfo i = new Camera.CameraInfo(); i.facing = id; i.orientation = turned(id); i.canDisableShutterSound = true; return i; }
    /** The same on one that is held as this one is now: the person in front of the computer does not tilt the head with it. */
    private static int quarters(int id) { int d = Sys.display()[4] * 90; return (turned(id) + (id == BACK ? 360 - d : d)) / 90 & 3; }
    static long view(int id, int w, int h, boolean mirror) { return cut(w, h, quarters(id), mirror); }
    /** For people: the camera in front is a mirror. `turn`: what the app or the system wants done with it on the way to the screen, in degrees */
    static void show(int id, Surface s, int w, int h, long ns, int turn) { long f = view(id, w, h, id == FRONT); if (f != 0) try { Codec.show(f, s, ns, turn); } finally { Codec.free(f); } }
    static byte[] photo(int id, int w, int h, int turn, int quality) {
        long f = view(id, w, h, false); if (f == 0) return new byte[0];
        Bitmap b; try { b = Codec.picture(f); } finally { Codec.free(f); }
        if (turn % 360 != 0) { android.graphics.Matrix m = new android.graphics.Matrix(); m.postRotate(turn); b = Bitmap.createBitmap(b, 0, 0, w, h, m, false); }
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, quality > 0 && quality <= 100 ? quality : 90, o); return o.toByteArray();
    }
}
