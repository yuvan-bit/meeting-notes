"""User-operated Linux WeChat display over the project's existing SSH transport."""
import io
import queue
import subprocess
import threading
import tkinter as tk
from pathlib import Path
from PIL import Image, ImageTk

HARNESS = Path.home() / 'Downloads' / 'AI恋人' / 'deploy' / 'harness' / 'ssh.mjs'
COMMAND = 'runuser -u meeting-wechat -- /usr/bin/python3 -B /opt/meeting-wechat/view.py'


def frame(coords=None):
    cmd = COMMAND
    if coords:
        x, y = coords
        cmd += f' {int(x)} {int(y)}'
    result = subprocess.run(['node', str(HARNESS), 'exec', cmd], stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=22, check=True,
                            creationflags=subprocess.CREATE_NO_WINDOW)
    image = Image.open(io.BytesIO(result.stdout), formats=['PNG'])
    if image.size != (1024, 768):
        raise ValueError()
    return image.convert('RGB')


def main():
    root = tk.Tk()
    root.title('服务器微信 · 私有桌面')
    root.resizable(False, False)
    status = tk.StringVar()
    actions = tk.Frame(root)
    actions.pack(fill='x')
    busy = False
    inbox = queue.Queue()
    allow = tk.BooleanVar(value=False)
    def load(coords=None):
        nonlocal busy
        if busy:
            return
        busy = True
        status.set('正在连接服务器…')
        def worker():
            try:
                inbox.put(frame(coords))
            except Exception:
                inbox.put(None)
        threading.Thread(target=worker, daemon=True).start()
        root.after(100, finish)

    def finish():
        nonlocal busy
        if inbox.empty():
            root.after(100, finish)
            return
        busy = False
        image = inbox.get()
        if image is None:
            status.set('暂时无法显示，请检查网络或重试。')
            return
        canvas.frame = ImageTk.PhotoImage(image.resize((width, height)))
        canvas.delete('all')
        canvas.create_image(0, 0, image=canvas.frame, anchor='nw')
        status.set('请用手机微信扫码。登录后关闭此窗口，服务会继续运行。')

    def tap(event):
        if allow.get() and not busy and hasattr(canvas, 'frame'):
            allow.set(False)
            load((event.x * 1024 // width, event.y * 768 // height))

    tk.Button(actions, text='刷新画面', command=load).pack(side='left')
    tk.Checkbutton(actions, text='允许下一次点击操作远端微信', variable=allow).pack(side='left')
    tk.Label(root, textvariable=status).pack()
    scale = min(1, (root.winfo_screenheight()-180)/768, (root.winfo_screenwidth()-40)/1024)
    width, height = int(1024*scale), int(768*scale)
    canvas = tk.Canvas(root, width=width, height=height, highlightthickness=0)
    canvas.pack()
    canvas.bind('<Button-1>', tap)
    load()
    root.after(300000, root.destroy)
    root.mainloop()


if __name__ == '__main__':
    main()
