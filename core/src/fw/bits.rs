//! Natives of which a device without the hardware needs only a little: they say what there is not.
use std::collections::VecDeque;
use crate::heap::*;
use crate::natives::io::{errno, fd_int, inet, wake_io};
use crate::vfs::*;
use crate::vm::*;

/// name, number, flags, address, bits of the network, bytes in a packet
type Net = (&'static str, u32, u32, [u8; 4], u32, u32);
fn nets(vm: &Vm) -> Vec<Net> {
    // up, running and either the loopback or something that can broadcast
    let mut v = vec![("lo", 1, 0x49, [127, 0, 0, 1], 8, 65536)];
    if vm.props.iter().any(|p| p.0 == "tinydroid.net" && p.1 == "true") { v.push(("wlan0", 2, 0x1043, WLAN, 24, 1500)); }
    v
}
/// Move bytes from one descriptor to another without Java seeing them.
fn pass(vm: &mut Vm, name: &str, from: i32, at: Option<u64>, to: i32, n: u64) -> NRes {
    let mut b = vec![0u8; n.min(128 << 10) as usize];
    // to a socket of the machine: only what that takes is read
    let net = vm.ext.files.get(to).ok().and_then(|f| { let f = f.borrow(); if let FKind::Net(h) = f.kind { Some((h, f.flags & O_NONBLOCK != 0)) } else { None } });
    if let (Some((h, nb)), Ok(own)) = (net, vm.ext.files.seek(from, 0, 1)) {
        let from_at = at.unwrap_or(own as u64);
        let k = match vm.ext.files.read(from, &mut b, Some(from_at), &mut |b| b.fill(0)) { Ok(k) => k.unwrap_or(0), Err(e) => return errno(vm, name, e) };
        if k == 0 { return Ok(0); }
        return match vm.host.net_send(h, &b[..k], None) {
            Ok(k) => { if at.is_none() { let _ = vm.ext.files.seek(from, from_at as i64 + k as i64, 0); } Ok(k as u64) }
            Err(EAGAIN) if !nb => Err(crate::natives::io::look_again(vm, u64::MAX)),
            Err(e) => errno(vm, name, e),
        };
    }
    // what an app makes comes one piece at a time
    if crate::fw::proxy::is(vm, from) {
        if !vm.ext.files.room(to) { return if vm.ext.files.get(to).is_ok_and(|f| f.borrow().patient()) { Err(Trap::Block(Wait::Io(to, true))) } else { errno(vm, name, EAGAIN) }; }
        let k = match crate::fw::proxy::native(vm, |vm, new| crate::fw::proxy::read(vm, from, &[(b.as_mut_ptr(), b.len())], at, new))? { Ok(k) => k, Err(e) => return errno(vm, name, e) };
        let r = vm.ext.files.write_whole(to, &b[..k]);
        wake_io(vm);
        return match r { Ok(_) => Ok(k as u64), Err(e) => errno(vm, name, e) };
    }
    let (mut all, mut pos) = (0u64, at);
    while all < n {
        // nothing is taken that nobody has room for
        if !vm.ext.files.room(to) {
            if all > 0 { break; }
            if vm.ext.files.get(to).is_ok_and(|f| f.borrow().patient()) { return Err(Trap::Block(Wait::Io(to, true))); }
            return errno(vm, name, EAGAIN);
        }
        let k = b.len().min((n - all) as usize);
        let k = match vm.ext.files.read(from, &mut b[..k], pos, &mut |b| b.fill(0)) {
            Ok(Some(k)) => k,
            Ok(None) if all > 0 => break,
            Ok(None) => { if vm.ext.files.get(from).map_or(true, |f| f.borrow().flags & O_NONBLOCK != 0) { return errno(vm, name, EAGAIN); } return Err(Trap::Block(Wait::Io(from, false))); }
            Err(e) => return errno(vm, name, e),
        };
        if k == 0 { break; }
        if let Err(e) = vm.ext.files.write_whole(to, &b[..k]) { return errno(vm, name, e); }
        all += k as u64;
        if let Some(p) = &mut pos { *p += k as u64; }
    }
    wake_io(vm);
    Ok(all)
}
/// An offset that is given and taken back, as android.system.Int64Ref
fn slot(vm: &Vm, r: Ref) -> Option<u64> { if r == 0 { None } else { Some(vm.get_field(r, "value")) } }
pub fn register(n: &mut Nats) {
    n.class("Llibcore/io/Linux;");
    n.n("getifaddrs", |vm, _| {
        let c = vm.boot("Landroid/system/StructIfaddrs;");
        let mut v = vec![];
        for (name, _, flags, ip, bits, _) in nets(vm) {
            let mask = (u32::MAX << (32 - bits)).to_be_bytes();
            let o = vm.heap.new_obj(c);
            let s = vm.str_new(name);
            vm.set_field(o, "ifa_name", s as u64);
            vm.set_field(o, "ifa_flags", flags as u64);
            for (f, x) in [("ifa_addr", ip), ("ifa_netmask", mask), ("ifa_broadaddr", std::array::from_fn(|i| ip[i] | !mask[i]))] { if f != "ifa_broadaddr" || flags & 2 != 0 { let a = inet(vm, None, &x); vm.set_field(o, f, a as u64); } }
            v.push(o);
        }
        let a = vm.array_of(c);
        Ok(vm.arr_refs(a, &v) as u64)
    });
    n.n("if_nametoindex", |vm, a| { let s = vm.str_get(a.r(1)); Ok(nets(vm).iter().find(|x| x.0 == s).map_or(0, |x| x.1) as u64) });
    n.n("if_indextoname", |vm, a| { let i = a.u(1); Ok(nets(vm).iter().find(|x| x.1 == i).map_or(0, |x| vm.str_new(x.0)) as u64) });
    n.n("ioctlFlags", |vm, a| { let s = vm.str_get(a.r(2)); match nets(vm).iter().find(|x| x.0 == s) { Some(x) => Ok(x.2 as u64), None => errno(vm, "ioctl", 19) } });
    n.n("ioctlMTU", |vm, a| { let s = vm.str_get(a.r(2)); match nets(vm).iter().find(|x| x.0 == s) { Some(x) => Ok(x.5 as u64), None => errno(vm, "ioctl", 19) } });
    n.n("ioctlInetAddress", |vm, a| { let s = vm.str_get(a.r(3)); match nets(vm).iter().find(|x| x.0 == s) { Some(x) => { let ip = x.3; Ok(inet(vm, None, &ip) as u64) } None => errno(vm, "ioctl", 19) } });
    // (to, from, offset, count)
    n.n("sendfile", |vm, a| { let (to, from) = (fd_int(vm, a.r(1)), fd_int(vm, a.r(2))); let at = slot(vm, a.r(3)); let k = pass(vm, "sendfile", from, at, to, a.j(4).max(0) as u64)?; if let Some(p) = at { vm.set_field(a.r(3), "value", p + k); } Ok(k) });
    // (from, offset, to, offset, count, flags)
    n.n("splice", |vm, a| { let (from, to) = (fd_int(vm, a.r(1)), fd_int(vm, a.r(3))); let at = slot(vm, a.r(2)); let k = pass(vm, "splice", from, at, to, a.j(5).max(0) as u64)?; if let Some(p) = at { vm.set_field(a.r(2), "value", p + k); } Ok(k) });
    n.n("symlink", |vm, a| { let (to, p) = (vm.str_get(a.r(1)), vm.str_get(a.r(2))); match vm.ext.files.fs.symlink(&to, &p) { Ok(()) => Ok(0), Err(e) => errno(vm, "symlink", e) } });
    // better no than a yes that is not true
    n.n("link", |vm, _| errno(vm, "link", EPERM));
    n.n("mkfifo", |vm, a| { let p = vm.str_get(a.r(1)); match vm.ext.files.mkfifo(&p, a.i(2) as u32 & 0o777) { Ok(()) => Ok(0), Err(e) => errno(vm, "mkfifo", e) } });
    n.n("mincore", |vm, _| errno(vm, "mincore", ENOSYS));
    for s in ["execv", "execve"] { n.n(s, |vm, _| errno(vm, "execve", EACCES)); }
    n.n("waitpid", |vm, _| errno(vm, "waitpid", 10));
    n.n("getpgid", |_, _| Ok(4321));

    // no sensors: the first one is not there
    n.class("Landroid/hardware/SystemSensorManager;");
    for s in ["nativeClassInit", "nativeGetSensorAtIndex", "nativeGetDynamicSensors", "nativeIsDataInjectionEnabled", "nativeDestroyDirectChannel"] { n.n(s, |_, _| Ok(0)); }
    n.n("nativeCreate", |_, _| Ok(1));

    // microphone: a page may send its PCM; otherwise it is silent
    n.class("Landroid/media/AudioRecord;");
    n.n("native_get_min_buff_size", |_, a| { let b = match a.i(2) { 3 => 1, 2 => 2, 4 => 4, _ => return Ok(-2i32 as u32 as u64) }; if !(4000..=192_000).contains(&a.i(0)) { return Ok(-2i32 as u32 as u64); } Ok(((a.i(0) / 25).max(256) * a.i(1).max(1) * b) as u64) });
    n.n("native_setup", |vm, a| {
        let arr = a.r(3);
        let rate = if arr != 0 { vm.heap.r32(arr, 8) as i32 } else { 0 };
        let mask = a.i(4) as u32;
        if rate >= 4000 && rate <= 192_000 { vm.ext.fw.mic.rate = rate; }
        vm.ext.fw.mic.channels = if mask == 0 { 1 } else { mask.count_ones().max(1) as i32 };
        vm.ext.fw.mic.fmt = a.i(6);
        vm.ext.fw.mic.pos = 0;
        let sess = a.r(8);
        if sess != 0 { vm.heap.w32(sess, 8, 1); }
        // as on a phone: without the permission there is no recording to begin with
        hears(vm, |_, _, r| Ok(if r.unwrap_or(0) as u32 != 0 { 0 } else { -1i32 as u32 as u64 }))
    });
    n.n("native_start", |vm, _| hears(vm, |vm, _, r| {
        if r.unwrap_or(0) as u32 == 0 { return Ok(-1i32 as u32 as u64); }
        let m = &mut vm.ext.fw.mic; m.pos = 0; m.live.clear(); m.live_at = 0.; m.next = 0; m.on = true;
        vm.ext.fw.cmds.push("mic 1".into());
        Ok(0)
    }));
    n.n("native_stop", |vm, _| { if vm.ext.fw.mic.on { vm.ext.fw.mic.on = false; vm.ext.fw.cmds.push("mic 0".into()); } Ok(0) });
    for s in ["native_release", "native_finalize"] { n.n(s, |vm, _| { if vm.ext.fw.mic.on { vm.ext.fw.mic.on = false; vm.ext.fw.cmds.push("mic 0".into()); } Ok(0) }); }
    n.n("native_read_in_byte_array", |vm, a| { let n = a.i(3).max(0) as u32; let ch = vm.ext.fw.mic.channels.max(1) as usize; let bps = if vm.ext.fw.mic.fmt == 3 { 1 } else { 2 }; mic_wait(vm, n as usize / (ch * bps))?; let off = a.u(2); let buf = vm.cut(a.r(1), off, n)?; fill_mic_bytes(vm, buf); Ok(n as u64) });
    n.n("native_read_in_short_array", |vm, a| { let n = a.i(3).max(0) as u32; let ch = vm.ext.fw.mic.channels.max(1) as usize; mic_wait(vm, n as usize / ch)?; let arr = a.r(1); let off = a.u(2); for i in 0..n { let s = mic_sample(vm); vm.heap.w16(arr, 8 + (off + i) * 2, s as u16); } Ok(n as u64) });
    n.n("native_read_in_float_array", |vm, a| { let n = a.i(3).max(0) as u32; let ch = vm.ext.fw.mic.channels.max(1) as usize; mic_wait(vm, n as usize / ch)?; let arr = a.r(1); let off = a.u(2); for i in 0..n { let f = mic_float(vm); vm.heap.w32(arr, 8 + (off + i) * 4, f.to_bits()); } Ok(n as u64) });
    n.n("native_read_in_direct_buffer", |vm, a| { let n = a.i(2).max(0) as usize; if n == 0 || a.r(1) == 0 { return Ok(0); } let ch = vm.ext.fw.mic.channels.max(1) as usize; let bps = if vm.ext.fw.mic.fmt == 3 { 1 } else { 2 }; mic_wait(vm, n / (ch * bps))?; let p = crate::fw::buf_at(vm, a.r(1)); let b = unsafe { std::slice::from_raw_parts_mut(p, n) }; fill_mic_bytes(vm, b); Ok(n as u64) });
    for s in ["native_get_buffer_size_in_frames", "native_set_marker_pos", "native_get_marker_pos", "native_set_pos_update_period", "native_get_pos_update_period", "native_get_timestamp", "native_setInputDevice", "native_getRoutedDeviceId", "native_enableDeviceCallback", "native_disableDeviceCallback", "native_get_active_microphones", "native_getPortId"] { n.n(s, |_, _| Ok(0)); }
}

/// May the app that runs hear the microphone? Somebody can take that back at any time (Ask.java).
fn hears(vm: &mut Vm, then: ContFn) -> NRes { let c = vm.boot("Ltinydroid/Ask;"); let m = vm.method(c, "hears", "()Z"); Err(Trap::call(m, &[]).then(then, &[], 0)) }

/// The microphone: rate and channels of the current recording, where the waveform is, and what a page sent.
#[derive(Default)]
pub struct Mic { pub rate: i32, pub channels: i32, pub fmt: i32, pub pos: u64, live: VecDeque<i16>, live_at: f64, last: f32, pub on: bool, next: u64, in_rate: i32 }
/// Browser microphone input is 48 kHz mono 16-bit little-endian.
pub const MIC_RATE: i32 = 48_000;
impl Mic {
    /// Take what a page sent; only a little is kept, so that what was said long ago is not heard now.
    fn say(&mut self, bytes: &[u8]) {
        for c in bytes.chunks_exact(2) { self.live.push_back(i16::from_le_bytes([c[0], c[1]])); }
        while self.live.len() > 24000 { self.live.pop_front(); self.live_at = (self.live_at - 1.).max(0.); } // 500 ms
    }
    /// The next sample: from the page if it is there and resampled, otherwise silence.
    fn sample(&mut self) -> f32 {
        let rate = if self.rate > 0 { self.rate as f64 } else { MIC_RATE as f64 };
        let in_rate = if self.in_rate > 0 { self.in_rate as f64 } else { MIC_RATE as f64 };
        let step = in_rate / rate;
        let ch = self.channels.max(1) as u64;
        let first = self.pos % ch == 0;
        self.pos = self.pos.wrapping_add(1);
        if first {
            let mut real = false;
            if !self.live.is_empty() {
                let n = self.live.len();
                let at = self.live_at;
                if step >= 1.5 {
                    // take fewer samples: average the ones that fall in this moment, so that high tones do not fold down
                    let i0 = at.floor() as usize;
                    let hi = ((at + step).ceil() as usize).max(i0 + 1).min(n);
                    if i0 < n {
                        let sum: i32 = self.live.iter().skip(i0).take(hi - i0).map(|v| *v as i32).sum();
                        self.last = sum as f32 / ((hi - i0) as f32 * 32768.);
                        real = true;
                    }
                } else if at < n as f64 {
                    let i = at as usize;
                    let a = self.live[i] as f32;
                    let b = if i + 1 < n { self.live[i + 1] as f32 } else { a };
                    self.last = (a + (b - a) * (at - i as f64) as f32) / 32768.;
                    real = true;
                }
                if real {
                    self.live_at = at + step;
                    let k = self.live_at.floor() as usize;
                    if k > 0 { let k = k.min(n); for _ in 0..k { self.live.pop_front(); } self.live_at -= k as f64; }
                }
            }
            if !real { self.last = 0.; }
        }
        self.last
    }
}
/// A piece of the microphone that a page sent: mono, 16-bit little-endian.
pub fn microphone(vm: &mut Vm, bytes: &[u8]) { vm.ext.fw.mic.say(bytes); }
pub fn microphone_rate(vm: &mut Vm, rate: i32) { if (4000..=192_000).contains(&rate) { vm.ext.fw.mic.in_rate = rate; } }
/// The browser microphone if it is there; otherwise silence.
pub fn mic_float(vm: &mut Vm) -> f32 { vm.ext.fw.mic.sample() }
/// Wait until the app has asked for as many frames as a real microphone would have taken by now.
fn mic_wait(vm: &mut Vm, frames: usize) -> Result<(), Trap> {
    if frames == 0 { return Ok(()); }
    let rate = if vm.ext.fw.mic.rate > 0 { vm.ext.fw.mic.rate as u64 } else { MIC_RATE as u64 };
    let now = vm.host.now();
    let at = {
        let m = &mut vm.ext.fw.mic;
        if m.next == 0 { m.next = now; }
        if now < m.next { Some(m.next) } else { m.next = now + frames as u64 * 1_000_000_000 / rate; None }
    };
    if let Some(at) = at { vm.t().wake_at = at; return Err(Trap::Block(Wait::Sleep)); }
    Ok(())
}
fn mic_sample(vm: &mut Vm) -> i16 { (mic_float(vm) * 32767.).round() as i16 }
fn fill_mic_bytes(vm: &mut Vm, b: &mut [u8]) {
    let f = vm.ext.fw.mic.fmt;
    if f == 3 { // ENCODING_PCM_8BIT: unsigned 8 bit
        for x in b.iter_mut() { *x = ((mic_float(vm) * 127.) + 128.).clamp(0., 255.) as u8; }
    } else {
        for x in b.chunks_exact_mut(2) { let s = mic_sample(vm); x.copy_from_slice(&s.to_le_bytes()); }
        if b.len() & 1 != 0 { b[b.len() - 1] = 128; }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn pcm(v: &[i16]) -> Vec<u8> { v.iter().flat_map(|x| x.to_le_bytes()).collect() }
    #[test]
    fn microphone_comes_from_the_page_or_falls_back() {
        let mut m = Mic::default();
        assert!((0..1000).all(|_| m.sample() == 0.));
        // what a page sends is heard, also as stereo and at another rate
        let mut m = Mic { rate: 48000, channels: 1, ..Default::default() };
        m.say(&pcm(&[16384; 100]));
        assert!((m.sample() - 0.5).abs() < 0.01);
        let mut s = Mic { rate: 48000, channels: 2, ..Default::default() };
        s.say(&pcm(&[3276, 3276]));
        assert_eq!(s.sample(), s.sample());
        let mut r = Mic { rate: 16000, channels: 1, ..Default::default() };
        r.say(&pcm(&[8192; 100]));
        for _ in 0..10 { assert!((r.sample() - 0.25).abs() < 0.01); }
    }
}
