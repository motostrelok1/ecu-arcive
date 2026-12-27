"""Reconstructed safe adapter to the existing edge_probe executable.
The validated interface is: edge_probe model.gguf question.
No real device is actuated. Unknown results fail closed.
"""
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path
from settings import RUNTIME

BASE = RUNTIME / "gigaedge"
DEVICES = {"чайник": ("kettle", 0, "Чайник"), "люстру": ("light", 1, "Люстра"),
           "люстра": ("light", 1, "Люстра")}
COMMAND = re.compile(r"^(?:пожалуйста[, ]+)?(включи|выключи)\s+(чайник|люстру|люстра)(?:\s+пожалуйста)?[.!?]*$", re.I)
CALL = re.compile(r"<start_function_call><f_set_device_parameter><d_(kettle|light)>(\d+)<arg_sep><p_rw_on_off><arg_sep>(true|false)(?=\s|<|$)")


def parse_command(question):
    match = COMMAND.fullmatch(" ".join(question.strip().split()))
    if not match:
        return None
    action, device = match.groups()
    kind, index, label = DEVICES[device.lower()]
    return kind, index, label, action.lower() == "включи"


def parse_result(output):
    clean = re.sub(r"\x1b\[[0-?]*[ -/]*[@-~]", "", output)
    clean = clean.replace("\u200b", "").replace("\ufeff", "")
    calls = CALL.findall(clean)
    if len(calls) != 1:
        raise ValueError("GigaEdge не вернул одну допустимую команду")
    kind, index, enabled = calls[0]
    return kind, int(index), enabled == "true"


def get_edge_answer(question):
    command = parse_command(question)
    if not command:
        # Do not treat unrecognized device commands as successful cloud operations.
        if re.match(r"^(?:пожалуйста[, ]+)?(?:включи|выключи)\b", question.strip(), re.I):
            return "Не умею управлять этим устройством. Доступны виртуальные чайник и люстра."
        return None
    kind, index, label, enabled = command
    binary, model = BASE / "edge_probe", BASE / "function_calling.gguf"
    if not binary.is_file() or not model.is_file():
        return "Локальный GigaEdge не установлен. Проверьте edge_probe и function_calling.gguf."
    env = os.environ.copy()
    env["LD_LIBRARY_PATH"] = str(BASE)
    result = subprocess.run([str(binary), str(model), question],
                            env=env, capture_output=True, text=True, timeout=30, check=True)
    parsed = parse_result(result.stdout)
    if parsed != (kind, index, enabled):
        raise ValueError("Результат GigaEdge не соответствует разрешенной команде; состояние не изменено.")
    state_file = BASE / "virtual_state.json"
    state = json.loads(state_file.read_text(encoding="utf-8")) if state_file.exists() else {}
    state[label] = enabled
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=BASE, delete=False) as tmp:
        json.dump(state, tmp, ensure_ascii=False, indent=2)
        path = Path(tmp.name)
    path.replace(state_file)
    print("Режим: GigaEdge локальный")
    print("Состояние устройств:", state)
    return f"Виртуальное устройство {label}: {'включено' if enabled else 'выключено'}."
