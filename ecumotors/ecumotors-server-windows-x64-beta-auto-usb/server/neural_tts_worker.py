"""Локальный Silero worker: только JSON pipes и PCM16/16кГц, без сети и файлов речи."""
import base64
import hashlib
import json
import os
from pathlib import Path
import sys
from xml.sax.saxutils import escape

ROOT=Path(__file__).resolve().parent.parent
sys.path.insert(0,str(ROOT))

def main():
    import numpy as np
    import torch
    from scipy.signal import resample_poly
    torch.set_num_threads(2)
    torch.set_num_interop_threads(1)
    model_path=ROOT/'server/models/silero-ru/v5_6_ru.pt'
    expected='04cc9b1d08ce38bcaa9d02c488d80d3e6806d17f7eaa7c95982f36a3cbf50b2e'
    if hashlib.sha256(model_path.read_bytes()).hexdigest()!=expected:
        raise RuntimeError('Model checksum mismatch')
    model=torch.package.PackageImporter(str(model_path)).load_pickle('tts_models','model')
    model.to(torch.device('cpu'))
    print(json.dumps({'ready':True,'format':'pcm_s16le','rate':16000,'channels':1}),flush=True)
    for line in sys.stdin:
        request={}
        try:
            request=json.loads(line)
            text=request.get('text')
            speaker=request.get('speaker')
            rate=request.get('rate','medium')
            if not isinstance(text,str) or not 1<=len(text)<=900 or speaker not in model.speakers:
                raise ValueError('Invalid synthesis options')
            if rate not in ('slow','medium','fast'):raise ValueError('Invalid rate')
            with torch.inference_mode():
                source={'text':text} if rate=='medium' else {'ssml_text':f'<speak><prosody rate="{rate}">{escape(text)}</prosody></speak>'}
                audio=model.apply_tts(**source,speaker=speaker,sample_rate=24000,
                                      put_accent=True,put_stress_homo=True,put_yo=True,put_yo_homo=True)
            samples=audio.detach().cpu().numpy().reshape(-1)
            if not np.all(np.isfinite(samples)):raise ValueError('Nonfinite audio')
            samples=resample_poly(samples,2,3)
            pcm=np.round(np.clip(samples,-1,32767/32768)*32768).astype('<i2').tobytes()
            if not pcm or len(pcm)>1920000:raise ValueError('Audio limit')
            print(json.dumps({'id':request['id'],'ok':True,'pcm':base64.b64encode(pcm).decode('ascii')}),flush=True)
        except Exception:
            # Ни текст, ни внутренний traceback/пути модели не идут в протокол.
            print(json.dumps({'id':request.get('id'),'ok':False,'error':'neural_tts_failed'}),flush=True)

if __name__=='__main__':
    try:main()
    except Exception:
        print('{"ready":false,"error":"neural_tts_initialization_failed"}',flush=True)
        raise SystemExit(1)
