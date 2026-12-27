"""Local clock: a deliberately bounded city dictionary, using IANA timezones."""
import re
from datetime import datetime
from zoneinfo import ZoneInfo

CITIES = {
    "москве": ("Москве", "Europe/Moscow"), "москва": ("Москве", "Europe/Moscow"),
    "ярославле": ("Ярославле", "Europe/Moscow"), "ярославль": ("Ярославле", "Europe/Moscow"),
    "томске": ("Томске", "Asia/Tomsk"), "томск": ("Томске", "Asia/Tomsk"),
    "тобольске": ("Тобольске", "Asia/Yekaterinburg"), "тобольск": ("Тобольске", "Asia/Yekaterinburg"),
    "варшаве": ("Варшаве", "Europe/Warsaw"), "варшава": ("Варшаве", "Europe/Warsaw"),
    "новосибирске": ("Новосибирске", "Asia/Novosibirsk"), "новосибирск": ("Новосибирске", "Asia/Novosibirsk"),
    "екатеринбурге": ("Екатеринбурге", "Asia/Yekaterinburg"),
    "петербурге": ("Петербурге", "Europe/Moscow"), "санкт-петербурге": ("Санкт-Петербурге", "Europe/Moscow"),
    "лондоне": ("Лондоне", "Europe/London"), "нью-йорке": ("Нью-Йорке", "America/New_York"),
}


def get_time_answer(question):
    q = question.lower().strip().rstrip("!?.,")
    if q in ("какое сегодня число", "какая сегодня дата", "какой сегодня день"):
        return "Сегодня " + datetime.now().astimezone().strftime("%d.%m.%Y") + "."
    m = re.fullmatch(r"(?:сколько (?:сейчас )?времени|который час|какое сейчас время)(?:\s+в\s+(.+))?", q)
    if not m:
        return None
    city = m.group(1)
    if not city:
        return "Сейчас " + datetime.now().astimezone().strftime("%H:%M") + "."
    if city not in CITIES:
        return "Пока не знаю часовой пояс этого города."
    name, zone = CITIES[city]
    return f"В {name} сейчас {datetime.now(ZoneInfo(zone)):%H:%M}."
