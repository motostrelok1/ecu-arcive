#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .download-cache app/src/main/assets
model=vosk-model-small-ru-0.22
url="https://alphacephei.com/vosk/models/$model.zip"
curl --fail --location --retry 3 --proto '=https' --proto-redir '=https' --output ".download-cache/$model.zip.tmp" "$url"
mv ".download-cache/$model.zip.tmp" ".download-cache/$model.zip"
(cd .download-cache && sha256sum "$model.zip" > vosk-model-sha256.txt)
cat .download-cache/vosk-model-sha256.txt
(cd .download-cache && printf '%s  %s\n' '961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4' "$model.zip" | sha256sum --check)
python3 - <<'PY'
from pathlib import Path, PurePosixPath
import shutil, zipfile, stat
archive = Path(".download-cache/vosk-model-small-ru-0.22.zip")
dest = Path("app/src/main/assets/vosk-model")
if dest.exists():
    shutil.rmtree(dest)
dest.mkdir(parents=True)
with zipfile.ZipFile(archive) as z:
    assert sum(i.file_size for i in z.infolist()) < 300_000_000
    for i in z.infolist():
        path = PurePosixPath(i.filename)
        assert not path.is_absolute() and ".." not in path.parts and path.parts[0] == "vosk-model-small-ru-0.22"
        assert not stat.S_ISLNK(i.external_attr >> 16)
        if i.is_dir() or len(path.parts) < 2:
            continue
        out = dest.joinpath(*path.parts[1:])
        out.parent.mkdir(parents=True, exist_ok=True)
        with z.open(i) as src, out.open("wb") as dst:
            shutil.copyfileobj(src, dst)
for path in ["am/final.mdl", "conf/mfcc.conf", "conf/model.conf", "graph/HCLr.fst", "graph/Gr.fst"]:
    assert (dest / path).stat().st_size > 0, path
(dest / "SOURCES.txt").write_text(
    "Model: https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip\n"
    "Upstream model listing and license: https://alphacephei.com/vosk/models\n"
    "Vosk API: https://github.com/alphacep/vosk-api (Apache-2.0)\n", encoding="utf-8")
PY
# Isolated Linux smoke/lexicon probe; runtime on the phone uses the Android AAR.
python3 -m venv .download-cache/vosk-venv
.download-cache/vosk-venv/bin/python -m pip install --disable-pip-version-check 'vosk==0.3.45'
.download-cache/vosk-venv/bin/python scripts/check-wake-words.py | tee .download-cache/vosk-smoke.txt
