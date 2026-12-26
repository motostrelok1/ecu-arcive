"""Русская передача иностранных слов: без переключения голоса и облачных запросов."""
from functools import lru_cache
from pathlib import Path
import re

PHONES = dict(zip(
    'AA AE AH AO AW AY B CH D DH EH ER EY F G HH IH IY JH K L M N NG OW OY P R S SH T TH UH UW V W Y Z ZH'.split(),
    'а э а о ау ай б ч д з э ер эй ф г х и и дж к л м н нг оу ой п р с ш т т у у в в й з ж'.split()))


@lru_cache(maxsize=1)
def dictionary():
    values = {}
    path = Path(__file__).with_name('pronunciation')/'cmudict.dict'
    for line in path.read_text(encoding='utf-8').splitlines():
        if not line or line.startswith(';;;'):
            continue
        word, *phones = line.split(' #', 1)[0].split()
        if '(' in word:
            continue
        values.setdefault(word, ''.join(PHONES[re.sub('[012]', '', phone)] for phone in phones))
    return values


def pronounce(word):
    """Словарное звучание передаётся русскими буквами; новые имена — приближённо."""
    key = word.casefold()
    known = dictionary().get(key)
    if known:
        return known
    parts = re.findall(r'[A-Z]?[a-z]+|[A-Z]+(?=[A-Z][a-z]|$)', word)
    if len(parts) > 1 and ''.join(parts) == word:
        return ' '.join(pronounce(part) for part in parts)
    if '-' in key:
        return '-'.join(pronounce(part) for part in key.split('-'))
    # Резерв для отсутствующих в словаре новых названий: слово, а не имена букв.
    pairs = [('tion','шн'), ('sion','жн'), ('igh','ай'), ('shch','щ'), ('sch','ск'),
             ('sh','ш'), ('ch','ч'), ('ph','ф'), ('th','т'), ('ck','к'), ('qu','кв'),
             ('ee','и'), ('oo','у'), ('ou','ау'), ('ai','эй'), ('ay','эй')]
    for source, target in pairs:
        key = key.replace(source, target)
    key = re.sub(r'c(?=[eiy])', 'с', key)
    if len(key) > 3 and key.endswith('e'):
        key = key[:-1]
    letters = str.maketrans(dict(zip('abcdefghijklmnopqrstuvwxyz',
                                     ['а','б','к','д','е','ф','г','х','и','дж','к','л','м',
                                      'н','о','п','к','р','с','т','у','в','в','кс','и','з'])))
    return key.translate(letters).replace("'", '')
