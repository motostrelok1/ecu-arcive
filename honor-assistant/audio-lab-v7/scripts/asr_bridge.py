#!/usr/bin/env python3
"""Local-only authenticated bridge to the existing Honor GigaAM process."""
import hashlib
import hmac
import json
import os
from pathlib import Path
import queue
import secrets
import signal
import socket
import struct
import subprocess
import tempfile
import threading
import time
import wave

PORT = 28461
MAX_PCM = 25 * 16000 * 2
MAGIC = b"HASR1"

def read_exact(sock, n):
    data = bytearray()
    while len(data) < n:
        block = sock.recv(n - len(data))
        if not block:
            raise EOFError("disconnected")
        data.extend(block)
    return bytes(data)

def proof(key, role, a, b):
    return hmac.new(key, role + a + b, hashlib.sha256).digest()

def auth(sock, key):
    if read_exact(sock, len(MAGIC)) != MAGIC:
        raise ValueError("protocol")
    a = read_exact(sock, 32)
    b = secrets.token_bytes(32)
    sock.sendall(b + proof(key, b"server-v1", a, b))
    if not hmac.compare_digest(read_exact(sock, 32), proof(key, b"client-v1", a, b)):
        raise ValueError("auth")

def response(sock, message):
    data = json.dumps(message, ensure_ascii=False).encode()
    if len(data) > 8192:
        data = b'{"ok":false,"error":"response too large"}'
    sock.sendall(struct.pack(">I", len(data)) + data)

class Worker:
    def __init__(self, directory):
        self.directory = directory
        self.lines = queue.Queue()
        self.proc = subprocess.Popen(
            [str(directory/"asr_server"), str(directory/"model")],
            cwd=directory, env={**os.environ, "LD_LIBRARY_PATH": str(directory)},
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            text=True, encoding="utf-8", bufsize=1)
        threading.Thread(target=self.read, daemon=True).start()
        try:
            line = self.wait("READY_MS:", 420)
            self.ready_ms = int(line)
        except BaseException:
            self.close()
            raise

    def read(self):
        try:
            for line in self.proc.stdout:
                self.lines.put(line.rstrip("\r\n"))
        finally:
            self.lines.put(None)

    def wait(self, prefix, timeout):
        deadline = time.monotonic() + timeout
        while True:
            t = deadline - time.monotonic()
            if t <= 0:
                raise TimeoutError("ASR timeout")
            try:
                line = self.lines.get(timeout=t)
            except queue.Empty:
                raise TimeoutError("ASR timeout") from None
            if line is None or line.startswith("ERROR:"):
                raise RuntimeError("ASR stopped/error")
            if line.startswith(prefix):
                return line[len(prefix):].strip()

    def recognize(self, pcm):
        # Unique private temporary WAV; never in Downloads. Removed after every request.
        path = None
        try:
            with tempfile.NamedTemporaryFile(prefix="voice-", suffix=".wav",
                                               dir=self.directory/"bridge-tmp", delete=False) as f:
                path = Path(f.name)
                with wave.open(f, "wb") as w:
                    w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
                    w.writeframes(pcm)
            self.proc.stdin.write(str(path) + "\n")
            self.proc.stdin.flush()
            start = time.monotonic()
            ms = int(self.wait("ASR_MS:", 60))
            text = self.wait("TEXT:", max(1, 60 - (time.monotonic() - start)))
            return {"ok": True, "ready_ms": self.ready_ms, "asr_ms": ms, "text": text[:2000]}
        except Exception:
            self.close()  # never reuse misaligned stdout after a failed request
            raise
        finally:
            if path is not None:
                path.unlink(missing_ok=True)

    def close(self):
        if self.proc.poll() is None:
            try:
                self.proc.stdin.write("QUIT\n"); self.proc.stdin.flush()
                self.proc.wait(timeout=2)
            except Exception:
                self.proc.terminate()
                try:
                    self.proc.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    self.proc.kill(); self.proc.wait()
        for stream in (self.proc.stdin, self.proc.stdout):
            if stream:
                stream.close()

def serve_connection(sock, key, worker):
    sock.settimeout(8)
    auth(sock, key)
    n = struct.unpack(">I", read_exact(sock, 4))[0]
    if n == 0:  # readiness query, never sends audio
        response(sock, {"ok": worker.proc.poll() is None, "ready_ms": worker.ready_ms})
        return
    if n > MAX_PCM or n % 2:
        response(sock, {"ok": False, "error": "invalid pcm length"})
        return
    pcm = read_exact(sock, n)
    try:
        result = worker.recognize(pcm)
    except Exception:
        result = {"ok": False, "error": "ASR failed; restart bridge"}
    response(sock, result)

def token_for(directory):
    path = directory / "bridge-token"
    if not path.exists():
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(secrets.token_hex(32) + "\n")
    os.chmod(path, 0o600)
    key = bytes.fromhex(path.read_text().strip())
    if len(key) != 32:
        raise ValueError("invalid token")
    return key

def main():
    os.umask(0o077)
    directory = Path.home() / "assistant" / "asr"
    if not (directory/"asr_server").is_file() or not (directory/"model").is_dir():
        raise SystemExit("Не найдены ~/assistant/asr/asr_server или model")
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv:
        # Bind before touching private temp files, prevent concurrent bridge instances.
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("127.0.0.1", PORT)); srv.listen(2)
        tmp = directory/"bridge-tmp"
        tmp.mkdir(mode=0o700, exist_ok=True)
        os.chmod(tmp, 0o700)
        for old in tmp.glob("voice-*.wav"):
            old.unlink(missing_ok=True)
        key = token_for(directory)
        print("TOKEN (вставьте в приложение, не отправляйте в чат):", key.hex(), flush=True)
        print("Загрузка GigaAM…", flush=True)
        worker = Worker(directory)
        print(f"BRIDGE_READY port={PORT} READY_MS={worker.ready_ms}", flush=True)
        try:
            while worker.proc.poll() is None:
                conn, _ = srv.accept()
                with conn:
                    try:
                        serve_connection(conn, key, worker)
                    except (OSError, EOFError, ValueError):
                        pass  # no voice, token, or transcript logging
        finally:
            worker.close()

if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt()))
    try:
        main()
    except KeyboardInterrupt:
        print("BRIDGE_STOPPED", flush=True)
