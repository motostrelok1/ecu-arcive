"""Эксперимент: фоновый PCM распознаётся только локальным Vosk, без хранения/LLM."""
import json
import re
import time
from array import array
import math


def words(text):
    return re.findall(r"[а-яёa-z]+", text.casefold().replace("ё", "е"))


class ServerWake:
    def __init__(self, model_loader, name, recognizer_factory=None):
        self.name = words(name)
        if not self.name or len(self.name) > 3:
            raise ValueError("Имя активации: от одного до трёх слов")
        self.model_loader = model_loader
        self.factory = recognizer_factory
        self.sessions = {}
        self.chunks = 0
        self.detections = 0
        self.playback_chunks = 0
        self.playback_detections = 0
        self.diagnostics={'peak':0,'rms':0,'max_peak':0,'last_feed_ms':0,'maximum_feed_ms':0,'sequence_resets':0,'periodic_resets':0,'partial_name_matches':0,'name_variant_matches':0,'playback_warmups':0,'last_warmup_ms':0}

    def contains_name(self, text):
        tokens = words(text)
        return any(tokens[i:i+len(self.name)] == self.name
                   for i in range(len(tokens)-len(self.name)+1))

    def feed(self, session, sequence, pcm, playback_warmup=False):
        now = time.monotonic()
        self.sessions = {k:v for k,v in self.sessions.items() if now-v['last'] < 15}
        state = self.sessions.get(session)
        if state is not None and sequence!=state['next']:self.diagnostics['sequence_resets']+=1
        if state is None or sequence != state['next'] or now-state['last'] > 2.5:
            if state is None and len(self.sessions) >= 2:
                oldest=min(self.sessions,key=lambda k:self.sessions[k]["last"])
                del self.sessions[oldest]
            factory = self.factory
            if factory is None:
                from vosk import KaldiRecognizer
                factory = KaldiRecognizer
            state = {'recognizer':factory(self.model_loader(),16000),
                     'last':now,'created':now,'next':sequence,'stable':0}
            self.sessions[session] = state
        samples=array('h');samples.frombytes(pcm)
        self.diagnostics['peak']=max((abs(v) for v in samples),default=0)
        self.diagnostics['max_peak']=max(self.diagnostics['max_peak'],self.diagnostics['peak'])
        self.diagnostics['rms']=round(math.sqrt(sum(v*v for v in samples)/len(samples))) if samples else 0
        began=time.perf_counter()
        rec = state['recognizer']
        if playback_warmup:
            # The C3 sends a 20ms zero handshake before starting its AEC queue.
            # Prepare the decoder here, while no live microphone frames can overflow.
            rec.AcceptWaveform(b'\0'*32000)
            rec.PartialResult()
            self.diagnostics['playback_warmups']+=1
            self.diagnostics['last_warmup_ms']=round((time.perf_counter()-began)*1000)
        final = rec.AcceptWaveform(pcm)
        result = json.loads(rec.Result() if final else rec.PartialResult())
        match = not playback_warmup and self.contains_name(result.get('text' if final else 'partial',''))
        elapsed=round((time.perf_counter()-began)*1000)
        self.diagnostics['last_feed_ms']=elapsed
        self.diagnostics['maximum_feed_ms']=max(self.diagnostics['maximum_feed_ms'],elapsed)
        if match:self.diagnostics['partial_name_matches']+=1
        if self.name==['софия'] and 'софья' in words(result.get('text' if final else 'partial','')):
            self.diagnostics['name_variant_matches']+=1

        state['stable'] = state['stable']+1 if match else 0
        hit = match and (final or state['stable'] >= 2)
        state.update(last=now,next=sequence+1)
        self.chunks += 1
        if hit:
            self.detections += 1
            del self.sessions[session]
        elif now-state['created']>30 and final:
            # Reset at a recognized utterance boundary, never in the middle of a name.
            self.diagnostics['periodic_resets']+=1
            del self.sessions[session]
        return hit
