"""Текущее время по часам и часовому поясу компьютера сервера."""
from datetime import datetime
import re


def requested_time(text, name=''):
    from server.followup import words, without_name
    value=' '.join(without_name(words(text),name))
    return bool(re.fullmatch(r'(?:(?:скажи|подскажи) )?(?:(?:пожалуйста|мне) )?'
                             r'(?:сколько (?:сейчас )?времени|который (?:сейчас )?час|'
                             r'какое сейчас время)(?: пожалуйста)?',value))


def current_time(now=None):
    now=now or datetime.now().astimezone()
    def unit(n, forms):
        return forms[2] if 11<=n%100<=14 else forms[0] if n%10==1 else forms[1] if 2<=n%10<=4 else forms[2]
    return f'Сейчас {now.hour} {unit(now.hour,("час","часа","часов"))} {now.minute} {unit(now.minute,("минута","минуты","минут"))}.'
