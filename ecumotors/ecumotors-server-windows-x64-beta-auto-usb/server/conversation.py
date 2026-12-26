"""Краткий контекст диалога только в RAM; отдельный ключ для каждой сессии."""
from collections import OrderedDict
import copy
import re
import time

class ConversationMemory:
    def __init__(self, ttl=300, capacity=8, max_turns=20, max_chars=12000, clock=time.monotonic):
        self.ttl,self.capacity,self.max_turns,self.max_chars,self.clock=ttl,capacity,max_turns,max_chars,clock
        self.sessions=OrderedDict()

    def _expire(self):
        now=self.clock()
        for key in list(self.sessions):
            if now-self.sessions[key]['updated']>=self.ttl:
                del self.sessions[key]

    def messages(self, key, signature):
        self._expire()
        if not key:
            return []
        value=self.sessions.get(key)
        if value and value['signature']!=signature:
            del self.sessions[key]
            return []
        return [dict(message) for message in value['messages']] if value else []

    def append(self, key, signature, question, answer):
        if not key:
            return
        self.messages(key,signature)
        value=self.sessions.pop(key,{'signature':signature,'messages':[]})
        value['messages'] += [{'role':'user','content':question[:2000]},
                              {'role':'assistant','content':answer[:900]}]
        while len(value['messages'])>self.max_turns*2 or sum(len(m['content']) for m in value['messages'])>self.max_chars:
            del value['messages'][:2]
        value['updated']=self.clock()
        self.sessions[key]=value
        while len(self.sessions)>self.capacity:
            self.sessions.popitem(last=False)

    def clear(self, key):
        self.sessions.pop(key,None)

    def game_state(self,key,signature):
        self.messages(key,signature)  # TTL и смена модели применяются и к навыку.
        return copy.deepcopy(self.sessions.get(key,{}).get('game'))

    def set_game_state(self,key,state):
        if key in self.sessions:
            self.sessions[key]['game']=copy.deepcopy(state)

    def last_route(self,key,signature):
        self.messages(key,signature)
        return self.sessions.get(key,{}).get('last_route')

    def set_last_route(self,key,route):
        if key in self.sessions:self.sessions[key]['last_route']=route

    def followup_game(self,key,signature):
        self.messages(key,signature)
        return bool(self.sessions.get(key,{}).get('followup_game',False))

    def set_followup_game(self,key,enabled):
        if key in self.sessions:self.sessions[key]['followup_game']=bool(enabled)


def end_requested(text, name=''):
    normalized=' '.join(re.findall(r'\w+',text.casefold()))
    name=' '.join(re.findall(r'\w+',name.casefold()))
    if name and normalized.startswith(name+' '):
        normalized=normalized[len(name)+1:]
    return normalized in {'стоп диалог','закончи диалог','закончим диалог','заверши диалог','конец диалога',
                          'закончи игру','закончим игру','хватит играть','конец игры','давай закончим игру'}


class SilentStopRequest:
    pass


class SpeechResumeRequest:
    pass


def narration_requested(text, name=''):
    value=' '.join(re.findall(r'\w+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'\w+',name.casefold().replace('ё','е')))
    if name and value.startswith(name+' '):
        value=value[len(name)+1:]
    value=re.sub(r'^(?:(?:ну|пожалуйста|давай|теперь) )+','',value)
    return bool(re.match(
        r'(?:расскажи|рассказывай|придумай|сочини|прочитай|почитай)'
        r'(?: (?:мне|нам|пожалуйста|на ночь|короткую|длинную|интересную|детскую|новую|любую))* '
        r'(?:сказку|рассказ|историю|стихотворение|стих|басню|книгу|главу|сказание|анекдот)\b',
        value,
    ))


def speech_resume_requested(text,name='',allow_short=False):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яё]+',name.casefold().replace('ё','е')))
    if name:
        value=re.sub(r'^'+re.escape(name)+r' | '+re.escape(name)+r'$','',value)
    value=re.sub(r'^(?:(?:ну|пожалуйста|давай|теперь) )+| пожалуйста$','',value)
    verb=r'(?:продолжи|продолжу|продолжим|продолжай|продолжить|возобнови|возобновить)'
    if allow_short and re.fullmatch(verb,value):
        return True
    return bool(re.fullmatch(
        verb+r'(?: мне)? (?:сказку|рассказ|историю|стихотворение|стих|басню|книгу|главу|чтение|рассказывать|читать)(?: дальше)?',
        value,
    ))


def silent_stop_requested(text,name=''):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яё]+',name.casefold().replace('ё','е')))
    if name and value.startswith(name+' '):value=value[len(name)+1:]
    value=re.sub(r'^пожалуйста | пожалуйста$','',value)
    return value in {'стоп','спать','хватит','замолчи','хватит говорить','перестань говорить',
                     'все','прекрати','перестань','достаточно','все хватит','все прекрати',
                     'остановись','останови сказку','останови рассказ','останови чтение'}


def game_stop_requested(text,name=''):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    prefix=' '.join(re.findall(r'[а-яё]+',name.casefold().replace('ё','е')))
    if prefix and value.startswith(prefix+' '):value=value[len(prefix)+1:]
    if value=='все':return True
    value=re.sub(r'^(?:(?:ну|ладно|давай|пожалуйста|все) )+| пожалуйста$','',value)
    action=r'(?:стоп|хватит|достаточно|прекрати|перестань|остановись|останови|закончи|закончим|заканчивай|заканчиваем|заверши|завершим)'
    if re.fullmatch(action+r'(?: игру| играть| города| играть в города)?',value):return True
    return bool(re.fullmatch(
        r'(?:больше )?не (?:хочу|хотим|будем|надо|нужно|продолжай)'
        r'(?: больше)?(?: играть| игру| играть в города)?(?: больше)?',value))


def game_city_name(text,name=''):
    # Только нормализация известного названия; следующий город выбирает модель.
    from server.followup import words,without_name
    from server.cities import CITY_NAMES
    value=' '.join(without_name(words(text),name))
    for city in CITY_NAMES:
        canonical=city.casefold().replace('ё','е')
        if value==canonical:return city
        if re.search('[бвгджзклмнпрстфхцчшщ]$',canonical):
            if value in {canonical+ending for ending in ('а','у','ом','е')}:return city
    return None


def game_move_letter(text,name=''):
    # Условие для запроса модели; города и ответы здесь не подбираются.
    from server.followup import words,without_name,QUESTION,COMMAND
    tokens=without_name(words(text),name)
    excluded=QUESTION|COMMAND|{'нет','да','не','это','этот','я','ты','мы','он','она',
                              'поиграем','играем','сыграем','правила','привет'}
    if not 1<=len(tokens)<=4 or tokens[0] in excluded:return None
    canonical=game_city_name(text,name)
    tail=(canonical.casefold().split()[-1] if canonical else tokens[-1]).rstrip('ьъы')
    if not tail or not re.fullmatch('[а-яё]+',tail):return None
    return tail[-1].upper()
