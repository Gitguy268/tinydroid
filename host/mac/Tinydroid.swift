// The Mac app: a window for the device, which is a process of its own (../src) and ends with this one. They talk through the web socket of --serve (../src/serve.rs), as the page
// in a browser does; only the pixels go through memory that both have (../src/mac/frame.rs). tools/app.sh builds it.
import AppKit
import AVFoundation
import GameController
import IOSurface
import UniformTypeIdentifiers

let packages = ["apk", "xapk", "apks", "apkm", "apk+"]
/// As much as the biggest device has, 16 million pixels. Only what is written there takes memory
let frameSize = 64 << 20
/// Behind it: a picture of the camera, brightness and then the colours
let lensSize = 4 << 20

/// What Android calls a key that has no text (android.view.KeyEvent), by its place on the keyboard
let special: [UInt16: Int] = [51: 67, 36: 66, 76: 66, 48: 61, 53: 4, 126: 19, 125: 20, 123: 21, 124: 22, 117: 112, 115: 122, 119: 123, 116: 92, 121: 93]
/// The digits of the top row, by their place, because some languages have other characters there
let digits: [UInt16: Int] = [29: 7, 18: 8, 19: 9, 20: 10, 21: 11, 23: 12, 22: 13, 26: 14, 28: 15, 25: 16]
/// Which key it is for the device, if it is one. While somebody writes, letters are text; otherwise they are keys as well, as games want them.
func keyCode(_ code: UInt16, _ letters: String?, writing: Bool) -> Int? {
    if let k = special[code] { return k }
    if writing { return nil }
    if code == 49 { return 62 }
    if let k = digits[code] { return k }
    guard let l = letters?.uppercased().unicodeScalars.first, ("A"..."Z").contains(l) else { return nil }
    return Int(l.value) - 65 + 29
}
/// The last address in what the device has printed: each one that starts to listen says where
func port(in log: String) -> Int? {
    guard let r = log.range(of: "http://localhost:", options: .backwards) else { return nil }
    let rest = log[r.upperBound...]
    guard let end = rest.firstIndex(of: "/") else { return nil }
    return Int(rest[..<end])
}

/// The part of a picture that is new, in pixels
struct Part {
    var l = Int.max, t = Int.max, r = 0, b = 0
    mutating func add(_ p: Part) { l = min(l, p.l); t = min(t, p.t); r = max(r, p.r); b = max(b, p.b) }
}
/// What the device shows. The computer's own compositor reads the pixels out of sheets of memory that it shares with us (IOSurface), and scales them: nothing is drawn or converted here.
/// While it may still look at one sheet, the next picture goes into another. The memory that the device writes always has the whole picture, so each sheet only has to catch up with what
/// has changed since it was used last.
final class Picture {
    final class Sheet { let s: IOSurface; var old: Part; init(_ s: IOSurface, _ old: Part) { self.s = s; self.old = old } }
    let layer = CALayer()
    private(set) var w = 0, h = 0
    private(set) var sheets: [Sheet] = []
    private(set) var shown: Sheet?
    private var last = 0
    init() { layer.isOpaque = true; layer.contentsGravity = .resize; layer.magnificationFilter = .linear; layer.minificationFilter = .linear; layer.actions = ["contents": NSNull(), "bounds": NSNull(), "position": NSNull()] }
    /// u16 width and height of the screen, then x, y, width and height of the part that is new
    func take(_ d: Data, from shared: UnsafeRawPointer?) -> Bool {
        guard d.count == 12, let shared else { return false }
        let v = d.withUnsafeBytes { $0.bindMemory(to: UInt16.self).map(Int.init) }, p = Part(l: v[2], t: v[3], r: v[2] + v[4], b: v[3] + v[5])
        guard v[0] > 0, v[1] > 0, v[0] * v[1] * 4 <= frameSize, p.l < p.r, p.t < p.b, p.r <= v[0], p.b <= v[1] else { return false }
        if v[0] != w || v[1] != h { (w, h) = (v[0], v[1]); sheets = [] }
        for s in sheets { s.old.add(p) }
        let free = sheets.first { $0 !== shown && !$0.s.isInUse } ?? (sheets.count < 3 ? new() : sheets.first { $0 !== shown })
        guard let to = free else { return false }
        to.s.lock(options: [], seed: nil)
        let row = to.s.bytesPerRow, n = (to.old.r - to.old.l) * 4
        for y in to.old.t..<to.old.b { memcpy(to.s.baseAddress + y * row + to.old.l * 4, shared + (y * w + to.old.l) * 4, n) }
        to.s.unlock(options: [], seed: nil)
        to.old = Part(); shown = to
        layer.contents = to.s
        last += 1
        // nothing moves any more: one sheet is enough
        let now = last
        if sheets.count > 1 { DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self] in if let s = self, s.last == now, let one = s.shown { s.sheets = [one] } } }
        return true
    }
    private func new() -> Sheet? {
        guard let s = IOSurface(properties: [.width: w, .height: h, .bytesPerElement: 4, .pixelFormat: 0x52474241 /* RGBA */]) else { return nil }
        if let c = CGColorSpace(name: CGColorSpace.sRGB)?.copyPropertyList() { IOSurfaceSetValue(unsafeBitCast(s, to: IOSurfaceRef.self), "IOSurfaceColorSpace" as CFString, c) }
        let k = Sheet(s, Part(l: 0, t: 0, r: w, b: h)); sheets.append(k); return k
    }
}

final class Screen: NSView, NSTextInputClient {
    let picture = Picture()
    var shared: UnsafeRawPointer?
    var say: (String) -> Void = { _ in }
    var dropped: ([URL]) -> Void = { _ in }
    var resized: (NSSize) -> Void = { _ in }
    /// The device has a field for text in front, or its keyboard is up
    var typing = false { didSet { if typing != oldValue { inputContext?.discardMarkedText(); marked = "" } } }
    var keyboard = false
    var caret = NSRect.zero
    private var marked = ""
    private var held: [UInt16: Int] = [:]
    private var pressed = false

    override init(frame: NSRect) {
        super.init(frame: frame)
        let back = CALayer(); back.backgroundColor = .black; back.addSublayer(picture.layer); layer = back; wantsLayer = true
        registerForDraggedTypes([.fileURL])
    }
    required init?(coder: NSCoder) { fatalError() }
    override var acceptsFirstResponder: Bool { true }
    override var isFlipped: Bool { true }
    override var isOpaque: Bool { true }

    // pictures

    /// Where the picture is: as big as it fits
    var area: NSRect {
        guard picture.w > 0 else { return .zero }
        let k = min(bounds.width / CGFloat(picture.w), bounds.height / CGFloat(picture.h)), w = CGFloat(picture.w) * k, h = CGFloat(picture.h) * k
        return NSRect(x: (bounds.width - w) / 2, y: (bounds.height - h) / 2, width: w, height: h)
    }
    private func place() { CATransaction.begin(); CATransaction.setDisableActions(true); picture.layer.frame = area; CATransaction.commit() }
    override func setFrameSize(_ s: NSSize) { super.setFrameSize(s); place() }
    func take(_ d: Data) -> Bool {
        let was = (picture.w, picture.h)
        guard picture.take(d, from: shared) else { return false }
        if was != (picture.w, picture.h) { resized(NSSize(width: picture.w, height: picture.h)); place() }
        return true
    }

    // fingers

    private func point(_ e: NSEvent) -> String? {
        guard area.width > 0 else { return nil }
        let p = convert(e.locationInWindow, from: nil), k = CGFloat(picture.w) / area.width
        return "\(max(0, min(picture.w - 1, Int((p.x - area.minX) * k)))) \(max(0, min(picture.h - 1, Int((p.y - area.minY) * k))))"
    }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func mouseDown(with e: NSEvent) {
        unmarkText(); inputContext?.discardMarkedText()
        if area.contains(convert(e.locationInWindow, from: nil)), let p = point(e) { pressed = true; say("t 0 " + p) }
    }
    override func mouseDragged(with e: NSEvent) { if pressed, let p = point(e) { say("t 2 " + p) } }
    override func mouseUp(with e: NSEvent) { if pressed, let p = point(e) { pressed = false; say("t 1 " + p) } }
    override func rightMouseDown(with e: NSEvent) { tap(4) }
    /// A trackpad says how far in points, a wheel in notches
    override func scrollWheel(with e: NSEvent) {
        let k: CGFloat = e.hasPreciseScrollingDeltas ? 1.4 : 46
        if e.scrollingDeltaX != 0 || e.scrollingDeltaY != 0, let p = point(e) { say("w \(p) \(k * e.scrollingDeltaX) \(k * e.scrollingDeltaY) \(e.hasPreciseScrollingDeltas ? 0 : 1)") }
    }

    // keys

    private var writing: Bool { typing || keyboard }
    func tap(_ k: Int) { say("k 0 \(k) 0"); say("k 1 \(k) 0") }
    override func keyDown(with e: NSEvent) {
        if e.keyCode == 109 { if !e.isARepeat { say("meter") }; return }
        // an input method that is in the middle of a word gets all keys
        if !hasMarkedText(), e.modifierFlags.isDisjoint(with: [.command, .option, .control]), let k = held[e.keyCode] ?? keyCode(e.keyCode, e.charactersIgnoringModifiers, writing: writing) {
            held[e.keyCode] = k
            say("k 0 \(k) \(e.modifierFlags.contains(.shift) ? 1 : 0)")
            return
        }
        interpretKeyEvents([e])
    }
    override func keyUp(with e: NSEvent) { if let k = held.removeValue(forKey: e.keyCode) { say("k 1 \(k) \(e.modifierFlags.contains(.shift) ? 1 : 0)") } }
    override func flagsChanged(with e: NSEvent) {
        // (a Mac does not say that a key comes up while Command is down)
        if e.modifierFlags.contains(.command) { release(); return }
        guard let (k, flag) = [56: (59, NSEvent.ModifierFlags.shift), 60: (60, .shift), 59: (113, .control)][Int(e.keyCode)] else { return }
        if held.removeValue(forKey: e.keyCode) != nil { say("k 1 \(k) 0") } else if !writing && e.modifierFlags.contains(flag) { held[e.keyCode] = k; say("k 0 \(k) 0") }
    }
    /// Somebody else gets the keys: nobody says any more that one of them comes up.
    func release() { for k in held.values { say("k 1 \(k) 0") }; held = [:] }
    override func resignFirstResponder() -> Bool { release(); return true }
    /// What these keys do on a Mac, Ctrl and a letter do in Android.
    private func control(_ letter: Character) { let k = Int(letter.asciiValue!) - 65 + 29; say("k 0 \(k) \(0x3000)"); say("k 1 \(k) \(0x3000)") }
    @objc func copy(_ sender: Any?) { control("C") }
    @objc func cut(_ sender: Any?) { control("X") }
    override func selectAll(_ sender: Any?) { control("A") }
    @objc func undo(_ sender: Any?) { control("Z") }
    @objc func paste(_ sender: Any?) { if let t = NSPasteboard.general.string(forType: .string), !t.isEmpty { say("x " + t.replacingOccurrences(of: "\r\n", with: "\n")) } }

    // text, also from input methods, dead keys and the panel with emoji

    private func plain(_ s: Any) -> String { (s as? NSAttributedString)?.string ?? s as? String ?? "" }
    func insertText(_ string: Any, replacementRange: NSRange) { marked = ""; let t = plain(string); if !t.isEmpty { say("x " + t) } }
    func setMarkedText(_ string: Any, selectedRange: NSRange, replacementRange: NSRange) { marked = plain(string); say("c " + marked) }
    func unmarkText() { if !marked.isEmpty { say("x " + marked); marked = "" } }
    func hasMarkedText() -> Bool { !marked.isEmpty }
    func markedRange() -> NSRange { marked.isEmpty ? NSRange(location: NSNotFound, length: 0) : NSRange(location: 0, length: marked.utf16.count) }
    func selectedRange() -> NSRange { NSRange(location: marked.utf16.count, length: 0) }
    func validAttributesForMarkedText() -> [NSAttributedString.Key] { [] }
    func attributedSubstring(forProposedRange range: NSRange, actualRange: NSRangePointer?) -> NSAttributedString? { nil }
    func characterIndex(for point: NSPoint) -> Int { NSNotFound }
    /// The list of words of an input method opens at the caret.
    func firstRect(forCharacterRange range: NSRange, actualRange: NSRangePointer?) -> NSRect {
        guard picture.w > 0, let window else { return .zero }
        let k = area.width / CGFloat(picture.w), r = NSRect(x: area.minX + caret.minX * k, y: area.minY + caret.minY * k, width: max(1, caret.width * k), height: max(8, caret.height * k))
        return window.convertToScreen(convert(r, to: nil))
    }
    /// (what is a key for us never comes here, and for the others there is nothing to do, not even a beep)
    override func doCommand(by selector: Selector) {}

    // files

    private func files(_ i: NSDraggingInfo) -> [URL] { i.draggingPasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL] ?? [] }
    override func draggingEntered(_ i: NSDraggingInfo) -> NSDragOperation { files(i).isEmpty ? [] : .copy }
    override func performDragOperation(_ i: NSDraggingInfo) -> Bool { let l = files(i); dropped(l); return !l.isEmpty }
}

/// A port where adb looks for emulators by itself. An emulator that runs has the first one, and the next is as good.
func adbPort() -> Int? {
    stride(from: 5555, through: 5585, by: 2).first { p in
        let s = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        defer { close(s) }
        // (as the device does it, or a port that somebody has just left would count as taken)
        var on: Int32 = 1, a = sockaddr_in()
        setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &on, 4)
        a.sin_family = sa_family_t(AF_INET); a.sin_port = in_port_t(p).bigEndian; a.sin_addr.s_addr = inet_addr("127.0.0.1")
        return withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(s, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } } == 0
    }
}

/// A game controller, with the numbers that web/www/gamepad.js uses, too: 800 to 815 are the buttons in the order of the Standard Gamepad, the last four are the left stick, and 820 lets go
/// of everything.
final class Pad {
    var say: (String) -> Void = { _ in }, front: () -> Bool = { true }
    private var held = 0, blocked = true, now: GCController?
    func start() {
        let c = NotificationCenter.default
        c.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { [weak self] _ in self?.choose() }
        c.addObserver(forName: .GCControllerDidDisconnect, object: nil, queue: .main) { [weak self] n in if let s = self, n.object as? GCController === s.now { s.reset(); s.now = nil; s.choose() } }
        choose()
    }
    /// The one that is there stays, even if another one comes.
    private func choose() {
        guard now == nil, let c = GCController.controllers().first(where: { $0.extendedGamepad != nil }), let g = c.extendedGamepad else { return }
        now = c
        g.valueChangedHandler = { [weak self] g, _ in self?.look(g) }
    }
    private func look(_ g: GCExtendedGamepad) {
        guard front() else { return reset() }
        let l: [GCControllerButtonInput?] = [g.buttonA, g.buttonB, g.buttonX, g.buttonY, g.leftShoulder, g.rightShoulder, g.leftTrigger, g.rightTrigger, g.buttonOptions, g.buttonMenu, g.leftThumbstickButton, g.rightThumbstickButton, g.dpad.up, g.dpad.down, g.dpad.left, g.dpad.right]
        move(l.enumerated().reduce(0) { $0 | ($1.element?.isPressed == true ? 1 << $1.offset : 0) }, g.leftThumbstick.xAxis.value, g.leftThumbstick.yAxis.value)
    }
    /// `x` to the right and `y` upwards, from -1 to 1. The way back needs less, so that nothing flutters at the edge.
    func move(_ buttons: Int, _ x: Float, _ y: Float) {
        var bits = buttons
        for (i, v) in [y, -y, -x, x].enumerated() where v >= (held & (1 << (16 + i)) != 0 ? 0.35 : 0.55) { bits |= 1 << (16 + i) }
        // (what was down before the window came to the front belongs to somebody else)
        if bits == 0 { blocked = false }
        if blocked || bits == held { return }
        for i in 0..<20 where (bits ^ held) & (1 << i) != 0 { say("k \(bits & (1 << i) != 0 ? 0 : 1) \(800 + i) 0") }
        held = bits
    }
    func reset() { if held != 0 { say("k 1 820 0") }; held = 0; blocked = true }
}

/// Pixels and dots per inch of a device that stands on this monitor pixel by pixel, with a bar above it, so that it is as sharp as the monitor
func size(high: CGFloat) -> (Int, Int, Int) { [(1440, 2560, 640), (1080, 1920, 480), (900, 1600, 400), (720, 1280, 320), (540, 960, 240)].first { CGFloat($0.1) <= high } ?? (360, 640, 160) }

/// The size for the monitor that the window opens on, and how many pixels a point has there
func fitting() -> (w: Int, h: Int, dpi: Int, scale: CGFloat) { let on = NSScreen.main, k = on?.backingScaleFactor ?? 1, s = size(high: ((on?.visibleFrame.height ?? 800) - 40) * k); return (s.0, s.1, s.2, k) }

/// The microphone, as 48 kHz mono in 16 bits, while an Android app records. macOS asks once whether Tinydroid may, and Tinydroid asks for each app.
final class Mic {
    var give: (Data) -> Void = { _ in }, denied: () -> Void = {}
    private var engine: AVAudioEngine?, wanted = false
    static let format = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 48000, channels: 1, interleaved: true)!
    init() {
        // another microphone was plugged in, or this one is gone
        NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: .main) { [weak self] n in if let s = self, let e = s.engine, n.object as? AVAudioEngine === e { s.stop(); s.start() } }
    }
    func want(_ on: Bool) {
        if on == wanted { return }
        wanted = on
        if !on { return stop() }
        AVCaptureDevice.requestAccess(for: .audio) { ok in DispatchQueue.main.async { if ok { self.start() } else if self.wanted { self.denied() } } }
    }
    private func stop() { engine?.inputNode.removeTap(onBus: 0); engine?.stop(); engine = nil }
    private func start() {
        guard wanted, engine == nil else { return }
        let e = AVAudioEngine(), from = e.inputNode.outputFormat(forBus: 0)
        guard from.sampleRate > 0, from.channelCount > 0, let c = AVAudioConverter(from: from, to: Mic.format) else { return NSLog("no microphone") }
        e.inputNode.installTap(onBus: 0, bufferSize: 1024, format: from) { [weak self] b, _ in if let d = Mic.convert(b, c) { DispatchQueue.main.async { if self?.engine === e { self?.give(d) } } } }
        do { try e.start(); engine = e } catch { e.inputNode.removeTap(onBus: 0); NSLog("microphone: \(error)") }
    }
    static func convert(_ b: AVAudioPCMBuffer, _ c: AVAudioConverter) -> Data? {
        guard let o = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: UInt32(Double(b.frameLength) * 48000 / b.format.sampleRate) + 64) else { return nil }
        var once = false
        c.convert(to: o, error: nil) { _, s in s.pointee = once ? .noDataNow : .haveData; defer { once = true }; return once ? nil : b }
        return o.frameLength == 0 ? nil : Data(bytes: o.int16ChannelData![0], count: Int(o.frameLength) * 2)
    }
}

/// The camera, while an Android app uses it. A picture goes to the device only when that asks for the next one, so nothing is written while somebody reads.
final class Lens: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    static var there: Bool { AVCaptureDevice.default(for: .video) != nil }
    var say: (String) -> Void = { _ in }, denied: () -> Void = {}, shared: UnsafeMutableRawPointer?
    private let queue = DispatchQueue(label: "camera"); private var session: AVCaptureSession?, wanted = false, asked = false
    /// true: go on, or begin
    func next(_ on: Bool) {
        if !on { wanted = false; return queue.async { self.asked = false; self.session?.stopRunning(); self.session = nil } }
        queue.async { self.asked = true }
        if wanted { return }
        wanted = true
        AVCaptureDevice.requestAccess(for: .video) { ok in DispatchQueue.main.async { if !self.wanted { return }; if ok { self.queue.async { self.start() } } else { self.denied() } } }
    }
    private func start() {
        guard session == nil, let d = AVCaptureDevice.default(for: .video), let i = try? AVCaptureDeviceInput(device: d) else { return }
        let s = AVCaptureSession(), o = AVCaptureVideoDataOutput()
        guard s.canAddInput(i), s.canAddOutput(o) else { return NSLog("the camera can't be used") }
        s.beginConfiguration(); s.addInput(i); s.addOutput(o)
        if let p = [AVCaptureSession.Preset.hd1920x1080, .hd1280x720, .vga640x480].first(where: s.canSetSessionPreset) { s.sessionPreset = p }
        o.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
        o.alwaysDiscardsLateVideoFrames = true; o.setSampleBufferDelegate(self, queue: queue)
        s.commitConfiguration(); s.startRunning(); session = s
    }
    func captureOutput(_ o: AVCaptureOutput, didOutput b: CMSampleBuffer, from c: AVCaptureConnection) {
        guard asked, let p = CMSampleBufferGetImageBuffer(b), let shared, let size = Lens.copy(p, to: shared) else { return }
        asked = false
        let m = CVBufferCopyAttachment(p, kCVImageBufferYCbCrMatrixKey, nil) as? String
        DispatchQueue.main.async { if self.wanted { self.say("cam \(size.0) \(size.1) \(m == kCVImageBufferYCbCrMatrix_ITU_R_709_2 as String ? 1 : 0)") } }
    }
    /// Without the gaps between the lines
    static func copy(_ p: CVPixelBuffer, to: UnsafeMutableRawPointer) -> (Int, Int)? {
        let w = CVPixelBufferGetWidth(p) & ~1, h = CVPixelBufferGetHeight(p) & ~1
        guard CVPixelBufferGetPlaneCount(p) == 2, w > 0, h > 0, w * h * 3 / 2 <= lensSize, CVPixelBufferLockBaseAddress(p, .readOnly) == kCVReturnSuccess else { return nil }
        defer { CVPixelBufferUnlockBaseAddress(p, .readOnly) }
        for (k, at) in [(0, 0), (1, w * h)] { guard let from = CVPixelBufferGetBaseAddressOfPlane(p, k) else { return nil }; let row = CVPixelBufferGetBytesPerRowOfPlane(p, k); for y in 0..<(h >> k) { memcpy(to + at + y * w, from + y * row, w) } }
        return (w, h)
    }
}

/// The process that is the device
final class Device {
    let process = Process(), log: URL, frame: URL
    var shared: UnsafeRawPointer?
    /// `more`: options from the command line, as in `open Tinydroid.app --args --offline`
    init(_ program: URL, image: URL, storage: URL, more: [String]) throws {
        try FileManager.default.createDirectory(at: storage, withIntermediateDirectories: true)
        log = storage.appendingPathComponent("tinydroid.log")
        frame = FileManager.default.temporaryDirectory.appendingPathComponent("tinydroid-\(UUID().uuidString)")
        let f = open(frame.path, O_RDWR | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
        guard f >= 0, ftruncate(f, off_t(frameSize + lensSize)) == 0, let p = mmap(nil, frameSize + lensSize, PROT_READ | PROT_WRITE, MAP_SHARED, f, 0), p != MAP_FAILED else { throw CocoaError(.fileWriteUnknown) }
        close(f)
        shared = UnsafeRawPointer(p)
        // both ends of its output go into the log, not through here: so the device can save and end in peace if this process is gone
        let l = open(log.path, O_WRONLY | O_CREAT | O_TRUNC | O_APPEND, 0o600)
        guard l >= 0 else { throw CocoaError(.fileWriteNoPermission) }
        let out = FileHandle(fileDescriptor: l, closeOnDealloc: true)
        process.executableURL = program
        let s = fitting()
        process.arguments = ["--sys", image.path, "--data", storage.path, "--serve", "0", "--net"] + (more.contains("--size") || more.contains("--tv") ? [] : ["--size", "\(s.w)x\(s.h)", "--dpi", "\(s.dpi)"]) + (more.contains("--adb") || more.contains("--no-adb") ? [] : adbPort().map { ["--adb", String($0)] } ?? []) + more
        process.standardInput = FileHandle.nullDevice; process.standardOutput = out; process.standardError = out
        var e = ProcessInfo.processInfo.environment
        e["TINYDROID_FRAME"] = frame.path
        e["TINYDROID_CAMERA"] = Lens.there ? "1" : "0"
        e["TINYDROID_HZ"] = String(NSScreen.main?.maximumFramesPerSecond ?? 60)
        // whoever starts an app in the Finder has no LANG
        if e["LC_ALL"] == nil && e["LANG"] == nil {
            let one = { (l: String) in let c = Locale(identifier: l); return [c.languageCode ?? "en", c.regionCode ?? Locale.current.regionCode].compactMap { $0 }.joined(separator: "_") }
            let l = Locale.preferredLanguages.map(one)
            // (LANGUAGE has all of them, because it comes before the other one)
            e["LANG"] = (l.first ?? "en_US") + ".UTF-8"; e["LANGUAGE"] = l.joined(separator: ":")
        }
        process.environment = e
        do { try process.run() } catch { clean(); throw error }
    }
    var text: String { (try? Data(contentsOf: log)).map { String(decoding: $0, as: UTF8.self) } ?? "" }
    func clean() { try? FileManager.default.removeItem(at: frame) }
}

/// Files on their way into the device: a piece goes when it has written the one before.
final class Gifts {
    var say: (String) -> Void = { _ in }, give: (Data) -> Void = { _ in }, problem: (String) -> Void = { _ in }
    private var wait: [URL] = [], file: FileHandle?, left = 0, opens = false
    func add(_ l: [URL]) { wait += l; next() }
    /// The device is there, or here again after it has opened the app that came last.
    func ready() { opens = false; next() }
    /// The connection is gone, and what was on its way with it
    func stop() { file = nil; opens = false }
    func more() {
        guard let f = file else { return }
        guard left > 0 else { return done() }
        guard let d = try? f.read(upToCount: min(left, 32768)), !d.isEmpty else { file = nil; say("done"); problem("The file could not be read."); return next() }
        left -= d.count
        give(d)
    }
    var sending: Bool { file != nil }
    private func done() { file = nil; say("done"); next() }
    var connected = false
    private func next() {
        guard connected, file == nil, !opens, !wait.isEmpty else { return }
        let u = wait.removeFirst()
        guard let v = try? u.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]), v.isRegularFile == true, let n = v.fileSize, let f = try? FileHandle(forReadingFrom: u) else { problem("\(u.lastPathComponent) is not a file that can be read."); return next() }
        file = f; left = n
        opens = packages.contains { u.lastPathComponent.lowercased().hasSuffix("." + $0) }
        // (if it says nothing, the app could not be opened, and the next one may come)
        if opens { DispatchQueue.main.asyncAfter(deadline: .now() + 30) { [weak self] in if let s = self, s.file == nil, s.opens { s.ready() } } }
        say("file \(n) \(u.lastPathComponent)")
        more()
    }
}

final class App: NSObject, NSApplicationDelegate, NSWindowDelegate, URLSessionDelegate {
    let screen = { let s = fitting(); return Screen(frame: NSRect(x: 0, y: 0, width: CGFloat(s.w) / s.scale, height: CGFloat(s.h) / s.scale)) }(), gifts = Gifts(), pad = Pad(), mic = Mic(), lens = Lens()
    var window: NSWindow!, device: Device?, socket: URLSessionWebSocketTask?, quitting = false, full = false
    let audio = AVAudioEngine(), player = AVAudioPlayerNode(), format = AVAudioFormat(standardFormatWithSampleRate: 48000, channels: 2)!
    var queued = 0, heard = Date.distantPast
    lazy var session: URLSession = { let c = URLSessionConfiguration.ephemeral; c.timeoutIntervalForRequest = 1e9; c.timeoutIntervalForResource = 1e9; c.connectionProxyDictionary = [:]; return URLSession(configuration: c) }()
    let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Tinydroid")

    func applicationDidFinishLaunching(_ n: Notification) {
        window = NSWindow(contentRect: screen.frame, styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.title = "Tinydroid"; window.contentView = screen; window.delegate = self; window.isReleasedWhenClosed = false; window.collectionBehavior = .fullScreenPrimary
        window.center(); window.setFrameAutosaveName("Device"); window.makeKeyAndOrderFront(nil); window.makeFirstResponder(screen)
        screen.say = { [weak self] in self?.say($0) }
        screen.dropped = { [weak self] in self?.gifts.add($0) }
        screen.resized = { [weak self] in self?.fit($0) }
        gifts.say = { [weak self] in self?.say($0) }
        gifts.give = { [weak self] in self?.socket?.send(.data($0)) { _ in } }
        gifts.problem = { [weak self] in self?.tell("The file was not copied", $0) }
        pad.say = { [weak self] in self?.say($0) }
        pad.front = { [weak self] in self?.window.isKeyWindow == true }
        pad.start()
        lens.say = { [weak self] in self?.say($0) }
        lens.denied = { [weak self] in self?.tell("The app sees nothing", "Tinydroid may not use the camera. You can allow it in System Settings, under Privacy & Security, Camera.") }
        // (a file that is on its way uses the same kind of message)
        mic.give = { [weak self] d in if let s = self, !s.gifts.sending { s.socket?.send(.data(d)) { _ in } } }
        mic.denied = { [weak self] in self?.tell("The app hears nothing", "Tinydroid may not use the microphone. You can allow it in System Settings, under Privacy & Security, Microphone.") }
        audio.attach(player); audio.connect(player, to: audio.mainMixerNode, format: format)
        NSApp.activate(ignoringOtherApps: true)
        start()
    }

    // the device

    func start() {
        let own = Bundle.main.bundleURL.appendingPathComponent("Contents")
        let images = [own.appendingPathComponent("Resources/image"), folder.appendingPathComponent("image")]
        guard let image = images.first(where: { FileManager.default.fileExists(atPath: $0.appendingPathComponent("system").path) }) else {
            tell("Android is missing", "This app was built without the system image. Build it again with tools/app.sh <image folder>, or put the folder \"image\" into \(folder.path).")
            return NSApp.terminate(nil)
        }
        do { device = try Device(own.appendingPathComponent("Helpers/tinydroid"), image: image, storage: folder.appendingPathComponent("storage"), more: options()) }
        catch { tell("Tinydroid can't start", error.localizedDescription); return NSApp.terminate(nil) }
        screen.shared = device?.shared; lens.shared = device?.shared.map { UnsafeMutableRawPointer(mutating: $0) + frameSize }
        device?.process.terminationHandler = { [weak self] p in DispatchQueue.main.async { self?.ended(p.terminationStatus) } }
        connect()
    }
    /// (macOS has some of its own for whoever starts an app from Xcode or a terminal: -NSName value)
    func options() -> [String] { let a = Array(CommandLine.arguments.dropFirst()); return a.firstIndex { $0.hasPrefix("--") }.map { Array(a[$0...]) } ?? [] }
    func ended(_ code: Int32) {
        device?.clean()
        if quitting { return NSApp.reply(toApplicationShouldTerminate: true) }
        // (a device that ends by itself has said why in its last lines)
        let last = device?.text.split(separator: "\n").suffix(4).joined(separator: "\n") ?? ""
        device = nil
        tell(code == 3 ? "Tinydroid is already running" : "Tinydroid has ended", last)
        NSApp.terminate(nil)
    }
    func connect() {
        guard let d = device, d.process.isRunning, !quitting else { return }
        guard let p = port(in: d.text) else { return again(0.05) }
        var r = URLRequest(url: URL(string: "ws://127.0.0.1:\(p)/ws")!)
        r.setValue("http://127.0.0.1:\(p)", forHTTPHeaderField: "Origin")
        r.setValue("1", forHTTPHeaderField: "X-Tinydroid-App")
        let s = session.webSocketTask(with: r)
        s.maximumMessageSize = 80 << 20
        socket = s
        s.resume()
        receive(s)
        say("sound")
    }
    func again(_ t: Double) { DispatchQueue.main.asyncAfter(deadline: .now() + t) { [weak self] in self?.connect() } }
    func say(_ t: String) { socket?.send(.string(t)) { _ in } }
    func receive(_ s: URLSessionWebSocketTask) {
        s.receive { [weak self] r in DispatchQueue.main.async {
            guard let self, s === self.socket else { return }
            switch r {
            case .failure:
                self.socket = nil; self.mic.want(false); self.lens.next(false); self.gifts.connected = false; self.gifts.stop()
                return self.again(0.3)
            case .success(.data(let d)):
                if d.count >= 4 && d[0] == 0 && d[1] == 0 { self.hear(d) } else { if !self.screen.take(d) { NSLog("a picture that makes no sense") }; self.say("ok") }
            case .success(.string(let t)): self.heard(t)
            default: break
            }
            self.receive(s)
        } }
    }
    func heard(_ t: String) {
        let w = t.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: false).map(String.init), v = w.count > 1 ? w[1] : ""
        switch w[0] {
        // the first word to whoever is new, also from the next process
        case "fps": gifts.connected = true; gifts.ready()
        case "more": gifts.more()
        case "typing": screen.typing = v == "1"
        case "keyboard": screen.keyboard = v == "1"
        case "caret": let n = v.split(separator: " ").compactMap { Double($0) }; if n.count == 4 { screen.caret = NSRect(x: n[0], y: n[1], width: n[2] - n[0], height: n[3] - n[1]) }
        case "full": if v.hasPrefix("1") != full { window.toggleFullScreen(nil) }
        case "pick": choose(nil)
        case "camera": lens.next(v == "1")
        case "mic": mic.want(v == "1")
        case "copied": let c = NSPasteboard.general; c.clearContents(); c.setString(v, forType: .string)
        case "reveal": NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: v)])
        case "url": if let u = URL(string: v), ["http", "https"].contains(u.scheme?.lowercased()), ask("An app wants to open this page in the browser", String(v.prefix(300)), "Open") { NSWorkspace.shared.open(u) }
        default: break
        }
    }

    // sound: 48 kHz, left and right in turn. The computer's own part of it runs only while there is some.

    func hear(_ d: Data) {
        let n = (d.count - 4) / 4
        guard n > 0, n <= 48000, queued < 9600, let b = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: UInt32(n)) else { return }
        if !audio.isRunning { do { try audio.start() } catch { return } }
        if !player.isPlaying { player.play() }
        b.frameLength = UInt32(n)
        d.withUnsafeBytes { raw in let p = raw.bindMemory(to: Int16.self); for c in 0...1 { let to = b.floatChannelData![c]; for i in 0..<n { to[i] = Float(p[2 + i * 2 + c]) / 32768 } } }
        queued += n; heard = Date()
        player.scheduleBuffer(b) { DispatchQueue.main.async { self.queued -= n } }
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { if self.audio.isRunning && Date().timeIntervalSince(self.heard) > 4.9 { self.player.stop(); self.audio.stop() } }
    }

    // the window

    /// The device has another size, or lies now: the window keeps its area, and stays on the monitor.
    func fit(_ s: NSSize) {
        window.contentAspectRatio = s
        guard !full, let most = (window.screen ?? NSScreen.main)?.visibleFrame.insetBy(dx: 10, dy: 30) else { return }
        let now = screen.bounds.size, k = min((now.width * now.height / (s.width * s.height)).squareRoot(), most.width / s.width, most.height / s.height)
        let old = window.frame; var f = window.frameRect(forContentRect: NSRect(x: 0, y: 0, width: (s.width * k).rounded(), height: (s.height * k).rounded()))
        f.origin = NSPoint(x: min(max(old.midX - f.width / 2, most.minX), most.maxX - f.width), y: min(max(old.maxY - f.height, most.minY - 20), most.maxY + 20 - f.height))
        window.setFrame(f, display: true)
    }
    func windowDidEnterFullScreen(_ n: Notification) { full = true }
    func windowDidExitFullScreen(_ n: Notification) { full = false }
    func windowDidResignKey(_ n: Notification) { screen.release(); pad.reset() }
    func windowShouldClose(_ w: NSWindow) -> Bool { NSApp.terminate(nil); return false }
    /// The device sees that the window is gone, lets the app in front save, and ends.
    func applicationShouldTerminate(_ a: NSApplication) -> NSApplication.TerminateReply {
        guard let d = device, d.process.isRunning else { return .terminateNow }
        if quitting { return .terminateLater }
        quitting = true
        window.orderOut(nil)
        // (one that nobody has reached yet cannot see that)
        if let s = socket, gifts.connected { s.cancel(with: .goingAway, reason: nil) } else { d.process.terminate() }
        DispatchQueue.main.asyncAfter(deadline: .now() + 6) { if d.process.isRunning { d.process.terminate() } }
        return .terminateLater
    }
    func application(_ a: NSApplication, open l: [URL]) { gifts.add(l.filter { $0.isFileURL }) }
    func applicationSupportsSecureRestorableState(_ a: NSApplication) -> Bool { true }
    func tell(_ what: String, _ why: String) { let a = NSAlert(); a.messageText = what; a.informativeText = why; a.runModal() }
    func ask(_ what: String, _ why: String, _ yes: String) -> Bool { let a = NSAlert(); a.messageText = what; a.informativeText = why; a.addButton(withTitle: yes); a.addButton(withTitle: "Cancel"); return a.runModal() == .alertFirstButtonReturn }

    // the menu

    @objc func choose(_ s: Any?) {
        let p = NSOpenPanel(); p.allowsMultipleSelection = true; p.message = "Apps are installed, other files go to Downloads."
        // (no sheet: that would be wider than the window)
        p.begin { if $0 == .OK { self.gifts.add(p.urls) } }
    }
    @objc func key(_ s: NSMenuItem) { screen.tap(s.tag) }
    @objc func turn(_ s: Any?) { say("turn") }
    @objc func meter(_ s: Any?) { say("meter") }
    @objc func storage(_ s: Any?) { NSWorkspace.shared.open(folder.appendingPathComponent("storage")) }
    func menu() -> NSMenu {
        let bar = NSMenu()
        func add(_ title: String, _ l: [NSMenuItem]) { let i = NSMenuItem(), m = NSMenu(title: title); l.forEach(m.addItem); i.submenu = m; bar.addItem(i) }
        func item(_ t: String, _ a: Selector, _ k: String, to: AnyObject? = nil, tag: Int = 0) -> NSMenuItem { let i = NSMenuItem(title: t, action: a, keyEquivalent: k); i.target = to; i.tag = tag; return i }
        add("Tinydroid", [item("About Tinydroid", #selector(NSApplication.orderFrontStandardAboutPanel(_:)), ""), .separator(), item("Hide Tinydroid", #selector(NSApplication.hide(_:)), "h"), .separator(), item("Quit Tinydroid", #selector(NSApplication.terminate(_:)), "q")])
        add("File", [item("Install App or Copy File…", #selector(choose), "o", to: self), item("Show Storage in Finder", #selector(storage), "", to: self), .separator(), item("Close", #selector(NSWindow.performClose(_:)), "w")])
        add("Edit", [item("Undo", #selector(Screen.undo(_:)), "z"), .separator(), item("Cut", #selector(Screen.cut(_:)), "x"), item("Copy", #selector(Screen.copy(_:)), "c"), item("Paste", #selector(Screen.paste(_:)), "v"), item("Select All", #selector(Screen.selectAll(_:)), "a")])
        add("Device", [item("Back", #selector(key), "[", to: self, tag: 4), item("Home", #selector(key), "1", to: self, tag: 3), item("Rotate", #selector(turn), "t", to: self), .separator(), item("Show Frames per Second", #selector(meter), "", to: self)])
        add("Window", [item("Minimize", #selector(NSWindow.performMiniaturize(_:)), "m"), item("Enter Full Screen", #selector(NSWindow.toggleFullScreen(_:)), "f")])
        bar.items.last?.submenu?.items.last?.keyEquivalentModifierMask = [.command, .control]
        return bar
    }
}

if CommandLine.arguments.contains("--test") {
    func check(_ ok: Bool, _ what: String) { if !ok { print("FAILED: \(what)"); exit(1) } }
    func packet(_ w: [UInt32]) -> Data { w.withUnsafeBytes { Data($0) } }
    let s = Screen(frame: NSRect(x: 0, y: 0, width: 600, height: 400))
    func pixel(_ x: Int, _ y: Int) -> UInt32 { let t = s.picture.shown!.s; return (t.baseAddress + y * t.bytesPerRow + x * 4).load(as: UInt32.self) }
    check(!s.take(packet([0x20002, 0, 0x20002])), "no shared memory")
    let m = UnsafeMutableRawPointer.allocate(byteCount: frameSize, alignment: 4096), px = m.bindMemory(to: UInt32.self, capacity: 9); s.shared = UnsafeRawPointer(m)
    for i in 0..<9 { px[i] = UInt32(i) }
    check(!s.take(packet([0x10003, 1, 0x10003])) && !s.take(packet([0x10003, 0, 0x20003])) && !s.take(packet([0, 0, 0])) && !s.take(packet([0x10003, 0])), "parts that are not in the picture")
    check(s.take(packet([0x20004, 0, 0x20004])) && pixel(3, 1) == 7 && pixel(0, 0) == 0, "a whole picture")
    check(s.area == NSRect(x: 0, y: 50, width: 600, height: 300), "where the picture is")
    // each one goes to another sheet, and that has to catch up with all that it has missed
    px[0] = 70; check(s.take(packet([0x20004, 0, 0x10001])) && pixel(0, 0) == 70 && pixel(3, 1) == 7, "a part")
    px[7] = 71; check(s.take(packet([0x20004, 0x10003, 0x10001])) && pixel(0, 0) == 70 && pixel(3, 1) == 71, "another part")
    for i in 0..<9 { px[i % 8] = UInt32(100 + i); check(s.take(packet([0x20004, UInt32(i % 8 / 4) << 16 | UInt32(i % 4), 0x10001])), "many") }
    check((0..<8).allSatisfy { pixel($0 % 4, $0 / 4) == px[$0] } && s.picture.sheets.count <= 3, "all parts are there in the end")
    var pads: [String] = []; let pad = Pad(); pad.say = { pads.append($0) }
    pad.move(1, 0, 0); check(pads == [], "a button that was down before"); pad.move(0, 0, 0); pad.move(1, 0, 0.6); check(pads == ["k 0 800 0", "k 0 816 0"], "a button and the stick: \(pads)")
    pads = []; pad.move(0, 0, 0.4); check(pads == ["k 1 800 0"], "the stick is still up"); pad.reset(); check(pads.last == "k 1 820 0", "all of it is let go")
    var film: CVPixelBuffer?; CVPixelBufferCreate(nil, 70, 40, kCVPixelFormatType_420YpCbCr8BiPlanarFullRange, nil, &film)
    CVPixelBufferLockBaseAddress(film!, []); for k in 0...1 { let r = CVPixelBufferGetBytesPerRowOfPlane(film!, k); for y in 0..<(40 >> k) { memset(CVPixelBufferGetBaseAddressOfPlane(film!, k)! + y * r, Int32(k * 100 + y), r) } }; CVPixelBufferUnlockBaseAddress(film!, [])
    let seen = Lens.copy(film!, to: m), byte = m.bindMemory(to: UInt8.self, capacity: 4200)
    check(seen?.0 == 70 && seen?.1 == 40 && byte[69] == 0 && byte[70] == 1 && byte[2799] == 39 && byte[2800] == 100 && byte[4199] == 119, "a picture of the camera")
    let cd = AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2)!, tone = AVAudioPCMBuffer(pcmFormat: cd, frameCapacity: 4410)!; tone.frameLength = 4410
    for c in 0...1 { for i in 0..<4410 { tone.floatChannelData![c][i] = 0.5 } }
    let heard = Mic.convert(tone, AVAudioConverter(from: cd, to: Mic.format)!) ?? Data(), mid = heard.withUnsafeBytes { $0.count > 6000 ? Int($0.load(fromByteOffset: 4000, as: Int16.self)) : 0 }
    check((3900...4900).contains(heard.count / 2) && abs(mid - 16384) < 700, "the microphone at 48 kHz: \(heard.count / 2) samples, \(mid)")
    check(size(high: 2000) == (1080, 1920, 480) && size(high: 100) == (360, 640, 160), "how big the device is")
    check(port(in: "a\nhttp://localhost:80/\nhttp://localhost:4711/\nb") == 4711 && port(in: "http://localhost:47") == nil && port(in: "") == nil, "the port")
    check(keyCode(0, "a", writing: false) == 29 && keyCode(0, "a", writing: true) == nil && keyCode(36, "\r", writing: true) == 66 && keyCode(29, "à", writing: false) == 7 && keyCode(0, "ф", writing: false) == nil, "keys")
    var said: [String] = []; s.say = { said.append($0) }
    s.setMarkedText("ni", selectedRange: NSRange(), replacementRange: NSRange()); check(s.hasMarkedText(), "half a word")
    s.insertText("你", replacementRange: NSRange()); check(said == ["c ni", "x 你"] && !s.hasMarkedText(), "a word of an input method: \(said)")
    let g = Gifts(), f = FileManager.default.temporaryDirectory.appendingPathComponent("tinydroid test.txt"); try! Data(count: 40000).write(to: f)
    var pieces: [Int] = []; said = []; g.say = { said.append($0) }; g.give = { pieces.append($0.count) }
    g.add([f]); check(said.isEmpty, "nothing before the device is there"); g.connected = true; g.ready(); g.more(); g.more()
    check(said == ["file 40000 tinydroid test.txt", "done"] && pieces == [32768, 7232], "a file in pieces: \(said) \(pieces)")
    try? FileManager.default.removeItem(at: f)
    print("all right"); exit(0)
}
// a key that is held repeats, instead of offering its accents
UserDefaults.standard.register(defaults: ["ApplePressAndHoldEnabled": false])
let delegate = App(), app = NSApplication.shared
app.setActivationPolicy(.regular)
app.delegate = delegate
app.mainMenu = delegate.menu()
app.run()
