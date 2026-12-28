"""Full-graph lexicon/initialization smoke; synthetic silence is not human KWS."""
from pathlib import Path
import json
from vosk import Model, KaldiRecognizer, SetLogLevel

SetLogLevel(-1)
assets = Path("app/src/main/assets")
model = Model(str(assets / "vosk-model"))
candidates = {
    "Хэй, Атлас": ["хэй атлас", "хей атлас"],
    "Атлас": ["атлас"],
    "Илон": ["илон"],
    "Орион": ["орион"],
    "Мага": ["мага"],
    "Гига Ёж": ["гига ёж", "гига еж"],
}
supported = {}
for name, variants in candidates.items():
    phrases = [p for p in variants if all(model.vosk_model_find_word(w) >= 0 for w in p.split())]
    if not phrases:
        print(f"{name}: UNSUPPORTED")
        continue
    supported[name] = "|".join(phrases)
    print(f"{name}: SUPPORTED ({supported[name]})")
assert "Хэй, Атлас" in supported, "Neither 'хэй атлас' nor 'хей атлас' exists in the model lexicon"
# The same constructor (without a grammar) is used on Android.
rec = KaldiRecognizer(model, 16000)
rec.SetWords(True)
for _ in range(50):
    if rec.AcceptWaveform(bytes(640)):
        assert not json.loads(rec.Result()).get("text")
assert not json.loads(rec.FinalResult()).get("text")
(assets / "wake-words.tsv").write_text(
    "".join(f"{name}\t{phrase}\n" for name, phrase in supported.items()), encoding="utf-8")
print("FULL_VOCAB initialization + 1 s silence OK; no acoustic wake quality or latency claim")
