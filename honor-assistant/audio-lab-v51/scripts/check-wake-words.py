"""Lexicon and initialization smoke; synthetic silence is not a human KWS test."""
from pathlib import Path
import json
from vosk import Model, KaldiRecognizer, SetLogLevel

SetLogLevel(-1)
assets = Path("app/src/main/assets")
model = Model(str(assets / "vosk-model"))
candidates = {
    "Илон": ["илон"],
    "Атлас": ["атлас"],
    "Орион": ["орион"],
    "Мага": ["мага"],
    "Гига Ёж": ["гига ёж", "гига еж"],
}
supported = {}
assert model.vosk_model_find_word("[unk]") >= 0, "Unknown token unavailable"
for name, variants in candidates.items():
    phrase = next((p for p in variants if all(model.vosk_model_find_word(w) >= 0 for w in p.split())), None)
    if phrase is None:
        print(f"{name}: UNSUPPORTED")
        continue
    rec = KaldiRecognizer(model, 16000, json.dumps([phrase, "[unk]"], ensure_ascii=False))
    rec.SetWords(True)
    for _ in range(50):
        if rec.AcceptWaveform(bytes(640)):
            assert not json.loads(rec.Result()).get("text")
    assert not json.loads(rec.FinalResult()).get("text")
    supported[name] = phrase
    print(f"{name}: SUPPORTED ({phrase}), grammar initialization + 1 s silence OK")
    del rec
assert supported, "No candidate name is present in the model lexicon"
(assets / "wake-words.tsv").write_text(
    "".join(f"{name}\t{phrase}\n" for name, phrase in supported.items()), encoding="utf-8")
print("Silence only: no acoustic wake quality or latency claim")
