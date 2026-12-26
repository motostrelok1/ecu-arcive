"""Личная музыка через интерфейс официального JS SDK Mail.ru; без cookies."""
import base64
import os
from dataclasses import dataclass, field
import hashlib
import json
from pathlib import Path
import re
import time
import threading
from urllib.parse import urlsplit

import requests

from server.music import MusicProviderError
from server.radio import RadioSession, Station
from server.secret_store import _crypt

class MusicAuthorizationError(MusicProviderError):
    pass


class MusicNotFound(MusicProviderError):
    pass


class MusicClarification(MusicProviderError):
    def __init__(self,candidates):
        super().__init__('Нужно уточнить личную запись')
        self.candidates=tuple(candidates[:3])


STORE = Path(__file__).resolve().parent/'mailru.credentials.local.json'


def flag(value):
    return value not in (False, None, 0, '0', '', 'false', 'False', 'N')


def validate_music_url(url):
    import ipaddress
    import socket
    parsed = urlsplit(url)
    if (parsed.scheme != 'https' or parsed.hostname != 'moosic.my.mail.ru'
            or parsed.username or parsed.password or parsed.port not in (None, 443)
            or '\r' in url or '\n' in url):
        raise MusicProviderError('Недопустимый адрес музыкального потока')
    rows = socket.getaddrinfo(parsed.hostname, 443, type=socket.SOCK_STREAM)
    if not rows or any(not ipaddress.ip_address(row[4][0]).is_global for row in rows):
        raise MusicProviderError('Музыкальный адрес недоступен')


@dataclass(frozen=True)
class MailruTrack:
    id: str
    title: str
    artist: str
    url: str
    duration: int


@dataclass(frozen=True)
class MusicRequest:
    track: MailruTrack
    start_seconds: float = 0
    autoplay: bool = False
    catalog: 'MailruMusic | None' = field(default=None,compare=False,repr=False)


MAX_COLLECTION_PAGES=100
_COLLECTION_CACHE={}
_COLLECTION_CACHE_LOCK=threading.Lock()
_REFRESH_LOCK=threading.Lock()
_CATALOG_LOADING=set()
CATALOG_MAX_AGE=30*86400


class MailruMusic:
    def __init__(self, path=STORE,cache_ttl=0):
        self.path = Path(path)
        self.cache_ttl=min(300,max(0,cache_ttl))
        self._page_cache={}
        self._page_lock=threading.Lock()
        self._page_request_lock=threading.Lock()

    def _live_page(self,offset,data):
        if not self.cache_ttl:
            return self.call('audio.get',uid=data['x_mailru_vid'],mid='',offset=offset,limit=100)
        key=self._cache_key(self.path,data)
        def cached():
            with self._page_lock:
                value=self._page_cache.get(offset)
                return value[2] if value and value[0]==key and time.monotonic()-value[1]<self.cache_ttl else None
        rows=cached()
        if rows is not None:return rows
        # Ready pages must remain readable while another page is loading.
        with self._page_request_lock:
            rows=cached()
            if rows is not None:return rows
            rows=self.call('audio.get',uid=data['x_mailru_vid'],mid='',offset=offset,limit=100)
            if not isinstance(rows,list) or any(not isinstance(row,dict) or not row.get('mid') for row in rows):
                raise MusicProviderError('Некорректный ответ коллекции')
            latest=self._load()
            if latest['x_mailru_vid']!=data['x_mailru_vid']:
                raise MusicAuthorizationError('Аккаунт Mail.ru изменён. Повторите команду.')
            with self._page_lock:
                self._page_cache[offset]=(self._cache_key(self.path,latest),time.monotonic(),rows)
            return rows

    @property
    def catalog_path(self):
        return self.path.with_name(self.path.stem+'.catalog.local.json')

    @staticmethod
    def _cache_key(path,data):
        return (str(path.resolve()),str(data['x_mailru_vid']),hashlib.sha256(str(data.get('ticket') or data.get('access_token','')).encode()).digest())

    def _save_catalog(self,rows,locations,data):
        if not self.cache_ttl:return
        # Только личный каталог, зашифрованный DPAPI; звук не сохраняется.
        # Ссылки из этого снимка никогда не используются без проверки Mail.ru.
        try:
            if self._load()['x_mailru_vid']!=data['x_mailru_vid']:return
            value={'version':1,'uid':data['x_mailru_vid'],'saved_at':time.time(),
                   'rows':rows,'locations':locations}
            encoded=base64.b64encode(_crypt(json.dumps(value).encode())).decode()
            temp=self.catalog_path.with_name(self.catalog_path.name+f'.{os.getpid()}.{threading.get_ident()}.tmp')
            try:
                temp.write_text(json.dumps({'format':'windows-dpapi-user-v1','encrypted':encoded}),encoding='utf-8')
                os.replace(temp,self.catalog_path)
            finally:temp.unlink(missing_ok=True)
        except Exception:
            # Недоступный диск не должен останавливать музыку.
            pass

    def _catalog(self,data):
        if not self.cache_ttl:return None
        try:
            if self.catalog_path.stat().st_size>8_000_000:return None
            record=json.loads(self.catalog_path.read_text(encoding='utf-8'))
            if record.get('format')!='windows-dpapi-user-v1':return None
            value=json.loads(_crypt(base64.b64decode(record['encrypted'],validate=True),decrypt=True))
            if (value.get('version')!=1 or value.get('uid')!=data['x_mailru_vid']
                or not 0<=time.time()-value['saved_at']<CATALOG_MAX_AGE
                or not isinstance(value.get('rows'),list) or len(value['rows'])>10000
                or not isinstance(value.get('locations'),dict)):return None
            if any(not isinstance(row,dict) or not row.get('mid') for row in value['rows']):return None
            return value
        except Exception:return None

    def _selection(self):
        if not self.cache_ttl:return self.collection(),None
        data=self._load()
        # Keep the complete live list on this player, as in the original player.
        # The shared cache expiring must not add provider calls to every Next.
        if hasattr(self,'_collection_cache') and getattr(self,'_collection_owner',None)==data['x_mailru_vid']:
            return self._collection_cache,None
        with _COLLECTION_CACHE_LOCK:
            cached=_COLLECTION_CACHE.get(self._cache_key(self.path,data))
            if cached and time.monotonic()-cached[0]<self.cache_ttl:
                self._collection_cache=list(cached[1]);self._collection_owner=data['x_mailru_vid']
                self._collection_at=cached[0];self._collection_identity=self._cache_key(self.path,data)
                return self._collection_cache,None
        catalog=self._catalog(data)
        if catalog:return catalog['rows'],catalog
        return self.collection(),None

    def _resolve_catalog_track(self,track,catalog):
        if catalog is None:return track
        data=self._load()
        if data['x_mailru_vid']!=catalog['uid']:
            raise MusicAuthorizationError('Аккаунт Mail.ru изменён. Повторите команду.')
        key=self._cache_key(self.path,data)
        with self._page_lock:
            ready=[value[2] for value in self._page_cache.values()
                   if value[0]==key and time.monotonic()-value[1]<self.cache_ttl]
        # A fresh page can contain a neighbouring song at a different position
        # than the saved index. Use those live rows before its old offset.
        for rows in ready:
            for row in rows:
                fresh=self._track(row)
                if fresh and fresh.id==track.id:
                    self._finish_catalog_in_background()
                    return fresh
        offset=catalog['locations'].get(track.id)
        if type(offset) is int and offset%100==0 and 0<=offset<10000:
            rows=self._live_page(offset,data)
            for row in rows:
                fresh=self._track(row)
                if fresh and fresh.id==track.id:
                    # The old experiment stopped here: later Next reloaded this
                    # same page and the complete RAM list was never populated.
                    self._finish_catalog_in_background()
                    return fresh
        # Позиция могла сдвинуться после добавления/удаления песен.
        for row in self.collection():
            fresh=self._track(row)
            if fresh and fresh.id==track.id:return fresh
        raise MusicNotFound('Личная запись больше не доступна')

    def _finish_catalog_in_background(self):
        key=self._cache_key(self.path,self._load())
        with _COLLECTION_CACHE_LOCK:
            if key in _CATALOG_LOADING:return
            _CATALOG_LOADING.add(key)
        def finish():
            try:self.collection()
            except Exception:pass
            finally:
                with _COLLECTION_CACHE_LOCK:_CATALOG_LOADING.discard(key)
        self._catalog_worker=threading.Thread(target=finish,name='mailru-catalog',daemon=True)
        self._catalog_worker.start()

    def _load(self):
        try:
            record = json.loads(self.path.read_text(encoding='utf-8'))
            if record.get('format') != 'windows-dpapi-user-v1':
                raise ValueError
            data = json.loads(_crypt(base64.b64decode(record['encrypted']), decrypt=True))
            if data.get('broker') is True:
                from server.mailru_broker import session_fields
                session_fields({'ticket':data.get('ticket'),'uid':data.get('x_mailru_vid')})
            elif not all(data.get(k) for k in ['client_id', 'client_private_key', 'access_token', 'x_mailru_vid']):
                raise ValueError
            return data
        except Exception:
            raise MusicProviderError('Подключение Mail.ru не настроено') from None

    def _refresh_session(self,previous):
        with _REFRESH_LOCK:
            data=self._load()
            if data['access_token']!=previous['access_token']:return data
            if not data.get('refresh_token') or not data.get('client_secret'):
                raise MusicAuthorizationError('Нужно повторно подключить Mail.ru')
            try:
                response=requests.post('https://appsmail.ru/oauth/token',data={
                    'grant_type':'refresh_token','client_id':data['client_id'],
                    'client_secret':data['client_secret'],'refresh_token':data['refresh_token']},
                    timeout=15,allow_redirects=False)
                response.raise_for_status()
                if len(response.content)>65536:raise ValueError('Invalid refresh response')
                token=response.json()
                if not token.get('access_token') or token.get('error'):raise ValueError('Refresh rejected')
                if token.get('x_mailru_vid') and str(token['x_mailru_vid'])!=str(data['x_mailru_vid']):raise ValueError('Account changed')
                updated=dict(data)
                for key in ('access_token','refresh_token','expires_in','token_type','x_mailru_vid'):
                    if token.get(key) is not None:updated[key]=token[key]
                updated['obtained_at']=int(time.time())
                encoded=base64.b64encode(_crypt(json.dumps(updated).encode())).decode()
                temp=self.path.with_name(self.path.name+'.refresh.tmp')
                temp.write_text(json.dumps({'format':'windows-dpapi-user-v1','encrypted':encoded}),encoding='utf-8')
                os.replace(temp,self.path)
                if hasattr(self,'_collection_cache'):del self._collection_cache
                return updated
            except MusicProviderError:raise
            except Exception:raise MusicAuthorizationError('Не удалось продлить подключение Mail.ru') from None

    def call(self,method,**extra):return self._call(method,extra,False)

    def _call(self,method,extra,refreshed):
        if method != 'audio.get':raise MusicProviderError('Метод не разрешён')
        data=self._load()
        if data.get('broker') is True:
            return self._call_broker(data,extra)
        obtained=data.get('obtained_at');lifetime=data.get('expires_in')
        if (not refreshed and type(obtained) in (int,float) and type(lifetime) in (int,float)
            and lifetime>0 and time.time()>=obtained+lifetime-60):
            data=self._refresh_session(data);refreshed=True
        params = {'app_id': data['client_id'], 'method': method,
                  'cb': 'ecumotorsMusic', 'session_key': data['access_token'],
                  **{k:str(v) for k,v in extra.items()}}
        canonical = ''.join(k+'='+params[k] for k in sorted(params))
        params['sig'] = hashlib.md5((str(data['x_mailru_vid'])+canonical+data['client_private_key']).encode()).hexdigest()
        try:
            with requests.get('https://www.appsmail.ru/platform/japi', params=params,
                              headers={'Referer': 'https://ai.ecumotors.ru/'},
                              timeout=15, stream=True, allow_redirects=False) as response:
                response.raise_for_status()
                chunks = bytearray()
                for block in response.iter_content(16384):
                    chunks.extend(block)
                    if len(chunks) > 2_000_000:
                        raise ValueError
            text = bytes(chunks).decode('utf-8').strip()
            if text.startswith('ecumotorsMusic('):
                text = text[len('ecumotorsMusic('):].rstrip(';').rstrip(')').strip()
            result = json.loads(text)
            if isinstance(result, dict) and result.get('error'):
                code = result['error'].get('error_code')
                if code==102 and not refreshed:
                    self._refresh_session(data)
                    return self._call(method,extra,True)
                if code==102:raise MusicAuthorizationError('Нужно повторно подключить Mail.ru')
                raise MusicProviderError('Mail.ru отклонил запрос, код '+str(code if type(code) is int else 'unknown'))
            return result
        except MusicProviderError:
            raise
        except Exception:
            raise MusicProviderError('Музыкальный сервис недоступен') from None

    def _call_broker(self, data, extra):
        from server.mailru_broker import BrokerAuthorizationError, BrokerError, request, session_fields
        if str(extra.get('uid'))!=data['x_mailru_vid'] or extra.get('mid') not in ('',None):
            raise MusicProviderError('Разрешена только личная коллекция Mail.ru')
        try:
            with _REFRESH_LOCK:
                latest=self._load()
                if latest.get('broker') is not True or latest['x_mailru_vid']!=data['x_mailru_vid']:
                    raise MusicAuthorizationError('Аккаунт Mail.ru изменён. Повторите команду.')
                result=request('collection',ticket=latest['ticket'],offset=int(extra.get('offset',0)),
                               limit=int(extra.get('limit',100)))
                if 'ticket' in result:
                    updated=session_fields({'ticket':result['ticket'],'uid':result.get('uid')})
                    if updated['x_mailru_vid']!=latest['x_mailru_vid']:
                        raise MusicAuthorizationError('Аккаунт Mail.ru изменён.')
                    encoded=base64.b64encode(_crypt(json.dumps(updated).encode())).decode()
                    temp=self.path.with_name(self.path.name+'.refresh.tmp')
                    temp.write_text(json.dumps({'format':'windows-dpapi-user-v1','encrypted':encoded}),encoding='utf-8')
                    os.replace(temp,self.path)
                if not isinstance(result.get('rows'),list):
                    raise MusicProviderError('Некорректный ответ коллекции')
                return result['rows']
        except BrokerAuthorizationError as exc:
            raise MusicAuthorizationError(str(exc)) from None
        except BrokerError as exc:
            raise MusicProviderError(str(exc)) from None

    def collection(self):
        if hasattr(self,'_collection_cache'):
            if not self.cache_ttl:return self._collection_cache
            data=self._load()
            if (getattr(self,'_collection_identity',None)==self._cache_key(self.path,data)
                and time.monotonic()-getattr(self,'_collection_at',0)<self.cache_ttl):
                return self._collection_cache
            del self._collection_cache
        data = self._load()
        cache_key=self._cache_key(self.path,data)
        if self.cache_ttl:
            with _COLLECTION_CACHE_LOCK:
                cached=_COLLECTION_CACHE.get(cache_key)
                if cached and time.monotonic()-cached[0]<self.cache_ttl:
                    self._collection_cache=list(cached[1]);self._collection_at=cached[0]
                    self._collection_identity=cache_key
                    self._collection_owner=data['x_mailru_vid']
                    return self._collection_cache
        page_size=100;rows=[];seen=set();pages=set();locations={}
        for page in range(MAX_COLLECTION_PAGES):
            result=self._live_page(page*page_size,data)
            if not isinstance(result,list) or any(not isinstance(row,dict) or not row.get('mid') for row in result):
                raise MusicProviderError('Некорректный ответ коллекции')
            if not result:
                if self._load()['x_mailru_vid']!=data['x_mailru_vid']:
                    raise MusicAuthorizationError('Аккаунт Mail.ru изменён. Повторите команду.')
                self._collection_cache=rows
                self._collection_at=time.monotonic()
                self._collection_identity=self._cache_key(self.path,self._load())
                self._collection_owner=data['x_mailru_vid']
                self._save_catalog(rows,locations,data)
                if self.cache_ttl:
                    with _COLLECTION_CACHE_LOCK:
                        if len(_COLLECTION_CACHE)>=2:_COLLECTION_CACHE.pop(next(iter(_COLLECTION_CACHE)))
                        _COLLECTION_CACHE[self._cache_key(self.path,self._load())]=(time.monotonic(),tuple(rows))
                return rows
            fingerprint=tuple(str(row['mid']) for row in result)
            if fingerprint in pages:raise MusicProviderError('Mail.ru повторил страницу коллекции; полный список не подтверждён')
            pages.add(fingerprint)
            for row in result:
                key=str(row['mid'])
                if key not in seen:seen.add(key);rows.append(row);locations[key]=page*page_size
            # API фильтрует часть позиций: короткая страница НЕ означает конец.
            # Offset относится к исходным позициям, а не к len(result).
        raise MusicProviderError('Слишком большая коллекция; полный список не подтверждён')

    def refresh_collection(self):
        if hasattr(self,'_collection_cache'):del self._collection_cache
        with self._page_lock:self._page_cache.clear()
        key=self._cache_key(self.path,self._load())
        with _COLLECTION_CACHE_LOCK:_COLLECTION_CACHE.pop(key,None)
        return self.collection()

    @staticmethod
    def _track(row):
        if not isinstance(row, dict) or flag(row.get('is_restricted')) or flag(row.get('is_restricted_manual')):
            return None
        url = row.get('link')
        if not isinstance(url, str):
            return None
        if url.startswith('//'):
            url = 'https:'+url
        if urlsplit(url).scheme != 'https' or urlsplit(url).hostname != 'moosic.my.mail.ru':
            return None
        try:
            duration = int(row.get('duration', 0))
        except (ValueError, TypeError):
            duration = 0
        return MailruTrack(str(row.get('mid', '')), str(row.get('title', ''))[:160],
                           str(row.get('artist', ''))[:160], url, duration)

    @staticmethod
    def _name(value):
        import html,unicodedata
        text=unicodedata.normalize('NFKC',html.unescape(str(value))).casefold().replace('ё','е').replace('’',"'")
        return ''.join(re.findall(r'[\w]+',text))

    @classmethod
    def _same_recording(cls,left,right):
        if left.id and left.id==right.id:return True
        return (cls._name(left.title)==cls._name(right.title)
                and cls._name(left.artist)==cls._name(right.artist)
                and left.duration>0 and right.duration>0
                and abs(left.duration-right.duration)<=2)

    @staticmethod
    def _matches(track,query):
        from server.music_phonetics import variants
        def words(value):return re.findall(r"[\w]+(?:'[\w]+)?",value.casefold().replace('ё','е').replace('’',"'"))
        wanted=words(query);name=words(track.artist+' '+track.title)
        if wanted and all(word in name for word in wanted):return True
        sought=set(variants(query))
        titles=set(variants(track.title));artists=set(variants(track.artist))
        # Русские падежные окончания относятся к исполнителю, не к названию песни.
        for artist in tuple(artists):
            if len(artist)>=5 and artist.endswith(('а','я')):
                stem=artist[:-1]
                artists.update(stem+ending for ending in ('ы','и','е','у','ю','ой','ей'))
        if sought.intersection(titles|artists|{t+a for t in titles for a in artists}|{a+t for t in titles for a in artists}):return True
        # Только целые слова/их соединения: «юси» == «You see», но не часть Lucy.
        for phrase in (track.title,track.artist,track.title+' '+track.artist,track.artist+' '+track.title):
            tokens=words(phrase)[:30]
            for i in range(len(tokens)):
                for j in range(i+1,len(tokens)+1):
                    if sought.intersection(variants(' '.join(tokens[i:j]))):return True
        return False

    @staticmethod
    def _sound(value):
        from server.music_phonetics import variants
        values=variants(value)
        return values[0] if values else ''

    @classmethod
    def _rank(cls,tracks,query):
        from difflib import SequenceMatcher
        from server.music_phonetics import variants
        wanted=variants(query)
        if not wanted or max(map(len,wanted))<5:return []
        scored=[]
        for track in tracks:
            names=(track.title+' '+track.artist,track.artist+' '+track.title,track.title)
            candidates=set(s for name in names for s in variants(name))
            score=max(SequenceMatcher(None,w,c).ratio() for w in wanted for c in candidates)
            if score>=.70:scored.append((score,track))
        scored.sort(key=lambda pair:pair[0],reverse=True)
        return scored

    @classmethod
    def _unique_recordings(cls,tracks):
        result=[]
        for track in tracks:
            if not any(cls._same_recording(track,t) for t in result):result.append(track)
        return result

    def adjacent(self,track_id,direction):
        if type(direction) is not int or direction not in (-1,1):raise ValueError('Invalid track direction')
        tracks=[];seen=set()
        rows,catalog=self._selection()
        for row in rows:
            track=self._track(row)
            if track and track.id and track.id not in seen:
                tracks.append(track);seen.add(track.id)
        for index,track in enumerate(tracks):
            if track.id==track_id:
                for distance in range(1,len(tracks)):
                    candidate=tracks[(index+direction*distance)%len(tracks)]
                    if not self._same_recording(track,candidate):return self._resolve_catalog_track(candidate,catalog)
                raise MusicNotFound('В личной музыке нет другой доступной песни')
        raise MusicNotFound('Текущая песня больше не доступна в личной коллекции')

    def confirm(self,track_id):
        # Подтверждение заново сверяет доступность записи в собственной коллекции.
        rows,catalog=self._selection()
        for row in rows:
            track=self._track(row)
            if track and track.id==track_id:return self._resolve_catalog_track(track,catalog)
        raise MusicNotFound('Личная запись больше не доступна')

    def choose(self, query=''):
        if self.cache_ttl and not query.strip():
            data=self._load()
            if hasattr(self,'_collection_cache') and getattr(self,'_collection_owner',None)==data['x_mailru_vid']:
                return self._choose_rows(query,self._collection_cache)
            with _COLLECTION_CACHE_LOCK:
                cached=_COLLECTION_CACHE.get(self._cache_key(self.path,data))
            if not cached or time.monotonic()-cached[0]>=self.cache_ttl:
                catalog=self._catalog(data)
                if catalog:
                    return self._resolve_catalog_track(self._choose_rows(query,catalog['rows']),catalog)
                # Для начала личного плейлиста не нужен полный обход каталога.
                pages=set()
                for page in range(MAX_COLLECTION_PAGES):
                    rows=self._live_page(page*100,data)
                    if not isinstance(rows,list) or any(not isinstance(r,dict) or not r.get('mid') for r in rows):
                        raise MusicProviderError('Некорректный ответ коллекции')
                    if not rows:break
                    fingerprint=tuple(str(r['mid']) for r in rows)
                    if fingerprint in pages:raise MusicProviderError('Mail.ru повторил страницу коллекции')
                    pages.add(fingerprint)
                    for row in rows:
                        track=self._track(row)
                        if track:
                            self._finish_catalog_in_background()
                            return track
                raise MusicNotFound('В личной коллекции Mail.ru нет доступной записи')
        rows,catalog=self._selection()
        try:track=self._choose_rows(query,rows)
        except MusicNotFound:
            if catalog is None:raise
            # Новая песня могла появиться после сохранения списка.
            track=self._choose_rows(query,self.collection());catalog=None
        return self._resolve_catalog_track(track,catalog)

    def _choose_rows(self,query,rows):
        if not query.strip():
            for row in rows:
                track=self._track(row)
                if track:return track
        else:
            own=self._unique_recordings([t for row in rows if (t:=self._track(row))])
            exact=[t for t in own if self._matches(t,query)]
            if len(exact)==1:return exact[0]
            if len(exact)>1:raise MusicClarification(exact)
            ranked=self._rank(own,query)
            if ranked:
                # Небольшая ошибка в длинном имени допустима только при явном отрыве.
                first,track=ranked[0];second=ranked[1][0] if len(ranked)>1 else 0
                if len(self._sound(query))>=8 and first>=.95 and first-second>=.15:return track
                raise MusicClarification([t for score,t in ranked if score>=first-.12])
        raise MusicNotFound('В личной коллекции Mail.ru нет подходящей доступной записи')


class MailruSession(RadioSession):
    def __init__(self, track, start_seconds=0):
        # Один трек; тот же bounded PCM тракт и прерывание, что у радио.
        self.track = track
        super().__init__(Station('mailru', 'Личная музыка Mail.ru', track.url, ''),
                         max_seconds=min(max(track.duration-start_seconds, 1), 1800) if track.duration else 600,
                         start_seconds=start_seconds)

    def validate_source(self):
        validate_music_url(self.track.url)
