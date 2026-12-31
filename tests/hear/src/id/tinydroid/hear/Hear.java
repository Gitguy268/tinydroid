package id.tinydroid.hear;

import android.app.Activity;
import android.media.*;
import android.os.Bundle;
import android.util.Log;
import java.io.File;
import java.nio.*;

/** Listens in both ways that apps have, and says what tone it was (tests/mic.py). */
public class Hear extends Activity {
    static void say(String s) { Log.i("Hear", s); }
    /** How high the tone is, from how often it goes through zero, and how loud */
    static String tone(short[] s, int from, int n, int rate) { int z = 0, l = 0; for (int i = from + 1; i < from + n; i++) { if (s[i - 1] < 0 && s[i] >= 0) z++; l = Math.max(l, Math.abs(s[i])); } return Math.round(z * (double) rate / n / 50) * 50 + " Hz, " + (l > 5000 ? "loud" : l > 0 ? "quiet " + l : "silent"); }
    @Override protected void onCreate(Bundle b) { super.onCreate(b); new Thread(() -> { try { all(); } catch (Throwable t) { Log.w("Hear", t); say("FAILED " + t); } say("the end"); }).start(); }
    void all() throws Exception {
        boolean may = checkSelfPermission("android.permission.RECORD_AUDIO") == 0;
        AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 8000);
        say("may " + may + ", state " + r.getState());
        if (!may) { try { new MediaRecorder().setAudioSource(1); say("FAILED: MediaRecorder without permission"); } catch (RuntimeException e) { say("refused"); } return; }
        r.startRecording(); short[] s = new short[24000]; long t = System.nanoTime(); for (int n = 0; n < s.length; ) n += r.read(s, n, 800); long ms = (System.nanoTime() - t) / 1000000;
        r.stop(); r.release(); say("AudioRecord: " + tone(s, 8000, 16000, 16000) + (ms > 1300 && ms < 1800 ? ", in time" : ", FAILED: 1.5 s took " + ms + " ms"));
        for (int f : new int[] { MediaRecorder.OutputFormat.MPEG_4, MediaRecorder.OutputFormat.THREE_GPP, MediaRecorder.OutputFormat.AAC_ADTS }) {
            File to = new File(getCacheDir(), "a" + f); MediaRecorder m = new MediaRecorder(); m.setAudioSource(1); m.setOutputFormat(f); m.setAudioEncoder(f == 1 ? 1 : 3); m.setAudioSamplingRate(44100); m.setAudioEncodingBitRate(96000); m.setOutputFile(to.getPath());
            m.prepare(); m.start(); Thread.sleep(700); m.pause(); Thread.sleep(300); m.resume(); Thread.sleep(500); int loud = m.getMaxAmplitude(); m.stop(); m.release();
            // (nothing here plays AAC without a file around it)
            if (f == 6) { byte[] b = java.nio.file.Files.readAllBytes(to.toPath()); int at = 0, k = 0; while (at + 7 < b.length && b[at] == -1 && b[at + 1] == -15) { at += (b[at + 3] & 3) << 11 | (b[at + 4] & 255) << 3 | (b[at + 5] & 255) >> 5; k++; } say("MediaRecorder 6: " + (at == b.length && k > 40 && k < 62 && b.length > 5000 ? "whole" : "FAILED: " + k + " packets, " + at + " of " + b.length)); continue; }
            MediaExtractor x = new MediaExtractor(); x.setDataSource(to.getPath()); MediaFormat k = x.getTrackFormat(0); x.selectTrack(0); MediaCodec c = MediaCodec.createDecoderByType(k.getString("mime")); c.configure(k, null, null, 0); c.start();
            short[] all = new short[200000]; int n = 0; boolean in = true; MediaCodec.BufferInfo i = new MediaCodec.BufferInfo();
            while (true) {
                if (in) { int q = c.dequeueInputBuffer(10000); if (q >= 0) { int z = x.readSampleData(c.getInputBuffer(q), 0); if (z < 0) { c.queueInputBuffer(q, 0, 0, 0, 4); in = false; } else { c.queueInputBuffer(q, 0, z, x.getSampleTime(), 0); x.advance(); } } }
                int o = c.dequeueOutputBuffer(i, 10000); if (o < 0) continue;
                ShortBuffer p = c.getOutputBuffer(o).order(ByteOrder.nativeOrder()).asShortBuffer(); int z = i.size / 2; p.get(all, n, Math.min(z, all.length - n)); n += z; c.releaseOutputBuffer(o, false); if ((i.flags & 4) != 0) break;
            }
            c.release(); say("MediaRecorder " + f + ": " + tone(all, 8000, 16000, 44100) + (n > 44100 && n < 62000 ? ", as long as it was" : ", FAILED: " + n + " frames") + (loud > 5000 ? "" : ", FAILED: amplitude " + loud));
        }
    }
}
