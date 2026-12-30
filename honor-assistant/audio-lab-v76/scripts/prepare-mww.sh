#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .third-party app/src/main/assets/generated/licenses
if [[ ! -f .third-party/pymicro_features-2.0.2.tar.gz ]]; then
  python3 -m pip download --no-deps --no-binary :all: pymicro-features==2.0.2 -d .third-party
fi
echo '0d0bed7843ec78b6ced82d1a2dcddeb4fe5df61b3af80a281d0868c8e279c727  .third-party/pymicro_features-2.0.2.tar.gz' | sha256sum -c -
tar xzf .third-party/pymicro_features-2.0.2.tar.gz -C .third-party
cp .third-party/pymicro_features-2.0.2/LICENSE app/src/main/assets/generated/licenses/microfrontend-APACHE.txt
python3 - <<'PY'
from pathlib import Path
root = Path('.third-party/pymicro_features-2.0.2/kissfft')
text = (root / 'kiss_fft.cc').read_text()
notice = text.split('*/', 1)[0].removeprefix('/*').strip()
assert 'Mark Borgerding' in notice and 'Redistribution' in notice
Path('app/src/main/assets/generated/licenses/KISSFFT.txt').write_text(notice + '\n')
PY
