//! AAC for apps that record sound (tinydroid.Recorder): the encoder that macOS has.
use std::ffi::c_void;

#[repr(C)]
#[derive(Default)]
struct Kind { rate: f64, id: u32, flags: u32, packet: u32, frames: u32, frame: u32, ch: u32, bits: u32, zero: u32 }
#[repr(C)]
struct Buffers { n: u32, _gap: u32, ch: u32, size: u32, data: *mut c_void }
type Feed = extern "C" fn(*mut c_void, *mut u32, *mut Buffers, *mut *mut c_void, *mut c_void) -> i32;
#[link(name = "AudioToolbox", kind = "framework")]
extern "C" {
    fn AudioConverterNew(from: *const Kind, to: *const Kind, c: *mut *mut c_void) -> i32;
    fn AudioConverterDispose(c: *mut c_void) -> i32;
    fn AudioConverterSetProperty(c: *mut c_void, id: u32, n: u32, v: *const c_void) -> i32;
    fn AudioConverterGetProperty(c: *mut c_void, id: u32, n: *mut u32, v: *mut c_void) -> i32;
    fn AudioConverterFillComplexBuffer(c: *mut c_void, feed: Feed, user: *mut c_void, n: *mut u32, out: *mut Buffers, d: *mut [u64; 2]) -> i32;
}
/// Our own answer to the converter: there is no more for now. (With 0 and no data it would take that for the end.)
const LATER: i32 = 1;
struct Encoder { c: *mut c_void, ch: u32, pcm: Vec<i16>, given: Vec<i16> }
impl Drop for Encoder { fn drop(&mut self) { unsafe { AudioConverterDispose(self.c); } } }
extern "C" fn feed(_: *mut c_void, n: *mut u32, b: *mut Buffers, _: *mut *mut c_void, user: *mut c_void) -> i32 {
    let (e, b) = unsafe { (&mut *(user as *mut Encoder), &mut *b) };
    let k = (e.pcm.len() / e.ch as usize).min(unsafe { *n } as usize);
    unsafe { *n = k as u32; }
    if k == 0 { b.size = 0; return LATER; }
    // it has to stay where it is until the next question
    e.given = e.pcm.drain(..k * e.ch as usize).collect();
    (b.n, b.ch, b.size, b.data) = (1, e.ch, e.given.len() as u32 * 2, e.given.as_mut_ptr() as *mut c_void);
    0
}
/// Takes samples, left and right in turn, and gives the packets of 1024 frames that are done.
pub fn encoder(rate: u32, ch: u32, bits: u32) -> Option<Box<dyn FnMut(&[i16]) -> Vec<Vec<u8>>>> {
    let from = Kind { rate: rate as f64, id: u32::from_be_bytes(*b"lpcm"), flags: 12, packet: ch * 2, frames: 1, frame: ch * 2, ch, bits: 16, zero: 0 };
    let to = Kind { rate: rate as f64, id: u32::from_be_bytes(*b"aac "), frames: 1024, ch, ..Default::default() };
    let mut c = std::ptr::null_mut();
    if unsafe { AudioConverterNew(&from, &to, &mut c) } != 0 { return None; }
    // It has a list of what goes with this rate and these channels, and with any other number it makes nothing at all.
    let (mut l, mut n) = ([[0f64; 2]; 64], 1024);
    if bits > 0 && unsafe { AudioConverterGetProperty(c, u32::from_be_bytes(*b"aebr"), &mut n, l.as_mut_ptr() as *mut c_void) } == 0 {
        let near = l[..n as usize / 16].iter().map(|r| r[1] as u32).filter(|r| *r > 0).min_by_key(|r| r.abs_diff(bits));
        if let Some(b) = near { unsafe { AudioConverterSetProperty(c, u32::from_be_bytes(*b"brat"), 4, &b as *const u32 as *const c_void); } }
    }
    let mut e = Box::new(Encoder { c, ch, pcm: vec![], given: vec![] });
    Some(Box::new(move |pcm| {
        e.pcm.extend_from_slice(pcm);
        let mut all = vec![];
        loop {
            let (mut out, mut n, mut d) = (vec![0u8; 8192], 1, [0; 2]);
            let mut b = Buffers { n: 1, _gap: 0, ch: e.ch, size: out.len() as u32, data: out.as_mut_ptr() as *mut c_void };
            let r = unsafe { AudioConverterFillComplexBuffer(e.c, feed, &mut *e as *mut Encoder as *mut c_void, &mut n, &mut b, &mut d) };
            if n == 1 && b.size > 0 { out.truncate(b.size as usize); all.push(out); }
            if r != 0 || n == 0 { return all; }
        }
    }))
}

#[test]
fn sound_becomes_packets() {
    for (rate, ch) in [(8000, 1), (44100, 2), (48000, 1)] {
        let mut e = encoder(rate, ch, 64000).unwrap();
        let n: usize = (0..50).map(|k| e(&(0..1000 * ch).map(|i| (((k * 1000 + i / ch) as f32 * 0.05).sin() * 9000.) as i16).collect::<Vec<_>>()).iter().map(|p| { assert!(p.len() < 768 * ch as usize); 1 }).sum::<usize>()).sum();
        assert!((44..=50).contains(&n), "{n} packets of 50000 frames");
    }
    assert!(encoder(1, 1, 0).is_none());
}
