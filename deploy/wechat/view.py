"""On-demand view of this service's private Xvfb only. No HTTP, VNC or saved frames."""
import ctypes as ct
import json
import os
import socket
import socketserver
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path('/run/meeting-wechat')
PATH = str(ROOT / 'view.sock')


def click(x, y):
    if type(x) != int or type(y) != int or not (0 <= x < 1024 and 0 <= y < 768):
        raise ValueError()
    xlib = ct.CDLL('libX11.so.6')
    xtest = ct.CDLL('libXtst.so.6')
    xlib.XOpenDisplay.restype = ct.c_void_p
    display = ct.c_void_p(xlib.XOpenDisplay(None))
    if not display:
        raise RuntimeError()
    try:
        xtest.XTestFakeMotionEvent(display, -1, x, y, 0)
        xtest.XTestFakeButtonEvent(display, 1, 1, 0)
        xtest.XTestFakeButtonEvent(display, 1, 0, 0)
        xlib.XSync(display, 0)
    finally:
        xlib.XCloseDisplay(display)


class View(socketserver.StreamRequestHandler):
    timeout = 5

    def handle(self):
        request = json.loads(self.rfile.readline(100))
        if request != []:
            click(*request)
            time.sleep(0.35)
        frame = subprocess.check_output([
            '/usr/bin/ffmpeg', '-nostdin', '-loglevel', 'error', '-f', 'x11grab', '-framerate', '2',
            '-video_size', '1024x768', '-i', os.environ['DISPLAY'], '-frames:v', '1',
            '-threads', '1', '-c:v', 'png', '-f', 'image2pipe', '-'], timeout=7)
        self.wfile.write(frame)


def start():
    Path(PATH).unlink(missing_ok=True)
    server = socketserver.UnixStreamServer(PATH, View)
    os.chmod(PATH, 0o600)
    threading.Thread(target=server.serve_forever, daemon=True).start()


if __name__ == '__main__':
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(10)
        client.connect(PATH)
        client.sendall(json.dumps([int(v) for v in sys.argv[1:]]).encode() + b'\n')
        with client.makefile('rb') as stream:
            sys.stdout.buffer.write(stream.read(4 * 1024 * 1024))
