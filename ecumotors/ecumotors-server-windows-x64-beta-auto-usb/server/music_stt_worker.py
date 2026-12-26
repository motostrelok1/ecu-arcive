"""Локальный многоязычный STT: только PCM в памяти, сеть/запись речи не используются."""
import base64,json,sys
from pathlib import Path
ROOT=Path(__file__).resolve().parent.parent

def main():
    import numpy as np
    from faster_whisper import WhisperModel
    model=WhisperModel(str(ROOT/'server/models/faster-whisper-base'),device='cpu',compute_type='int8',cpu_threads=2,local_files_only=True)
    print(json.dumps({'ready':True,'format':'pcm_s16le','rate':16000,'channels':1}),flush=True)
    for line in sys.stdin:
        req={}
        try:
            if len(line)>600000:raise ValueError()
            req=json.loads(line);pcm=base64.b64decode(req['pcm'],validate=True)
            if not 8000<=len(pcm)<=384000 or len(pcm)%2:raise ValueError()
            audio=np.frombuffer(pcm,dtype='<i2').astype('float32')/32768
            segments,info=model.transcribe(audio,language=None,beam_size=3,temperature=0,
                condition_on_previous_text=False,vad_filter=False,
                initial_prompt='Названия песен и исполнителей. Song titles and artists.',
                no_speech_threshold=0.6)
            text=' '.join(s.text.strip() for s in segments if s.no_speech_prob<0.7).strip()[:500]
            print(json.dumps({'id':req['id'],'ok':True,'text':text},ensure_ascii=False),flush=True)
        except Exception:
            print(json.dumps({'id':req.get('id'),'ok':False,'error':'local_music_stt_failed'}),flush=True)
if __name__=='__main__':
    try:main()
    except Exception:
        print('{"ready":false,"error":"local_music_stt_unavailable"}',flush=True)
