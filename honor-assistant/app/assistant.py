"""Recovery edition of the tested v4 assistant. Enter-to-talk; no background recording."""
import argparse
import os
import re
import subprocess
from clock_tools import get_time_answer
from cloud import CloudClient
from gigaedge_tools import get_edge_answer
from local_asr_live import LiveASR

LAST_SOURCES = {"источники", "покажи источники", "назови источники", "покажи ссылки", "дай ссылки", "откуда информация"}
SEARCH = re.compile(r"погод|прогноз|новост|курс валют|курс доллара|найди|поищи|актуальн|последн|свеж|сегодня|завтра", re.I)


def needs_search(question):
    return bool(SEARCH.search(question))


class Assistant:
    def __init__(self, mute=False, cloud_factory=CloudClient):
        self.mute = mute
        self.cloud_factory = cloud_factory
        self.cloud = None
        self.last_sources = {}

    def speak(self, text):
        print("Помощник:", text)
        if not self.mute and text:
            subprocess.run(["termux-tts-speak", "-l", "ru", "-s", "MUSIC", text],
                           check=True, timeout=40)

    def answer(self, question):
        question = question.strip().rstrip(".!?…").strip()
        if not question:
            print("Речь не распознана.")
            return
        if question.lower() in LAST_SOURCES:
            for url, title in self.last_sources.items():
                print(title, url)
            self.speak("Источники последнего поиска выведены." if self.last_sources else "Нет сохранённых источников.")
            return
        for handler in (get_edge_answer, get_time_answer):
            local = handler(question)
            if local is not None:
                self.speak(local)
                return
        search = needs_search(question)
        print("Режим:", "Интернет-поиск" if search else "Диалог")
        if self.cloud is None:
            self.cloud = self.cloud_factory()
        text, sources, usage, reason = self.cloud.ask(question, search)
        if search:
            self.last_sources = sources
        self.speak(text)
        if usage:
            print("Токены:", usage.get("total_tokens", "?"),
                  "| вход:", usage.get("input_tokens", "?"),
                  "| выход:", usage.get("output_tokens", "?"))
        if reason == "length":
            print("Ответ достиг лимита токенов.")
        if search and not sources:
            print("Поиск не вернул источников.")
        if sources and any(x in question.lower() for x in ("укажи источники", "со ссылками", "покажи источники")):
            for url, title in sources.items():
                print(title, url)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--text", action="store_true", help="Ввод текста вместо микрофона")
    parser.add_argument("--mute", action="store_true", help="Не использовать Android TTS")
    args = parser.parse_args()
    os.umask(0o077)
    assistant = Assistant(mute=args.mute)
    asr = None
    try:
        if not args.text:
            asr = LiveASR()
        while True:
            cmd = input("Вопрос (q — выход): " if args.text else "Enter — говорить, q — выход: ").strip()
            if cmd.lower() in ("q", "quit", "exit"):
                break
            if not args.text and cmd:
                continue
            try:
                question = cmd if args.text else asr.listen()
                print("Ты:", question)
                assistant.answer(question)
            except Exception as e:
                print("Ошибка:", e)
                if asr is not None and asr.proc.poll() is not None:
                    break
    except (KeyboardInterrupt, EOFError):
        pass
    finally:
        if asr is not None:
            asr.close()


if __name__ == "__main__":
    main()
