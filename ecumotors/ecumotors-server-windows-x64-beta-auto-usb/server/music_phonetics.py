"""Варианты русской передачи метаданных музыки; исходные ответы и TTS не меняет."""
from functools import lru_cache
import html,re,unicodedata
from server.russian_pronunciation import pronounce


def normalize(text):
    text=text.casefold().replace('ё','е').replace('э','е').replace('оу','о').replace('йу','ю').replace('йа','я')
    return re.sub(r'([бвгджзклмнпрстфхцчшщ])\1+',r'\1',text)


def written(word):
    text=word.casefold().replace("'",'')
    for a,b in [('shch','щ'),('sch','ш'),('sh','ш'),('ch','ч'),('ph','ф'),('th','т'),('ck','к'),('ee','и'),('oo','у')]:text=text.replace(a,b)
    text=re.sub(r'c(?=[eiy])','с',text)
    return text.translate(str.maketrans(dict(zip('abcdefghijklmnopqrstuvwxyz',
        ['а','б','к','д','е','ф','г','х','и','дж','к','л','м','н','о','п','к','р','с','т','у','в','в','кс','й','з']))))


@lru_cache(maxsize=2048)
def variants(value):
    value=unicodedata.normalize('NFKC',html.unescape(value)).replace('’',"'")
    tokens=re.findall(r"[\w]+(?:'[\w]+)?",value)
    if not tokens:return ()
    options=[]
    for token in tokens[:30]:
        if re.fullmatch(r"[a-zA-Z]+(?:'[a-zA-Z]+)?",token):
            choices=[normalize(pronounce(token)),normalize(written(token))]
            if 1<len(token)<=4 and token.isalpha():choices.append(normalize(''.join(pronounce(c) for c in token)))
        else:choices=[normalize(token)]
        options.append(tuple(dict.fromkeys(choices)))
    base=[o[0] for o in options];result=[''.join(base)]
    # Полная русская передача написания и ограниченное число смешанных вариантов.
    result.append(''.join(o[min(1,len(o)-1)] for o in options))
    for i,choices in enumerate(options):
        for choice in choices[1:]:result.append(''.join(base[:i]+[choice]+base[i+1:]))
    return tuple(dict.fromkeys(result))[:32]
