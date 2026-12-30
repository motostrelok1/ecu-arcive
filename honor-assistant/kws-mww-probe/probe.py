"""Local, offline microWakeWord v2 PCM16/16 kHz probe; does not execute commands."""
from __future__ import annotations
import argparse
from collections import deque
from dataclasses import dataclass
import hashlib
import json
import math
from pathlib import Path
import statistics
import time
import wave

RATE = 16000
STEP = RATE // 100  # 10 ms, 160 samples


@dataclass(frozen=True)
class Config:
    model: Path
    wake_word: str
    cutoff: float
    window: int

    @classmethod
    def read(cls, path: Path) -> Config:
        manifest = json.loads(path.read_text(encoding="utf-8"))
        m = manifest["micro"]
        if manifest.get("type") != "micro" or manifest.get("version") != 2 or m.get("feature_step_size") != 10:
            raise ValueError("Only microWakeWord v2 with 10 ms feature step is supported")
        name = manifest["model"]
        if not isinstance(name, str) or not name.endswith(".tflite") or Path(name).name != name or "\\" in name:
            raise ValueError("Manifest must refer to a local TFLite filename in the same directory")
        model = path.parent / name
        cutoff, window = m["probability_cutoff"], m["sliding_window_size"]
        if type(window) is not int or not 1 <= window <= 100:
            raise ValueError("Invalid sliding_window_size")
        if not isinstance(cutoff, (float, int)) or not 0 < cutoff <= 1:
            raise ValueError("Invalid probability_cutoff")
        if not model.is_file():
            raise FileNotFoundError(f"Model not found alongside manifest: {name}")
        return cls(model, manifest["wake_word"], float(cutoff), window)


class Gate:
    """Full-window average with hysteresis and minimum separation between hits."""
    def __init__(self, cutoff: float, window: int, cooldown_ms: int = 1200):
        if not 0 < cutoff <= 1 or not 1 <= window <= 100 or cooldown_ms < 0:
            raise ValueError("invalid gate config")
        self.values = deque(maxlen=window)
        self.cutoff = cutoff
        self.cooldown = cooldown_ms
        self.last_hit = -cooldown_ms
        self.armed = True
        self.peak_mean = 0.0

    def update(self, p: float, ms: int) -> tuple[float | None, bool]:
        if not math.isfinite(p) or not 0 <= p <= 1:
            raise ValueError("invalid probability")
        self.values.append(p)
        if len(self.values) != self.values.maxlen:
            return None, False
        avg = sum(self.values) / len(self.values)
        self.peak_mean = max(self.peak_mean, avg)
        if not self.armed and avg < max(0.0, self.cutoff - 0.10):
            self.armed = True
        if self.armed and avg >= self.cutoff and ms - self.last_hit >= self.cooldown:
            self.last_hit = ms
            self.armed = False
            return avg, True
        return avg, False


class Probe:
    def __init__(self, cfg: Config, threads: int = 1, threshold: float | None = None):
        import numpy as np
        from ai_edge_litert.interpreter import Interpreter
        from pymicro_features import MicroFrontend

        self.np = np
        self.frontend = MicroFrontend()
        self.interpreter = Interpreter(model_path=str(cfg.model), num_threads=threads)
        self.interpreter.allocate_tensors()
        ins = self.interpreter.get_input_details()
        outs = self.interpreter.get_output_details()
        if len(ins) != 1 or len(outs) != 1:
            raise ValueError("Expected one input and one output")
        self.inp, self.out = ins[0], outs[0]
        shape = tuple(int(x) for x in self.inp["shape"])
        if len(shape) != 3 or shape[0] != 1 or shape[2] != 40 or not 1 <= shape[1] <= 20:
            raise ValueError(f"Unsupported input shape {shape}")
        if self.inp["dtype"] != np.int8 or self.out["dtype"] not in (np.uint8, np.int8) or tuple(self.out["shape"]) != (1, 1):
            raise ValueError("Expected int8 features and scalar quantized probability")
        self.in_scale, self.in_zero = self.inp["quantization"]
        self.out_scale, self.out_zero = self.out["quantization"]
        if not all(math.isfinite(v) and v > 0 for v in (self.in_scale, self.out_scale)):
            raise ValueError("Expected positive per-tensor scales")
        self.stride = shape[1]
        self.gate = Gate(cfg.cutoff if threshold is None else threshold, cfg.window)
        self.features = []
        self.steps = 0
        self.inferences = 0
        self.peak = 0.0
        self.hits = []
        self.timings = []

    def feed_step(self, pcm: bytes) -> None:
        if len(pcm) != STEP * 2:
            raise ValueError("Expected 160 samples (320 bytes)")
        before = time.perf_counter_ns()
        output = self.frontend.process_samples(pcm)
        self.steps += 1
        if output.samples_read != STEP:
            raise RuntimeError("Unexpected frontend sample consumption")
        if len(output.features):
            if len(output.features) != 40:
                raise RuntimeError("Unexpected frontend shape")
            self.features.append(output.features)
        if len(self.features) == self.stride:
            np = self.np
            # MicroFrontend returns floating values in the training frontend scale.
            # Apply the actual tensor's quantization, not a hard-coded gain.
            data = np.asarray(self.features, dtype=np.float32)
            q = np.clip(np.rint(data / self.in_scale + self.in_zero), -128, 127).astype(np.int8)
            self.interpreter.set_tensor(self.inp["index"], q.reshape(1, self.stride, 40))
            self.interpreter.invoke()
            raw = int(self.interpreter.get_tensor(self.out["index"]).item())
            p = (raw - self.out_zero) * self.out_scale
            self.inferences += 1
            self.peak = max(self.peak, p)
            avg, hit = self.gate.update(p, self.steps * 10)
            if hit:
                self.hits.append({"audio_ms": self.steps * 10, "probability_mean": round(avg, 6)})
            self.features.clear()
        self.timings.append((time.perf_counter_ns() - before) / 1e6)


def wave_steps(path: Path):
    with wave.open(str(path), "rb") as w:
        if (w.getnchannels(), w.getsampwidth(), w.getframerate(), w.getcomptype()) != (1, 2, RATE, "NONE"):
            raise ValueError("WAV must be uncompressed mono PCM16 16000 Hz")
        while True:
            pcm = w.readframes(STEP)
            if not pcm:
                return
            # Do not invent padding or report synthetic tail as input audio.
            if len(pcm) != 2 * STEP:
                return
            yield pcm


def run(cfg: Config, steps, threads: int, threshold: float | None = None):
    t0 = time.perf_counter()
    p = Probe(cfg, threads, threshold)
    init = (time.perf_counter() - t0) * 1000
    wall, cpu = time.perf_counter(), time.process_time()
    for step in steps:
        p.feed_step(step)
    wall, cpu = time.perf_counter() - wall, time.process_time() - cpu
    duration = p.steps / 100
    if not duration or not p.inferences:
        raise ValueError("Not enough complete PCM steps for inference")
    ordered = sorted(p.timings)
    return {
        "wake_word": cfg.wake_word, "model_bytes": cfg.model.stat().st_size,
        "model_sha256": hashlib.sha256(cfg.model.read_bytes()).hexdigest(),
        "threads": threads, "sample_rate": RATE, "input_shape": [1, p.stride, 40],
        "input_quantization": [p.in_scale, p.in_zero],
        "output_quantization": [p.out_scale, p.out_zero],
        "cutoff": p.gate.cutoff, "window": cfg.window,
        "audio_seconds": duration, "feature_steps": p.steps, "inferences": p.inferences,
        "init_ms": round(init, 2), "wall_ms": round(wall * 1000, 2),
        "cpu_ms": round(cpu * 1000, 2), "rtf": round(wall / duration, 5),
        "step_p50_ms": round(statistics.median(ordered), 5),
        "step_p95_ms": round(ordered[math.ceil(len(ordered) * .95) - 1], 5),
        "peak_probability": round(p.peak, 6),
        "peak_window_mean": round(p.gate.peak_mean, 6),
        "hit_count": len(p.hits), "hits": p.hits,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--threads", type=int, choices=(1, 2, 3, 4), default=1)
    parser.add_argument("--threshold", type=float, default=None, help="Override manifest threshold only for comparison")
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--wav", type=Path)
    source.add_argument("--silence-seconds", type=int, choices=range(1, 301), metavar="1..300")
    args = parser.parse_args()
    cfg = Config.read(args.manifest)
    steps = wave_steps(args.wav) if args.wav else (bytes(STEP * 2) for _ in range(100 * args.silence_seconds))
    report = run(cfg, steps, args.threads, args.threshold)
    report["source"] = "wav" if args.wav else "synthetic_silence"
    print(json.dumps(report, indent=2, ensure_ascii=False, allow_nan=False))


if __name__ == "__main__":
    main()
