"""Клиент изолированного распознавателя музыкальных названий."""
import base64,json,os
from server.tts_worker import WindowsTTS,ROOT

class MusicSTT(WindowsTTS):
    def __init__(self):
        python=ROOT/'.venv-music-stt'/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
        super().__init__(timeout=30,command=[str(python),'-X','utf8',str(ROOT/'server/music_stt_worker.py')])
    def transcribe(self,pcm):
        if not 8000<=len(pcm)<=384000 or len(pcm)%2:raise ValueError('Invalid PCM length')
        with self._lock:
            try:
                self.start();self._sequence+=1
                self._process.stdin.write(json.dumps({'id':self._sequence,'pcm':base64.b64encode(pcm).decode()})+'\n')
                self._process.stdin.flush();result=self._receive()
                if result.get('id')!=self._sequence or result.get('ok') is not True:raise RuntimeError('Local music STT failed')
                text=result.get('text')
                if not isinstance(text,str) or len(text)>500:raise RuntimeError('Invalid STT output')
                return text
            except Exception:
                self.close();raise
