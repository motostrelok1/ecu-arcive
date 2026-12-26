"""Текст для произнесения; исходный ответ и история диалога не изменяются."""
import re
from server.technical_speech import technical_speech
from server.spoken_numbers import calculator_speech, model_numbers_speech

LETTER_NAMES=dict(zip('АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ',
    ['а','бэ','вэ','гэ','дэ','е','ё','жэ','зэ','и','и краткое','ка','эль','эм','эн','о','пэ','эр','эс','тэ','у','эф','ха','цэ','че','ша','ща','твёрдый знак','ы','мягкий знак','э','ю','я']))

def for_speech(text,preserve_english_words=False,russian_foreign_words=False):
    def letter(match):
        return match[1]+LETTER_NAMES[match[2].upper()]
    text=re.sub(r'(?i)(\bбукв(?:а|у|е|ы|ой)\s+)[«"“]?([а-яё])[»"”]?(?=$|[\s,.!?;:])',letter,text)
    # Голосовая игра часто возвращает сокращение «Тебе на К».
    text=re.sub(r'(?i)(\b(?:тебе|вам)\s+на\s+)[«"“]?([а-яё])[»"”]?(?=$|[\s,.!?;:])',
                lambda m:m[1]+'букву '+LETTER_NAMES[m[2].upper()],text)
    return model_numbers_speech(calculator_speech(technical_speech(text,preserve_english_words=preserve_english_words,russian_foreign_words=russian_foreign_words)))


def speech_chunks(text,limit=800):
    """Keep expanded model spellings within the worker's900character request limit."""
    chunks=[]
    while len(text)>limit:
        boundary=text.rfind(' ',0,limit+1)
        if boundary<1:boundary=limit
        chunks.append(text[:boundary]);text=text[boundary:].lstrip()
    if text:chunks.append(text)
    return chunks


def speech_segments(text):
    """Group adjacent English words for the English voice; all other speech is Russian."""
    pattern=re.compile(r"[A-Za-z]+(?:[-'][A-Za-z]+)*(?:[ \t]+[A-Za-z]+(?:[-'][A-Za-z]+)*)*")
    segments=[];position=0
    def add(language,value):
        if not value:return
        if segments:
            punctuation=re.match(r'^\W*',value)[0]
            if punctuation:
                segments[-1]=(segments[-1][0],segments[-1][1]+punctuation)
                value=value[len(punctuation):]
        if not value or not re.search(r'\w',value):return
        if segments and segments[-1][0]==language:
            segments[-1]=(language,segments[-1][1]+value)
        else:
            segments.append((language,value))
    for match in pattern.finditer(text):
        add('ru',text[position:match.start()])
        add('en',match[0])
        position=match.end()
    add('ru',text[position:])
    return [(language,value.strip()) for language,value in segments if value.strip()]
