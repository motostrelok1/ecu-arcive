import json
from pathlib import Path
import tempfile
import unittest
import wave

from probe import Config, Gate, STEP, wave_steps


class GateTest(unittest.TestCase):
    def test_full_window_hysteresis_and_cooldown(self):
        g = Gate(.9, 3, 100)
        self.assertEqual(g.update(1, 10), (None, False))
        self.assertEqual(g.update(1, 20), (None, False))
        self.assertTrue(g.update(1, 30)[1])
        self.assertFalse(g.update(1, 200)[1])
        g.update(0, 210)
        g.update(1, 220)
        g.update(1, 230)
        self.assertTrue(g.update(1, 240)[1])

    def test_no_accidental_peak(self):
        g = Gate(.9, 3)
        self.assertFalse(any(g.update(p, i * 10)[1] for i, p in enumerate([0, 1, 0, 1, 0])))

    def test_invalid_probability(self):
        with self.assertRaises(ValueError):
            Gate(.9, 1).update(float("nan"), 0)


class ConfigTest(unittest.TestCase):
    def test_only_local_v2_model(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            (p / "x.tflite").write_bytes(b"placeholder")
            m = dict(type="micro", version=2, model="x.tflite", wake_word="Алиса",
                     micro=dict(feature_step_size=10, probability_cutoff=.9, sliding_window_size=10))
            target = p / "x.json"
            target.write_text(json.dumps(m), encoding="utf-8")
            self.assertEqual(Config.read(target).window, 10)
            for invalid in ("../x.tflite", "https://example.com/x.tflite"):
                m["model"] = invalid
                target.write_text(json.dumps(m), encoding="utf-8")
                with self.assertRaises(ValueError):
                    Config.read(target)

    def test_wav_full_steps_only(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "x.wav"
            with wave.open(str(p), "wb") as w:
                w.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
                w.writeframes(bytes(2 * STEP * 2 + 4))
            self.assertEqual([len(x) for x in wave_steps(p)], [STEP * 2] * 2)
            with wave.open(str(p), "wb") as w:
                w.setparams((2, 2, 16000, 0, "NONE", "not compressed"))
                w.writeframes(bytes(640))
            with self.assertRaises(ValueError):
                list(wave_steps(p))


if __name__ == "__main__":
    unittest.main()
