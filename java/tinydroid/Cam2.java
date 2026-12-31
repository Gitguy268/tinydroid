package tinydroid;

import android.hardware.*;
import android.hardware.camera2.*;
import android.hardware.camera2.impl.*;
import android.hardware.camera2.legacy.*;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.utils.SubmitInfo;
import android.os.RemoteException;
import android.os.ServiceSpecificException;
import android.util.Size;
import android.view.Surface;
import java.util.*;

/**
 * The service behind android.hardware.camera2. What the camera can do and what became of a picture is worked out by the classes that Android has for old cameras; the pictures themselves go
 * straight to the surfaces of the app.
 */
public abstract class Cam2 extends ICameraService.Stub {
    private static final int NOT_ALLOWED = 1, BAD = 3, NONE = 4, IN_USE = 7;
    private static ServiceSpecificException no(int code, String why) { return new ServiceSpecificException(code, why); }
    private static int id(String s) { try { int i = Integer.parseInt(s); if (i >= 0 && i < Lens.count()) return i; } catch (NumberFormatException e) { } throw no(BAD, "No camera device with ID \"" + s + "\" currently available"); }
    public int getNumberOfCameras(int type) { return Lens.count(); }
    public CameraInfo getCameraInfo(int id) { CameraInfo i = new CameraInfo(); i.info = Lens.info(id("" + id)); return i; }
    public boolean supportsCameraApi(String id, int api) { return true; }
    public String getLegacyParameters(int id) { return Cam1.DEFAULTS; }
    public android.hardware.camera2.utils.ConcurrentCameraIdCombination[] getConcurrentCameraIds() { return new android.hardware.camera2.utils.ConcurrentCameraIdCombination[0]; }
    public CameraStatus[] addListener(ICameraServiceListener l) {
        CameraStatus[] r = new CameraStatus[Lens.count()];
        for (int i = 0; i < r.length; i++) { r[i] = new CameraStatus(); r[i].cameraId = "" + i; r[i].status = ICameraServiceListener.STATUS_PRESENT; r[i].unavailablePhysicalCameras = new String[0]; }
        return r;
    }
    private static CameraCharacteristics about(int id) { CameraInfo i = new CameraInfo(); i.info = Lens.info(id); int[] d = Sys.display(); return LegacyMetadataMapper.createCharacteristics(Cam1.DEFAULTS, i, id, new Size(d[0], d[1])); }
    public CameraMetadataNative getCameraCharacteristics(String id) { return about(id(id)).getNativeCopy(); }
    public void setTorchMode(String id, boolean on, android.os.IBinder b) { throw no(BAD, "Camera \"" + id + "\" has no flashlight"); }
    public ICameraDeviceUser connectDevice(ICameraDeviceCallbacks cb, String id, String pkg, String feature, int uid) {
        int i = id(id);
        if (!Lens.may()) throw no(NOT_ALLOWED, "Caller \"" + pkg + "\" cannot open camera \"" + id + "\" without camera permission");
        Device d = Sys.implement(Device.class);
        if (!Lens.claim(d)) throw no(IN_USE, "Camera \"" + id + "\" is in use");
        d.cb = cb; d.id = i; d.about = about(i); new Thread(d, "camera").start();
        return d;
    }

    public abstract static class Device extends ICameraDeviceUser.Stub implements Runnable {
        ICameraDeviceCallbacks cb; int id; CameraCharacteristics about;
        private final ArrayDeque<Job> once = new ArrayDeque<>(); private Job[] again; private int turn; private boolean gone, busy, told = true;
        private int requests, streams; private long next, lastAgain = -1; private boolean held; private final LegacyResultMapper mapper = new LegacyResultMapper(); private final Camera.Parameters set = Camera.getEmptyParameters();
        private final HashMap<CaptureRequest, LegacyRequest> known = new HashMap<>();
        static final class Job { final CaptureRequest r; final int id, at; Job(CaptureRequest r, int id, int at) { this.r = r; this.id = id; this.at = at; } }

        public SubmitInfo submitRequest(CaptureRequest r, boolean repeat) { return submitRequestList(new CaptureRequest[] { r }, repeat); }
        public synchronized SubmitInfo submitRequestList(CaptureRequest[] l, boolean repeat) {
            if (gone) throw no(NONE, "Camera is closed");
            if (l.length == 0) throw no(BAD, "Request list is empty");
            for (CaptureRequest r : l) if (r.getTargets().isEmpty()) throw no(BAD, "Request has no targets");
            int n = requests++; Job[] j = new Job[l.length]; for (int i = 0; i < j.length; i++) j[i] = new Job(l[i], n, i);
            told = false; long last;
            // (those that come once go first, so their numbers are certain. For one that repeats: the last picture of the one before)
            if (repeat) { last = again == null ? -1 : lastAgain; again = j; turn = 0; lastAgain = -1; known.clear(); } else { Collections.addAll(once, j); last = next + once.size() - 1; }
            notifyAll(); Lens.run(this, true);
            return new SubmitInfo(n, last);
        }
        public synchronized long cancelRequest(int n) { if (again == null || again[0].id != n) return -1; long l = lastAgain; again = null; notifyAll(); return l; }
        public synchronized long flush() { long l = lastAgain; for (Job j : once) try { cb.onDeviceError(ICameraDeviceCallbacks.ERROR_CAMERA_REQUEST, extras(j, next++)); } catch (RemoteException e) { } once.clear(); again = null; notifyAll(); rest(); return l; }
        public synchronized void waitUntilIdle() { if (again != null) throw no(10, "a request repeats"); boolean i = false; while (!gone && (busy || !once.isEmpty())) try { wait(); } catch (InterruptedException e) { i = true; } if (i) Thread.currentThread().interrupt(); }
        public void disconnect() { synchronized (this) { gone = true; once.clear(); again = null; notifyAll(); } Lens.leave(this); }
        public void beginConfigure() { }
        public int[] endConfigure(int mode, CameraMetadataNative with) { if (mode != 0) throw no(BAD, "No such mode"); return new int[0]; }
        public boolean isSessionConfigurationSupported(android.hardware.camera2.params.SessionConfiguration c) { return c.getSessionType() == 0; }
        public synchronized int createStream(OutputConfiguration c) { return streams++; }
        public void deleteStream(int n) { }
        public CameraMetadataNative createDefaultRequest(int template) { return LegacyMetadataMapper.createRequestTemplate(about, template); }
        public CameraMetadataNative getCameraInfo() { return about.getNativeCopy(); }
        public void prepare(int n) throws RemoteException { cb.onPrepared(n); }
        public void prepare2(int max, int n) throws RemoteException { cb.onPrepared(n); }

        private static CaptureResultExtras extras(Job j, long n) { return new CaptureResultExtras(j.id, j.at, 0, 0, n, 1, -1, null, n - 1, -1, -1); }
        /** With the lock: nothing to do any more. Sessions wait for this before they close. */
        private void rest() { if (busy || again != null || !once.isEmpty() || told || gone) return; told = true; Lens.run(this, false); try { cb.onDeviceIdle(); } catch (RemoteException e) { } }
        /** The size that a stream has: that of the surface, or the nearest one that there is */
        private static int[] near(int w, int h) { int[] b = null; long least = Long.MAX_VALUE; for (int[] s : Lens.PHOTOS) { long d = (long) (s[0] - w) * (s[0] - w) + (long) (s[1] - h) * (s[1] - h); if (d < least) { least = d; b = s; } } return b; }
        @Override public void run() {
            while (true) {
                Job j; long n;
                synchronized (this) { busy = false; notifyAll(); rest(); while (!gone && once.isEmpty() && again == null) try { wait(); } catch (InterruptedException e) { } if (gone) return; }
                if (!Lens.take()) { try { Thread.sleep(4); } catch (InterruptedException e) { } continue; }
                synchronized (this) { if (gone) return; j = once.poll(); if (j == null) { if (again == null) continue; j = again[turn++ % again.length]; lastAgain = next; } n = next++; busy = true; }
                try { picture(j, n); }
                catch (RemoteException | RuntimeException e) { android.util.Log.w("Camera", e); try { cb.onDeviceError(ICameraDeviceCallbacks.ERROR_CAMERA_REQUEST, extras(j, n)); } catch (RemoteException x) { return; } }
            }
        }
        private void picture(Job j, long n) throws RemoteException {
            long ns = System.nanoTime(); CaptureResultExtras x = extras(j, n);
            cb.onCaptureStarted(x, ns);
            for (Surface s : j.r.getTargets()) {
                // (one that the app has let go of in the meantime gets nothing)
                if (!s.isValid()) continue;
                int[] l = Lens.look(s), size = near(l[0], l[1]);
                Integer turn = j.r.get(CaptureRequest.JPEG_ORIENTATION); Byte q = j.r.get(CaptureRequest.JPEG_QUALITY);
                if (l[2] == 0x21) Lens.give(s, Lens.photo(id, size[0], size[1], turn == null ? 0 : turn, q == null ? 90 : q), ns);
                else if (l[2] == 0x23) { long f = Lens.view(id, size[0], size[1], false); if (f != 0) try { Codec.show(f, s, ns, 0); } finally { Codec.free(f); } }
                else { int t = Lens.turned(id); Lens.show(id, s, size[0], size[1], ns, id == Lens.BACK ? t : (360 - t) % 360); }
            }
            LegacyRequest r; synchronized (this) { r = known.get(j.r); if (r == null) { set.unflatten(Cam1.DEFAULTS); r = new LegacyRequest(about, j.r, new Size(1280, 720), set); if (known.size() > 8) known.clear(); known.put(j.r, r); } }
            CameraMetadataNative m = new CameraMetadataNative(mapper.cachedConvertResultMetadata(r, ns));
            // The lens is where it has to be and the light is right, at once. An app that has asked for either waits until it hears so.
            Integer af = j.r.get(CaptureRequest.CONTROL_AF_TRIGGER), ae = j.r.get(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER);
            if (af != null) if (af == CaptureRequest.CONTROL_AF_TRIGGER_START) held = true; else if (af == CaptureRequest.CONTROL_AF_TRIGGER_CANCEL) held = false;
            m.set(CaptureResult.CONTROL_AF_STATE, held ? CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED : CaptureResult.CONTROL_AF_STATE_INACTIVE);
            m.set(CaptureResult.CONTROL_AE_STATE, ae != null && ae == CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START ? CaptureResult.CONTROL_AE_STATE_PRECAPTURE : CaptureResult.CONTROL_AE_STATE_CONVERGED);
            m.set(CaptureResult.CONTROL_AWB_STATE, CaptureResult.CONTROL_AWB_STATE_CONVERGED);
            cb.onResultReceived(m, x, new PhysicalCaptureResultInfo[0]);
        }
    }
}
