import time
"""Радиоплеер с ограниченной PCM-очередью, без файлов эфира."""
from dataclasses import dataclass
import ipaddress
import os
from pathlib import Path
import queue
import re
import shutil
import socket
import subprocess
import threading

import httpx

PROJECT_ROOT=Path(__file__).resolve().parent.parent

@dataclass(frozen=True)
class Station:
    id: str
    name: str
    url: str
    format: str='mp3'

STATIONS={
    'rusradio':Station('rusradio','Русское Радио','https://rusradio.hostingradio.ru/rusradio128.mp3'),
    'record':Station('record','Радио Рекорд','https://radiorecord.hostingradio.ru/rr_main96.aacp','aac'),
}

@dataclass(frozen=True)
class RadioStopRequest:
    message: str = 'Радио выключено.'

def radio_stop_requested(text,assistant_name=''):
    normalized=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яё]+',assistant_name.casefold().replace('ё','е')))
    if name and normalized.startswith(name+' '):normalized=normalized[len(name)+1:]
    normalized=re.sub(r'^пожалуйста | пожалуйста$','',normalized)
    if normalized in {'без музыки','музыку не надо','музыку больше не надо','музыки не надо','не надо музыки','не надо музыку','хватит музыки'}:
        return True
    return bool(re.fullmatch(r'(?:выключи|выключить|отключи|отключить|останови|остановить|прекрати|не включай|не надо включать|перестань играть) (?:пожалуйста )?(?:русское радио|[а-яё]*радио(?: [а-яё ]{1,80})?|(?:мою )?музыку|песню|трек)',normalized))

@dataclass(frozen=True)
class RadioRequest:
    station: Station
    step: int = 0


@dataclass(frozen=True)
class RadioStepRequest:
    direction: int


def radio_step_requested(text,assistant_name='',allow_short=False):
    value=' '.join(re.findall(r'[а-яёa-z0-9]+',text.casefold()))
    if assistant_name:
        value=value.removeprefix(assistant_name.casefold()+' ')
    value=value.removeprefix('пожалуйста ').removesuffix(' пожалуйста')
    value=re.sub(r'^(?:включи|поставь|переключи)(?: мне)? (?:на )?', '',value)
    noun=r'(?:радио|(?:радио)?станци[яю]|(?:радио)?канал)'
    direction=r'(?:следующ(?:ая|ую|ий|ее|ие)|предыдущ(?:ая|ую|ий|ее|ие)|прошл(?:ая|ую|ый|ое))'
    if re.fullmatch(direction+' '+noun,value):
        value=value.split()[0]
    elif re.fullmatch(noun+' '+direction,value):
        value=value.split()[1]
    elif not allow_short or not re.fullmatch(direction,value):
        return None
    return 1 if value.startswith('следующ') else -1


class RadioResumeRequest:
    pass


def radio_resume_requested(text,assistant_name='',allow_short=False):
    value=' '.join(re.findall(r'[а-яё]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яё]+',assistant_name.casefold().replace('ё','е')))
    if name:
        value=re.sub(r'^'+re.escape(name)+r' | '+re.escape(name)+r'$','',value)
    value=re.sub(r'^(?:(?:давай|теперь|пожалуйста) )+| пожалуйста$','',value)
    verb=r'(?:продолжи|продолжу|продолжай|продолжить|возобнови|возобновить|верни)'
    return bool(re.fullmatch(verb+r' (?:радио|эфир)',value) or (allow_short and re.fullmatch(verb,value)))

def requested_station(text,assistant_name=''):
    normalized=' '.join(re.findall(r'[а-яёa-z0-9]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яёa-z0-9]+',assistant_name.casefold().replace('ё','е')))
    if name and normalized.startswith(name+' '):normalized=normalized[len(name)+1:]
    if re.search(r'\b(?:песню|трек|музыку|композицию)\b',normalized):return None
    if not re.match(r'^(?:включи|включить|поставь|запусти)\b',normalized):return None
    query=station_query(normalized)
    if query in {'радио','радиостанцию','русское радио','радио русское'}:return STATIONS['rusradio']
    if query in {'рекорд','радио рекорд','рекорд радио'}:return STATIONS['record']
    if re.search(r'\b(?:[а-я]*радио|радиостанци[юя]|фм|fm)\b',normalized):return False
    if query in {'европа плюс','маяк','шансон','монте карло','говорит москва','dfm','ди фм'}:return False
    return None

def station_query(text,assistant_name=''):
    value=' '.join(re.findall(r'[а-яёa-z0-9]+',text.casefold().replace('ё','е')))
    name=' '.join(re.findall(r'[а-яёa-z0-9]+',assistant_name.casefold().replace('ё','е')))
    if name and value.startswith(name+' '):value=value[len(name)+1:]
    value=re.sub(r'^(?:включи|включить|поставь|запусти)(?: мне)? (?:пожалуйста )?','',value)
    value=re.sub(r' пожалуйста$','',value).removeprefix('радиостанцию ')
    return re.sub(r'\bевропу плюс\b','европа плюс',value)


def ffmpeg_path():
    configured=os.environ.get('ECUMOTORS_FFMPEG')
    if configured:
        path=Path(configured)
        if not path.is_file():raise RuntimeError('FFmpeg missing')
        return str(path)
    portable=PROJECT_ROOT/'.tools/ffmpeg'/('ffmpeg.exe' if os.name=='nt' else 'ffmpeg')
    if portable.is_file():return str(portable)
    # Совместимость с установленным декодером текущего рабочего макета.
    legacy=Path('E:/AI/ECUMOTORS-AI-build/tools/ffmpeg/ffmpeg.exe')
    if os.name=='nt' and legacy.is_file():return str(legacy)
    found=shutil.which('ffmpeg')
    if found:return found
    raise RuntimeError('FFmpeg missing')

def validate_stream_url(value):
    from urllib.parse import urlsplit
    url=urlsplit(value)
    if (url.scheme not in {'https','http'} or not url.hostname or url.username or url.password
        or (url.port is not None and url.port not in (80,443) and url.port<1024)
        or '\r' in value or '\n' in value):raise ValueError('Invalid station URL')
    addresses=socket.getaddrinfo(url.hostname,url.port or (443 if url.scheme=='https' else 80),type=socket.SOCK_STREAM)
    if not addresses or any(not ipaddress.ip_address(row[4][0]).is_global for row in addresses):raise ValueError('Radio address must be public')


def validate_station(station):
    if station.id not in STATIONS or station!=STATIONS[station.id]:
        from server.radio_directory import registered
        if not registered(station):raise ValueError('Unknown station')
    validate_stream_url(station.url)


def playback_resume_position(session,at):
    custom=getattr(session,'resume_position',None)
    if callable(custom):return custom(at)
    """Окончание передачи PCM не означает, что динамик закончил играть."""
    started=getattr(session,'started_at',0)
    offset=getattr(session,'start_seconds',0)
    sent=getattr(session,'played_bytes',0)/32000
    limit=getattr(session,'max_bytes',0)/32000
    if not limit and hasattr(session,'track'):limit=max(0,session.track.duration-offset)
    if started and limit:
        if getattr(session,'completed',False):limit=min(limit,sent)
        elapsed=max(0,at-started)
        if elapsed>=limit:return None
        return offset+min(sent,elapsed)
    if not getattr(session,'completed',False) and at-getattr(session,'closed_at',at)<30:
        return offset+sent
    return None


class RadioSession:
    def __init__(self,station,max_seconds=1800,start_seconds=0):
        self.station=station;self.max_bytes=int(max_seconds)*32000
        self.stop=threading.Event();self.blocks=queue.Queue(maxsize=64)
        self.client=self.response=self.process=None;self.threads=[]
        self.first=None;self._close_lock=threading.Lock()
        self.start_seconds=max(0,min(float(start_seconds),1800));self.played_bytes=0
        self.buffer_waits=0;self.maximum_wait_ms=0;self.completed=False;self.closed_at=0;self.started_at=0

    def validate_source(self):
        validate_station(self.station)

    def _enqueue(self,block):
        while not self.stop.is_set():
            try:self.blocks.put(block,timeout=.2);return
            except queue.Full:pass

    def _feed(self):
        try:
            for block in self.response.iter_bytes(4096):
                if self.stop.is_set():break
                self.process.stdin.write(block);self.process.stdin.flush()
        except Exception:pass
        finally:
            try:self.process.stdin.close()
            except (OSError,ValueError,AttributeError):pass

    def _read(self):
        try:
            while not self.stop.is_set():
                block=self.process.stdout.read(4096)
                if not block:break
                self._enqueue(block)
        except (OSError,ValueError):pass
        finally:self._enqueue(None)

    def prepare(self):
        try:
            self.validate_source()
            self.client=httpx.Client(timeout=10,trust_env=False,follow_redirects=False,
                                     headers={'User-Agent':'ECUMOTORS-AI/0.1','Icy-MetaData':'0'})
            current_url=self.station.url
            for hop in range(4):
                self.response=self.client.send(self.client.build_request('GET',current_url),stream=True)
                if self.response.status_code not in (301,302,303,307,308):break
                if not self.station.id.startswith('browser:') or hop==3:raise RuntimeError('Unexpected radio redirect')
                from urllib.parse import urljoin
                location=self.response.headers.get('location','');self.response.close()
                current_url=urljoin(current_url,location);validate_stream_url(current_url)
            self.response.raise_for_status()
            if self.response.status_code!=200 or self.response.headers.get('content-type','').split(';')[0] not in {'audio/mpeg','audio/aac','audio/aacp','audio/ogg','application/ogg','audio/flac','audio/x-flac','application/octet-stream'}:
                raise RuntimeError('Unexpected radio response')
            self.process=subprocess.Popen([ffmpeg_path(),'-hide_banner','-loglevel','error','-nostdin',
                '-protocol_whitelist','pipe',*(['-f',self.station.format] if self.station.format else []),'-i','pipe:0',
                *(['-ss',str(self.start_seconds)] if self.start_seconds else []),'-ac','1','-ar','16000','-f','s16le','pipe:1'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,bufsize=0,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
            self.threads=[threading.Thread(target=self._feed,daemon=True),threading.Thread(target=self._read,daemon=True)]
            for thread in self.threads:thread.start()
            initial=[];deadline=time.monotonic()+12
            # Две секунды PCM до старта; память ограничена ~256КБ на сервере.
            while sum(map(len,initial))<65536:
                block=self.blocks.get(timeout=max(.1,deadline-time.monotonic()))
                if block is None:
                    self.blocks.put_nowait(None);break
                initial.append(block)
                if time.monotonic()>=deadline:break
            self.first=b''.join(initial)
            if not self.first:raise RuntimeError('No decoded radio audio')
            return self
        except Exception:
            self.close();raise

    def pcm(self):
        total=0;self.started_at=time.monotonic()
        try:
            block=self.first;self.first=None
            while block and not self.stop.is_set() and total<self.max_bytes:
                block=block[:self.max_bytes-total];total+=len(block)
                self.played_bytes+=len(block)
                # Ограниченные TLS-порции для C3 и параллельной активации.
                for offset in range(0,len(block),1024):yield block[offset:offset+1024]
                began=time.monotonic()
                try:
                    block=self.blocks.get(timeout=12)
                    wait=round((time.monotonic()-began)*1000)
                    self.maximum_wait_ms=max(self.maximum_wait_ms,wait)
                    if wait>40:self.buffer_waits+=1
                except queue.Empty:break
            self.completed=not self.stop.is_set() and (not block or total>=self.max_bytes)
        finally:self.close()

    def close(self):
        with self._close_lock:
            if self.stop.is_set():return
            self.stop.set();self.closed_at=time.monotonic()
            if self.process:
                try:
                    if self.process.poll() is None:
                        self.process.terminate()
                        try:self.process.wait(timeout=2)
                        except subprocess.TimeoutExpired:self.process.kill();self.process.wait(timeout=2)
                finally:
                    for pipe in (self.process.stdin,self.process.stdout):
                        try:pipe.close()
                        except (OSError,ValueError,AttributeError):pass
            if self.response:
                try:self.response.close()
                except Exception:pass
            if self.client:self.client.close()
            for thread in self.threads:
                if thread is not threading.current_thread():thread.join(timeout=1)
