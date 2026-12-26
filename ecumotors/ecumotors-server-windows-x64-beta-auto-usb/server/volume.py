"""Голосовые команды громкости; уровень 0..100 без усиления/клиппинга."""
from dataclasses import dataclass
import re
@dataclass(frozen=True)
class VolumeRequest:
    percent:int

def volume_phrase(text,name=''):
    value=' '.join(re.findall(r'[а-яё0-9]+',text.casefold()))
    if name and value.startswith(name.casefold()+' '):value=value[len(name)+1:]
    value=re.sub(r'^пожалуйста | пожалуйста$','',value)
    return re.sub(r'^(?:(?:установи|поставь|сделай) )?(?:громкости|громкост|громко|громкость звука|уровень громкости) (?=(?:на )?(?:\d|ноль|один|два|три|четыр|пят|шест|сем|вос|дев|деся|сорок|сто))','громкость ',value)

def requested_volume(text,current=100,name=''):
    value=volume_phrase(text,name)
    value=value.replace('погромче','громче').replace('потише','тише')
    value=re.sub(r'^(?:ещё|еще|чуть|немного) (громче|тише)$',r'\1',value)
    if value in {'громче','сделай громче','громче сделай','громче сделать','сделать громче','прибавь громкость','увеличь громкость','добавь звук','прибавь звук','прибавь громкости','добавь громкости','увеличь звук','сделай звук громче'}:return min(100,current+10)
    if value in {'тише','сделай тише','тише сделай','тише сделать','сделать тише','убавь громкость','уменьши громкость','убавь звук','убавь громкости','уменьши звук','сделай звук тише'}:return max(0,current-10)
    if value in {'максимальная громкость','громкость максимум','звук максимум','звук на максимум','громкость на максимум','звук на полную'}:return 100
    match=re.fullmatch(r'(?:(?:установи|поставь|сделай) )?(?:громкость(?: звука| звук)?|звук)(?: на)? (.+?)(?: процент(?:ов|а)?)?',value)
    if not match:return None
    raw=match[1]
    if raw.isdigit():number=int(raw)
    else:
        units={'ноль':0,'один':1,'два':2,'три':3,'четыре':4,'пять':5,'шесть':6,'семь':7,'восемь':8,'девять':9,
               'десять':10,'одиннадцать':11,'двенадцать':12,'тринадцать':13,'четырнадцать':14,'пятнадцать':15,
               'шестнадцать':16,'семнадцать':17,'восемнадцать':18,'девятнадцать':19,'сто':100}
        tens={'двадцать':20,'тридцать':30,'сорок':40,'пятьдесят':50,'шестьдесят':60,'семьдесят':70,'восемьдесят':80,'девяносто':90}
        parts=raw.split()
        if raw in units:number=units[raw]
        elif parts[0] in tens and (len(parts)==1 or len(parts)==2 and parts[1] in units and units[parts[1]]<10):number=tens[parts[0]]+(units[parts[1]] if len(parts)==2 else 0)
        else:return None
    return number if 0<=number<=100 else None


def unclear_volume_command(text,name=''):
    value=volume_phrase(text,name)
    if value in {'звук что','громкость что'}:return True
    if len(value.split())>7:return False
    if re.search(r'\b(?:почему|зачем|когда|где|что|как|какой|какая|какие|сколько|расскажи|объясни|посоветуй)\b',value):return False
    if value in {'громкий','громко','тихо'}:return True
    return bool(re.match(r'^(?:звук|громкость)\b',value) or re.fullmatch(r'(?:сделай|прибавь|убавь|увеличь|уменьши|добавь) (?:звук|громкость)(?: .+)?',value))


def number_words(number):
    units='ноль один два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать'.split()
    if number<20:return units[number]
    if number==100:return 'сто'
    tens={20:'двадцать',30:'тридцать',40:'сорок',50:'пятьдесят',60:'шестьдесят',70:'семьдесят',80:'восемьдесят',90:'девяносто'}
    return tens[number//10*10]+(' '+units[number%10] if number%10 else '')


def recheck_volume(pcm,model,current=100,recognizer_factory=None):
    """Только для уже выделенной неясной команды плеера; PCM остаётся в RAM."""
    import json
    if recognizer_factory is None:
        from vosk import KaldiRecognizer
        recognizer_factory=KaldiRecognizer
    phrases=['[unk]','громче','тише','сделай громче','сделай тише','погромче','потише']
    for number in range(101):
        for prefix in ('звук','звук на','громкость','громкость на'):
            phrase=prefix+' '+number_words(number)
            phrases.extend((phrase,phrase+' процентов'))
    rec=recognizer_factory(model,16000,json.dumps(phrases,ensure_ascii=False));rec.SetWords(True)
    results=[]
    for start in range(0,len(pcm),8000):
        if rec.AcceptWaveform(pcm[start:start+8000]):results.append(json.loads(rec.Result()))
    results.append(json.loads(rec.FinalResult()))
    text=' '.join(r.get('text','') for r in results).strip()
    words=[w for result in results for w in result.get('result',[])]
    if '[unk]' in text or not words:return None
    confidence=[w.get('conf',0) for w in words]
    if min(confidence)<.75 or sum(confidence)/len(confidence)<.85:return None
    return requested_volume(text,current)
