#!/usr/bin/env python3
"""The camera, with a picture in place of the world: cam.py <tinydroid> <image> <see.apk>, on a Mac. It is dark on the left and red above, 30 times a second. An app without the permission
sees nothing; one that has it sees everything upright, through the old interface and through Camera2, in portrait and on a wide screen, and what is on the screen of the camera in front is a mirror."""
import sys, threading, time
from window import run

W, H, AT = 1920, 1080, 64 << 20
VIEW = b''.join(bytes(30 + x * 200 // W for x in range(W)) for y in range(H)) + b''.join((bytes([110, 200]) if y < H // 4 else bytes([190, 90])) * (W // 2) for y in range(H // 2))
asked = []
def heard(w, t):
    if t.startswith('camera '):
        asked.append(t[7:])
        if t == 'camera 1': threading.Timer(1 / 30, lambda: (w.mem.__setitem__(slice(AT, AT + len(VIEW)), VIEW), w.send(f'cam {W} {H} 1')) if asked[-1] == '1' else None).start()

a, ok = sys.argv[1:4], True
def look(grants, want, more=(), there='1', size=(360, 640)):
    global ok
    def press(w, t):
        if t == 'now press': [(w.send(f't {k} {size[0] // 2} {size[1] - 68}'), time.sleep(.1)) for k in (0, 1)]
    asked.clear(); t = run(*a, 'See', grants, heard, press, ['--gl', 'cpu', *more], {'TINYDROID_CAMERA': there}, 68 << 20); print(*t, sep='\n')
    if t != want or bool(grants) != ('1' in asked) or asked[-1:] == ['1']: ok = False; print('camera:', asked[-4:], 'FAILED, it should be:', *want, sep='\n')
FIRST = '2 cameras, 2 in Camera2, feature true'
def all_(tall):
    p, q, s, t = ('480x640', '720x1280', '1080x1920', '') if tall else ('640x480', '1280x720', '1920x1080', ''); l = [FIRST]
    for i in (0, 1):
        m = 'mirrored' if i else 'upright'
        l += [f'Camera {i} preview: {p} upright way up', f'Camera {i} is smooth', f'Camera {i} on the screen: SCREEN {m} way up', f'Camera {i} photo: {q} upright way up',
            f'Camera2 {i}: {"front" if i else "back"} true true true', f'Camera2 {i} picture: {p} upright way up', f'Camera2 {i} is smooth', f'Camera2 {i} on the screen: SCREEN {m} way up', f'Camera2 {i} photo: {s} upright way up', f'Camera2 {i} closed']
    return l + ['now press', 'answer true', 'Photo screen: ' + ('135x240' if tall else '240x135') + ' upright way up', 'the end']
look('', ['0 cameras, 0 in Camera2, feature false', 'the end'], there='0')
look('', [FIRST, 'refused', 'refused', 'the end'])
look('android.permission.CAMERA', [x.replace('SCREEN', '360x616') for x in all_(True)], ['--size', '360x640', '--dpi', '160'])
look('android.permission.CAMERA', [x.replace('SCREEN', '640x336') for x in all_(False)], ['--size', '640x360', '--dpi', '160'], size=(640, 360))
print('all right' if ok else 'FAILED'); sys.exit(not ok)
