package tinydroid;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;

/** Takes a photo for an app that leaves that to somebody else: into the file that it names, or small, as part of the answer. */
public final class Shoot extends Activity implements TextureView.SurfaceTextureListener, Runnable {
    static boolean takes(String a) { return Lens.count() > 0 && (MediaStore.ACTION_IMAGE_CAPTURE.equals(a) || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(a)); }
    private TextureView view; private Surface to; private boolean shoot, gone;
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); setResult(RESULT_CANCELED);
        // (an app that wants to use the camera by itself as well has to have been allowed to, as on a phone)
        if (Pm.get().app.requestedPermissions.contains("android.permission.CAMERA") && !Lens.may() || !Lens.claim(this)) { finish(); return; }
        FrameLayout f = new FrameLayout(this); f.setBackgroundColor(Color.BLACK);
        view = new TextureView(this); view.setSurfaceTextureListener(this);
        int[] d = Sys.display(); boolean wide = (d[4] & 1) != 0 ? d[1] > d[0] : d[0] > d[1];
        f.addView(new FrameLayout(this) { @Override protected void onMeasure(int w, int h) { int a = MeasureSpec.getSize(w), c = MeasureSpec.getSize(h), x = Math.min(a, wide ? c * 16 / 9 : c * 9 / 16), y = wide ? x * 9 / 16 : x * 16 / 9; super.onMeasure(MeasureSpec.makeMeasureSpec(x, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(y, MeasureSpec.EXACTLY)); } { addView(view); } }, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        float k = getResources().getDisplayMetrics().density; Button go = new Button(this); go.setContentDescription(Sys.tr("Take a photo"));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(); g.setShape(android.graphics.drawable.GradientDrawable.OVAL); g.setColor(Color.WHITE); g.setStroke((int) (5 * k), 0xff9aa0a6); go.setBackground(g);
        go.setOnClickListener(v -> { synchronized (this) { shoot = true; } v.setEnabled(false); });
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams((int) (72 * k), (int) (72 * k), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL); p.bottomMargin = (int) (32 * k); f.addView(go, p); setContentView(f);
        Lens.run(this, true); new Thread(this, "camera").start();
    }
    @Override protected void onDestroy() { synchronized (this) { gone = true; } Lens.leave(this); super.onDestroy(); }
    @Override public void run() {
        while (true) {
            Surface s; boolean now; synchronized (this) { if (gone) return; s = to; now = shoot; }
            if (!Lens.take()) { try { Thread.sleep(4); } catch (InterruptedException e) { } continue; }
            // it lies as the screen does
            int t = Lens.turned(Lens.BACK), d = Sys.display()[4] * 90;
            if (now) { byte[] j = Lens.photo(Lens.BACK, 1920, 1080, (t + 360 - d) % 360, 92); Lens.leave(this); runOnUiThread(() -> answer(j)); return; }
            if (s != null && s.isValid()) Lens.show(Lens.BACK, s, 1280, 720, System.nanoTime(), (t + 360 - d) % 360);
        }
    }
    private void answer(byte[] j) {
        Uri u = getIntent().getParcelableExtra(MediaStore.EXTRA_OUTPUT);
        try {
            if (u != null) { try (java.io.OutputStream o = getContentResolver().openOutputStream(u, "wt")) { o.write(j); } setResult(RESULT_OK); }
            else { BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = 8; setResult(RESULT_OK, new Intent("inline-data").putExtra("data", BitmapFactory.decodeByteArray(j, 0, j.length, o))); }
        } catch (java.io.IOException | RuntimeException e) { android.util.Log.w("Camera", e); }
        finish();
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { t.setDefaultBufferSize(1280, 720); synchronized (this) { to = new Surface(t); } }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { synchronized (this) { to = null; } return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { }
}
