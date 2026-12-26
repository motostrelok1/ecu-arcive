"""Произношение обозначений; не выбирает устройства и не исправляет ответы модели."""
import re
from server.russian_pronunciation import pronounce
from server.spoken_numbers import ONES,integer_words

ENGLISH_LETTERS=dict(zip('ABCDEFGHIJKLMNOPQRSTUVWXYZ',[
 'эй','би','си','ди','и','эф','джи','эйч','ай','джей','кей','эл','эм',
 'эн','оу','пи','кью','ар','эс','ти','ю','ви','дабл ю','икс','уай','зед']))
# Phonetic hints only. These are examples of names, not recommendations/compatibility.
TERMS={
 'Elgato':'Эльгато','Cam Link':'кэм линк','CamLink':'кэм линк',
 'AVerMedia':'Авермедиа','Live Gamer':'лайв геймер','Live Streamer':'лайв стример',
 'Blackmagic':'Блэкмэджик','DeckLink':'дэк линк','Intensity':'интэнсити',
 'Magewell':'мэйджвел','Mirabox':'мирабокс','Razer':'рэйзер','Ripsaw':'рипсо',
 'UGREEN':'югрин','TP-Link':'ти, пи, линк','Archer':'арчер',
 'Canon':'Кэнон','EOS':'эос','Nikon':'Никон','Sony':'Сони',
 'Bluetooth':'блютус','Wi-Fi':'вай фай','WiFi':'вай фай',
 'USB-C':'юэсби си','USB-A':'юэсби эй','USB':'юэсби',
 'HDMI':'ашдиэмай','HDCP':'эйч, ди, си, пи','UVC':'ю, ви, си',
 'UART':'юарт','OBD-II':'оу, би, ди, два','OBD2':'оу, би, ди, два','OBD':'оу, би, ди',
 'Full HD':'фул эйч ди','UHD':'ю, эйч, ди','HD':'эйч, ди',
 'Capture':'кэпчер','Video':'видео','Mini':'мини','Nano':'нано',
 'Pro':'про','Plus':'плюс','Ultra':'ультра',
}
RUSSIAN_TERMS={
 'YouTube':'Ютуб','You Tube':'Ютуб','DeepSeek':'Дипсик','Deep Seek':'Дипсик',
 'Netflix':'Нетфликс','Lite':'лайт','Light':'лайт','Blender':'Блендер',
 'DaVinci Resolve':'Да Винчи Резолв','DaVinci':'Да Винчи','Resolve':'Резолв',
 'Windows':'Виндоус','Microsoft':'Майкрософт','ChatGPT':'Чат джипити',
 'Instagram':'Инстаграм','Telegram':'Телеграм','Google':'Гугл','Apple':'Эппл',
}
RUSSIAN_PATTERN=re.compile(r"(?<![A-Za-z])("+"|".join(re.escape(k) for k in sorted(RUSSIAN_TERMS,key=len,reverse=True))+r")(?![A-Za-z])",re.IGNORECASE)
RUSSIAN_LOOKUP={k.casefold():v for k,v in RUSSIAN_TERMS.items()}
TERM_PATTERN=re.compile(r'(?<![A-Za-z])('+ '|'.join(re.escape(k) for k in sorted(TERMS,key=len,reverse=True))+r')(?![A-Za-z])',re.IGNORECASE)
TERM_LOOKUP={k.casefold():v for k,v in TERMS.items()}
TOKEN=re.compile(r"(?<![A-Za-z0-9])[A-Za-z0-9]+(?:[-_'][A-Za-z0-9]+)*(?![A-Za-z0-9])")


def technical_speech(text,preserve_english_words=False,russian_foreign_words=False):
    # Versions: say a dot, rather than treating USB 3.0 as a decimal quantity.
    def version(m):
        return TERMS[m[1].upper() if m[1].casefold()!='bluetooth' else 'Bluetooth']+' '+ ' точка '.join(integer_words(int(n)) for n in m[2].split('.'))
    text=re.sub(r'\b(USB|HDMI|Bluetooth)\s*(\d{1,3}(?:\.\d{1,3})+)\b',version,text,flags=re.IGNORECASE)
    text=re.sub(r'(?i)\b([248])K\b',lambda m:integer_words(int(m[1]))+' ка',text)
    if russian_foreign_words:text=RUSSIAN_PATTERN.sub(lambda m:' '+RUSSIAN_LOOKUP[m[0].casefold()]+' ',text)
    text=TERM_PATTERN.sub(lambda m:' '+TERM_LOOKUP[m[0].casefold()]+' ',text)
    def token(m):
        value=m[0]
        if not re.search('[A-Za-z]',value):return value
        if russian_foreign_words:
            plain=re.fullmatch(r"[A-Za-z]+(?:[-'][A-Za-z]+)*",value)
            if plain and len(value)>1 and (not value.isupper() or len(value)>=5):
                return pronounce(value)
            mixed=re.fullmatch(r"([A-Za-z]{4,})(\d+)",value)
            if mixed and not mixed[1].isupper() and len(mixed[2])<=18 and not (len(mixed[2])>1 and mixed[2].startswith('0')):
                return pronounce(mixed[1])+' '+integer_words(int(mixed[2]))
        if preserve_english_words:
            plain=re.fullmatch(r"[A-Za-z]+(?:[-'][A-Za-z]+)*",value)
            if plain and len(value)>1 and (not value.isupper() or len(value)>=5 or value.casefold() in {'lite','live','free','home','open','link'}):
                return value.lower() if value.isupper() else value
            mixed=re.fullmatch(r"([A-Za-z]{4,})(\d+)",value)
            if mixed and not mixed[1].isupper() and len(mixed[2])<=18 and not (len(mixed[2])>1 and mixed[2].startswith('0')):
                return mixed[1]+' '+integer_words(int(mixed[2]))

        # Preserve every letter/digit, including zeros and ordering in model codes.
        parts=[]
        for part in re.findall(r'[A-Za-z]|\d+|[-_]',value):
            if part.isascii() and part.isalpha():parts.append(ENGLISH_LETTERS[part.upper()])
            elif part.isdigit():
                if (len(part)>1 and part.startswith('0')) or len(part)>18:
                    parts.extend(ONES[int(char)] for char in part)
                else:
                    parts.append(integer_words(int(part)))
            else:parts.append('дефис' if part=='-' else 'нижнее подчёркивание')
        return ', '.join(parts)
    text=TOKEN.sub(token,text)
    text=re.sub(r'[ \t]+',' ',text)
    text=re.sub(r' +([,.;:!?])',r'\1',text)
    return text.strip()
