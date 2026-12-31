package id.tinydroid.see;

import android.app.Activity;
import android.graphics.*;
import android.hardware.camera2.*;
import android.media.*;
import android.os.*;
import android.util.*;
import android.view.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

/** Uses the camera in both ways that apps have, and says which way up the pictures are (tests/cam.py shows it something dark on the left and red above). */
@SuppressWarnings("deprecation")
public class See extends Activity {
    static void say(String s) { Log.i("See", s); }
    static Handler h; final BlockingQueue<Object> photo = new LinkedBlockingQueue<>();
    @Override protected void onActivityResult(int q, int r, android.content.Intent i) { say("answer " + (r == RESULT_OK)); if (i != null) photo.offer(i.getParcelableExtra("data")); }
    static String side(int a, int b, String x, String y) { return Math.abs(a - b) < 25 ? "?" : a < b ? x : y; }
    /** Dark on the left, red above: what is it here? */
    static String where(Bitmap b) {
        int w = b.getWidth(), k = b.getHeight(), l = b.getPixel(w / 8, k / 2), r = b.getPixel(w * 7 / 8, k / 2), t = b.getPixel(w / 2, k / 8), u = b.getPixel(w / 2, k * 7 / 8);
        return w + "x" + k + " " + side(Color.green(l), Color.green(r), "upright", "mirrored") + " " + side(Color.red(u) - Color.blue(u), Color.red(t) - Color.blue(t), "way up", "upside down");
    }
    static Bitmap turn(Bitmap b, int d) { Matrix m = new Matrix(); m.postRotate(d); return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, false); }
    static Bitmap nv21(byte[] d, int w, int k) { java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); new YuvImage(d, ImageFormat.NV21, w, k, null).compressToJpeg(new Rect(0, 0, w, k), 90, o); return BitmapFactory.decodeByteArray(o.toByteArray(), 0, o.size()); }
    static byte[] nv21(Image i) {
        int w = i.getWidth(), k = i.getHeight(), at = 0; byte[] o = new byte[w * k * 3 / 2]; Image.Plane[] p = i.getPlanes();
        for (int y = 0; y < k; y++) for (int x = 0; x < w; x++) o[at++] = p[0].getBuffer().get(y * p[0].getRowStride() + x * p[0].getPixelStride());
        for (int y = 0; y < k / 2; y++) for (int x = 0; x < w / 2; x++) for (int c : new int[] { 2, 1 }) o[at++] = p[c].getBuffer().get(y * p[c].getRowStride() + x * p[c].getPixelStride());
        return o;
    }
    static <T> T get(BlockingQueue<Object> q, String what) throws Exception { Object o = q.poll(8, TimeUnit.SECONDS); if (o == null) throw new Exception("no " + what); @SuppressWarnings("unchecked") T t = (T) o; return t; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); HandlerThread t = new HandlerThread("camera"); t.start(); h = new Handler(t.getLooper()); TextureView v = new TextureView(this); setContentView(v);
        v.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture x, int w, int k) { new Thread(() -> { try { all(v); } catch (Throwable e) { Log.w("See", e); say("FAILED " + e); } say("the end"); }).start(); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture x, int w, int k) { } public boolean onSurfaceTextureDestroyed(SurfaceTexture x) { return true; } public void onSurfaceTextureUpdated(SurfaceTexture x) { }
        });
    }
    void all(TextureView v) throws Exception {
        CameraManager m = getSystemService(CameraManager.class); int n = android.hardware.Camera.getNumberOfCameras();
        say(n + " cameras, " + m.getCameraIdList().length + " in Camera2, feature " + getPackageManager().hasSystemFeature("android.hardware.camera"));
        if (n == 0) return;
        if (checkSelfPermission("android.permission.CAMERA") != 0) {
            try { android.hardware.Camera.open(0); say("FAILED: open without permission"); } catch (RuntimeException e) { say("refused"); }
            try { m.openCamera("0", new CameraDevice.StateCallback() { public void onOpened(CameraDevice d) { say("FAILED: opened"); } public void onDisconnected(CameraDevice d) { } public void onError(CameraDevice d, int e) { } }, h); say("FAILED: Camera2 without permission"); } catch (SecurityException e) { say("refused"); }
            return;
        }
        for (int id = 0; id < 2; id++) { one(id, v); two("" + id, m, v); }
        runOnUiThread(() -> startActivityForResult(new android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE), 1)); Thread.sleep(1500); say("now press"); Bitmap b = get(photo, "answer"); say("Photo screen: " + where(b));
    }
    void one(int id, TextureView v) throws Exception {
        android.hardware.Camera.CameraInfo i = new android.hardware.Camera.CameraInfo(); android.hardware.Camera.getCameraInfo(id, i);
        android.hardware.Camera[] c = { null }; CountDownLatch open = new CountDownLatch(1); h.post(() -> { c[0] = android.hardware.Camera.open(id); open.countDown(); }); open.await();
        android.hardware.Camera.Parameters p = c[0].getParameters(); p.setPreviewSize(640, 480); p.setPictureSize(1280, 720); p.setRotation(i.orientation); c[0].setParameters(p);
        c[0].setDisplayOrientation(id == 0 ? i.orientation : (360 - i.orientation) % 360); c[0].setPreviewTexture(v.getSurfaceTexture());
        BlockingQueue<Object> q = new LinkedBlockingQueue<>(); int[] frames = { 0 }; c[0].setPreviewCallback((d, x) -> { frames[0]++; q.offer(d); }); c[0].startPreview();
        byte[] d = get(q, "preview"); say("Camera " + id + " preview: " + where(turn(nv21(d, 640, 480), i.orientation)));
        long t = System.nanoTime(); int f = frames[0]; Thread.sleep(1000); say("Camera " + id + " " + (frames[0] - f > 20 ? "is smooth" : "FAILED: " + (frames[0] - f) + " pictures a second"));
        say("Camera " + id + " on the screen: " + where(v.getBitmap()));
        BlockingQueue<Object> j = new LinkedBlockingQueue<>(); c[0].autoFocus((ok, x) -> x.takePicture(null, null, (b, y) -> j.offer(b)));
        byte[] b = get(j, "photo"); say("Camera " + id + " photo: " + where(BitmapFactory.decodeByteArray(b, 0, b.length)));
        c[0].release();
    }
    void two(String id, CameraManager m, TextureView v) throws Exception {
        CameraCharacteristics c = m.getCameraCharacteristics(id); int o = c.get(CameraCharacteristics.SENSOR_ORIENTATION); boolean front = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT;
        android.hardware.camera2.params.StreamConfigurationMap s = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        say("Camera2 " + id + ": " + (front ? "front" : "back") + " " + Arrays.asList(s.getOutputSizes(SurfaceTexture.class)).contains(new Size(1280, 720)) + " " + Arrays.asList(s.getOutputSizes(ImageFormat.JPEG)).contains(new Size(1920, 1080)) + " " + Arrays.asList(s.getOutputSizes(ImageFormat.YUV_420_888)).contains(new Size(640, 480)));
        BlockingQueue<Object> q = new LinkedBlockingQueue<>(), y = new LinkedBlockingQueue<>(), j = new LinkedBlockingQueue<>(), done = new LinkedBlockingQueue<>();
        m.openCamera(id, new CameraDevice.StateCallback() { public void onOpened(CameraDevice d) { q.offer(d); } public void onDisconnected(CameraDevice d) { } public void onError(CameraDevice d, int e) { say("FAILED: error " + e); } public void onClosed(CameraDevice d) { done.offer("closed"); } }, h);
        CameraDevice d = get(q, "device"); ImageReader yuv = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2), jpeg = ImageReader.newInstance(1920, 1080, ImageFormat.JPEG, 1);
        yuv.setOnImageAvailableListener(r -> { try (Image i = r.acquireLatestImage()) { if (i != null && y.isEmpty()) y.offer(nv21(i)); } }, h);
        jpeg.setOnImageAvailableListener(r -> { try (Image i = r.acquireNextImage()) { ByteBuffer b = i.getPlanes()[0].getBuffer(); byte[] x = new byte[b.remaining()]; b.get(x); j.offer(x); } }, h);
        v.getSurfaceTexture().setDefaultBufferSize(1280, 720); Surface show = new Surface(v.getSurfaceTexture());
        d.createCaptureSession(Arrays.asList(show, yuv.getSurface(), jpeg.getSurface()), new CameraCaptureSession.StateCallback() { public void onConfigured(CameraCaptureSession x) { q.offer(x); } public void onConfigureFailed(CameraCaptureSession x) { say("FAILED: not configured"); } }, h);
        CameraCaptureSession x = get(q, "session"); CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); b.addTarget(show); b.addTarget(yuv.getSurface());
        int[] frames = { 0 }; CameraCaptureSession.CaptureCallback count = new CameraCaptureSession.CaptureCallback() { @Override public void onCaptureCompleted(CameraCaptureSession a, CaptureRequest r, TotalCaptureResult t) { frames[0]++; if (t.get(CaptureResult.SENSOR_TIMESTAMP) == null) say("FAILED: no time"); Integer af = t.get(CaptureResult.CONTROL_AF_STATE); if (af != null && af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) done.offer("focus"); } @Override public void onCaptureFailed(CameraCaptureSession a, CaptureRequest r, CaptureFailure f) { say("FAILED: a picture"); } };
        x.setRepeatingRequest(b.build(), count, h); byte[] f = get(y, "picture"); say("Camera2 " + id + " picture: " + where(turn(nv21(f, 640, 480), o)));
        Thread.sleep(300); int k = frames[0]; Thread.sleep(1000); say("Camera2 " + id + " " + (frames[0] - k > 20 ? "is smooth" : "FAILED: " + (frames[0] - k) + " pictures a second")); say("Camera2 " + id + " on the screen: " + where(v.getBitmap()));
        b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START); x.capture(b.build(), count, h); get(done, "focus");
        CaptureRequest.Builder p = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE); p.addTarget(jpeg.getSurface()); p.set(CaptureRequest.JPEG_ORIENTATION, o); x.stopRepeating(); x.capture(p.build(), count, h);
        byte[] g = get(j, "photo"); say("Camera2 " + id + " photo: " + where(BitmapFactory.decodeByteArray(g, 0, g.length)));
        done.clear(); x.close(); d.close(); for (Object w; !(w = get(done, "end")).equals("closed"); ) { } yuv.close(); jpeg.close(); say("Camera2 " + id + " closed");
    }
}
