//! The runtime's side of the camera (java/tinydroid/Lens.java, Cam1.java, Cam2.java): pictures come from the window (host/src/serve.rs), one each time that somebody asks.
use super::codec::ours;
use super::view::*;
use crate::gfx::paint::*;
use crate::heap::Ref;
use crate::video::{Frame, Shot};
use crate::vm::*;
use std::rc::Rc;

/// What a camera of this computer sees, upright: brightness, then U and V in turns
pub struct View { w: usize, h: usize, wide: bool, px: Vec<u8> }
#[derive(Default)]
pub struct Lens { next: Option<View>, now: Option<View>, pub on: bool }

pub fn came(vm: &mut Vm, w: usize, h: usize, wide: bool, px: &[u8]) {
    if !vm.ext.fw.lens.on || w < 16 || h < 16 || w % 2 + h % 2 != 0 || px.len() != w * h * 3 / 2 { return; }
    vm.ext.fw.lens.next = Some(View { w, h, wide, px: px.to_vec() });
}
impl View {
    /// The middle of it as a sensor of `w` x `h` pixels would have it that has to be turned by `turn` quarters clockwise to stand upright. `mirror`: left and right change places on the sensor.
    fn cut(&self, w: usize, h: usize, turn: usize, mirror: bool) -> Rc<Shot> {
        // how big the upright part is, in our pixels
        let (uw, uh) = if turn & 1 != 0 { (h, w) } else { (w, h) };
        let (cw, ch) = if self.w * uh > self.h * uw { (self.h * uw / uh, self.h) } else { (self.w, self.w * uh / uw) };
        let (l, t) = ((self.w - cw) / 2, (self.h - ch) / 2);
        let f = Frame::empty(w, w, h);
        for p in 0..3 {
            let (at, st) = f.plane(p);
            let k = (p > 0) as usize;
            let (pw, ph, sw, sh, line) = (w >> k, h >> k, self.w >> k, self.h >> k, self.w);
            let s = &self.px[if p > 0 { self.w * self.h } else { 0 }..];
            // brightness follows itself, colours come in turns
            let (step, off) = if p > 0 { (2, p - 1) } else { (1, 0) };
            // where the columns and the lines of the sensor are in the upright picture, as offsets
            let place = |i: usize, n: usize, back: bool, across: bool| {
                let i = if back { n - 1 - i } else { i };
                let (from, all, end) = if across { (l >> k, cw >> k, sw) } else { (t >> k, ch >> k, sh) };
                let v = (from + (i * 2 + 1) * all / (n * 2)).min(end - 2);
                if across { v * step } else { v * line }
            };
            let odd = turn & 1 != 0;
            let xs: Vec<usize> = (0..pw).map(|x| place(if mirror { pw - 1 - x } else { x }, pw, turn == 2 || turn == 3, !odd)).collect();
            let ys: Vec<usize> = (0..ph).map(|y| place(y, ph, turn == 1 || turn == 2, odd)).collect();
            let o = unsafe { std::slice::from_raw_parts_mut((f.px.as_ptr() as *mut u8).add(at), st * ph) };
            for (y, row) in ys.iter().zip(o.chunks_exact_mut(st)) {
                for (x, o) in xs.iter().zip(row) { let i = x + y + off; *o = ((s[i] as u32 + s[i + step] as u32 + s[i + line] as u32 + s[i + line + step] as u32 + 2) >> 2) as u8; }
            }
        }
        f.shot().part([0, 0, w, h], true, self.wide)
    }
}
fn pic(h: i64) -> &'static Rc<Shot> { unsafe { &*(h as usize as *const Rc<Shot>) } }
fn surf(vm: &Vm, o: Ref) -> Option<SurfRc> { let h = if o == 0 { 0 } else { vm.get_field(o, "mNativeObject") }; (h != 0).then(|| unsafe { &*(h as usize as *const SurfRc) }.clone()) }
/// The numbers of the system for what an ImageReader wants, and for everything that is only shown
fn kind(s: &Surf) -> i32 { match s.line.as_ref().map(|l| l.fmt()) { Some(256) => 0x21, Some(f) => f, None => 0x22 } }
const ABANDONED: u64 = -19i32 as u32 as u64;

pub fn register(n: &mut Nats) {
    n.class("Landroid/hardware/Camera;");
    for s in ["_addCallbackBuffer", "_enableShutterSound", "_getCameraInfo", "_stopPreview", "getNumberOfCameras", "native_autoFocus", "native_cancelAutoFocus", "native_getParameters", "native_release", "native_setParameters", "native_setup", "native_takePicture",
        "setHasPreviewCallback", "previewEnabled", "setDisplayOrientation", "setPreviewSurface", "setPreviewTexture", "startPreview"] { n.n(s, |vm, a| ours(vm, a, "Ltinydroid/Cam1;")); }
    for s in ["_startFaceDetection", "_stopFaceDetection", "enableFocusMoveCallback", "setPreviewCallbackSurface", "getAudioRestriction", "lock", "reconnect", "setAudioRestriction", "startSmoothZoom", "stopSmoothZoom", "unlock"] { n.n(s, |_, _| Ok(0)); }

    n.class("Landroid/hardware/camera2/impl/CameraMetadataNative;");
    for s in ["nativeAllocate", "nativeAllocateCopy", "nativeClose", "nativeGetEntryCount", "nativeGetTagFromKey", "nativeGetTagFromKeyLocal", "nativeGetTypeFromTag", "nativeGetTypeFromTagLocal", "nativeIsEmpty", "nativeReadFromParcel", "nativeReadValues", "nativeSwap", "nativeWriteToParcel", "nativeWriteValues"] { n.n(s, |vm, a| ours(vm, a, "Ltinydroid/Tags;")); }
    for s in ["nativeDump", "nativeGetAllVendorKeys", "nativeSetupGlobalVendorTagDescriptor"] { n.n(s, |_, _| Ok(0)); }

    // what Camera2 wants to know about the surfaces that an app gives it
    n.class("Landroid/hardware/camera2/legacy/LegacyCameraDevice;");
    n.n("nativeDetectSurfaceType", |vm, a| Ok(surf(vm, a.r(0)).map_or(ABANDONED, |s| kind(&s.borrow()) as u64)));
    n.n("nativeDetectSurfaceDataspace", |vm, a| Ok(surf(vm, a.r(0)).map_or(ABANDONED, |s| if kind(&s.borrow()) == 0x21 { 0x8c2_0000 } else { 0 })));
    n.n("nativeDetectSurfaceUsageFlags", |vm, a| Ok(surf(vm, a.r(0)).map_or(ABANDONED, |s| if s.borrow().line.is_some() { 3 } else { 0x900 })));
    n.n("nativeDetectSurfaceDimens", |vm, a| { let Some(s) = surf(vm, a.r(0)) else { return Ok(ABANDONED) }; let s = s.borrow(); vm.heap.w32(a.r(1), 8, s.w as u32); vm.heap.w32(a.r(1), 12, s.h as u32); Ok(0) });
    n.n("nativeGetSurfaceId", |vm, a| Ok(surf(vm, a.r(0)).map_or(0, |s| s.borrow().id)));
    for s in ["nativeConnectSurface", "nativeDisconnectSurface", "nativeSetSurfaceFormat", "nativeSetSurfaceDimens", "nativeSetScalingMode", "nativeSetNextTimestamp", "nativeSetSurfaceOrientation", "nativeGetJpegFooterSize"] { n.n(s, |_, _| Ok(0)); }

    n.class("Ltinydroid/Lens;");
    n.n("power", |vm, a| { let on = a.z(0); vm.ext.fw.lens = Lens { on, ..Default::default() }; vm.ext.fw.cmds.push(format!("camera {}", on as i32)); Ok(0) });
    n.n("take", |vm, _| {
        let l = &mut vm.ext.fw.lens;
        let Some(v) = l.next.take() else { return Ok(0) };
        l.now = Some(v);
        vm.ext.fw.cmds.push("camera 1".into());
        Ok(1)
    });
    n.n("cut", |vm, a| { let (w, h) = (a.i(0), a.i(1)); Ok(match &vm.ext.fw.lens.now { Some(v) if w >= 16 && h >= 16 && w <= 4096 && h <= 4096 && (w | h) & 1 == 0 => crate::handle(v.cut(w as usize, h as usize, a.u(2) as usize & 3, a.z(3))), _ => 0 }) });
    n.n("bytes", |vm, a| {
        // as cameras hand them to apps: brightness, then V and U in turns (NV21), or each by itself (YV12)
        let f = pic(a.j(0));
        let ([_, _, w, h], n) = (f.crop, vm.heap.len(a.r(2)));
        let o = vm.cut(a.r(2), 0, n)?;
        if o.len() < w * h * 3 / 2 { return Ok(0); }
        let (y, c) = o.split_at_mut(w * h);
        y.copy_from_slice(&f.px[..w * h]);
        let [u, v] = [1, 2].map(|k| &f.px[f.plane(k).0..][..w * h / 4]);
        if a.z(3) { c[..w * h / 4].copy_from_slice(v); c[w * h / 4..][..w * h / 4].copy_from_slice(u); } else { for (i, c) in c[..w * h / 2].chunks_exact_mut(2).enumerate() { c[0] = v[i]; c[1] = u[i]; } }
        Ok(1)
    });
    n.n("look", |vm, a| { let v = surf(vm, a.r(0)).map_or([0, 0, 0], |s| { let s = s.borrow(); [s.w, s.h, kind(&s)] }); Ok(vm.arr_ints(&v) as u64) });
    // a photo for an ImageReader: the file as it is, in one line
    n.n("give", |vm, a| {
        let Some(s) = surf(vm, a.r(0)) else { return Ok(0) };
        let n = vm.heap.len(a.r(1));
        let b = Bmp::with(n as i32, 1, Fmt::A8, vm.cut(a.r(1), 0, n)?.to_vec());
        queue_at(vm, &s, Rc::new(b), a.j(2));
        Ok(0)
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    /// 64 x 48, darker from left to right and from top to bottom; U says left or right, V above or below
    fn view() -> View {
        let (w, h) = (64, 48);
        let mut px: Vec<u8> = (0..w * h).map(|i| (i % w + i / w * 2) as u8).collect();
        for i in 0..w * h / 4 { px.push(if i % 32 < 16 { 50 } else { 200 }); px.push(if i / 32 < 12 { 60 } else { 210 }); }
        View { w, h, wide: false, px }
    }
    /// Corners of a plane: above on the left and on the right, below on the left and on the right
    fn corners(s: &Shot, p: usize) -> [u8; 4] { let (at, st) = s.plane(p); let k = (p > 0) as usize; let (w, h) = (s.crop[2] >> k, s.crop[3] >> k); [0, w - 1, (h - 1) * st, (h - 1) * st + w - 1].map(|i| s.px[at + i]) }
    #[test]
    fn a_sensor_that_is_turned() {
        let v = view();
        let [a, b, c, d] = corners(&v.cut(64, 48, 0, false), 0);
        assert!(a < b && a < c && b < d && c < d && a < 4 && d > 150);
        for (turn, mirror, u, w) in [(0, false, [50, 200, 50, 200], [60, 60, 210, 210]), (0, true, [200, 50, 200, 50], [60, 60, 210, 210]), (1, false, [200, 200, 50, 50], [60, 210, 60, 210]), (2, false, [200, 50, 200, 50], [210, 210, 60, 60]), (3, false, [50, 50, 200, 200], [210, 60, 210, 60])] {
            let s = v.cut(32, 32, turn, mirror);
            assert_eq!((corners(&s, 1), corners(&s, 2)), (u, w), "turned by {turn}, mirror {mirror}");
        }
        // the middle of it: a tall picture has nothing of the sides
        let s = v.cut(48, 16, 1, false);
        let (lo, hi) = s.px[..48 * 16].iter().fold((255, 0), |(l, h), v| (v.min(&l).to_owned(), v.max(&h).to_owned()));
        assert!(lo >= 24 && hi < 40 + 96, "{lo} {hi}");
        for (w, h) in [(1920, 1080), (16, 16), (640, 480)] { for t in 0..4 { v.cut(w, h, t, t == 1); } }
    }
}
