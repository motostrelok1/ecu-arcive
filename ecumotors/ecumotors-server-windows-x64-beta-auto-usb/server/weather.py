"""Прогноз для населённого пункта из локальных настроек."""

from dataclasses import asdict, dataclass
import json
import math
from pathlib import Path
import re
from tempfile import NamedTemporaryFile
from time import monotonic

import httpx


PLACE_FILE = Path(__file__).with_name('weather.local.json')
GEOCODING = 'https://geocoding-api.open-meteo.com/v1/search'
FORECAST = 'https://api.open-meteo.com/v1/forecast'


@dataclass(frozen=True)
class Place:
    label: str
    latitude: float
    longitude: float

    def __post_init__(self):
        if not isinstance(self.label, str) or not 1 <= len(self.label) <= 220 or not self.label.isprintable():
            raise ValueError('Некорректное название населённого пункта')
        for coordinate, limit in ((self.latitude, 90), (self.longitude, 180)):
            if type(coordinate) not in (int, float) or not -limit <= coordinate <= limit:
                raise ValueError('Некорректные координаты')


def load_place(path=None):
    try:
        return Place(**json.loads((path or PLACE_FILE).read_text(encoding='utf-8')))
    except FileNotFoundError:
        return None


def save_place(place, path=None):
    path = path or PLACE_FILE
    with NamedTemporaryFile(mode='w', encoding='utf-8', dir=path.parent, delete=False) as handle:
        temporary = Path(handle.name)
        try:
            json.dump(asdict(place), handle, ensure_ascii=False)
            handle.close()
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)


def geocoding_rows(query):
    query = query.strip()
    if not 2 <= len(query) <= 100 or not query.isprintable():
        raise ValueError('Введите название населённого пункта от 2 до 100 символов.')
    with httpx.Client(timeout=5, trust_env=False) as client:
        response = client.get(GEOCODING, params={'name': query, 'count': 8, 'language': 'ru'})
        response.raise_for_status()
    return response.json().get('results', [])


def place_from_row(row):
    label = ', '.join(dict.fromkeys(row[key] for key in ('name', 'admin2', 'admin1', 'country') if row.get(key)))
    return Place(label, row['latitude'], row['longitude'])


def find_places(query):
    return [place_from_row(row) for row in geocoding_rows(query)]


@dataclass(frozen=True)
class WeatherRequest:
    period: str = 'now'
    location: str = ''


WEATHER_PERIOD = r'сейчас|сегодня|завтра'
WEATHER_QUESTION = re.compile(
    r'(?:(?:скажи|расскажи|сообщи|подскажи|дай) (?:мне )?)?'
    r'(?:(?:какая|какую|какой|сколько) |(?:будет|идет) ли )?'
    r'(?:(?P<early>' + WEATHER_PERIOD + r') )?(?:будет )?(?:у нас |на улице )?'
    r'(?:прогноз погоды|погод[ауеы]|температур[ауые]|градусов|ветер|дождь|снег|осадки)'
    r'(?: воздуха)?(?P<tail>.*)'
)


def requested_weather(text, name=''):
    value = ' '.join(re.findall(r'[а-яa-z0-9]+(?:-[а-яa-z0-9]+)*|,', text.casefold().replace('ё', 'е')))
    value = re.sub(r'\s+,', ',', value)
    if name:
        value = re.sub(r'^' + re.escape(name.casefold().replace('ё', 'е')) + r'(?:,?\s+|$)', '', value)
    value = re.sub(r'^(?:(?:а|ну|пожалуйста),? )+|,? пожалуйста$', '', value)
    match = WEATHER_QUESTION.fullmatch(value)
    if match is None:
        return None
    tail = match['tail'].strip()
    days = re.findall(r'(?<!\S)(?:на )?(' + WEATHER_PERIOD + r')(?!\S)', tail)
    if days:
        tail = re.sub(r'(?<!\S)(?:на )?(?:' + WEATHER_PERIOD + r')(?!\S)', '', tail).strip()
    location = ''
    if tail not in ('', 'у нас', 'на улице'):
        explicit = re.fullmatch(r'(?:в|во|для) (?:городе |поселке |селе )?([а-яa-z0-9]+[\w ,\-]*)', tail)
        if explicit is None:
            return None
        location = explicit[1].strip()
    day = (days[-1] if days else match['early']) or ('сегодня' if value.startswith('будет ли ') else 'сейчас')
    return WeatherRequest({'сейчас': 'now', 'сегодня': 'today', 'завтра': 'tomorrow'}[day], location)


class AmbiguousPlace(ValueError):
    pass


def place_words(text):
    return re.findall(r'[а-яa-z0-9]+', text.casefold().replace('ё', 'е'))


PLACE_CASES = {
    'ий': ('ем', 'ом', 'его'), 'ый': ('ом', 'ого'), 'ой': ('ом', 'ого', 'ой'),
    'ая': ('ой',), 'яя': ('ей',), 'ое': ('ом', 'ого'), 'ее': ('ем', 'его'),
    'ые': ('ых',), 'ие': ('их',), 'а': ('е', 'ы'), 'я': ('е', 'и'),
    'ь': ('и', 'е', 'я'), 'й': ('е', 'я'), 'ы': ('ах',), 'и': ('ях',),
}


def matches_place(spoken, official):
    said, named = place_words(spoken), place_words(official)
    if len(said) != len(named):
        return False
    for word, base in zip(said, named):
        if word == base or word in (base + 'е', base + 'а'):
            continue
        if not any(base.endswith(ending) and word in (base[:-len(ending)] + variant for variant in variants)
                   for ending, variants in PLACE_CASES.items()):
            return False
    return True


def resolve_place(query):
    city, comma, region = query.partition(',')
    if not comma:
        with_region = re.fullmatch(r'(.+?) ([а-я-]+ (?:област[ьи]|кра[йея]|республик[ае]))', city)
        if with_region:
            city, region = with_region.groups()
    region = region.strip()
    # GeoNames searches by prefix. Strip a possible case ending, then verify the
    # complete spoken name against the localized result before selecting it.
    inflected = re.search(r'[а-я]{3,}?(?:ого|его|ом|ем|ой|ей|ах|ях|е|и|ы|а|я)(?![а-я])', city)
    prefix = city[:inflected.end()] if inflected else city
    if inflected:
        prefix = re.sub(r'(?:ого|его|ом|ем|ой|ей|ах|ях|е|и|ы|а|я)$', '', prefix)
    for term in dict.fromkeys((prefix, city)):
        rows = [row for row in geocoding_rows(term)
                if row.get('feature_code', '').startswith('PPL') and matches_place(city, row['name'])
                and (not region or any(matches_place(region, row.get(key) or '') for key in ('admin1', 'country')))]
        if not rows:
            continue
        rows.sort(key=lambda row: (place_words(city) == place_words(row['name']), row.get('population') or 0), reverse=True)
        first = rows[0]
        if len(rows) > 1:
            second = rows[1]
            exact = place_words(city) == place_words(first['name']) != place_words(second['name'])
            population = first.get('population') or 0
            if not exact and (population < 100000 or population < 5 * (second.get('population') or 0)):
                raise AmbiguousPlace
        return place_from_row(first)
    return None


CONDITIONS = {
    0: 'ясно', 1: 'преимущественно ясно', 2: 'переменная облачность', 3: 'пасмурно',
    45: 'туман', 48: 'туман с изморозью', 51: 'слабая морось', 53: 'морось', 55: 'сильная морось',
    56: 'ледяная морось', 57: 'ледяная морось', 61: 'слабый дождь', 63: 'дождь', 65: 'сильный дождь',
    66: 'ледяной дождь', 67: 'ледяной дождь', 71: 'слабый снег', 73: 'снег', 75: 'сильный снег',
    77: 'снежные зёрна', 80: 'небольшой ливень', 81: 'ливень', 82: 'сильный ливень',
    85: 'кратковременный снег', 86: 'сильный кратковременный снег',
    95: 'гроза', 96: 'гроза с градом', 99: 'гроза с градом',
}


def spoken_temperature(value):
    if type(value) not in (int, float) or not math.isfinite(value):
        raise ValueError('Некорректная температура')
    degrees = round(value)
    sign = 'минус ' if degrees < 0 else 'плюс ' if degrees > 0 else ''
    return sign + str(abs(degrees))


def cloud_condition(coverage):
    if not isinstance(coverage, (int, float)):
        return ''
    if coverage < 15:
        return 'ясно'
    if coverage < 40:
        return 'малооблачно'
    if coverage < 80:
        return 'переменная облачность'
    return 'пасмурно'


def describe_conditions(code, coverage):
    condition = CONDITIONS.get(code, '')
    clouds = cloud_condition(coverage)
    if not condition or code in (0, 1, 2, 3):
        return condition or clouds
    return ', '.join(filter(None, (clouds, condition)))


def quantity_unit(value, singular, few, many):
    value = abs(value)
    if value % 10 == 1 and value % 100 != 11:
        return singular
    if 2 <= value % 10 <= 4 and not 12 <= value % 100 <= 14:
        return few
    return many


def wind_speed(value):
    rounded = round(value, 1)
    if rounded.is_integer():
        rounded = int(rounded)
        unit = quantity_unit(rounded, 'метр', 'метра', 'метров')
    else:
        unit = 'метра'
    return f'{rounded} {unit} в секунду'


def wind_sentence(speed, gust, *, maximum=False):
    if type(speed) not in (int, float) or not math.isfinite(speed) or speed < 0:
        return ''
    if speed == 0:
        return 'Штиль.'
    prefix = 'Максимальный ветер' if maximum else 'Ветер'
    result = f'{prefix} {wind_speed(float(speed))}'
    if type(gust) in (int, float) and math.isfinite(gust) and gust >= speed + 1:
        result += f', порывы {wind_speed(float(gust))}'
    return result + '.'


def forecast_summary(forecast, period):
    if period == 'now':
        row = forecast['current']
        condition = describe_conditions(row.get('weather_code'), row.get('cloud_cover'))
        weather = f'Сейчас {condition}.' if condition else ''
        if row.get('precipitation') == 0 and row.get('weather_code') in (0, 1, 2, 3, 45, 48):
            weather += ' Без осадков.'
        degrees = row['temperature_2m']
        spoken = spoken_temperature(degrees)
        unit = quantity_unit(round(degrees), 'градус', 'градуса', 'градусов')
        temperature = f'Температура {spoken} {unit} по Цельсию.'
        wind = wind_sentence(row.get('wind_speed_10m'), row.get('wind_gusts_10m'))
    else:
        day = int(period == 'tomorrow')
        row = {key: values[day] for key, values in forecast['daily'].items()}
        condition = describe_conditions(row.get('weather_code'), row.get('cloud_cover_mean'))
        when = 'Завтра' if day else 'Сегодня'
        weather = f'{when} {condition}.' if condition else when + '.'
        low = spoken_temperature(row['temperature_2m_min'])
        high = spoken_temperature(row['temperature_2m_max'])
        temperature = f'Температура от {low} до {high} градусов по Цельсию.'
        chance = row.get('precipitation_probability_max')
        if type(chance) in (int, float) and 0 <= chance <= 100:
            weather += f' Вероятность осадков до {round(chance)} процентов.' if round(chance) else ' Осадки маловероятны.'
        wind = wind_sentence(row.get('wind_speed_10m_max'), row.get('wind_gusts_10m_max'), maximum=True)
    return ' '.join(part for part in (weather.strip(), temperature, wind) if part)


class Weather:
    def __init__(self):
        self.cached = None

    def forecast(self, place):
        now = monotonic()
        if self.cached and self.cached[:1] == (place,) and now < self.cached[1]:
            return self.cached[2]
        with httpx.Client(timeout=5, trust_env=False) as client:
            response = client.get(FORECAST, params={
                'latitude': place.latitude, 'longitude': place.longitude, 'timezone': 'auto',
                'forecast_days': 2, 'wind_speed_unit': 'ms',
                'current': 'temperature_2m,weather_code,cloud_cover,precipitation,wind_speed_10m,wind_gusts_10m',
                'daily': ('temperature_2m_min,temperature_2m_max,weather_code,cloud_cover_mean,'
                          'precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max'),
            })
            response.raise_for_status()
        forecast = response.json()
        self.cached = (place, now + 180, forecast)
        return forecast

    def spoken(self, request):
        try:
            place = resolve_place(request.location) if request.location else load_place()
            if place is None:
                if request.location:
                    return 'Не удалось найти этот населённый пункт. Назови город и при необходимости регион.'
                return 'Сначала выбери город или населённый пункт в настройках погоды.'
            forecast = self.forecast(place)
            label = place.label.partition(',')[0]
            return f'{label}. {forecast_summary(forecast, request.period)}'
        except AmbiguousPlace:
            return 'Есть несколько городов с таким названием. Уточни регион.'
        except (OSError, httpx.HTTPError, ValueError, TypeError, KeyError, IndexError):
            return 'Сейчас не удалось получить погоду. Попробуй немного позже.'
