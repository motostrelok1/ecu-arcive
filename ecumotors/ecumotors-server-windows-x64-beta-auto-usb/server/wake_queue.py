"""Ограниченная RAM-очередь: HTTP-приём не ждёт каждый шаг локального Vosk."""
from collections import deque
from threading import Condition, Lock, Thread
import time

class WakeDecodeQueue:
    def __init__(self,wake,capacity=16):
        self.wake=wake;self.capacity=capacity
        self.condition=Condition();self.feed_lock=Lock();self.items=deque()
        self.session=None;self.epoch=0;self.hit=None;self.closed=False;self.failed=False
        self.worker=None
        self.metrics={'queued':0,'max_queued':0,'overflows':0,'errors':0,'maximum_age_ms':0}

    def _select(self,session):
        if self.session!=session:
            self.session=session;self.epoch+=1;self.items.clear();self.hit=None

    def submit(self,session,sequence,pcm,mode):
        with self.condition:
            if self.closed:raise RuntimeError('Wake decoder closed')
            self._select(session)
            if self.failed:
                self.failed=False;raise RuntimeError('Local wake decode failed')
            if self.hit is not None:
                at=self.hit;self.hit=None
                if time.monotonic()-at<2.5:return True
            if len(self.items)>=self.capacity:
                self.metrics['overflows']+=1
                self.epoch+=1;self.items.clear()
                raise ValueError('Wake queue full')
            self.items.append((self.epoch,session,sequence,bytes(pcm),mode,time.monotonic()))
            self.metrics['queued']=len(self.items)
            self.metrics['max_queued']=max(self.metrics['max_queued'],len(self.items))
            if self.worker is None:
                self.worker=Thread(target=self._work,name='local-wake-decode',daemon=True);self.worker.start()
            self.condition.notify()
        return False

    def warmup(self,session,sequence,pcm):
        with self.condition:
            self._select(session);self.epoch+=1;self.items.clear();self.hit=None
        with self.feed_lock:
            self.wake.feed(session,sequence,pcm,playback_warmup=True)
            self.wake.playback_chunks+=1
        return False

    def _work(self):
        while True:
            with self.condition:
                self.condition.wait_for(lambda:self.closed or self.items)
                if self.closed:return
                item=self.items.popleft();self.metrics['queued']=len(self.items)
            epoch,session,sequence,pcm,mode,at=item
            try:
                with self.feed_lock:
                    with self.condition:
                        if epoch!=self.epoch:continue
                    hit=self.wake.feed(session,sequence,pcm)
                    if mode=='playback-aec':
                        self.wake.playback_chunks+=1;self.wake.playback_detections+=int(hit)
                with self.condition:
                    if epoch!=self.epoch:continue
                    self.metrics['maximum_age_ms']=max(self.metrics['maximum_age_ms'],round((time.monotonic()-at)*1000))
                    if hit:
                        self.hit=time.monotonic();self.items.clear();self.metrics['queued']=0
            except Exception:
                with self.condition:
                    self.metrics['errors']+=1;self.failed=True;self.items.clear();self.metrics['queued']=0

    def close(self):
        with self.condition:
            self.closed=True;self.items.clear();self.condition.notify_all()
        if self.worker:self.worker.join(timeout=3)
