"""Постоянный локальный System.Speech: JSON pipes, PCM в памяти, без WAV-файлов."""
import atexit
import base64
import json
import os
from pathlib import Path
import queue
import subprocess
import threading

ROOT = Path(__file__).resolve().parent.parent
MAX_LINE = 2600000


class WorkerDisconnected(RuntimeError):
    pass


class WindowsTTS:
    def __init__(self, timeout=60, command=None):
        self.timeout = timeout
        self.command = command
        self._process = None
        self._messages = None
        self._reader = None
        self._sequence = 0
        self._lock = threading.RLock()
        atexit.register(self.close)

    @staticmethod
    def _read_messages(stream, messages):
        try:
            while True:
                line = stream.readline(MAX_LINE+1)
                if not line or len(line) > MAX_LINE:
                    break
                messages.put(line, timeout=1)
        except (OSError, ValueError, UnicodeError, queue.Full):
            pass
        finally:
            try:
                messages.put_nowait(None)
            except queue.Full:
                pass

    def _receive(self):
        try:
            line = self._messages.get(timeout=self.timeout)
        except queue.Empty:
            raise TimeoutError('Local TTS worker timed out') from None
        if line is None:
            raise WorkerDisconnected('Local TTS worker disconnected')
        try:
            message = json.loads(line)
        except (ValueError, TypeError):
            raise WorkerDisconnected('Invalid local TTS protocol') from None
        if not isinstance(message, dict):
            raise WorkerDisconnected('Invalid local TTS message')
        return message

    def start(self):
        with self._lock:
            if self._process is not None and self._process.poll() is None:
                return
            self.close()
            if os.name != 'nt' and self.command is None:
                raise RuntimeError('Windows speech engine is not available')
            self._messages = queue.Queue(maxsize=4)
            self._process = subprocess.Popen(
                self.command or ['powershell.exe', '-NoProfile', '-NonInteractive', '-STA', '-ExecutionPolicy', 'Bypass',
                 '-File', str(ROOT/'server/speak_worker.ps1')],
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                text=True, encoding='utf-8', errors='strict', bufsize=1,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self._reader = threading.Thread(target=self._read_messages,
                                            args=(self._process.stdout, self._messages), daemon=True)
            self._reader.start()
            try:
                ready = self._receive()
                if (ready.get('ready') is not True or ready.get('format') != 'pcm_s16le'
                    or ready.get('rate') != 16000 or ready.get('channels') != 1):
                    raise RuntimeError('Local TTS initialization failed')
            except Exception:
                self.close()
                raise

    def synthesize(self, text, **options):
        if not isinstance(text, str) or not 1 <= len(text) <= 900:
            raise ValueError('Invalid TTS text length')
        with self._lock:
            for attempt in range(2):
                try:
                    self.start()
                    self._sequence += 1
                    request_id = self._sequence
                    self._process.stdin.write(json.dumps(dict(options,id=request_id,text=text), ensure_ascii=False)+'\n')
                    self._process.stdin.flush()
                    response = self._receive()
                    if response.get('id') != request_id:
                        raise WorkerDisconnected('Local TTS response mismatch')
                    if response.get('ok') is not True:
                        raise RuntimeError('Local TTS synthesis failed')
                    try:
                        pcm = base64.b64decode(response['pcm'], validate=True)
                    except (KeyError, TypeError, ValueError):
                        raise WorkerDisconnected('Invalid local TTS audio encoding') from None
                    if not pcm or len(pcm) % 2 or len(pcm) > 1920000 or pcm.startswith(b'RIFF'):
                        raise WorkerDisconnected('Invalid local TTS audio')
                    return pcm
                except TimeoutError:
                    self.close()
                    raise
                except (WorkerDisconnected, BrokenPipeError, OSError):
                    self.close()
                    if attempt:
                        raise RuntimeError('Local TTS could not recover') from None

    def close(self):
        with self._lock:
            process, reader = self._process, self._reader
            self._process = self._reader = self._messages = None
            if process is None:
                return
            try:
                if process.stdin:
                    try:
                        process.stdin.close()
                    except OSError:
                        pass
                try:
                    process.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    process.terminate()
                    try:
                        process.wait(timeout=2)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=2)
            finally:
                if reader:
                    reader.join(timeout=2)
                if process.stdout:
                    process.stdout.close()
