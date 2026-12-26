"""Последовательное воспроизведение личной музыки с отменой и точкой продолжения."""
import logging
import threading
import time

from server.mailru_music import MailruMusic,MailruSession
from server.radio import playback_resume_position


class MusicPlaylistSession:
    def __init__(self,track,start_seconds=0,catalog=None,session_factory=None,pace=True):
        self.catalog=catalog if catalog is not None else MailruMusic(cache_ttl=300)
        self.factory=session_factory or MailruSession
        self.current=self._make(track,start_seconds)
        self.stopped=threading.Event()
        self.guard=threading.Lock()
        self.interrupted_at=0
        self.pending_track=None
        self.ready=None
        self.advance_worker=None
        self.pace=pace

    def _make(self,track,position=0):
        return self.factory(track,start_seconds=position) if position else self.factory(track)

    @property
    def track(self):return self.pending_track or self.current.track

    def __getattr__(self,key):
        # Метрики и позиция относятся к текущей песне, не ко всей очереди.
        return getattr(self.current,key)

    def resume_position(self,at):
        with self.guard:
            if self.pending_track is not None:return 0
            if not getattr(self.current,'started_at',0):return self.current.start_seconds
            return playback_resume_position(self.current,at)

    def prepare(self):
        self.current.prepare()
        return self

    def _prepare_next(self,identity,done,result):
        candidate=None
        try:
            track=self.catalog.adjacent(identity,1)
            if track.id==identity:raise RuntimeError('No other personal track')
            with self.guard:
                if self.stopped.is_set() or self.interrupted_at:return
                self.pending_track=track
            candidate=self._make(track)
            candidate.prepare()
            with self.guard:
                if not self.stopped.is_set() and not self.interrupted_at:
                    self.ready=candidate;result['session']=candidate;candidate=None
        except Exception as exc:result['error']=type(exc).__name__
        finally:
            if candidate is not None:candidate.close()
            done.set()

    def pcm(self):
        try:
            while not self.stopped.is_set() and not self.interrupted_at:
                session=self.current;began=time.monotonic();sent=0
                for block in session.pcm():
                    # Не отправлять следующую песню заранее, пока C3 ещё играет предыдущую.
                    if self.pace and self.stopped.wait(max(0,began+sent/32000-time.monotonic())):return
                    if self.stopped.is_set() or self.interrupted_at:return
                    sent+=len(block)
                    yield block
                if self.stopped.is_set() or self.interrupted_at or not getattr(session,'completed',False):return
                done=threading.Event();result={}
                worker=threading.Thread(target=self._prepare_next,args=(session.track.id,done,result),daemon=True)
                self.advance_worker=worker
                worker.start()
                # У C3 read-timeout 1.5с: поддерживать PCM-поток тишиной, пока готовится источник.
                while not done.wait(.02):
                    if self.stopped.is_set() or self.interrupted_at:return
                    yield b'\0'*1024
                    if self.stopped.wait(.012):return
                candidate=result.get('session')
                if candidate is None:
                    logging.getLogger('uvicorn.error').warning('Music autoplay unavailable type=%s',result.get('error','cancelled'))
                    return
                with self.guard:
                    if self.stopped.is_set() or self.interrupted_at:
                        candidate.close();return
                    self.current=candidate;self.ready=None;self.pending_track=None
                logging.getLogger('uvicorn.error').info('Music autoplay advanced to next personal track')
        finally:self.close()

    def close(self):
        with self.guard:
            self.stopped.set()
            self.current.close()
            if self.ready is not None:
                self.ready.close();self.ready=None
