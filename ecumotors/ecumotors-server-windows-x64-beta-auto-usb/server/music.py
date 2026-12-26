"""Поиск каталога через официальный API. Пробные общие Client ID в работу не включаются."""
from dataclasses import dataclass
import re
from urllib.parse import urlsplit
import httpx

class MusicProviderError(RuntimeError):pass

@dataclass(frozen=True)
class MusicTrack:
    id: str
    title: str
    artist: str
    stream_url: str
    license_url: str

def music_query(text,assistant_name=''):
    phrase=re.sub(r"[^\w\s'-]", ' ', text.replace('’', "'"), flags=re.UNICODE)
    phrase=' '.join(phrase.split()).strip()
    if assistant_name:
        phrase=re.sub(r'^'+re.escape(assistant_name)+r'\b[\s,!:—-]*','',phrase,flags=re.IGNORECASE)
    phrase=re.sub(r'^(?:пожалуйста\s+)', '', phrase, flags=re.IGNORECASE)
    phrase=re.sub(r'\s+пожалуйста$', '', phrase, flags=re.IGNORECASE)
    phrase=re.sub(r'^(включи|поставь|найди|запусти)\s+мне\s+', r'\1 ', phrase, flags=re.IGNORECASE)
    if re.fullmatch(r'(?:включи|поставь|запусти)\s+(?:мою\s+музыку|мои\s+песни)[.!?]*',phrase,flags=re.IGNORECASE):
        return ''
    match=re.match(r'^(?:включи|поставь|найди|запусти)\s+(?:песню|трек|композицию|музыку)(?:\s+(.*))?[.!?]*$',phrase,re.IGNORECASE)
    return match[1].strip()[:160] if match and match[1] else ('' if match else None)

class JamendoCatalog:
    def __init__(self,client_id):
        if not isinstance(client_id,str) or not re.fullmatch(r'[a-zA-Z0-9_-]{6,64}',client_id):
            raise ValueError('Нужен личный Client ID музыкального API')
        self.client_id=client_id

    def search(self,query):
        if not isinstance(query,str) or not 1<=len(query.strip())<=160:raise ValueError('Invalid music query')
        with httpx.Client(timeout=12,trust_env=False) as client:
            response=client.get('https://api.jamendo.com/v3.0/tracks/',params={
                'client_id':self.client_id,'format':'json','limit':3,'search':query,'audioformat':'mp31','type':'single albumtrack'})
            response.raise_for_status();payload=response.json()
        if payload.get('headers',{}).get('status')!='success':
            # Тело ошибки может содержать учётные данные: наружу только числовой код.
            code=payload.get('headers',{}).get('code')
            raise MusicProviderError('Музыкальный API отклонил запрос, код '+str(code if type(code) is int else 'unknown'))
        tracks=[]
        for row in payload.get('results',[])[:3]:
            url=row.get('audio','');parsed=urlsplit(url)
            if parsed.scheme not in ('http','https') or not parsed.hostname or not parsed.hostname.endswith('.jamendo.com'):continue
            identity=str(row.get('id',''))
            if not identity.isdigit():continue
            tracks.append(MusicTrack(identity,str(row.get('name',''))[:160],str(row.get('artist_name',''))[:160],url,str(row.get('license_ccurl',''))[:300]))
        return tracks


def music_save_requested(text,assistant_name=''):
    phrase=' '.join(re.findall(r'[а-яё]+',text.casefold()))
    name=' '.join(re.findall(r'[а-яё]+',assistant_name.casefold()))
    if name and phrase.startswith(name+' '):phrase=phrase[len(name)+1:]
    return bool(re.fullmatch(r'(?:лайк|(?:поставь )?лайк(?: этой песне)?|добавь(?: эту песню| песню| её)? в (?:мой список|мою музыку))',phrase))


def music_followup_query(text,assistant_name=''):
    from server.followup import CHATTER,HUMAN_ASIDE,QUESTION,COMMAND
    phrase=text.strip()
    if assistant_name:phrase=re.sub(r'^'+re.escape(assistant_name)+r'\b[\s,!:—-]*','',phrase,flags=re.IGNORECASE)
    phrase=re.sub(r'^(?:песня называется|название песни|исполнитель|песня|это)\s+','',phrase,flags=re.IGNORECASE)
    tokens=re.findall(r"[\w']+",phrase.casefold())
    if not tokens or len(tokens)>12 or CHATTER.match(phrase.casefold()) or HUMAN_ASIDE.search(phrase.casefold()):return None
    if tokens[0] in QUESTION|COMMAND|{'отмена','отмени','стоп','нет','да','спасибо','закончи','закончим'}:return None
    return phrase[:160]


def personal_music_requested(text,assistant_name=''):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold()))
    name=assistant_name.casefold()
    if name and value.startswith(name+' '):value=value[len(name)+1:]
    return bool(re.fullmatch(r'(?:пожалуйста )?(?:включи|поставь|запусти)(?: мне)? (?:(?:мою )?музыку|мои песни)(?: пожалуйста)?',value))


def music_choice_reply(text,count,name=''):
    value=' '.join(re.findall(r'[а-яё0-9]+',text.casefold()))
    if name and value.startswith(name.casefold()+' '):value=value[len(name)+1:]
    if value in {'нет','отмена','отмени','не надо'}:return 'cancel'
    if count==1 and value in {'да','да включи','включи','включи её','включи ее','её','ее','эту','верно','правильно'}:return 0
    choices={'первую':0,'первая':0,'первый':0,'один':0,'1':0,'вторую':1,'вторая':1,'второй':1,'два':1,'2':1,'третью':2,'третья':2,'третий':2,'три':2,'3':2}
    value=re.sub(r'^включи ','',value)
    selected=choices.get(value)
    return selected if selected is not None and selected<count else None


@dataclass(frozen=True)
class MusicResumeRequest:
    pass


@dataclass(frozen=True)
class MusicRestartRequest:
    pass


def music_restart_requested(text,assistant_name=''):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яё]+',assistant_name.casefold().replace('ё','е')))
    if name:
        value=re.sub(r'^'+re.escape(name)+r' | '+re.escape(name)+r'$','',value)
    value=re.sub(r'^(?:(?:ну|пожалуйста|давай|теперь) )+| пожалуйста$','',value)
    value=value.replace('с начала','сначала')
    return bool(re.fullmatch(
        r'(?:(?:включи|поставь|запусти|начни|проиграй|повтори) )?'
        r'(?:сначала (?:эту песню|этот трек)|(?:эту песню|этот трек|песню|трек) сначала)',
        value,
    ))


def music_resume_requested(text,assistant_name='',allow_short=False):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яё]+',assistant_name.casefold().replace('ё','е')))
    addressed=bool(name and (value.startswith(name+' ') or value.endswith(' '+name)))
    if name:
        value=re.sub(r'^'+re.escape(name)+r' | '+re.escape(name)+r'$','',value)
    value=re.sub(r'^(?:(?:ну|пожалуйста|давай|теперь) )+| пожалуйста$','',value)
    verb=r'(?:продолжи|продолжу|продолжим|продолжили|продолжай|продолжить|возобнови|возобновлю|возобновим|возобновить)'
    if (addressed or allow_short) and re.fullmatch(verb,value):
        return True
    direct=verb+r'(?: мне)? (?:слушать )?(?:песню|музыку|трек|воспроизведение(?: музыки)?)'
    reversed_order=r'(?:музыку|песню|трек) '+verb
    from_position=r'(?:включи|поставь) (?:музыку|песню|трек) с (?:того места|места остановки)'
    return bool(re.fullmatch(r'(?:'+direct+'|'+reversed_order+'|'+from_position+r')',value))


@dataclass(frozen=True)
class MusicPauseRequest:
    pass


def music_pause_requested(text,assistant_name=''):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold()))
    if assistant_name and value.startswith(assistant_name.casefold()+' '):value=value[len(assistant_name)+1:]
    value=re.sub(r'^пожалуйста | пожалуйста$','',value)
    return bool(re.fullmatch(r'(?:пауза|(?:поставь|поставить|поставь мне) (?:музыку |песню |трек |радио )?на паузу|приостанови (?:музыку|песню|трек|радио|воспроизведение))',value))


@dataclass(frozen=True)
class MusicStepRequest:
    direction:int


def music_step_requested(text,assistant_name=''):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold()))
    if assistant_name and value.startswith(assistant_name.casefold()+' '):value=value[len(assistant_name)+1:]
    value=re.sub(r'^пожалуйста | пожалуйста$','',value)
    value=re.sub(r'^(?:включи|поставь|переключи)(?: мне)? ','',value)
    match=re.fullmatch(r'(следующ(?:ая|ую|ий|ее|ие)|предыдущ(?:ая|ую|ий|ее|ие)|прошл(?:ая|ую|ый|ое))(?: (?:песня|песню|трек|музыка|музыку|композиция|композицию))?',value)
    if not match:return None
    return 1 if match[1].startswith('следующ') else -1


@dataclass(frozen=True)
class MusicControlClarification:
    message:str='Не разобрала команду громкости. Скажи, например: звук сто, громче или тише.'
