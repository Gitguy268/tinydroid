#!/usr/bin/env python3
"""The microphone, with a tone in place of a person: mic.py <tinydroid> <image> <hear.apk>. An app without the permission hears nothing and nobody is asked for sound; one that has it hears
the tone through AudioRecord, and through MediaRecorder (which only macOS has an encoder for)."""
import math, struct, sys, threading, time
from window import run

on, asked = [False], []
def heard(w, t):
    if not t.startswith('mic '): return
    if not asked: threading.Thread(target=tone, args=[w], daemon=True).start()
    on[0] = t == 'mic 1'; asked.append(on[0])
def tone(w):
    i, t = 0, time.time()
    while True:
        t += .02; time.sleep(max(0, t - time.time()))
        if not on[0]: continue
        try: w.send(struct.pack('<960h', *(int(12000 * math.sin(2 * math.pi * 1000 * (i + k) / 48000)) for k in range(960))), 2)
        except OSError: return
        i += 960

a = sys.argv[1:4]
no = run(*a, 'Hear', heard=heard); print(*no, sep='\n')
ok = no == ['may false, state 0', 'refused', 'the end'] and True not in asked
asked.clear(); yes = run(*a, 'Hear', 'android.permission.RECORD_AUDIO', heard); print(*yes, sep='\n')
ok &= yes[:2] == ['may true, state 1', 'AudioRecord: 1000 Hz, loud, in time'] and asked[-1:] == [False]
ok &= sys.platform != 'darwin' or yes[2:] == [f'MediaRecorder {f}: 1000 Hz, loud, as long as it was' for f in (2, 1)] + ['MediaRecorder 6: whole', 'the end']
print('all right' if ok else 'FAILED'); sys.exit(not ok)
