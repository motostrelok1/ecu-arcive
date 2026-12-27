"""GigaChat REST v2; authentication and search are based on the tested prototype."""
import re
import time
import uuid
from datetime import date
from settings import CA_BUNDLE, KEY_FILE, MODEL, SCOPE

TOKEN_URL = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"
CHAT_URL = "https://api.giga.chat/v2/chat/completions"


def parse_response(data):
    answer, sources = [], {}
    for message in data.get("messages", []):
        if message.get("role") != "assistant":
            continue
        for part in message.get("content", []):
            if part.get("text"):
                answer.append(part["text"])
            for item in (part.get("inline_data", {}).get("sources", {}) or {}).values():
                if item.get("url"):
                    sources[item["url"]] = item.get("title", "")
    text = re.sub(r"\[sources=\[[^\]]*\]\]", "", " ".join(answer))
    text = text.replace("*", "").replace("#", "").strip()
    return text, sources, data.get("usage", {})


def build_payload(question, search=False):
    detailed = bool(re.search(r"\b(подробно|подробнее|развернуто|развёрнуто|пошагово)\b", question.lower()))
    limit = 512 if detailed else 128
    style = "Дай подробный ответ. " if detailed else "До двух коротких предложений и 30 слов. "
    prompt = f"Сегодня {date.today()}. Ответь по-русски, строго по вопросу. {style}"
    if search:
        prompt += "Проверяй даты источников. Не выдумывай актуальные сведения. Не перечисляй ссылки в тексте. "
    payload = {
        "model": MODEL,
        "model_options": {"max_tokens": limit},
        "messages": [{"role": "user", "content": [{"text": prompt + "Вопрос: " + question}]}],
    }
    if search:
        payload["tools"] = [{"web_search": {"type": "actual_info_web_search"}}]
        payload["tool_config"] = {"mode": "forced", "tool_name": "web_search"}
    return payload


class CloudClient:
    def __init__(self, session=None):
        if not CA_BUNDLE.is_file():
            raise FileNotFoundError(f"Нет доверенного CA bundle: {CA_BUNDLE}. См. docs/SETUP.md")
        if session is None:
            import requests
            session = requests.Session()
        self.session = session
        self.session.verify = str(CA_BUNDLE)
        self.token = None
        self.expires = 0

    def get_token(self):
        if self.token and time.time() + 60 < self.expires:
            return self.token
        key = KEY_FILE.read_text(encoding="utf-8").strip()
        if key.lower().startswith("basic "):
            key = key[6:].strip()
        if not key:
            raise ValueError("Файл Authorization Key пуст")
        response = self.session.post(
            TOKEN_URL,
            headers={"Authorization": "Basic " + key, "RqUID": str(uuid.uuid4())},
            data={"scope": SCOPE}, timeout=30,
        )
        response.raise_for_status()
        data = response.json()
        self.token = data["access_token"]
        expires = data.get("expires_at")
        if isinstance(expires, (int, float)):
            self.expires = expires / 1000 if expires > 10**11 else expires
        else:
            self.expires = time.time() + 25 * 60
        return self.token

    def ask(self, question, search=False):
        response = self.session.post(
            CHAT_URL, headers={"Authorization": "Bearer " + self.get_token()},
            json=build_payload(question, search), timeout=120,
        )
        response.raise_for_status()
        data = response.json()
        text, sources, usage = parse_response(data)
        return text, sources, usage, data.get("finish_reason")
