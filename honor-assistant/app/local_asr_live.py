"""Persistent GigaAM process. Only records when the operator requests it."""
import os
import queue
import subprocess
import threading
import time
import uuid
from pathlib import Path
from settings import RUNTIME

ASR = RUNTIME / "asr"


class LiveASR:
    def __init__(self):
        self.lines = queue.Queue()
        env = os.environ.copy()
        env["LD_LIBRARY_PATH"] = str(ASR)
        self.proc = subprocess.Popen(
            [str(ASR / "asr_server"), str(ASR / "model")],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
            encoding="utf-8", bufsize=1, env=env,
        )
        threading.Thread(target=self._reader, daemon=True).start()
        try:
            self.ready_ms = self._wait("READY_MS:", 60)
            print(f"GigaAM загружен за {self.ready_ms} мс")
        except Exception:
            self.close()
            raise

    def _reader(self):
        try:
            for line in self.proc.stdout:
                self.lines.put(line.rstrip())
        finally:
            self.lines.put(None)

    def _wait(self, prefix, timeout):
        deadline = time.monotonic() + timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("GigaAM timeout")
            try:
                line = self.lines.get(timeout=remaining)
            except queue.Empty:
                raise TimeoutError("GigaAM timeout") from None
            if line is None:
                raise RuntimeError("GigaAM остановлен")
            if line.startswith("ERROR:"):
                raise RuntimeError(line)
            if line.startswith(prefix):
                return line[len(prefix):].strip()
            if line.startswith("ASR_MS:"):
                print(line)

    def recognize_file(self, path):
        path = Path(path).resolve()
        if not path.is_file() or "\n" in str(path) or "\r" in str(path):
            raise ValueError("Нужен существующий WAV-файл")
        try:
            self.proc.stdin.write(str(path) + "\n")
            self.proc.stdin.flush()
            return self._wait("TEXT:", 60)
        except Exception:
            self.close()
            raise

    def listen(self, seconds=6):
        # Unique filenames in a persistent directory. On timeout it must not be
        # removed prematurely: Android may execute its delayed recording request.
        stamp = uuid.uuid4().hex
        RUNTIME.mkdir(parents=True, exist_ok=True)
        m4a = RUNTIME / f"live_{stamp}.m4a"
        wav = RUNTIME / f"live_{stamp}.wav"
        print("Запускаю микрофон...", flush=True)
        subprocess.run([
            "termux-microphone-record", "-f", str(m4a), "-l", str(seconds),
            "-e", "aac", "-r", "16000", "-c", "1", "-b", "64"
        ], check=True, timeout=40)
        print("Говори...", flush=True)
        time.sleep(seconds + 1)
        if not m4a.exists():
            raise RuntimeError("Аудиофайл не создан; проверьте Termux:API")
        subprocess.run([
            "ffmpeg", "-loglevel", "error", "-y", "-i", str(m4a),
            "-ar", "16000", "-ac", "1", "-c:a", "pcm_s16le", str(wav)
        ], check=True, timeout=30)
        result = self.recognize_file(wav)
        m4a.unlink(missing_ok=True)
        wav.unlink(missing_ok=True)
        return result

    def close(self):
        if self.proc.poll() is None:
            try:
                self.proc.stdin.write("QUIT\n")
                self.proc.stdin.flush()
                self.proc.wait(timeout=5)
            except Exception:
                self.proc.terminate()
                try:
                    self.proc.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    self.proc.kill()
                    self.proc.wait()
        if self.proc.stdin:
            self.proc.stdin.close()
        if self.proc.stdout:
            self.proc.stdout.close()

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.close()


if __name__ == "__main__":
    with LiveASR() as asr:
        while True:
            cmd = input("Enter — говорить, q — выход: ").strip().lower()
            if cmd in ("q", "quit", "exit"):
                break
            if cmd:
                continue
            print("Ты:", asr.listen())
