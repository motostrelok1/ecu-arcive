"""Optional local synthetic regression corpus, not a substitute for human recordings.
Requires espeakng-loader==0.2.4 and ffmpeg. No network access while synthesizing.
Outputs new WAVs into an explicitly specified directory (refuses to overwrite files).
"""
import argparse
import ctypes as c
from pathlib import Path
import subprocess
import tempfile
import wave

CASES = [
    ("alisa", "Алиса", 145), ("alisa_command", "Алиса сколько будет семь умножить на восемь", 175),
    ("alisa_fast", "Алиса", 210), ("lisa", "Лиса", 145), ("alina", "Алина", 145),
    ("background", "Сегодня отличный день. Давай обсудим новости. Вчера мы с семьёй ходили в магазин.", 160),
]


def main():
    from espeakng_loader import get_data_path, get_library_path, make_library_available
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("output", type=Path)
    args = p.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    if any((args.output / (name + ".wav")).exists() for name, _, _ in CASES):
        p.error("Refusing to overwrite existing WAVs; select a new output directory")

    make_library_available()
    lib = c.CDLL(get_library_path())
    lib.espeak_Initialize.argtypes = [c.c_int, c.c_int, c.c_char_p, c.c_int]
    lib.espeak_Initialize.restype = c.c_int
    rate = lib.espeak_Initialize(2, 0, str(Path(get_data_path()).parent).encode(), 0)
    if rate <= 0:
        raise RuntimeError("eSpeak initialization failed")
    cb_type = c.CFUNCTYPE(c.c_int, c.POINTER(c.c_short), c.c_int, c.c_void_p)
    chunks = []

    @cb_type
    def callback(audio, n, events):
        if audio and n > 0:
            chunks.append(c.string_at(audio, n * 2))
        return 0

    lib.espeak_SetSynthCallback.argtypes = [cb_type]
    lib.espeak_SetSynthCallback(callback)
    lib.espeak_SetVoiceByName.argtypes = [c.c_char_p]
    lib.espeak_Synth.argtypes = [c.c_void_p, c.c_size_t, c.c_uint, c.c_int, c.c_uint, c.c_uint, c.c_void_p, c.c_void_p]
    try:
        if lib.espeak_SetVoiceByName(b"ru") != 0:
            raise RuntimeError("Russian voice unavailable")
        with tempfile.TemporaryDirectory() as tmp:
            for name, phrase, speed in CASES:
                chunks.clear()
                if lib.espeak_SetParameter(1, speed, 0) != 0:
                    raise RuntimeError("eSpeak speed setting failed")
                buf = c.create_string_buffer(phrase.encode())
                if lib.espeak_Synth(buf, len(buf), 0, 1, 0, 1, None, None) != 0:
                    raise RuntimeError("Speech synthesis failed")
                lib.espeak_Synchronize()
                if not chunks:
                    raise RuntimeError("No synthesized audio")
                native = Path(tmp) / "input.wav"
                with wave.open(str(native), "wb") as w:
                    w.setparams((1, 2, rate, 0, "NONE", "not compressed"))
                    w.writeframes(bytes(2 * rate) + b"".join(chunks) + bytes(2 * rate))
                subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-n", "-i",
                                str(native), "-ar", "16000", "-ac", "1", "-c:a", "pcm_s16le",
                                str(args.output / (name + ".wav"))], check=True)
                print(name, "OK")
    finally:
        lib.espeak_Terminate()


if __name__ == "__main__":
    main()
