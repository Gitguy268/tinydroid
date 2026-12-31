package tinydroid;

import android.media.*;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * MediaRecorder: what the microphone hears, as AAC in an MP4 file or by itself. Its native methods end up here, in static methods of the same name. Pictures it does not record, and
 * who wants the old speech codecs gets AAC, too, in the kind of file that he has asked for.
 */
final class Recorder {
    private static final WeakHashMap<MediaRecorder, Recorder> ALL = new WeakHashMap<>();
    private static final int[] RATES = { 96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000 };
    private static final int NOT_YET = 0, READY = 1, RUNS = 2, RESTS = 3;
    private int source = -1, format, codec = -1, rate, ch = 1, bits, state = NOT_YET, loud; private boolean video, bad;
    private ParcelFileDescriptor file; private AudioRecord mic; private Thread thread;

    /** 0 if this computer has no encoder */
    static native long encoder(int rate, int ch, int bits);
    /** All packets that are done, one after the other; `sizes` gets how many there are and how long each one is */
    static native byte[] encode(long e, short[] pcm, int n, int[] sizes);
    static native void close(long e);

    private static Recorder of(MediaRecorder m) { synchronized (ALL) { return ALL.computeIfAbsent(m, k -> new Recorder()); } }
    static void native_setup(MediaRecorder m, Object self, String client, String pkg) { of(m); }
    static void native_reset(MediaRecorder m) { release(m); }
    static void native_finalize(MediaRecorder m) { release(m); }
    static void release(MediaRecorder m) { Recorder r; synchronized (ALL) { r = ALL.remove(m); } if (r != null) { r.end(); r.shut(); } }
    static void setAudioSource(MediaRecorder m, int s) { if (!Ask.hears()) throw new RuntimeException("setAudioSource failed."); of(m).source = s; }
    static void setVideoSource(MediaRecorder m, int s) { of(m).video = true; }
    static void setOutputFormat(MediaRecorder m, int f) { of(m).format = f; }
    static void setAudioEncoder(MediaRecorder m, int e) { of(m).codec = e; }
    static void setParameter(MediaRecorder m, String p) {
        int i = p.indexOf('='); if (i < 0) return;
        int v; try { v = Integer.parseInt(p.substring(i + 1).trim()); } catch (NumberFormatException e) { return; }
        switch (p.substring(0, i)) { case "audio-param-sampling-rate": of(m).rate = v; break; case "audio-param-number-of-channels": of(m).ch = v; break; case "audio-param-encoding-bitrate": of(m).bits = v; break; }
    }
    static void _setOutputFile(MediaRecorder m, FileDescriptor f) throws IOException { Recorder r = of(m); r.shut(); r.file = ParcelFileDescriptor.dup(f); }
    static int getMaxAmplitude(MediaRecorder m) { Recorder r = of(m); int l = r.loud; r.loud = 0; return l; }
    static void _prepare(MediaRecorder m) throws IOException {
        Recorder r = of(m);
        if (r.state != NOT_YET) throw new IllegalStateException();
        int near = 44100; if (r.rate > 0) for (int x : RATES) if (x <= 48000 && Math.abs(x - r.rate) < Math.abs(near - r.rate)) near = x;
        r.rate = near; r.ch = Math.max(1, Math.min(2, r.ch));
        if (r.video || r.source < 0 || r.codec < 0 || r.file == null || r.format == MediaRecorder.OutputFormat.WEBM || r.format == MediaRecorder.OutputFormat.OGG) throw new IOException("prepare failed.");
        long e = encoder(r.rate, r.ch, r.bits); if (e == 0) throw new IOException("prepare failed."); close(e);
        r.state = READY;
    }
    static void start(MediaRecorder m) {
        Recorder r = of(m); if (r.state != READY) throw new IllegalStateException();
        int mask = r.ch == 2 ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
        r.mic = new AudioRecord(r.source, r.rate, mask, AudioFormat.ENCODING_PCM_16BIT, AudioRecord.getMinBufferSize(r.rate, mask, AudioFormat.ENCODING_PCM_16BIT) * 2);
        if (r.mic.getState() != AudioRecord.STATE_INITIALIZED) throw new RuntimeException("start failed.");
        r.state = RUNS; r.mic.startRecording();
        r.thread = new Thread(r::run, "recorder"); r.thread.start();
    }
    static void pause(MediaRecorder m) { Recorder r = of(m); synchronized (r) { if (r.state == RESTS) return; if (r.state != RUNS) throw new IllegalStateException(); r.state = RESTS; r.mic.stop(); } }
    static void resume(MediaRecorder m) { Recorder r = of(m); synchronized (r) { if (r.state == RUNS) return; if (r.state != RESTS) throw new IllegalStateException(); r.mic.startRecording(); r.state = RUNS; r.notifyAll(); } }
    static void stop(MediaRecorder m) { Recorder r = of(m); if (r.state != RUNS && r.state != RESTS) throw new IllegalStateException(); r.end(); r.shut(); if (r.bad) throw new RuntimeException("stop failed."); }

    /** The file is whole when this comes back. */
    private void end() {
        synchronized (this) { state = NOT_YET; notifyAll(); }
        if (thread != null) { boolean i = false; while (true) try { thread.join(); break; } catch (InterruptedException e) { i = true; } if (i) Thread.currentThread().interrupt(); thread = null; }
        if (mic != null) { mic.release(); mic = null; }
    }
    private void shut() { if (file != null) try { file.close(); } catch (IOException e) { } file = null; }
    private void run() {
        long e = encoder(rate, ch, bits), n = 0; short[] pcm = new short[1024 * ch]; int[] sizes = new int[64]; int track = -1, at = 0;
        boolean raw = format == MediaRecorder.OutputFormat.AAC_ADTS; while (RATES[at] != rate) at++;
        bad = true;
        MediaMuxer to = null; FileOutputStream out = new FileOutputStream(file.getFileDescriptor());
        try {
            if (!raw) {
                to = new MediaMuxer(file.getFileDescriptor(), format == MediaRecorder.OutputFormat.THREE_GPP ? MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch); int c = 2 << 11 | at << 7 | ch << 3;
                f.setInteger(MediaFormat.KEY_BIT_RATE, bits > 0 ? bits : 64000 * ch); f.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[] { (byte) (c >> 8), (byte) c }));
                track = to.addTrack(f); to.start();
            }
            while (true) {
                synchronized (this) { while (state == RESTS) try { wait(); } catch (InterruptedException x) { } if (state != RUNS) break; }
                int k = mic.read(pcm, 0, pcm.length); if (k <= 0) { if (k < 0) throw new IOException("microphone: " + k); Thread.yield(); continue; }
                int l = loud; for (int i = 0; i < k; i++) l = Math.max(l, Math.abs(pcm[i])); loud = Math.min(l, 32767);
                byte[] b = encode(e, pcm, k, sizes);
                for (int i = 1, from = 0; i <= sizes[0]; from += sizes[i++], n++) {
                    if (raw) { int s = sizes[i] + 7; out.write(new byte[] { -1, (byte) 0xf1, (byte) (1 << 6 | at << 2 | ch >> 2), (byte) ((ch & 3) << 6 | s >> 11), (byte) (s >> 3), (byte) ((s & 7) << 5 | 31), (byte) 0xfc }); out.write(b, from, sizes[i]); continue; }
                    MediaCodec.BufferInfo t = new MediaCodec.BufferInfo(); t.set(from, sizes[i], n * 1024 * 1000000 / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME); to.writeSampleData(track, ByteBuffer.wrap(b), t);
                }
            }
            // (as on a phone: nothing was recorded, and there is no file to speak of)
            if (to != null && n > 0) to.stop();
            bad = n == 0;
        } catch (IOException | RuntimeException x) { android.util.Log.w("MediaRecorder", x); }
        finally { close(e); if (to != null) try { to.release(); } catch (RuntimeException x) { } }
    }
}
