"""Generate a fixed, non-product Russian speech fixture before assembling the APK."""
import array
import pathlib
import shutil
import subprocess
import sys
import tempfile
import wave

TEXT = "Сейчас помощник проверяет аудиосистему телефона. Он продолжает говорить, пока пользователь задаёт новый вопрос. Контрольная речевая запись."
RATE = 16000
PEAK = 5900
target = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/assets/test_voice.wav"
engine = shutil.which("espeak-ng") or shutil.which("espeak")
if not engine:
    raise SystemExit("Install espeak-ng (build-time test fixture only).")
with tempfile.TemporaryDirectory() as tmp:
    raw = pathlib.Path(tmp) / "speech.wav"
    subprocess.run([engine, "-v", "ru", "-s", "150", "-w", str(raw), TEXT], check=True)
    with wave.open(str(raw), "rb") as w:
        assert w.getsampwidth() == 2 and w.getnchannels() == 1
        source_rate = w.getframerate()
        pcm = array.array("h", w.readframes(w.getnframes()))
    if sys.byteorder != "little":
        pcm.byteswap()
    count = len(pcm) * RATE // source_rate
    assert RATE <= count <= 30 * RATE
    scale = PEAK / max(1, max(abs(v) for v in pcm))
    result = array.array("h")
    for i in range(count):
        pos = i * source_rate / RATE
        j = int(pos)
        a, b = pcm[j], pcm[min(j + 1, len(pcm)-1)]
        fade = min(1.0, i / 160, (count - 1 - i) / 160)
        result.append(round((a + (b-a)*(pos-j)) * scale * fade))
    result.extend([0] * (RATE // 2))
    if sys.byteorder != "little":
        result.byteswap()
    target.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(target), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE)
        w.writeframes(result.tobytes())
print(f"{target}: {len(result)/RATE:.2f} seconds; {RATE} Hz mono PCM16")
