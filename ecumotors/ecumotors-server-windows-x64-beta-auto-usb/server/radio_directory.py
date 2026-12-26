"""Поиск открытых прямых радиопотоков в публичном Radio Browser API."""
from collections import OrderedDict
from dataclasses import dataclass
from functools import lru_cache
import gzip
import json,re,time
from pathlib import Path
from urllib.parse import urlsplit
import httpx
from server.radio import Station

class RadioLookupError(RuntimeError):pass

REGISTERED=OrderedDict()
FALLBACKS={}
MIRRORS=('https://fi1.api.radio-browser.info','https://de1.api.radio-browser.info','https://nl1.api.radio-browser.info')
CODECS={'AUTO':'','MP3':'mp3','AAC':'aac','AAC+':'aac','OGG':'','OPUS':'','FLAC':'','VORBIS':''}
SNAPSHOT=Path(__file__).with_name('radio-catalog.json.gz')
PREFERRED={
    'авто': ('Авторадио', ('https://pub0102.101.ru:8443/stream/air/aac/64/100',)),
    'маяк': ('Радио Маяк', (
        'https://icecast-vgtrk.cdnvideo.ru/mayakfm_mp3_192kbps',
        'https://icecast-vgtrk.cdnvideo.ru/mayakfm_mp3_128kbps')),
}

def urlsplit_safe_https(value):return str(value).startswith('https://')


def key(value):
    value=value.casefold().replace('ё','е').replace('авторадио','авто радио')
    return ''.join(w for w in re.findall(r'[а-яa-z0-9]+',value) if w not in {'радио','radio','fm','фм'})


def register(stations):
    for station in stations:
        REGISTERED[station.id]=(time.monotonic(),station)
        REGISTERED.move_to_end(station.id)
    while len(REGISTERED)>256:
        expired,_=REGISTERED.popitem(last=False);FALLBACKS.pop(expired,None)
    FALLBACKS[stations[0].id]=tuple(stations[:3])
    return stations[0]


def registered(station):
    value=REGISTERED.get(station.id)
    return bool(value and value[1]==station and time.monotonic()-value[0]<86400)


def alternatives(station):return FALLBACKS.get(station.id,(station,))


@dataclass(frozen=True)
class DirectoryEntry:
    station: Station
    location: str


def directory_entry(row):
    if not isinstance(row,dict):
        return None
    label=' '.join(str(row.get('name') or '').split())[:160]
    identifier=str(row.get('stationuuid',''))
    codec=str(row.get('codec','')).upper()
    if not label or not re.fullmatch(r'[0-9a-fA-F-]{36}',identifier):
        return None
    if row.get('hls') not in (0,'0',False,None) or codec not in CODECS:
        return None
    url=str(row.get('url_resolved') or row.get('url') or '')
    try:
        address=urlsplit(url)
        if address.scheme not in {'http','https'} or not address.hostname or address.username or address.password:
            return None
    except ValueError:
        return None
    location=', '.join(dict.fromkeys(str(row.get(field)).strip() for field in ('country','state') if row.get(field)))[:120]
    return DirectoryEntry(Station('browser:'+identifier,label,url,CODECS[codec]),location)


@lru_cache(maxsize=1)
def local_catalog():
    try:
        with gzip.open(SNAPSHOT,'rt',encoding='utf-8') as file:
            return json.load(file)['stations']
    except (OSError,EOFError,ValueError,KeyError):
        return []


def local_matches(rows, name, country=''):
    target=key(name)
    return [row for row in rows
            if (not country or row['countrycode']==country) and (not target or target in key(row['name']))]


def adjacent_stations(current, direction):
    """Соседние станции в порядке списка страны, без повторов одного эфира."""
    from server.radio import STATIONS
    rows=local_catalog()
    country=next((r['countrycode'] for r in rows if 'browser:'+r['stationuuid']==current.id),'RU')
    groups={}
    def identity(station):
        return key(station.name.split('(')[0]) or station.id
    for row in rows:
        if row['countrycode']!=country:
            continue
        entry=directory_entry(row)
        if entry:
            group=groups.setdefault(identity(entry.station),[])
            if all(s.url!=entry.station.url for s in group):
                group.append(entry.station)
    if country=='RU':
        for station in STATIONS.values():
            groups[identity(station)]=[station]
        for label,urls in PREFERRED.values():
            groups[key(label)]=[Station(f'browser:ru-{key(label)}-{i}',label,url,'')
                                for i,url in enumerate(urls)]
    groups[identity(current)]=[current]
    names=list(groups)
    start=names.index(identity(current))
    for offset in range(1,len(names)):
        stations=groups[names[(start+direction*offset)%len(names)]]
        if any(s.url==current.url for s in stations):
            continue
        yield register(stations[:3]) if stations[0].id.startswith('browser:') else stations[0]


class RadioDirectory:
    def request_rows(self, params):
        for mirror in MIRRORS:
            try:
                with httpx.Client(timeout=5,trust_env=True,follow_redirects=False,headers={'User-Agent':'ECUMOTORS-AI/0.1'}) as client:
                    with client.stream('GET',mirror+'/json/stations/search',params=params) as response:
                        response.raise_for_status()
                        body=bytearray()
                        for block in response.iter_bytes():
                            body.extend(block)
                            if len(body)>2_000_000:raise ValueError('Directory response too large')
                rows=json.loads(body)
                if isinstance(rows,list):
                    return rows
            except (httpx.HTTPError,ValueError):
                continue
        raise RadioLookupError('Каталог радиостанций сейчас недоступен')

    def search(self,name):
        local=local_matches(local_catalog(),name)
        if local:
            target=key(name)
            local.sort(key=lambda row:(key(row['name'])!=target, row.get('countrycode')!='RU' and bool(re.search('[а-я]',name))))
            return local[:30]
        for secure_only in (True,False):
            params={'name':name,'hidebroken':'true','limit':30}
            if secure_only:params['is_https']='true'
            rows=self.request_rows(params)
            if rows:return rows
        raise RadioLookupError('Каталог радиостанций сейчас недоступен или станция не найдена')

    def find(self,name):
        from server.radio import validate_stream_url
        query=' '.join(name.split())[:100]
        if not key(query):raise RadioLookupError('Назови радиостанцию')
        target=key(query)
        if target in PREFERRED:
            label,urls=PREFERRED[target]
            stations=[]
            for index,url in enumerate(urls):
                try:validate_stream_url(url)
                except (ValueError,OSError):continue
                stations.append(Station(f'browser:ru-{target}-{index}',label,url,''))
            if stations:return register(stations)
        try:rows=self.search(query)
        except RadioLookupError:
            if not query.startswith('радио '):raise
            rows=self.search(query[6:])
        target=key(query);ranked=[]
        for row in rows:
            entry=directory_entry(row)
            if entry is None:continue
            station=entry.station
            label=station.name
            candidate_key=key(label)
            if target not in candidate_key:continue
            score=100 if candidate_key==target else 30
            score+=100 if row.get('countrycode')=='RU' and re.search('[а-я]',query) else 0
            if any(theme in label.casefold() and theme not in query.casefold() for theme in ('танцы','ностальг','дискотек','романтика','dance','rock','киномузыка')):score-=40
            score+=3 if urlsplit_safe_https(station.url) else 0
            score+=5 if 'москва' in label.casefold() or 'moscow' in label.casefold() else 0
            ranked.append((score,station))
        ranked.sort(key=lambda v:v[0],reverse=True)
        valid=[]
        for score,station in ranked:
            if valid and key(station.name)!=key(valid[0].name):continue
            try:validate_stream_url(station.url)
            except (ValueError,OSError):continue
            if station.url not in {s.url for s in valid}:valid.append(station)
            if len(valid)>=3:break
        if not valid:raise RadioLookupError('Не нашла доступный прямой поток этой станции. Уточни название или город.')
        return register(valid)
