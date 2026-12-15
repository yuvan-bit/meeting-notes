"""A freedesktop notification server on a dedicated desktop, never the host session."""
import collections
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import time

INTERFACE = 'org.freedesktop.Notifications'
SOCKET = '/run/meeting-wechat-inbox/relay.sock'
RUNTIME = Path('/run/meeting-wechat')
CLIENT = '/opt/meeting-wechat/client/wechat'


def send(event):
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as channel:
        channel.settimeout(2)
        channel.connect(SOCKET)
        channel.sendall(json.dumps(event, ensure_ascii=False).encode() + b'\n')
        with channel.makefile('rb') as stream:
            return json.loads(stream.readline(1024))['status']


class Pending:
    def __init__(self):
        self.items = collections.deque(maxlen=200)
        self.counts = collections.Counter()
        self.last = 0

    def receive(self, title, body, check=send):
        self.last = int(time.time())
        self.counts['received'] += 1
        if not title.strip() or not body.strip() or len(title) > 200 or len(body) > 4000:
            self.counts['unsupported'] += 1
            return
        try:
            status = check({'check_title': title})
        except (OSError, ValueError, KeyError, TypeError):
            status = 'error'
        if status != 'allowed':
            self.counts['unmatched' if status == 'ignored' else 'whitelist_unavailable'] += 1
            return
        if len(self.items) == self.items.maxlen:
            self.counts['overflow'] += 1
        self.items.append(dict(title=title, body=body, event_id=secrets.token_hex(16), timestamp=self.last))

    def flush(self, deliver=send):
        now = time.time()
        for _ in range(min(8, len(self.items))):
            event = self.items[0]
            age = now - event['timestamp']
            if age < 40:
                break
            if age >= 1800:
                self.items.popleft()
                self.counts['expired'] += 1
                continue
            try:
                status = deliver(event)
                if status not in ('accepted', 'duplicate', 'ignored'):
                    raise ValueError()
            except (OSError, ValueError, KeyError, TypeError):
                self.counts['retries'] += 1
                break
            self.counts[status] += 1
            self.items.popleft()


def main():
    import dbus
    import dbus.service
    from dbus.mainloop.glib import DBusGMainLoop
    from gi.repository import GLib

    DBusGMainLoop(set_as_default=True)
    bus = dbus.SessionBus()
    name = dbus.service.BusName(INTERFACE, bus=bus, do_not_queue=True)
    pending = Pending()
    loop = GLib.MainLoop()

    class Desktop(dbus.service.Object):
        index = 0

        @dbus.service.method(INTERFACE, in_signature='', out_signature='as')
        def GetCapabilities(self):
            return ['body']

        @dbus.service.method(INTERFACE, in_signature='', out_signature='ssss')
        def GetServerInformation(self):
            return 'Meeting Notes', 'Meeting Notes', '1.0', '1.2'

        @dbus.service.method(INTERFACE, in_signature='u', out_signature='')
        def CloseNotification(self, identifier):
            pass

        @dbus.service.method(INTERFACE, in_signature='susssasa{sv}i', out_signature='u', sender_keyword='sender')
        def Notify(self, application, replaces, icon, summary, body, actions, hints, timeout, sender=None):
            self.index = self.index % 4294967295 + 1
            try:
                pid = int(bus.get_object('org.freedesktop.DBus', '/org/freedesktop/DBus', introspect=False)
                          .GetConnectionUnixProcessID(sender, dbus_interface='org.freedesktop.DBus'))
                if os.path.samefile(f'/proc/{pid}/exe', CLIENT):
                    pending.receive(str(summary), str(body))
                else:
                    pending.counts['other_app'] += 1
            except Exception:
                pending.counts['identity_errors'] += 1
            return int(replaces or self.index)

    desktop = Desktop(name, '/org/freedesktop/Notifications')
    import view
    view.start()
    client = subprocess.Popen([CLIENT], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def check():
        if client.poll() is not None:
            loop.quit()
            return False
        pending.flush()
        state = dict(process='running', login='unverified', heartbeat=int(time.time()),
                     last_notification=pending.last, queued=len(pending.items), counts=dict(pending.counts))
        path = RUNTIME / 'health.tmp'
        path.write_text(json.dumps(state))
        path.replace(RUNTIME / 'health.json')
        return True

    GLib.timeout_add_seconds(2, check)
    loop.run()
    raise SystemExit(1)


if __name__ == '__main__':
    main()
