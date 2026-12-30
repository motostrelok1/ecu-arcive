"""Full-graph lexicon and silence smoke; no human KWS accuracy claim."""
from pathlib import Path
import json
from vosk import Model, KaldiRecognizer, SetLogLevel

SetLogLevel(-1)
assets = Path("app/src/main/assets")
model = Model(str(assets / "vosk-model"))
targets = {
    "Хэй Атлас": ["атлас"],
    "Хэй Орион": ["орион"],
    "Хэй Илон": ["илон"],
    "Хэй Мага": ["мага"],
    "Хэй Ёж": ["ёж", "еж"],
}
def present(phrase):
    return all(model.vosk_model_find_word(word) >= 0 for word in phrase.split())

supported = {}
for label, spellings in targets.items():
    spaced = [f"{hey} {word}" for hey in ("хэй", "хей") for word in spellings]
    joined = [f"{hey}{word}" for hey in ("хэй", "хей") for word in spellings]
    found_spaced = [p for p in spaced if present(p)]
    found_joined = [p for p in joined if present(p)]
    print(f"{label}: SPACED={'|'.join(found_spaced) or 'UNSUPPORTED'}; JOINED={'|'.join(found_joined) or 'UNSUPPORTED'}")
    assert found_spaced, f"No two-word spelling is supported: {label}"
    supported[label] = "|".join(found_spaced + found_joined)
assert present("алиса"), "Алиса is unavailable"
supported["Алиса"] = "алиса"
print("Алиса: SUPPORTED (алиса); no prefix")
end_words=[w for w in ("приём", "прием") if present(w)]
assert end_words, "End marker is unavailable"
supported["Приём"]="|".join(end_words)
print("Приём: "+supported["Приём"])
rec = KaldiRecognizer(model, 16000)
rec.SetWords(True)
for _ in range(50):
    if rec.AcceptWaveform(bytes(640)):
        assert not json.loads(rec.Result()).get("text")
assert not json.loads(rec.FinalResult()).get("text")
(assets / "wake-words.tsv").write_text(
    "".join(f"{name}\t{phrase}\n" for name, phrase in supported.items()), encoding="utf-8")
print("FULL_VOCAB initialization + 1 s silence OK; no acoustic wake quality or latency claim")
