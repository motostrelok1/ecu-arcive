"""Небольшой проверяемый навык: города из собственного списка, без генерации названий."""
import copy
import re

# Собственный стартовый список реальных городов; это не полный справочник.
CITY_NAMES = ('Абакан|Астрахань|Архангельск|Анапа|Белгород|Брянск|Барнаул|Владимир|Воронеж|Вологда|'
              'Гатчина|Геленджик|Грозный|Дубна|Дмитров|Дербент|Екатеринбург|Елабуга|Елец|'
              'Жуковский|Зеленоградск|Златоуст|Иркутск|Иваново|Ижевск|Йошкар-Ола|'
              'Калининград|Казань|Калуга|Краснодар|Курск|Кострома|Киров|Липецк|Луга|'
              'Москва|Мурманск|Магадан|Нижний Новгород|Новосибирск|Норильск|Омск|Орёл|Оренбург|'
              'Пермь|Пенза|Псков|Ростов|Рязань|Рыбинск|Самара|Саратов|Сочи|Смоленск|'
              'Тверь|Тула|Томск|Тюмень|Уфа|Ульяновск|Углич|Феодосия|Хабаровск|Ханты-Мансийск|'
              'Челябинск|Чита|Чебоксары|Шуя|Шахты|Щёлково|Элиста|Энгельс|Южно-Сахалинск|Юрга|'
              'Ярославль|Якутск').split('|')

def normalize(text):
    return ' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))

CITIES={normalize(city):city for city in CITY_NAMES}

def next_letter(city):
    letters=re.sub(r'[^а-яё]','',city.casefold()).rstrip('ьъы')
    return letters[-1].upper() if letters else None

def respond(text, previous=None):
    """Возвращает (ответ, новое состояние). None означает обычный вопрос модели.

    Входное состояние не меняется: подтверждать ход следует после успешного TTS.
    """
    phrase=normalize(text)
    if re.search(r'\b(?:поиграем|играем|играть|сыграем|игру) в города\b',phrase):
        return ('Давай! Называй первый город. Я буду проверять буквы и повторы.',
                {'used':[],'expected':None,'last_user':None,'last_answer':None})
    if previous is None:
        return None
    state=copy.deepcopy(previous)
    if phrase in {'хватит играть','закончим игру','закончи игру','стоп игра','давай поговорим','не хочу играть'}:
        return 'Хорошо, игру закончили. О чём поговорим?',None
    if any(word in phrase.split() for word in ('почему','буква','букву','ошибка','ошиблась')) and state.get('last_user'):
        return (f'После «{state["last_user"]}» нужна буква {next_letter(state["last_user"])}. '
                f'Мой ход — {state["last_answer"]}. Теперь тебе город на {state["expected"]}.',state)
    candidate=re.sub(r'^(?:мой город|мой ход|я называю|я говорю|город|это) ', '',phrase)
    if candidate not in CITIES:
        if len(candidate.split())<=2 and not any(word in candidate.split() for word in ('привет','спасибо','пока','как','что','где','кто','когда','почему')):
            return 'В моём проверенном списке такого названия нет. Назови другой город или скажи «закончи игру».',state
        return None
    city=CITIES[candidate]
    if candidate in state['used']:
        return f'«{city}» уже называли. Выбери другой город.',state
    if state['expected'] and candidate[0].upper()!=state['expected'].replace('Ё','Е'):
        return f'Сейчас твой ход на букву {state["expected"]}. «{city}» начинается с другой буквы.',state
    letter=next_letter(city)
    used=state['used']+[candidate]
    choice=next((name for key,name in CITIES.items()
                 if key[0].upper()==letter.replace('Ё','Е') and key not in used),None)
    if choice is None:
        return f'После «{city}» нужна буква {letter}. В моём списке не осталось подходящего города. Ты выиграл!',None
    state.update(used=used+[normalize(choice)],expected=next_letter(choice),last_user=city,last_answer=choice)
    return f'{choice}. Тебе на {state["expected"]}.',state
