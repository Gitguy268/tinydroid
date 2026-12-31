"""A stand-in for the window of the Mac app: starts a device with one app, talks to it as that does, and reads what the app writes to the log. For mic.py and cam.py."""
import base64, mmap, os, re, shutil, socket, struct, subprocess, tempfile, threading, time

class Window:
    def __init__(self, heard): self.heard, self.lock, self.s = heard, threading.Lock(), None
    def send(self, d, op=1):
        d = d.encode() if isinstance(d, str) else d; n = len(d)
        with self.lock: self.s.sendall(bytes([0x80 | op]) + (bytes([0x80 | n]) if n < 126 else b'\xfe' + struct.pack('>H', n)) + b'\0\0\0\0' + d)
    def talk(self, port, app):
        self.s = socket.create_connection(('127.0.0.1', port))
        self.s.sendall((f'GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nOrigin: http://127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: {base64.b64encode(bytes(16)).decode()}\r\n' + ('X-Tinydroid-App: 1\r\n' if app else '') + '\r\n').encode())
        f = self.s.makefile('rb')
        while f.readline() not in (b'\r\n', b''): pass
        while h := f.read(2):
            n = h[1] & 127
            n = struct.unpack('>H', f.read(2))[0] if n == 126 else struct.unpack('>Q', f.read(8))[0] if n == 127 else n
            d = f.read(n)
            if h[0] & 15 == 2 and d[:2] != b'\0\0': self.send('ok')
            if h[0] & 15 == 1: self.heard(self, d.decode(errors='replace'))

def run(prog, image, apk, tag, grants='', heard=lambda w, t: None, said=lambda w, t: None, more=(), env={}, frame=0, limit=60):
    """What the app has said until 'the end'. `frame`: so much memory for pictures, as the app has it; `heard` and `said`, what comes from the device and from the app, get that as w.mem"""
    data, text, there, w, tmp = tempfile.mkdtemp(), [], False, Window(heard), None
    if grants:
        pkg = 'id.tinydroid.' + tag.lower(); os.makedirs(f'{data}/data/system/grants'); open(f'{data}/data/system/grants/{pkg}', 'w').write(grants)
    if frame:
        tmp = data + '/frame'; fd = os.open(tmp, os.O_RDWR | os.O_CREAT, 0o600); os.ftruncate(fd, frame); w.mem = mmap.mmap(fd, frame); env = {**env, 'TINYDROID_FRAME': tmp}
    p = subprocess.Popen([prog, '--sys', image, '--data', data, '--serve', '0', '--no-adb', '--no-stats', '--log', '4', *more, apk], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace', env={**os.environ, **env})
    stop = threading.Timer(limit, p.kill); stop.start()
    for l in p.stdout:
        if (m := re.search(r'http://(?:localhost|127\.0\.0\.1):(\d+)', l)) and not there: there = True; threading.Thread(target=w.talk, args=[int(m[1]), bool(frame)], daemon=True).start()
        elif os.environ.get('ALL'): print(l, end='')
        if m := re.search(tag + r': (.+)', l):
            text.append(m[1]); said(w, m[1])
            if m[1] == 'the end': break
    stop.cancel(); time.sleep(.3); p.terminate(); p.wait(); shutil.rmtree(data, True)
    return text
