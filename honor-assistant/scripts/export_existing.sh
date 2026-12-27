#!/usr/bin/env bash
# Run only in the environment containing the actual working sources.
# Local-only export for review; does not transfer or publish anything.
set -euo pipefail
mode="${1:-phone}"
dest="${2:-$HOME/honor-source-export}"
umask 077
mkdir -p "$dest"
if [[ "$mode" == phone ]]; then
    src="$HOME/assistant"
    for name in assistant.py assistant_v2.py assistant_v3.py assistant_v4.py assistant_v4_lite.py local_asr.py local_asr_live.py gigaedge_tools.py clock_tools.py; do
        if [[ -f "$src/$name" ]]; then cp "$src/$name" "$dest/$name"; fi
    done
elif [[ "$mode" == wsl ]]; then
    work="${GIGAEDGE_WORK:-$HOME/gigaedge-work}"
    for name in main.cpp CMakeLists.txt; do
        if [[ -f "$work/probe/$name" ]]; then cp "$work/probe/$name" "$dest/$name"; fi
    done
    if [[ -d "$work/giga-edge-sdk/.git" ]]; then
        git -C "$work/giga-edge-sdk" rev-parse HEAD > "$dest/sdk-commit.txt"
    fi
else
    echo "Usage: export_existing.sh phone|wsl [destination]"; exit 1
fi
echo "Local export only: $dest"
echo "Review files for hardcoded credentials, private IPs and paths before sharing. Never add keys, recordings, model weights or state."
ls -lh "$dest"
