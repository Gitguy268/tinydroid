#!/usr/bin/env python3
"""The microphone, with a tone in place of a person: mic.py <tinydroid> <image> <hear.apk>. An app without the permission hears nothing and nobody is asked for sound; one that has it hears
the tone through AudioRecord, and through MediaRecorder (which only macOS has an encoder for)."""
import base64, math, os, re, shutil, socket, struct, subprocess, sys, tempfile, threading, time

def send(s, op, d):
    n = len(d)
    s.sendall(bytes([0x80 | op]) + (bytes([0x80 | n]) if n < 126 else b'\xfe' + struct.pack('>H', n)) + b'\0\0\0\0' + d)

def run(prog, image, apk, may):
    data, asked, text, there = tempfile.mkdtemp(), [], [], False
    if may:
        os.makedirs(f'{data}/data/system/grants')
        open(f'{data}/data/system/grants/id.tinydroid.hear', 'w').write('android.permission.RECORD_AUDIO')
    p = subprocess.Popen([prog, '--sys', image, '--data', data, '--serve', '0', '--no-adb', '--no-stats', '--log', '4', apk], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace')
    def page(port):
        s = socket.create_connection(('127.0.0.1', port))
        s.sendall(f'GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nOrigin: http://127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: {base64.b64encode(bytes(16)).decode()}\r\n\r\n'.encode())
        f, on, lock = s.makefile('rb'), [False], threading.Lock()
        while f.readline() not in (b'\r\n', b''): pass
        def tone():
            i, t = 0, time.time()
            while True:
                t += .02; time.sleep(max(0, t - time.time()))
                if not on[0]: continue
                with lock: send(s, 2, struct.pack('<960h', *(int(12000 * math.sin(2 * math.pi * 1000 * (i + k) / 48000)) for k in range(960))))
                i += 960
        threading.Thread(target=tone, daemon=True).start()
        while h := f.read(2):
            n = h[1] & 127
            n = struct.unpack('>H', f.read(2))[0] if n == 126 else struct.unpack('>Q', f.read(8))[0] if n == 127 else n
            d = f.read(n)
            if h[0] & 15 == 2 and d[:2] != b'\0\0':
                with lock: send(s, 1, b'ok')
            if h[0] & 15 == 1 and d.startswith(b'mic '): on[0] = d == b'mic 1'; asked.append(on[0])
    stop = threading.Timer(40, p.kill); stop.start()
    for l in p.stdout:
        if (m := re.search(r'http://(?:localhost|127\.0\.0\.1):(\d+)', l)) and not there:
            there = True; threading.Thread(target=page, args=[int(m[1])], daemon=True).start()
        if m := re.search(r'Hear: (.*)', l):
            text.append(m[1])
            if m[1] == 'the end': break
    stop.cancel(); time.sleep(.3); p.terminate(); p.wait(); shutil.rmtree(data, True)
    return text, asked

a = sys.argv[1:4]
no, asked = run(*a, False)
print(*no, sep='\n'); ok = no == ['may false, state 0', 'refused', 'the end'] and True not in asked
yes, asked = run(*a, True)
print(*yes, sep='\n'); ok &= yes[:2] == ['may true, state 1', 'AudioRecord: 1000 Hz, loud, in time'] and asked[-1:] == [False]
ok &= sys.platform != 'darwin' or yes[2:] == [f'MediaRecorder {f}: 1000 Hz, loud, as long as it was' for f in (2, 1)] + ['MediaRecorder 6: whole', 'the end']
print('all right' if ok else 'FAILED'); sys.exit(not ok)
