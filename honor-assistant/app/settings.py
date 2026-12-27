"""Local runtime paths. No API key is stored in source."""
import os
from pathlib import Path

RUNTIME = Path(os.getenv("HONOR_RUNTIME_DIR", str(Path.home() / "assistant"))).expanduser()
KEY_FILE = Path(os.getenv("GIGACHAT_KEY_FILE", str(Path.home() / ".config/honor-assistant/gigachat.key"))).expanduser()
CA_BUNDLE = Path(os.getenv("GIGACHAT_CA_BUNDLE", str(RUNTIME / "ca_bundle.pem"))).expanduser()
MODEL = os.getenv("GIGACHAT_MODEL", "GigaChat-2")
SCOPE = os.getenv("GIGACHAT_SCOPE", "GIGACHAT_API_PERS")
