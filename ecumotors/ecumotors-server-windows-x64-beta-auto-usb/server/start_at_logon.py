"""Start the local voice server from the current user's Windows logon task."""

from datetime import datetime
import json
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import time
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener

ROOT = Path(__file__).resolve().parent.parent
PORT = 8765
LOG_DIR = ROOT / 'tests' / 'private'


def port_open():
    with socket.socket() as probe:
        probe.settimeout(1)
        return probe.connect_ex(('127.0.0.1', PORT)) == 0


def local_request(path, *, authenticated=False, method='GET'):
    context = ssl.create_default_context(cafile=str(ROOT / 'server' / 'tls' / 'server.crt'))
    opener = build_opener(ProxyHandler({}), HTTPSHandler(context=context))
    headers = {}
    if authenticated:
        settings = json.loads((ROOT / 'server' / 'config.local.json').read_text(encoding='utf-8'))
        headers['Authorization'] = 'Bearer ' + settings['device_token']
    request = Request(f'https://127.0.0.1:{PORT}{path}', headers=headers, method=method)
    with opener.open(request, timeout=1.5) as response:
        return json.load(response) if response.status != 204 else None


def main(restart=False):
    import msvcrt

    LOG_DIR.mkdir(parents=True, exist_ok=True)
    if restart and port_open():
        try:
            local_request('/local/shutdown', authenticated=True, method='POST')
        except (OSError, ValueError, KeyError):
            return 2
        for _ in range(60):
            if not port_open():
                break
            time.sleep(.2)
        else:
            return 3

    with (LOG_DIR / 'launcher.lock').open('a+b') as lock:
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError:
            if not restart:
                return 0
            try:
                msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
            except OSError:
                return 3
        if port_open():
            return 0
        return run_server()


def run_server():
    stamp = datetime.now().strftime('%Y%m%d-%H%M%S-%f')
    with (LOG_DIR / f'server-autostart-{stamp}.log').open('ab', buffering=0) as log:
        python = ROOT / '.venv' / 'Scripts' / 'python.exe'
        return subprocess.call(
            [str(python), '-u', '-X', 'utf8', '-m', 'server.launcher', '--mode', 'voice', '--server-wake-name'],
            cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW,
        )


if __name__ == '__main__':
    sys.exit(main(restart='--restart' in sys.argv[1:]))
