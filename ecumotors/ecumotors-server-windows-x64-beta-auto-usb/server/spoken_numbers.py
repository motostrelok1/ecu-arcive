"""Числа в ограниченных ответах калькулятора для русского TTS."""
import re

ONES='ноль один два три четыре пять шесть семь восемь девять'.split()
TEENS='десять одиннадцать двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать'.split()
TENS=['','','двадцать','тридцать','сорок','пятьдесят','шестьдесят','семьдесят','восемьдесят','девяносто']
HUNDREDS=['','сто','двести','триста','четыреста','пятьсот','шестьсот','семьсот','восемьсот','девятьсот']
SCALES=[None,('тысяча','тысячи','тысяч'),('миллион','миллиона','миллионов'),('миллиард','миллиарда','миллиардов'),('триллион','триллиона','триллионов'),('квадриллион','квадриллиона','квадриллионов')]
DENOMINATORS=[None,('десятая','десятых'),('сотая','сотых'),('тысячная','тысячных'),('десятитысячная','десятитысячных'),('стотысячная','стотысячных'),('миллионная','миллионных')]


def singular(n):return n%10==1 and n%100!=11


def integer_words(value,feminine=False):
    if not 0<=value<10**18:raise ValueError('Unsupported spoken number')
    if not value:return 'ноль'
    parts=[];scale=0
    while value:
        group=value%1000;value//=1000
        if group:
            chunk=[];hundreds,rest=divmod(group,100)
            if hundreds:chunk.append(HUNDREDS[hundreds])
            if 10<=rest<20:chunk.append(TEENS[rest-10])
            else:
                tens,ones=divmod(rest,10)
                if tens:chunk.append(TENS[tens])
                if ones:chunk.append(('одна' if ones==1 else 'две') if (scale==1 or (scale==0 and feminine)) and ones in (1,2) else ONES[ones])
            if scale:
                form=0 if singular(group) else (1 if 2<=group%10<=4 and not 12<=group%100<=14 else 2)
                chunk.append(SCALES[scale][form])
            parts.insert(0,' '.join(chunk))
        scale+=1
    return ' '.join(parts)


def spoken_number(value):
    sign='минус ' if value.startswith('-') else ''
    value=value.lstrip('-');whole,dot,fraction=value.replace(',','.').partition('.')
    if not whole.isdigit() or (dot and (not fraction.isdigit() or len(fraction)>6)):
        raise ValueError('Unsupported spoken number')
    if not dot:return sign+integer_words(int(whole))
    a,b=int(whole),int(fraction)
    return (sign+integer_words(a,True)+(' целая ' if singular(a) else ' целых ')
            +integer_words(b,True)+' '+DENOMINATORS[len(fraction)][0 if singular(b) else 1])


def calculator_speech(text):
    match=re.fullmatch(r'(Результат:\s*|Приблизительно\s+)(-?\d{1,16}(?:[.,]\d{1,6})?)([.!]?)',text)
    if not match:return text
    return match[1]+spoken_number(match[2])+match[3]


def model_numbers_speech(text):
    # Formatting only: do not calculate expressions or alter the stored model answer.
    operators={'+':' плюс ','×':' умножить на ','*':' умножить на ','÷':' разделить на ','=':' равно '}
    text=re.sub(r'(?<=\d)\s*([+×*÷=])\s*(?=-?\d)',lambda m:operators[m[1]],text)
    pattern=r'(?<![\w/:.\-])(-?(?:\d{1,3}(?:[ \u00a0\u202f]\d{3})+|\d{1,18})(?:[.,]\d{1,6})?)(?![\w/:\-]|[.,]\d)'
    def convert(match):
        # Dates/years require grammatical case; keep their existing handling.
        if re.match(r'\s*год(?:а|у|ом|ы)?\b',text[match.end():],re.IGNORECASE):return match[0]
        numeric=re.sub(r'[ \u00a0\u202f]','',match[1])
        try:return spoken_number(numeric)
        except ValueError:return match[0]
    return re.sub(pattern,convert,text)
